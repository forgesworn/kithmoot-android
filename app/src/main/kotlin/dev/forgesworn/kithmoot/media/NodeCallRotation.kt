package dev.forgesworn.kithmoot.media

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/*
 * Rotating a node call relay login on a live connection.
 *
 * A scheduled login renewal restarts ICE on a healthy connection instead of
 * replacing it, so media, encoders and receivers carry on. The restart is
 * trusted only once the connection's selected pair runs over a relay candidate
 * gathered after the new login was installed: an ICE restart can otherwise
 * leave the old generation selected, on an allocation that dies with the old
 * login. Anything that cannot be proven falls back to replacing the
 * connection, as every renewal did before.
 *
 * Mirrors `src/node-call-rotation.ts` and `rotateInPlace` in the web client.
 * A ufrag, candidate or relay address read here never leaves this file: not
 * in a log, an exception message or a diagnostic.
 */

/** Longest wait for proof that a restart moved to the new login. */
internal const val ROTATION_PROOF_MAX_MS = 14_000L
/** A shorter window than this is not worth trying: rebuild instead. */
internal const val ROTATION_PROOF_MIN_MS = 5_000L
/** Room left before the old login's deadline for a fallback replacement and
 *  its make-before-break handoff. */
internal const val ROTATION_MARGIN_MS = 25_000L
internal const val ROTATION_POLL_MS = 1_000L
/** How long a re-check keeps looking before it falls back: a restart from the
 *  far end can briefly leave the selected pair on the previous generation. */
internal const val ROTATION_RECHECK_MS = 5_000L

/** How long a connection may spend proving an in-place rotation, given the
 *  time left on its old login, or null when it should be rebuilt instead. */
internal fun rotationWindow(oldRemainingMillis: Long): Long? =
    minOf(ROTATION_PROOF_MAX_MS, oldRemainingMillis - ROTATION_MARGIN_MS).takeIf { it >= ROTATION_PROOF_MIN_MS }

private val ufragLine = Regex("(?m)^a=ice-ufrag:(\\S+)\\s*$")

/** The ICE username fragment of a local description. */
internal fun localUfrag(sdp: String?): String? = sdp?.let { ufragLine.find(it)?.groupValues?.get(1) }

/** What the selected pair's local candidate says about itself. `ufrag` is
 *  null when the engine does not report `usernameFragment`. Deliberately not
 *  a data class, so no `toString` can carry the ufrag anywhere. */
internal class SelectedLocal(val type: String?, val ufrag: String?, val relayProtocol: String? = null)

/**
 * The local candidate of the transport's selected pair, or null when no pair
 * is selected yet. Engines without transport stats flag the selected pair
 * itself. More than one transport naming a pair is not a selection.
 */
internal fun selectedLocal(stats: List<CallRouteStat>): SelectedLocal? {
    val transports = stats.filter { it.type == "transport" && it.members["selectedCandidatePairId"] is String }
    val pair = if (transports.isNotEmpty()) {
        val id = transports.singleOrNull()?.members?.get("selectedCandidatePairId") ?: return null
        stats.firstOrNull { it.type == "candidate-pair" && it.id == id }
    } else stats.filter { it.type == "candidate-pair" && it.members["selected"] == true }.singleOrNull()
    val localId = pair?.members?.get("localCandidateId") as? String ?: return null
    val local = stats.firstOrNull { it.type == "local-candidate" && it.id == localId } ?: return null
    return SelectedLocal(local.members["candidateType"] as? String, local.members["usernameFragment"] as? String)
}

internal enum class RotationProof {
    /** The selected pair runs over a relay candidate of a local ICE generation
     *  that began after the new login was installed. A later restart from the
     *  far end can move the current generation on while the selected pair
     *  stays on an earlier one; both were gathered with the new login. */
    PROVEN,
    /** The engine names the selected relay candidate without its ufrag, so it
     *  can never prove a move. */
    UNPROVABLE,
    /** Not yet. */
    UNPROVEN,
}

/** [generations]: every local ufrag seen since the new login was installed,
 *  other than the one current at that moment. */
internal fun rotationProof(selected: SelectedLocal?, generations: Set<String>): RotationProof = when {
    selected?.type == "relay" && selected.ufrag != null && selected.ufrag in generations -> RotationProof.PROVEN
    selected?.type == "relay" && selected.ufrag == null -> RotationProof.UNPROVABLE
    else -> RotationProof.UNPROVEN
}

internal enum class RotationEnd {
    /** Proven, and still proven shortly before the old login ends: the link
     *  takes the new login's deadline. */
    KEPT,
    /** Replace this link now: no proof in the window, a failed re-check, an
     *  unprovable engine, or the old login's end with nothing else having
     *  replaced it. */
    REPLACE,
    /** Something else replaced or closed the link. */
    LEFT,
}

/**
 * Proves one link's in-place rotation, re-checks it shortly before the old
 * login ends, and backs it with a replacement at that end.
 *
 * Runs detached from the renewal: it holds no renewal or engine lock, and
 * every wait is a suspension. Times are milliseconds on [clock].
 *
 * - [current]: the link is still its device's current link, open, and the
 *   node call is still permitted. False stops the proof and the backstop.
 * - [superseded]: a forced all-peer recovery has started since the renewal.
 *   It stops the proof; the backstop stays armed until the old deadline.
 * - [paused]: a per-pair recovery for this link is pending. The proof waits.
 */
internal class NodeRotationProof(
    private val window: Long,
    private val installed: String?,
    private val oldDeadline: Long,
    private val clock: () -> Long,
    private val current: () -> Boolean,
    private val superseded: () -> Boolean,
    private val paused: () -> Boolean,
    private val selected: suspend () -> SelectedLocal?,
    private val currentUfrag: () -> String?,
) {
    /** Set when the engine reported a selected relay without its ufrag. */
    var unprovable = false
        private set

    // Every local generation seen since the new login was installed. Only the
    // proof's own coroutine touches it.
    private val generations = mutableSetOf<String>()

    suspend fun track(onProof: () -> Unit): RotationEnd {
        val untilDeadline = (oldDeadline - clock()).coerceAtLeast(1)
        val end = withTimeoutOrNull(untilDeadline) { prove(onProof) }
        // The old login has ended and nothing proved, re-checked or replaced
        // this link: it must not outlive that login.
        return end ?: if (current()) RotationEnd.REPLACE else RotationEnd.LEFT
    }

    private suspend fun prove(onProof: () -> Unit): RotationEnd {
        when (watch(window, ROTATION_POLL_MS)) {
            null -> return awaitBackstop()
            RotationProof.PROVEN -> onProof()
            else -> return RotationEnd.REPLACE
        }
        // Shortly before the old login ends, the old generation must not have
        // been selected again. Only then does this link take the new deadline.
        delay((oldDeadline - ROTATION_MARGIN_MS - clock()).coerceAtLeast(0))
        return when (watch(ROTATION_RECHECK_MS, 0)) {
            null -> awaitBackstop()
            RotationProof.PROVEN -> RotationEnd.KEPT
            else -> RotationEnd.REPLACE
        }
    }

    /** Stopped: leave the link to whatever took it over, but replace it at
     *  the old deadline if nothing did. */
    private suspend fun awaitBackstop(): RotationEnd =
        if (current()) awaitCancellation() else RotationEnd.LEFT

    /** PROVEN, UNPROVABLE, UNPROVEN once [limit] has passed, or null when the
     *  link was taken over. */
    private suspend fun watch(limit: Long, first: Long): RotationProof? {
        val from = clock()
        delay(first)
        while (true) {
            if (!current() || superseded()) return null
            if (!paused()) {
                currentUfrag()?.takeIf { it != installed }?.let { generations += it }
                val seen = selected()
                if (!current() || superseded()) return null
                if (!paused()) {
                    currentUfrag()?.takeIf { it != installed }?.let { generations += it }
                    when (val verdict = rotationProof(seen, generations)) {
                        RotationProof.PROVEN -> return verdict
                        RotationProof.UNPROVABLE -> { unprovable = true; return verdict }
                        RotationProof.UNPROVEN -> if (clock() - from >= limit) return verdict
                    }
                }
            }
            delay(ROTATION_POLL_MS)
        }
    }
}

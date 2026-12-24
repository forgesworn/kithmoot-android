package dev.forgesworn.kithmoot.ui

import dev.forgesworn.kithmoot.BuildConfig
import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.account.NostrDirectMessages
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.media.CallPeerSnapshot
import dev.forgesworn.kithmoot.media.CallSample
import dev.forgesworn.kithmoot.media.ForwardedCallFacts
import dev.forgesworn.kithmoot.protocol.NostrEvent

// Public support inbox and its advertised NIP-17 relays. Never derive
// either from the current room, an invitation or the account signer.
internal const val SUPPORT_RECIPIENT = "da19f1cd34beca44be74da4b306d9d1dd86b6343cef94ce22c49c6f59816e5bd"
internal val supportRelays = listOf("wss://relay.trotters.cc/", "wss://nos.lol/", "wss://relay.damus.io/", "wss://relay.primal.net/")

/** Build directly from counters and enums. Clipboard exports, native
 * error messages and even shortened device IDs have no place here. */
internal class SupportReport private constructor(val reference: String, val text: String) {
    companion object {
        fun create(symptom: DiagnosticSymptom, findings: List<DiagnosticFinding>,
            online: Boolean? = null, micElsewhere: Boolean? = null, listening: Boolean? = null,
            peers: List<CallPeerSnapshot> = emptyList(),
            sendSummary: String? = null, forwarded: ForwardedCallFacts? = null): SupportReport {
            val ref = Entropy.bytes(6).toHex()
            val version = BuildConfig.VERSION_NAME.takeIf { Regex("[0-9]{1,4}\\.[0-9]{1,4}\\.[0-9]{1,6}").matches(it) } ?: "unknown"
            val text = buildString {
                appendLine("KithMoot report $ref")
                appendLine("Android $version · ${symptom.name}")
                findings.take(16).forEach { appendLine("${it.code.name} ${it.outcome.name}") }
                sendSummary?.takeIf { it.isNotBlank() }?.let { appendLine(it.take(120)) }
                if (symptom == DiagnosticSymptom.CALL && online != null) {
                    appendLine("signalling=$online micElsewhere=$micElsewhere listening=$listening peers=${peers.size}")
                    forwarded?.let { appendLine(it.describe()) }
                    peers.take(8).forEachIndexed { index, peer ->
                        val state = peer.state?.takeIf { it in listOf("new", "connecting", "connected", "disconnected", "failed", "closed") } ?: "unknown"
                        appendLine("Peer ${index + 1} $state signals=${peer.signalsCompleted}/${peer.signalsStarted} health=${peer.healthReports} restored=${peer.tracksRestored} retry=${peer.recoveryAsked}")
                        val before = peer.samples.getOrNull(peer.samples.lastIndex - 1)
                        val last = peer.samples.lastOrNull()
                        if (before != null && last != null) {
                            fun change(select: (CallSample) -> Long?): String {
                                val a = select(before) ?: return "?"
                                val b = select(last) ?: return "?"
                                return if (b < a) "reset" else (b - a).coerceIn(0, 999999).toString()
                            }
                            appendLine("Audio packets in/out ${change { it.audioIn }}/${change { it.audioOut }} · video in/decoded/out ${change { it.videoIn }}/${change { it.videoDecoded }}/${change { it.videoOut }}")
                            if (last.fleetwingAccepted != null) appendLine("Fleetwing mic/camera ${change { it.fleetwingAccepted?.getOrNull(0) }}/${change { it.fleetwingAccepted?.getOrNull(1) }}")
                        }
                    }
                }
            }.trimEnd()
            return SupportReport(ref, text)
        }
    }

    suspend fun envelope(now: Long, current: () -> Boolean): NostrEvent {
        val secret = Entropy.bytes(32)
        return try {
            val wraps = NostrDirectMessages.prepare(LocalSigner(secret), SUPPORT_RECIPIENT, text, null, now, current).second
            wraps.single { it.kind == 1059 && it.tags == listOf(listOf("p", SUPPORT_RECIPIENT)) }
        } finally { secret.fill(0) }
    }
}

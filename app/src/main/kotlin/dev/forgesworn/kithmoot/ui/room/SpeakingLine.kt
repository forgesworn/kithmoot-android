package dev.forgesworn.kithmoot.ui.room

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import dev.forgesworn.kithmoot.ui.RoomState
import kotlinx.coroutines.delay

/**
 * Who is talking right now, held briefly so a name does not flicker in and
 * out between syllables.
 *
 * Entry is immediate - the moment somebody is in `speaking` they are held -
 * and the hold begins when somebody falls out of `speaking`.
 */
internal class HeldSpeakers(private val holdMs: Long = 1_000) {
    private var previous = emptySet<String>()
    private val expiresAt = mutableMapOf<String, Long>()

    /** True while somebody is being held past their actual speaking state,
     *  which is the only time a caller need tick this again on a timer. */
    val pending: Boolean get() = expiresAt.isNotEmpty()

    fun update(speaking: Set<String>, present: Set<String>, now: Long): Set<String> {
        val current = speaking.intersect(present)
        expiresAt.keys.retainAll(present)
        for (id in (previous - current).intersect(present)) expiresAt[id] = now + holdMs
        expiresAt.keys.removeAll(current)
        expiresAt.values.removeAll { now >= it }
        previous = current
        return current + expiresAt.keys
    }
}

/** [HeldSpeakers.update], reread on a timer only while somebody is held past
 *  their actual speaking state - a quiet call ticks nothing. */
@Composable
private fun rememberHeldSpeaking(roomId: String, speaking: Set<String>, present: Set<String>): Set<String> {
    val tracker = remember(roomId) { HeldSpeakers() }
    var held by remember(tracker) {
        mutableStateOf(tracker.update(speaking, present, android.os.SystemClock.elapsedRealtime()))
    }
    LaunchedEffect(tracker, speaking, present) {
        held = tracker.update(speaking, present, android.os.SystemClock.elapsedRealtime())
        while (tracker.pending) {
            delay(200)
            held = tracker.update(speaking, present, android.os.SystemClock.elapsedRealtime())
        }
    }
    return held
}

/**
 * The names to show for who is speaking, in the room's own tile order.
 *
 * This device's own person is left out entirely: their tile already carries
 * a speaking ring, and naming yourself on a line you are reading while you
 * talk is pointless. When only this device's own person is speaking, the
 * result is empty, exactly as when nobody is. A pure function so the
 * formatting can be tested without Compose.
 */
internal fun speakingNames(
    held: Set<String>,
    tiles: List<ParticipantTile>,
    profiles: Map<String, PublicProfile>,
): List<String> {
    val same = sameNamed(tiles, profiles)
    return tiles.filter { it.participant in held && !it.isSelf }.map { tile ->
        ownName(tile, profiles, tile.participant)?.let { keyedName(it, tile.participant, same) } ?: NAMELESS
    }
}

/** "Speaking: Daz, Donkey", or empty when nobody is. */
internal fun speakingLine(names: List<String>): String =
    if (names.isEmpty()) "" else "Speaking: " + names.joinToString(", ")

/**
 * One line naming who is talking, or nothing while the call is quiet.
 *
 * Deliberately plain text: no live-region semantics and no
 * `announceForAccessibility`, so TalkBack reaches it like any other label on
 * the screen rather than interrupting to announce every change of speaker.
 */
@Composable
internal fun SpeakingLine(state: RoomState, offPage: Set<String>) {
    val present = state.tiles.map { it.participant }.toSet()
    val held = rememberHeldSpeaking(state.roomId, state.speaking, present)
    val profiles = if (state.profilesEnabled) state.profiles else emptyMap()
    val line = speakingLine(speakingNames(held.intersect(offPage), state.tiles, profiles))
    if (line.isNotEmpty()) Text(
        line,
        style = MaterialTheme.typography.bodySmall,
        color = Color.White.copy(alpha = 0.85f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

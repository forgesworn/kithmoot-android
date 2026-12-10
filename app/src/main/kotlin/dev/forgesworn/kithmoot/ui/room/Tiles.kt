package dev.forgesworn.kithmoot.ui.room

import dev.forgesworn.kithmoot.account.shortNpub
import dev.forgesworn.kithmoot.session.Participant
import dev.forgesworn.kithmoot.session.Roles

/** One renderable track, still carrying the device it came off. */
data class TileTrack(val device: String, val trackId: String, val role: String)

/**
 * One person's tile group.
 *
 * There is one of these per **participant**, never per device. Someone sitting
 * at a laptop with their phone propped up beside it is one tile group with two
 * video panes in it, one name, and one microphone - not two strangers who
 * happen to share a face. Everything below is arranged so that the device count
 * is available where it is useful (labelling your own devices) and nowhere it
 * is not (the room's list of who is here).
 */
data class ParticipantTile(
    val participant: String,
    val isSelf: Boolean,
    val deviceCount: Int,
    /** Camera and screen tracks from every one of this person's devices. */
    val videos: List<TileTrack>,
    /** The device whose microphone the room is actually hearing, if any. */
    val micDevice: String?,
    /** True when the live microphone is the device you are holding. */
    val micIsThisDevice: Boolean,
    /** The device holding the microphone has muted it at the source; it is
     *  still live, just quiet. False when there is no live microphone. */
    val micMuted: Boolean = false,
    /** Set when this phone holds a contact card for the person: the name on
     *  it, or an empty string for a card without one. See storage/ContactBook.kt. */
    val cardName: String? = null,
    /** True when one of this person's devices is carrying their share's own
     *  sound as a separate track (`Roles.SCREEN_AUDIO`). Audio-only, so it
     *  never appears in [videos]. */
    val hasScreenAudio: Boolean = false,
    /** How loud this person is on this device only: 0.0 to 2.0, 1.0 being
     *  untouched. See media/CallVolume.kt. Meaningless for [isSelf]. */
    val callVolume: Float = 1.0f,
    val name: String? = null,
    val callAway: Boolean = false,
) {
    val holdsCard: Boolean get() = cardName != null
    val hasVideo: Boolean get() = videos.isNotEmpty()
    val hasMic: Boolean get() = micDevice != null
    val isSharingScreen: Boolean get() = videos.any { it.role == Roles.SCREEN }
    /** The web client's own name for a level dragged to zero: still in the
     *  room, just not heard here. */
    val isSilencedForYou: Boolean get() = !isSelf && callVolume <= 0f
}

/**
 * Folds the roster into tile groups.
 *
 * Ordering puts you first and everyone else in the roster's own stable order, so
 * the room does not reshuffle under your finger on every heartbeat. Only
 * [Participant.liveTracks] is used, which is what drops a second device's stale
 * microphone track after it has lost the claim.
 */
fun buildTiles(
    participants: List<Participant>,
    selfParticipant: String,
    selfDevice: String,
    /** Participants this phone holds a card for, to the name on the card. */
    cards: Map<String, String> = emptyMap(),
    /** This device's remembered call volume per participant. Missing means
     *  untouched (1.0). See media/CallVolume.kt. */
    volumes: Map<String, Float> = emptyMap(),
): List<ParticipantTile> = participants
    .map { person ->
        val isSelf = person.participant == selfParticipant
        ParticipantTile(
            participant = person.participant,
            isSelf = isSelf,
            deviceCount = person.deviceCount,
            videos = person.liveTracks
                .filter { it.role == Roles.CAMERA || it.role == Roles.SCREEN }
                .map { TileTrack(it.device, it.trackId, it.role) }
                // Screens before faces: if somebody is showing something, that is
                // what the room came to look at.
                .sortedWith(compareBy({ if (it.role == Roles.SCREEN) 0 else 1 }, { it.device }, { it.trackId })),
            micDevice = person.micDevice,
            micIsThisDevice = isSelf && person.micDevice == selfDevice,
            micMuted = person.micMuted,
            callAway = person.callDevices.isNotEmpty() &&
                person.devices.filter { it.device in person.callDevices }.all { it.callAway },
            cardName = cards[person.participant],
            name = person.devices.firstNotNullOfOrNull { it.name?.takeIf(String::isNotBlank) },
            hasScreenAudio = person.liveTracks.any { it.role == Roles.SCREEN_AUDIO },
            callVolume = volumes[person.participant] ?: 1.0f,
        )
    }
    .sortedWith(compareByDescending<ParticipantTile> { it.isSelf }.thenBy { it.participant })

/**
 * A pubkey, shortened for a label.
 *
 * Deliberately both ends rather than a prefix. Two keys that share a prefix are
 * cheap to grind; showing the tail as well means a name that looks right almost
 * certainly is.
 */
fun shortId(pubkey: String): String =
    if (pubkey.length <= 12) pubkey else "${pubkey.take(6)}…${pubkey.takeLast(4)}"

private val HEX_PUBKEY = Regex("^[0-9a-f]{64}$")

/**
 * A caller label for an incoming-call notification: [NAMELESS] for a bare
 * pubkey, never the key itself, and any other label as written. See
 * `service/BackgroundCallListenerService.kt`.
 */
fun callerLabel(caller: String): String = if (HEX_PUBKEY.matches(caller)) NAMELESS else caller

/** What the call calls somebody with no name: never their key (design-calm-shell check 13). */
const val NAMELESS = "Somebody"

/** Somebody's own name: their public profile's, the one on their contact
 *  card, or the one they announced. Null when they have none. */
internal fun ownName(tile: ParticipantTile?, profiles: Map<String, PublicProfile>, participant: String): String? =
    profiles[participant]?.name?.takeIf { it.isNotBlank() }
        ?: tile?.cardName?.takeIf { it.isNotBlank() }
        ?: tile?.name?.takeIf { it.isNotBlank() }

/**
 * Everybody here whose name somebody else here also claims, compared as the
 * web client does: trimmed, ignoring case. Only they get the short key next
 * to their name, so two people called Robin can be told apart; nobody else
 * shows a key on the call, and a nameless person is [NAMELESS] with none
 * (design-calm-shell C7 and check 13).
 */
internal fun sameNamed(tiles: List<ParticipantTile>, profiles: Map<String, PublicProfile>): Set<String> =
    tiles.distinctBy { it.participant }
        .mapNotNull { tile -> ownName(tile, profiles, tile.participant)?.let { it.trim().lowercase() to tile.participant } }
        .groupBy({ it.first }, { it.second })
        .values.filter { it.size > 1 }.flatten().toSet()

/** [name], with [participant]'s short key when they are in [sameNamed]. */
internal fun keyedName(name: String, participant: String, sameNamed: Set<String>): String =
    if (participant in sameNamed) "$name (${if (HEX_PUBKEY.matches(participant)) shortNpub(participant) else shortId(participant)})" else name

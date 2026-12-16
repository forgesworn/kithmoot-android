package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.protocol.OwnerApprovedRoomEpoch
import dev.forgesworn.kithmoot.protocol.RoomEpoch
import dev.forgesworn.kithmoot.protocol.SignedRoomLink
import dev.forgesworn.kithmoot.storage.SavedRoom

/** What a member's phone does with the signed new link the maker of a browser room announced. */
sealed interface AnnouncedLinkStep {
    /** Not this room's switch, not yet on the new key, or kept already: nothing changes. */
    data object Ignore : AnnouncedLinkStep
    /** The maker's clock is ahead of this one: stop the old link now, keep the new one in [seconds]. */
    data class Later(val seconds: Long) : AnnouncedLinkStep
    /** Keep [room]: the room's new link, and this epoch as the room's from the maker's rotatedAt. */
    data class Keep(val room: SavedRoom) : AnnouncedLinkStep
    /** Share [url], the room's new link, without keeping it: a paired phone, or a room kept in a
     *  way a link that knocks cannot be. The old link is stopped all the same. */
    data class ShareOnly(val url: String) : AnnouncedLinkStep
}

/**
 * Whether a knock on the room's new link is let straight in: the newest signed word ([states],
 * any order) says asking is off, and the room has removed nobody, since a removed person and
 * a newcomer look alike at the door. Nothing said, a room that knocks asks. As the web's
 * knock policy.
 */
fun letsKnocksStraightIn(states: List<dev.forgesworn.kithmoot.protocol.AskFirstState>, removed: Collection<String>): Boolean {
    val newest = states.maxByOrNull { it.version } ?: return false
    return !newest.on && removed.isEmpty()
}

/** The longest wait for this clock to reach the maker's, as the web's. */
private const val LATEST_WAIT_SECONDS = 15L * 60

/**
 * A room made in a browser that can change to asking first, as the web's `askFirstRoom`: its
 * link is answered by devices rather than a keeper, a node or a Bothy route, it is open to
 * whoever holds the link rather than named members, and it is not a conference, quiet or
 * self-destructing room, whose links and keys work differently.
 */
fun askFirstRoom(saved: SavedRoom, keeper: Boolean, bothy: Boolean): Boolean {
    val policy = saved.policy
    return saved.invitation != null && saved.nodeRoom == null && saved.nativeAuthority == null && !keeper && !bothy &&
        policy?.members.isNullOrEmpty() && policy?.quiet != true && saved.ends == null && !saved.destruct
}

/**
 * The maker's signed `link` (checked against the pinned inviter before this): a member keeps it
 * once this device is on the key the switch sealed (epoch 1 or later) and its clock has reached
 * the room's rotatedAt. Kept, the room shares that link, is kept as one whose desk is its
 * maker, and holds this epoch from that rotatedAt, as every grant on the new link does. As the
 * web's `adoptAnnouncedLink`.
 */
fun followAnnouncedLink(saved: SavedRoom, link: SignedRoomLink, epoch: RoomEpoch?, browserRoom: Boolean, now: Long): AnnouncedLinkStep {
    if (!browserRoom || epoch == null || epoch.epoch < 1) return AnnouncedLinkStep.Ignore
    // Already a link that knocks: this one, or the maker's own room.
    if (saved.invitation?.invitation?.ownerApprovedRoom != null) return AnnouncedLinkStep.Ignore
    if (link.rotatedAt > now) return AnnouncedLinkStep.Later(minOf(link.rotatedAt - now + 1, LATEST_WAIT_SECONDS))
    val url = saved.askFirstLinkUrl(link.bearer) ?: return AnnouncedLinkStep.Ignore
    return try {
        AnnouncedLinkStep.Keep(saved.withAskFirstLink(url, OwnerApprovedRoomEpoch(epoch, link.rotatedAt, desk = true)))
    } catch (_: IllegalArgumentException) { AnnouncedLinkStep.ShareOnly(url) }
}

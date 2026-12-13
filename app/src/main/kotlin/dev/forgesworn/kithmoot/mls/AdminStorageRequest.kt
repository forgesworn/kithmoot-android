package dev.forgesworn.kithmoot.mls

import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.vmls.ffi.VmlsMemberInfo

/** Compare the exact reviewed leaf and device with the current native roster.
 * The two bindings must remain live through final consent and publication. */
internal fun storageMemberExpiry(members: List<VmlsMemberInfo>, ownLeaf: String, persona: String, leaf: String,
    device: String, destination: VmlsPrivateRequestDestination, now: Long): ULong {
    require(now >= 0 && persona != destination.keeper && leaf != ownLeaf && device != destination.transmittingDevice)
    fun confirmed(row: VmlsMemberInfo, expectedLeaf: String, expectedDevice: String) {
        require(row.member.leafId.toHex() == expectedLeaf && row.member.device.toHex() == expectedDevice &&
            row.member.identity.toHex() == persona && row.homeBox.toHex() == destination.node &&
            !row.pending && row.bindingExpiresAt > now.toULong()) { "Review the two confirmed devices on this storage node." }
        require(members.count { it.member.device.toHex() == expectedDevice || it.member.leafId.toHex() == expectedLeaf } == 1)
    }
    val own = members.single { it.own }
    val target = members.single { it.member.leafId.toHex() == leaf }
    confirmed(own, ownLeaf, destination.transmittingDevice)
    confirmed(target, leaf, device)
    return minOf(own.bindingExpiresAt, target.bindingExpiresAt)
}

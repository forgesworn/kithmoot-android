package dev.forgesworn.kithmoot.mls

import dev.forgesworn.vmls.ffi.VmlsDestination
import dev.forgesworn.vmls.ffi.VmlsReturnRoute

/** Product boundary only: the experimental wire keeps independent homes. */
internal object InvitationDevelopmentPolicy {
    fun requireEnabled(debug: Boolean, explicitlyEnabled: Boolean) {
        check(debug && explicitlyEnabled) { "Experimental invitation MLS requires an explicitly enabled development build." }
    }
    // A paired home does not establish invitation mailbox rights.
    fun requirePrivateReturn(route: VmlsReturnRoute) {
        require(route is VmlsReturnRoute.PrivateOob) {
            "This invitation requires a separate mailbox. It cannot use the in-person exchange."
        }
    }

    fun requirePrivateExport(destination: VmlsDestination) {
        require(destination is VmlsDestination.InvitationOob && destination.contextCommitment.size == 32) {
            "The saved response is not addressed to the in-person exchange."
        }
    }

    fun requireSingleHome(groupHome: ByteArray, leafHome: ByteArray) {
        require(groupHome.size == 32 && leafHome.size == 32 && groupHome.contentEquals(leafHome)) {
            "This app currently delivers through one paired home. The invitation names different group and leaf homes."
        }
    }
}

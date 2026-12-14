package dev.forgesworn.kithmoot.mls

import dev.forgesworn.vmls.ffi.VmlsDestination
import dev.forgesworn.vmls.ffi.VmlsReturnRoute
import kotlin.test.Test
import kotlin.test.assertFailsWith

class InvitationDevelopmentPolicyTest {
    @Test fun `release and default debug both refuse before invitation operations`() {
        assertFailsWith<IllegalStateException> { InvitationDevelopmentPolicy.requireEnabled(false, false) }
        assertFailsWith<IllegalStateException> { InvitationDevelopmentPolicy.requireEnabled(false, true) }
        assertFailsWith<IllegalStateException> { InvitationDevelopmentPolicy.requireEnabled(true, false) }
        InvitationDevelopmentPolicy.requireEnabled(true, true)
    }
    @Test fun `app refuses unsupported delivery topology before leaf preparation`() {
        val home = ByteArray(32) { 1 }
        InvitationDevelopmentPolicy.requireSingleHome(home, home.copyOf())
        assertFailsWith<IllegalArgumentException> { InvitationDevelopmentPolicy.requireSingleHome(home, ByteArray(32) { 2 }) }
        assertFailsWith<IllegalArgumentException> { InvitationDevelopmentPolicy.requireSingleHome(home, byteArrayOf(1)) }
    }

    @Test fun `same home cannot convert mailbox rights into an in-person return`() {
        val home = ByteArray(32) { 7 }
        val context = ByteArray(32) { 4 }
        InvitationDevelopmentPolicy.requireSingleHome(home, home)
        InvitationDevelopmentPolicy.requirePrivateReturn(VmlsReturnRoute.PrivateOob)
        InvitationDevelopmentPolicy.requirePrivateExport(VmlsDestination.InvitationOob(context))
        assertFailsWith<IllegalArgumentException> {
            InvitationDevelopmentPolicy.requirePrivateReturn(VmlsReturnRoute.LinkMailbox(home))
        }
        assertFailsWith<IllegalArgumentException> {
            InvitationDevelopmentPolicy.requirePrivateExport(VmlsDestination.InvitationMailbox(context, home))
        }
        assertFailsWith<IllegalArgumentException> {
            InvitationDevelopmentPolicy.requirePrivateExport(VmlsDestination.InvitationOob(ByteArray(0)))
        }
    }
}

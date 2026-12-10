package dev.forgesworn.kithmoot.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.forgesworn.kithmoot.epoch.NativeHostingStatus
import dev.forgesworn.kithmoot.protocol.KIND_INVITATION_RETIREMENT
import dev.forgesworn.kithmoot.protocol.KIND_ROOM_REKEY
import dev.forgesworn.kithmoot.session.RoomEpochState
import dev.forgesworn.kithmoot.ui.room.ROOM_TITLE_TAG
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

class NativeHostClosureTest {
    @get:Rule val compose = createComposeRule()

    @Test fun keeperCanEndOrdinaryRoomAndCloseAnApprovedPeersSession() = runBlocking {
        val fixture = NativeHostFixture()
        try {
            fixture.startModel()
            compose.showNativeHost(fixture)
            compose.onNodeWithText("Start nearby chat").performScrollTo().performClick()
            val saved = fixture.opened()
            val now = System.currentTimeMillis() / 1_000
            val identity = fixture.identity(saved, now)
            val joining = async { fixture.join(saved, now, who = identity) }
            NativeHostFixture.await("member requests access") {
                fixture.model.room.value.letInAsks.any { it.participant == identity.participant }
            }
            compose.onNodeWithText("Let in").performClick()
            val peer = joining.await()
            fixture.awaitHost("keeper may end the room") {
                fixture.model.room.value.nativeHosting?.canChangeMembers == true
            }
            compose.onNodeWithTag(ROOM_TITLE_TAG).performClick()
            val end = compose.onNodeWithText("End room for everyone…")
            end.performScrollTo().performClick()
            compose.onNodeWithText("End this room for everyone?").assertIsDisplayed()
            compose.onNodeWithText("Cancel").performClick()
            assertFalse(peer.epochState.value is RoomEpochState.Closed)

            end.performScrollTo().performClick()
            compose.onNodeWithText("End room").performClick()
            fixture.awaitHost("holder and member receive room closure") {
                fixture.model.room.value.nativeHosting?.status == NativeHostingStatus.CLOSED &&
                    peer.epochState.value is RoomEpochState.Closed
            }
            assertFalse(fixture.model.room.value.canShareInvitation)
            assertEquals(1, fixture.phoneEvents.filter { it.kind == KIND_INVITATION_RETIREMENT }.distinctBy { it.id }.size)
            assertEquals(1, fixture.phoneEvents.filter { it.kind == KIND_ROOM_REKEY }.distinctBy { it.id }.size)
        } finally {
            fixture.close()
        }
    }
}

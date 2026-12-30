package dev.forgesworn.kithmoot.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.forgesworn.kithmoot.epoch.NativeHostingLifecycle
import dev.forgesworn.kithmoot.epoch.NativeHostingStatus
import dev.forgesworn.kithmoot.protocol.KIND_INVITATION_RETIREMENT
import dev.forgesworn.kithmoot.protocol.KIND_ROOM_REKEY
import dev.forgesworn.kithmoot.session.RoomEpochState
import dev.forgesworn.kithmoot.ui.room.ROOM_TITLE_TAG
import dev.forgesworn.kithmoot.ui.room.STAY_TO_TELL_MEMBERS
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    /** Ending the room restarts the radio, so for a few seconds there is nobody to tell. */
    @Test fun aMemberIsToldOnceTheRadioHasFoundThemAgain() = runBlocking<Unit> {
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
            fixture.reconnectMs = 4_000
            compose.onNodeWithTag(ROOM_TITLE_TAG).performClick()
            compose.onNodeWithText("End room for everyone…").performScrollTo().performClick()
            compose.onNodeWithText("End room").performClick()
            fixture.awaitHost("the ending waits for somebody to tell") {
                fixture.model.room.value.nativeHosting?.let {
                    it.status == NativeHostingStatus.RECOVERING && it.lifecycle == NativeHostingLifecycle.CLOSED } == true
            }
            compose.onNodeWithText(STAY_TO_TELL_MEMBERS).performScrollTo().assertIsDisplayed()
            fixture.awaitHost("the member is told the room ended", diagnostic = {
                "nearby=${fixture.model.room.value.nearby} peer=${peer.epochState.value} radios=${fixture.radios.size}"
            }) {
                fixture.model.room.value.nativeHosting?.status == NativeHostingStatus.CLOSED &&
                    peer.epochState.value is RoomEpochState.Closed
            }
            compose.onNodeWithText(STAY_TO_TELL_MEMBERS).performScrollTo().assertIsDisplayed()
        } finally {
            fixture.close()
        }
    }

    /** The relay turns the notice down until the room is gone from this phone. */
    @Test fun relaysAreStillToldAfterAnEndedRoomIsRemoved() = runBlocking {
        val fixture = NativeHostFixture()
        try {
            fixture.startModel()
            compose.showNativeHost(fixture)
            compose.onNodeWithText("Start nearby + Internet chat").performScrollTo().performClick()
            val saved = fixture.opened()
            fixture.awaitHost("keeper may end the room") {
                fixture.model.room.value.nativeHosting?.canChangeMembers == true
            }
            fixture.retirementAccepted = false
            compose.onNodeWithTag(ROOM_TITLE_TAG).performClick()
            compose.onNodeWithText("End room for everyone…").performScrollTo().performClick()
            compose.onNodeWithText("End room").performClick()
            fixture.awaitHost("the keeper sends the notice and is turned down") {
                !fixture.model.room.value.nativeHostingBusy &&
                    fixture.relayWrites.any { it.kind == KIND_INVITATION_RETIREMENT }
            }
            fixture.main { fixture.model.leave() }
            NativeHostFixture.await("the ended room is left") {
                fixture.model.stage.value == Stage.START && !fixture.model.start.value.busy && fixture.radios.all { it.closed }
            }
            fixture.main { fixture.model.forgetRoom(saved.id) }
            NativeHostFixture.await("the ended room is removed") {
                !fixture.model.start.value.busy && fixture.app.savedRooms.get(saved.id) == null
            }
            assertNull(fixture.sourceStore(saved).read())
            assertNull(fixture.courierStore(saved).read())
            assertTrue(fixture.stored.none { it.kind == KIND_INVITATION_RETIREMENT })

            fixture.retirementAccepted = true
            // A try turned down just before this waits a minute, and the app looks every 15 seconds.
            withTimeout(150_000) { while (fixture.stored.none { it.kind == KIND_INVITATION_RETIREMENT }) delay(250) }
            val notice = fixture.stored.single { it.kind == KIND_INVITATION_RETIREMENT }
            assertEquals(notice, fixture.relayWrites.first { it.kind == KIND_INVITATION_RETIREMENT })
            assertEquals(1, fixture.stored.count { it.kind == KIND_ROOM_REKEY })
        } finally {
            fixture.close()
        }
    }
}

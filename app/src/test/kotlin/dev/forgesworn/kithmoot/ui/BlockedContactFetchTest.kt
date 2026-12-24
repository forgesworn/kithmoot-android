package dev.forgesworn.kithmoot.ui

import dev.forgesworn.kithmoot.account.DeviceBlock
import dev.forgesworn.kithmoot.account.SignetDirectoryView
import dev.forgesworn.kithmoot.protocol.DISAPPEARING_LIMITS_NOTE
import dev.forgesworn.kithmoot.relay.RoomRoute
import dev.forgesworn.kithmoot.session.ChatAttachment
import dev.forgesworn.kithmoot.session.FileAttachmentRequest
import dev.forgesworn.kithmoot.session.RecordingAttachmentRequest
import dev.forgesworn.kithmoot.storage.SavedRoomSummary
import dev.forgesworn.kithmoot.ui.room.BlockedAttachmentException
import dev.forgesworn.kithmoot.ui.room.downloadAttachmentEnvelope
import dev.forgesworn.kithmoot.ui.room.roomInfoDisappearingNotice
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BlockedContactFetchTest {
    @Rule @JvmField val temp = TemporaryFolder()

    @Test
    fun `privateChatProfileScope omits blocked peers from device blocks and Signet contacts`() {
        val account = "11".repeat(32)
        val allowedPeer = "22".repeat(32)
        val deviceBlockedPeer = "33".repeat(32)
        val signetBlockedPeer = "44".repeat(32)
        val state = StartState(
            account = AccountView(pubkey = account, npub = "npub1test", short = "test", method = "local"),
            publicProfiles = true,
            savedRooms = listOf(
                SavedRoomSummary("r1", "Allowed", secondary = false, openedAt = 1L, account = account, privatePeer = allowedPeer, route = RoomRoute.INTERNET),
                SavedRoomSummary("r2", "DeviceBlocked", secondary = false, openedAt = 2L, account = account, privatePeer = deviceBlockedPeer, route = RoomRoute.INTERNET),
                SavedRoomSummary("r3", "SignetBlocked", secondary = false, openedAt = 3L, account = account, privatePeer = signetBlockedPeer, route = RoomRoute.INTERNET),
            ),
            blockedHere = listOf(DeviceBlock(deviceBlockedPeer, 100L)),
            signetContacts = SignetDirectoryView(blocked = setOf(signetBlockedPeer)),
        )

        val (_, peers) = privateChatProfileScope(state)
        assertEquals(listOf(allowedPeer), peers)
    }

    @Test
    fun `profileAuthorsToAsk excludes blocked pubkeys case-insensitively`() {
        val blockedLower = "aa".repeat(32)
        val allowed = "bb".repeat(32)
        val asked = profileAuthorsToAsk(
            authors = listOf(blockedLower.uppercase(), allowed),
            known = emptySet(),
            givenUp = emptySet(),
            blocked = setOf(blockedLower),
        )
        assertEquals(listOf(allowed), asked)
    }

    @Test
    fun `blocked attachment downloads refuse before any HTTP or group storage request`() = runTest {
        val blockedPeer = "aa".repeat(32)
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("never-fetched"))
        server.start()
        try {
            val att = ChatAttachment(
                url = server.url("/blob.bin").toString(),
                sha256 = "00".repeat(32),
                key = "11".repeat(32),
                name = "photo.png",
                type = "image/png",
                size = 64L,
            )
            var groupCalls = 0
            assertFailsWith<BlockedAttachmentException> {
                downloadAttachmentEnvelope(
                    attachment = att,
                    senderPubkey = blockedPeer,
                    isBlocked = { it.equals(blockedPeer, ignoreCase = true) },
                    fetchGroup = { groupCalls++; null },
                    httpFetch = { server.url("/blob.bin").toString().toByteArray() },
                )
            }
            // Fail closed when predicate is supplied but sender identity is missing.
            assertFailsWith<BlockedAttachmentException> {
                downloadAttachmentEnvelope(
                    attachment = att,
                    senderPubkey = null,
                    isBlocked = { false },
                    fetchGroup = { groupCalls++; null },
                    httpFetch = { ByteArray(0) },
                )
            }
            val fileReq = FileAttachmentRequest(
                attachment = att,
                root = temp.newFolder("files"),
                beforeFetch = { throw BlockedAttachmentException() },
            )
            fileReq.use { req ->
                assertFailsWith<BlockedAttachmentException> { req.download() }
            }
            val recReq = RecordingAttachmentRequest(
                attachment = att.copy(type = "audio/mp4"),
                cache = temp.newFolder("rec"),
                beforeFetch = { throw BlockedAttachmentException() },
            )
            recReq.use { req ->
                assertFailsWith<BlockedAttachmentException> { req.download() }
            }
            assertEquals(0, groupCalls)
            assertEquals(0, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `roomInfoDisappearingNotice includes offline recipient warning when timer is enabled`() {
        assertNull(roomInfoDisappearingNotice(0L))
        val notice = roomInfoDisappearingNotice(300L)!!
        assertTrue(notice.contains(DISAPPEARING_LIMITS_NOTE))
        assertTrue(notice.contains("Members who stay offline past the timer may never receive the message."))
    }
}

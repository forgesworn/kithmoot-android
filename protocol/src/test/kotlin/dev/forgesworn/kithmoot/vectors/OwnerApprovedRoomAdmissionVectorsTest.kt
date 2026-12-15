package dev.forgesworn.kithmoot.vectors

import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.Nip44
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.protocol.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

/** Events produced by Fold Kit's v8 implementation from synthetic keys. */
class OwnerApprovedRoomAdmissionVectorsTest {
    private val fixture = Json.parseToJsonElement(
        requireNotNull(javaClass.getResourceAsStream("/owner-approved-room-admission.json"))
            .bufferedReader().use { it.readText() },
    ).jsonObject
    private fun text(name: String) = fixture.getValue(name).jsonPrimitive.content
    private fun secret(name: String) = text(name).hexToBytes()
    private val now = fixture.getValue("now").jsonPrimitive.long
    private val payload = requireNotNull(decodeInvitationUrl(text("link")))
    private val invitation = payload.invitation
    private val request = NostrEvent.fromJson(fixture.getValue("request").jsonObject)
    private val grant = NostrEvent.fromJson(fixture.getValue("grant").jsonObject)
    private val requester = secret("requester")

    @Test fun webLinkAndRequestKeepTheOriginalRoomAndScopedRendezvous() {
        assertEquals(text("roomId"), invitation.ownerApprovedRoom)
        assertEquals(text("invitationId"), deriveInvitationId(invitation))
        assertEquals("Synthetic room", payload.name)
        val ask = requireNotNull(decodeInvitationRequest(request, invitation, now))
        assertEquals(request.id, ask.requestId)
        assertEquals(Schnorr.publicKeyHex(requester), ask.device)
        assertEquals(invitation, decodeInvitationUrl(encodeInvitationUrl("https://example.invalid/j/", invitation, payload.relays))?.invitation)
        val differentRoom = RoomInvitation(invitation.bearer, invitation.inviter, ownerApprovedRoom = "ab".repeat(32))
        assertNotEquals(deriveInvitationId(invitation), deriveInvitationId(differentRoom))
        assertNull(decodeInvitationRequest(request, differentRoom, now))
        assertThrows(JoinUrlException::class.java) { decodeJoinUrl(text("link")) }
    }

    @Test fun webAndAndroidGrantsCarryTheFreshEpochOnlyForTheNamedRequest() {
        val native = encodeInvitationGrant(
            RoomInvitationHost(invitation, secret("owner")),
            Schnorr.publicKeyHex(requester), request.id, secret("original"), now,
            approvedEpoch = OwnerApprovedRoomEpoch(RoomEpoch(1, secret("fresh")), fixture.getValue("rotatedAt").jsonPrimitive.long),
        )
        for (event in listOf(grant, native)) {
            val admitted = requireNotNull(decodeOwnerApprovedRoomAdmissionGrant(event, invitation, requester, request.id, now))
            assertArrayEquals(secret("original"), admitted.secret)
            assertEquals(1, admitted.epoch.key.epoch)
            assertArrayEquals(secret("fresh"), admitted.epoch.key.secret)
            assertEquals(fixture.getValue("rotatedAt").jsonPrimitive.long, admitted.epoch.rotatedAt)
            assertNull(decodeRoomAdmissionGrant(event, invitation, requester, request.id, now))
            assertNull(decodeOwnerApprovedRoomAdmissionGrant(event, invitation, requester, "ab".repeat(32), now))
            assertNull(decodeOwnerApprovedRoomAdmissionGrant(event, invitation, secret("owner"), request.id, now))
            assertNull(decodeOwnerApprovedRoomAdmissionGrant(event, invitation, requester, request.id, now + 91))
        }
        val otherOwner = RoomInvitation(invitation.bearer, Schnorr.publicKeyHex(requester), ownerApprovedRoom = invitation.ownerApprovedRoom)
        assertNull(decodeOwnerApprovedRoomAdmissionGrant(grant, otherOwner, requester, request.id, now))
        assertThrows(IllegalArgumentException::class.java) {
            encodeInvitationGrant(RoomInvitationHost(invitation, secret("owner")), Schnorr.publicKeyHex(requester),
                request.id, secret("original"), now, approvedEpoch = OwnerApprovedRoomEpoch(RoomEpoch(1, secret("original")), now))
        }
    }

    @Test fun aGrantWithoutTheKeeperDeskFieldsReadsExactlyAsBefore() {
        val admitted = requireNotNull(decodeOwnerApprovedRoomAdmissionGrant(grant, invitation, requester, request.id, now))
        assertFalse(admitted.epoch.desk)
        assertTrue(admitted.epoch.passed.isEmpty())
    }

    // fold-kit's keeperDesk group: a keeper's grant naming its desk and the room's last month.
    private val desk = fixture.getValue("keeperDesk").jsonObject
    private fun deskText(name: String) = desk.getValue(name).jsonPrimitive.content
    private val deskNow = desk.getValue("now").jsonPrimitive.long
    private val deskInvitation = requireNotNull(decodeInvitationUrl(deskText("link"))).invitation
    private val deskRequester = deskText("requester").hexToBytes()
    private val deskOwner = deskText("owner").hexToBytes()
    private val deskEpoch = desk.getValue("epoch").jsonObject
    private val deskGrant = NostrEvent.fromJson(desk.getValue("grant").jsonObject)
    private fun deskPassed() = deskEpoch.getValue("passed").jsonArray.map { it.jsonObject }.map {
        LeftEpoch(it.getValue("epoch").jsonPrimitive.int, it.getValue("secretHex").jsonPrimitive.content.hexToBytes(),
            it.getValue("leftAt").jsonPrimitive.long)
    }
    private fun deskApproved() = OwnerApprovedRoomEpoch(
        RoomEpoch(deskEpoch.getValue("epoch").jsonPrimitive.int, deskEpoch.getValue("secretHex").jsonPrimitive.content.hexToBytes()),
        deskEpoch.getValue("rotatedAt").jsonPrimitive.long, desk = true, passed = deskPassed(),
    )

    @Test fun aKeeperGrantCarriesItsDeskAndTheEpochsTheRoomPassed() {
        val admitted = requireNotNull(decodeOwnerApprovedRoomAdmissionGrant(deskGrant, deskInvitation, deskRequester, deskText("requestId"), deskNow))
        assertArrayEquals(deskText("original").hexToBytes(), admitted.secret)
        assertEquals(3, admitted.epoch.key.epoch)
        assertArrayEquals(deskEpoch.getValue("secretHex").jsonPrimitive.content.hexToBytes(), admitted.epoch.key.secret)
        assertEquals(deskEpoch.getValue("rotatedAt").jsonPrimitive.long, admitted.epoch.rotatedAt)
        assertTrue(admitted.epoch.desk)
        val expected = deskPassed()
        assertEquals(expected.map { it.epoch }, admitted.epoch.passed.map { it.epoch })
        assertEquals(expected.map { it.leftAt }, admitted.epoch.passed.map { it.leftAt })
        expected.zip(admitted.epoch.passed).forEach { (want, got) -> assertArrayEquals(want.secret, got.secret) }
    }

    @Test fun androidWritesTheKeeperGrantByteForByte() {
        val random = desk.getValue("grantRandom").jsonArray.map { it.jsonPrimitive.content.hexToBytes() }
        val native = encodeInvitationGrant(
            RoomInvitationHost(deskInvitation, deskOwner), Schnorr.publicKeyHex(deskRequester), deskText("requestId"),
            deskText("original").hexToBytes(), deskNow, nonce = random[0], auxRand = random[1], approvedEpoch = deskApproved(),
        )
        assertEquals(desk.getValue("body").jsonObject, Json.parseToJsonElement(Nip44.decrypt(native.content,
            Nip44.conversationKey(deskRequester, native.pubkey.hexToBytes()))).jsonObject)
        assertEquals(deskGrant, native)
    }

    /** A grant from the link's own inviter whose body is exactly [body], as a keeper might one day write it. */
    private fun forged(body: JsonObject): NostrEvent = Events.sign(deskOwner, KIND_INVITATION_GRANT, deskNow,
        listOf(listOf("d", deriveInvitationId(deskInvitation)), listOf("p", Schnorr.publicKeyHex(deskRequester))),
        Nip44.encrypt(body.toString(), Nip44.conversationKey(deskOwner, Schnorr.publicKeyHex(deskRequester).hexToBytes())))
    private fun opened(body: JsonObject) = decodeOwnerApprovedRoomAdmissionGrant(forged(body), deskInvitation, deskRequester, deskText("requestId"), deskNow)
    private val deskBody = desk.getValue("body").jsonObject
    private fun withField(name: String, value: kotlinx.serialization.json.JsonElement) = JsonObject(deskBody + (name to value))
    private fun passedEntry(epoch: Long, leftAt: Long, secret: ByteArray = ByteArray(32) { 5 }) = buildJsonObject {
        put("epoch", epoch); put("secret", java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(secret)); put("leftAt", leftAt)
    }

    @Test fun aBadPassedListRefusesTheWholeGrantAsFoldKitDoes() {
        val rotatedAt = deskEpoch.getValue("rotatedAt").jsonPrimitive.long
        assertNotNull(opened(deskBody))
        val refused = mapOf(
            "epoch 0" to listOf(passedEntry(0, rotatedAt + 1)),
            "the granted epoch" to listOf(passedEntry(3, rotatedAt + 1)),
            "a doubled epoch" to listOf(passedEntry(1, rotatedAt + 1), passedEntry(1, rotatedAt + 2)),
            "left before rotatedAt" to listOf(passedEntry(1, rotatedAt - 1)),
            "left after the grant" to listOf(passedEntry(1, deskNow + 1)),
            "a short secret" to listOf(passedEntry(1, rotatedAt + 1, ByteArray(16))),
        )
        for ((why, entries) in refused) assertNull(why, opened(withField("passed", JsonArray(entries))))
        val window = withField("rotatedAt", JsonPrimitive(deskNow - HISTORY_WINDOW_SECONDS - 10))
        assertNull("outside the window", opened(JsonObject(window + ("passed" to JsonArray(listOf(passedEntry(1, deskNow - HISTORY_WINDOW_SECONDS - 1)))))))
        val many = (1L..17L).map { passedEntry(it, rotatedAt + it) }
        val manyBody = JsonObject(withField("epoch", JsonPrimitive(18)) + ("passed" to JsonArray(many)))
        assertNull("more than 16", opened(manyBody))
        assertNull("not a list", opened(withField("passed", JsonPrimitive("none"))))
    }

    @Test fun anUnknownDeskIsNoDeskAndUnknownFieldsAndOrderAreTolerated() {
        val rotatedAt = deskEpoch.getValue("rotatedAt").jsonPrimitive.long
        assertFalse(requireNotNull(opened(withField("desk", JsonPrimitive("member")))).epoch.desk)
        assertTrue(requireNotNull(opened(withField("future", JsonPrimitive(1)))).epoch.desk)
        assertTrue(requireNotNull(opened(withField("passed", JsonArray(emptyList())))).epoch.passed.isEmpty())
        val reordered = requireNotNull(opened(withField("passed", JsonArray(listOf(passedEntry(2, rotatedAt + 2), passedEntry(1, rotatedAt + 1))))))
        assertEquals(listOf(1, 2), reordered.epoch.passed.map { it.epoch })
    }
}

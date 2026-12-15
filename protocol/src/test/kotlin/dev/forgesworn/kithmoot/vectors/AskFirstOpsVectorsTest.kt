package dev.forgesworn.kithmoot.vectors

import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.protocol.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.*
import org.junit.Test

/** The keeper's signed `ask-first-state` and `link` ops, signed by kithmoot's `src/ask-first.ts`. */
class AskFirstOpsVectorsTest {
    private val fixture = Json.parseToJsonElement(
        requireNotNull(javaClass.getResourceAsStream("/ask-first-ops-web.json")).bufferedReader().use { it.readText() },
    ).jsonObject
    private fun text(name: String) = fixture.getValue(name).jsonPrimitive.content
    private val room = text("roomId")
    private val authority = text("authority")
    private val states = fixture.getValue("states").jsonArray.map { it.jsonObject }.map {
        AskFirstState(it.getValue("on").jsonPrimitive.boolean, it.getValue("can").jsonPrimitive.boolean,
            it.getValue("version").jsonPrimitive.long) to it.getValue("sig").jsonPrimitive.content
    }
    private val link = fixture.getValue("link").jsonObject

    @Test fun theWebKeepersSignedStatesVerifyAndNothingElseDoes() {
        assertEquals(3, states.size)
        for ((state, sig) in states) {
            assertTrue(verifyAskFirstState(room, state, sig, authority))
            assertTrue(verifyAskFirstState(room.uppercase(), state, sig.uppercase(), authority.uppercase()))
            assertFalse(verifyAskFirstState(room, state.copy(on = !state.on), sig, authority))
            assertFalse(verifyAskFirstState(room, state.copy(can = !state.can), sig, authority))
            assertFalse(verifyAskFirstState(room, state.copy(version = state.version + 1), sig, authority))
            assertFalse(verifyAskFirstState("ab".repeat(32), state, sig, authority))
            assertFalse(verifyAskFirstState(room, state, sig, Schnorr.publicKeyHex(ByteArray(32) { 9 })))
            assertFalse(verifyAskFirstState(room, state, "00", authority))
        }
    }

    @Test fun theWebKeepersSignedLinkVerifiesAndAChangedBearerOrRotationDoesNot() {
        val bearer = link.getValue("bearer").jsonPrimitive.content
        val version = link.getValue("version").jsonPrimitive.long
        val rotatedAt = link.getValue("rotatedAt").jsonPrimitive.long
        val sig = link.getValue("sig").jsonPrimitive.content
        assertTrue(verifyRoomLink(room, version, rotatedAt, bearer, sig, authority))
        assertFalse(verifyRoomLink(room, version, rotatedAt, "d5".repeat(32), sig, authority))
        assertFalse(verifyRoomLink(room, version + 1, rotatedAt, bearer, sig, authority))
        // The room's rotatedAt is signed: a grant on the link must carry the same one.
        assertFalse(verifyRoomLink(room, version, rotatedAt + 1, bearer, sig, authority))
        assertFalse(verifyRoomLink(room, version, 0, bearer, sig, authority))
        assertFalse(verifyRoomLink(room, version, rotatedAt, bearer, sig, Schnorr.publicKeyHex(ByteArray(32) { 9 })))
    }

    @Test fun androidSignsWhatTheWebVerifies() {
        val sk = text("authoritySecretHex").hexToBytes()
        assertEquals(authority, Schnorr.publicKeyHex(sk))
        for ((state, _) in states) assertTrue(verifyAskFirstState(room, state, signAskFirstState(room, state, sk), authority))
        val bearer = link.getValue("bearer").jsonPrimitive.content
        assertTrue(verifyRoomLink(room, 7, 5, bearer, signRoomLink(room, 7, 5, bearer, sk), authority))
        assertThrows(IllegalArgumentException::class.java) { signRoomLink(room, 7, 0, bearer, sk) }
    }

    @Test fun theOpsDecodeAsTheWebsControlReaderDoes() {
        val (state, sig) = states.first()
        val decoded = requireNotNull(decodeAskFirstStateOp(encodeAskFirstStateOp(SignedAskFirstState(state, sig))))
        assertEquals(state, decoded.state)
        assertEquals(sig, decoded.sig)
        assertEquals(state, decodeAskFirstStateOp("""{"op":"ask-first-state","on":true,"can":true,"version":${state.version},"sig":"${sig.uppercase()}"}""")?.state)
        for (bad in listOf(
            """{"op":"ask-first-state","on":"true","can":true,"version":1,"sig":"$sig"}""",
            """{"op":"ask-first-state","on":true,"can":true,"version":-1,"sig":"$sig"}""",
            """{"op":"ask-first-state","on":true,"can":true,"version":1.5,"sig":"$sig"}""",
            """{"op":"ask-first-state","on":true,"version":1,"sig":"$sig"}""",
            """{"op":"ask-first-state","on":true,"can":true,"version":1,"sig":"abc"}""",
            """{"op":"link","on":true,"can":true,"version":1,"sig":"$sig"}""",
        )) assertNull(bad, decodeAskFirstStateOp(bad))
        val bearer = link.getValue("bearer").jsonPrimitive.content
        val signedLink = requireNotNull(decodeRoomLinkOp("""{"op":"link","bearer":"${bearer.uppercase()}","version":3,"rotatedAt":2,"sig":"$sig"}"""))
        assertEquals(bearer, signedLink.bearer)
        assertEquals(3, signedLink.version)
        assertEquals(2, signedLink.rotatedAt)
        val again = requireNotNull(decodeRoomLinkOp(encodeRoomLinkOp(signedLink)))
        assertEquals(listOf(bearer, 3L, 2L, sig), listOf(again.bearer, again.version, again.rotatedAt, again.sig))
        for (bad in listOf(
            """{"op":"link","bearer":"abc","version":3,"rotatedAt":2,"sig":"$sig"}""",
            // A link op without the room's rotatedAt is dropped, as the web's control reader drops it.
            """{"op":"link","bearer":"$bearer","version":3,"sig":"$sig"}""",
            """{"op":"link","bearer":"$bearer","version":3,"rotatedAt":0,"sig":"$sig"}""",
            """{"op":"link","bearer":"$bearer","version":3,"rotatedAt":-2,"sig":"$sig"}""",
            """{"op":"link","bearer":"$bearer","version":3,"rotatedAt":"2","sig":"$sig"}""",
            """{"op":"link","bearer":"$bearer","version":3,"rotatedAt":2.5,"sig":"$sig"}""",
            """{"op":"link","bearer":"$bearer","version":3,"rotatedAt":9007199254740992,"sig":"$sig"}""",
        )) assertNull(bad, decodeRoomLinkOp(bad))
        assertEquals("""{"op":"ask-first","on":true}""", encodeAskFirstOp(true))
        assertEquals("""{"op":"ask-first","on":false}""", encodeAskFirstOp(false))
    }

    @Test fun aKnockCardDecodesOnlyWithItsKnockItsExpiryAndBothVerdicts() {
        val account = "ab".repeat(32)
        fun card(knock: String, id: String = "knock-0123456789abcdef", options: String = """["let in","not now"]""", expires: String = ""","expiresAt":1800000085""") =
            """{"op":"approval-request","id":"$id","text":"Rowan wants to join","options":$options$expires,"knock":$knock}"""
        assertEquals(KeeperKnock("knock-0123456789abcdef", "Rowan", account, true, 1800000085),
            decodeKeeperKnock(card("""{"name":"Rowan","participant":"${account.uppercase()}","verified":true}""")))
        // A claimed account with no proof is not carried.
        assertEquals(KeeperKnock("knock-0123456789abcdef", "Rowan", null, false, 1800000085),
            decodeKeeperKnock(card("""{"name":"Rowan","participant":"$account","verified":false}""")))
        assertEquals(KeeperKnock("knock-0123456789abcdef", null, null, false, 1800000085), decodeKeeperKnock(card("""{"verified":false}""")))
        for (bad in listOf(
            card("""{"name":"Rowan","verified":true}"""),
            card("""{"name":"${"x".repeat(65)}","verified":false}"""),
            card("""{"participant":"abc","verified":false}"""),
            card("""{"name":"Rowan"}"""),
            card("""{"verified":false}""", id = "approve-1"),
            card("""{"verified":false}""", options = """["approve","reject"]"""),
            card("""{"verified":false}""", expires = ""),
            """{"op":"approval-request","id":"knock-1","text":"Rowan wants to join","options":["let in","not now"],"expiresAt":5}""",
        )) assertNull(bad, decodeKeeperKnock(bad))
        assertEquals("""{"op":"approval","id":"knock-1","verdict":"let in"}""", encodeApprovalOp("knock-1", KNOCK_LET_IN))
        assertEquals("knock-1" to "not now", decodeApprovalOp(encodeApprovalOp("knock-1", KNOCK_NOT_NOW)))
    }
}

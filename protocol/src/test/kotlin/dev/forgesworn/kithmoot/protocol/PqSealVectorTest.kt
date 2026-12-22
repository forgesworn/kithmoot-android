package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.MlKem768
import dev.forgesworn.kithmoot.crypto.NativeMlKem768
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.toHex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PqSealVectorTest {
    private val vectors by lazy {
        val stream = requireNotNull(javaClass.getResourceAsStream("/pq-seal-vectors.json")) {
            "pq-seal-vectors.json resource missing"
        }
        Json.parseToJsonElement(stream.bufferedReader().readText()).jsonObject
            .getValue("groups").jsonObject
            .getValue("pqSeal").jsonArray
            .map { it.jsonObject }
    }

    private fun vectorByName(name: String) = vectors.first { it.getValue("name").jsonPrimitive.content == name }

    private fun withBackends(block: (MlKem768.Backend) -> Unit) {
        val prev = MlKem768.backendOverride
        try {
            MlKem768.backendOverride = MlKem768.Backend.PURE_ONLY
            block(MlKem768.Backend.PURE_ONLY)

            val requireNative = System.getProperty("kithmoot.requireNativeMlKem") == "true"
            if (requireNative || NativeMlKem768.ensureLoaded()) {
                assertTrue("NativeMlKem768 failed to load", NativeMlKem768.ensureLoaded())
                MlKem768.backendOverride = MlKem768.Backend.NATIVE_ONLY
                block(MlKem768.Backend.NATIVE_ONLY)
            }
        } finally {
            MlKem768.backendOverride = prev
        }
    }

    @Test
    fun `mlkem768 KAT matches pure Kotlin and native JNI`() = withBackends { _ ->
        val vec = vectorByName("mlkem768-kat")
        val input = vec.getValue("input").jsonObject
        val out = vec.getValue("output").jsonObject
        val d = input.getValue("dHex").jsonPrimitive.content.hexToBytes()
        val z = input.getValue("zHex").jsonPrimitive.content.hexToBytes()
        val m = input.getValue("mHex").jsonPrimitive.content.hexToBytes()
        val mutIdx = input.getValue("mutatedCtByteIndex").jsonPrimitive.int
        val mutMask = input.getValue("mutatedCtXorMask").jsonPrimitive.int.toByte()

        val kp = MlKem768.keygen(d, z)
        assertEquals(out.getValue("ekBase64").jsonPrimitive.content, base64UrlEncode(kp.ek))
        assertEquals(out.getValue("ekSha256").jsonPrimitive.content, pqSealCommitment(kp.ek))
        assertEquals(out.getValue("dkSha256").jsonPrimitive.content, Digests.sha256(kp.dk).toHex())

        val enc = MlKem768.encaps(kp.ek, m)
        assertEquals(out.getValue("ctBase64").jsonPrimitive.content, base64UrlEncode(enc.ct))
        assertEquals(out.getValue("ssHex").jsonPrimitive.content, enc.ss.toHex())

        val dec = MlKem768.decaps(kp.dk, enc.ct)
        assertArrayEquals(enc.ss, dec)

        val seed = ByteArray(64).also {
            System.arraycopy(d, 0, it, 0, 32)
            System.arraycopy(z, 0, it, 32, 32)
        }
        assertArrayEquals(enc.ss, MlKem768.decapsFromSeed(seed, enc.ct))

        val badCt = enc.ct.copyOf()
        badCt[mutIdx] = (badCt[mutIdx].toInt() xor mutMask.toInt()).toByte()
        assertEquals(out.getValue("rejectedSsHex").jsonPrimitive.content, MlKem768.decaps(kp.dk, badCt).toHex())
    }

    @Test
    fun `hybrid seal and credential pqseal match canonical vector`() = withBackends { _ ->
        val vec = vectorByName("hybrid-seal-and-credential-pqseal")
        val input = vec.getValue("input").jsonObject
        val out = vec.getValue("output").jsonObject
        val pqSeed = input.getValue("pqSeedHex").jsonPrimitive.content.hexToBytes()
        val sealSk = input.getValue("sealSkHex").jsonPrimitive.content.hexToBytes()
        val deviceSk = input.getValue("deviceSkHex").jsonPrimitive.content.hexToBytes()
        val senderSk = input.getValue("senderSkHex").jsonPrimitive.content.hexToBytes()
        val cred = NostrEvent.fromJson(input.getValue("credential"))
        val randoms = input.getValue("randomHex").jsonArray.map { it.jsonPrimitive.content.hexToBytes() }
        val plaintext = input.getValue("plaintext").jsonPrimitive.content

        val pq = pqSealFromSeed(pqSeed)
        assertEquals(out.getValue("pqSealCommitment").jsonPrimitive.content, pq.commitment)
        assertEquals(pq.commitment, credentialPqSeal(cred))

        val sealed = sealTo(
            plaintext = plaintext,
            senderSecpSk = senderSk,
            device = Schnorr.publicKeyHex(deviceSk),
            credential = cred,
            pqSeal = pq.ek,
            kemSeed = randoms[0],
            nip44Nonce = randoms[1],
        )
        assertEquals(out.getValue("sealed").jsonPrimitive.content, sealed)

        val opened = openSealed(
            ciphertext = sealed,
            senderSecpPkHex = Schnorr.publicKeyHex(senderSk),
            deviceSecretKey = deviceSk,
            sealSks = listOf(sealSk),
            pqSealKeys = listOf(PqSealDecryptKey(pqSeed, sealSk, pq.ek)),
        )
        assertEquals(plaintext, opened)

        val shared = MlKem768.encaps(pq.ek, randoms[0]).ss
        val senderOpened = openHybridSealedAsSender(
            ciphertext = sealed,
            senderSecpSk = senderSk,
            targetSecpPkHex = sealTarget(Schnorr.publicKeyHex(deviceSk), cred),
            targetPqEk = pq.ek,
            kemSs = shared,
        )
        assertEquals(plaintext, senderOpened)
    }

    @Test
    fun `kind 1462 and split kind 1466 PQ rekey vectors decode cleanly and verify commitment`() = withBackends { _ ->
        run {
            val vec = vectorByName("pq-rekey-1462")
            val input = vec.getValue("input").jsonObject
            val out = vec.getValue("output").jsonObject
            val roomSecret = input.getValue("roomSecretHex").jsonPrimitive.content.hexToBytes()
            val room = deriveRoom(roomSecret)
            val authority = Schnorr.publicKeyHex(input.getValue("authoritySkHex").jsonPrimitive.content.hexToBytes())
            val deviceSk = input.getValue("deviceSkHex").jsonPrimitive.content.hexToBytes()
            val sealSk = input.getValue("sealSkHex").jsonPrimitive.content.hexToBytes()
            val pqSeed = input.getValue("pqSeedHex").jsonPrimitive.content.hexToBytes()
            val rekeyEvent = NostrEvent.fromJson(out.getValue("event"))
            val epoch0 = deriveEpoch(RoomEpoch(0, roomSecret))

            assertEquals(out.getValue("commit").jsonPrimitive.content, readRekeyCommit(rekeyEvent, room.roomId, authority, epoch0))
            val bareNotice = requireNotNull(decodeRekeyEvent(rekeyEvent, room.roomId, authority, epoch0, deviceSk))
            assertNull(bareNotice.secret)

            val notice = requireNotNull(
                decodeRekeyEvent(rekeyEvent, room.roomId, authority, epoch0, deviceSk, listOf(sealSk), listOf(PqSealDecryptKey(pqSeed, sealSk))),
            )
            assertEquals("pq-hybrid", notice.sealedMode)
            assertEquals(input.getValue("nextSecretHex").jsonPrimitive.content, notice.secret?.toHex())
        }

        run {
            val vec = vectorByName("pq-split-rekey-1466")
            val input = vec.getValue("input").jsonObject
            val out = vec.getValue("output").jsonObject
            val roomSecret = input.getValue("roomSecretHex").jsonPrimitive.content.hexToBytes()
            val room = deriveRoom(roomSecret)
            val authority = Schnorr.publicKeyHex(input.getValue("authoritySkHex").jsonPrimitive.content.hexToBytes())
            val epoch0 = deriveEpoch(RoomEpoch(0, roomSecret))
            val primaryEvent = NostrEvent.fromJson(out.getValue("primaryEvent"))
            val shardEvent = NostrEvent.fromJson(out.getValue("shardEvent"))
            val expectedCommit = out.getValue("commit").jsonPrimitive.content

            assertEquals(expectedCommit, readRekeyCommit(primaryEvent, room.roomId, authority, epoch0))
            val d2Sk = input.getValue("device2SkHex").jsonPrimitive.content.hexToBytes()
            val s2Sk = input.getValue("seal2SkHex").jsonPrimitive.content.hexToBytes()
            val pq2Seed = input.getValue("pq2SeedHex").jsonPrimitive.content.hexToBytes()

            val primaryNotice = requireNotNull(
                decodeRekeyEvent(primaryEvent, room.roomId, authority, epoch0, d2Sk, listOf(s2Sk), listOf(PqSealDecryptKey(pq2Seed, s2Sk))),
            )
            assertNull(primaryNotice.secret)

            val shardNotice = requireNotNull(
                decodeRekeyShardEvent(
                    shardEvent,
                    room.roomId,
                    authority,
                    epoch0,
                    d2Sk,
                    listOf(s2Sk),
                    listOf(PqSealDecryptKey(pq2Seed, s2Sk)),
                    primaryId = primaryEvent.id,
                    expectedCommit = expectedCommit,
                ),
            )
            assertEquals("pq-hybrid", shardNotice.sealedMode)
            assertEquals(input.getValue("nextSecretHex").jsonPrimitive.content, shardNotice.secret?.toHex())

            assertNull(
                decodeRekeyShardEvent(
                    shardEvent,
                    room.roomId,
                    authority,
                    epoch0,
                    d2Sk,
                    listOf(s2Sk),
                    listOf(PqSealDecryptKey(pq2Seed, s2Sk)),
                    primaryId = primaryEvent.id,
                    expectedCommit = "ff".repeat(32),
                ),
            )
        }
    }

    @Test
    fun `epoch grant, member epoch grant, and 0-RTT invitation PQ vectors decode`() = withBackends { _ ->
        run {
            val vec = vectorByName("pq-epoch-request-grant")
            val input = vec.getValue("input").jsonObject
            val out = vec.getValue("output").jsonObject
            val room = deriveRoom(input.getValue("roomSecretHex").jsonPrimitive.content.hexToBytes())
            val authSk = input.getValue("authoritySkHex").jsonPrimitive.content.hexToBytes()
            val authority = Schnorr.publicKeyHex(authSk)
            val deviceSk = input.getValue("deviceSkHex").jsonPrimitive.content.hexToBytes()
            val sealSk = input.getValue("sealSkHex").jsonPrimitive.content.hexToBytes()
            val pqSeed = input.getValue("pqSeedHex").jsonPrimitive.content.hexToBytes()
            val reqEvent = NostrEvent.fromJson(out.getValue("requestEvent"))
            val grantEvent = NostrEvent.fromJson(out.getValue("grantEvent"))
            val reqNow = input.getValue("requestNow").jsonPrimitive.long
            val grantNow = input.getValue("grantNow").jsonPrimitive.long

            val req = requireNotNull(decodeEpochRequest(reqEvent, room.roomId, authSk, room.roomKey, reqNow))
            assertNotNull(req.pqSeal)
            val grant = decodeEpochGrant(
                grantEvent,
                room.roomId,
                authority,
                deviceSk,
                req.request,
                grantNow,
                sealSks = listOf(sealSk),
                pqSealKeys = listOf(PqSealDecryptKey(pqSeed, sealSk)),
            ) as? EpochGrant.Current
            assertNotNull(grant)
            assertEquals(input.getValue("epochSecretHex").jsonPrimitive.content, grant!!.secret?.toHex())
        }

        run {
            val vec = vectorByName("pq-member-epoch-request-grant")
            val input = vec.getValue("input").jsonObject
            val out = vec.getValue("output").jsonObject
            val roomSecret = input.getValue("roomSecretHex").jsonPrimitive.content.hexToBytes()
            val room = deriveRoom(roomSecret)
            val authority = Schnorr.publicKeyHex(input.getValue("authoritySkHex").jsonPrimitive.content.hexToBytes())
            val deviceSk = input.getValue("deviceSkHex").jsonPrimitive.content.hexToBytes()
            val sealSk = input.getValue("sealSkHex").jsonPrimitive.content.hexToBytes()
            val pqSeed = input.getValue("pqSeedHex").jsonPrimitive.content.hexToBytes()
            val cred = NostrEvent.fromJson(input.getValue("credential"))
            val participant = verifyDeviceCredential(cred, room.roomId, 1800000000L).let {
                (it as CredentialCheck.Valid).participant
            }
            val reqEvent = NostrEvent.fromJson(out.getValue("requestEvent"))
            val grantEvent = NostrEvent.fromJson(out.getValue("grantEvent"))
            val reqNow = input.getValue("requestNow").jsonPrimitive.long
            val grantNow = input.getValue("grantNow").jsonPrimitive.long
            val epoch0 = deriveEpoch(RoomEpoch(0, roomSecret))

            val req = requireNotNull(decodeMemberEpochRequest(reqEvent, room.roomId, authority, room.roomKey, reqNow))
            assertNotNull(req.pqSeal)
            val grant = requireNotNull(
                decodeMemberEpochGrant(
                    grantEvent,
                    room.roomId,
                    authority,
                    deviceSk,
                    listOf(req.request),
                    0,
                    epoch0.key,
                    participant,
                    grantNow,
                    sealSks = listOf(sealSk),
                    pqSealKeys = listOf(PqSealDecryptKey(pqSeed, sealSk)),
                ),
            )
            assertEquals(input.getValue("epochSecretHex").jsonPrimitive.content, grant.epoch.secret.toHex())
        }

        run {
            val vec = vectorByName("pq-invitation-0rtt")
            val input = vec.getValue("input").jsonObject
            val out = vec.getValue("output").jsonObject
            val inviterSk = input.getValue("inviterSkHex").jsonPrimitive.content.hexToBytes()
            val inviter = Schnorr.publicKeyHex(inviterSk)
            val bearer = input.getValue("bearerHex").jsonPrimitive.content.hexToBytes()
            val invitation = RoomInvitation(bearer, inviter)
            val reqSk = input.getValue("requesterSkHex").jsonPrimitive.content.hexToBytes()
            val ephSeed = input.getValue("ephPqSeedHex").jsonPrimitive.content.hexToBytes()
            val reqEvent = NostrEvent.fromJson(out.getValue("requestEvent"))
            val grantEvent = NostrEvent.fromJson(out.getValue("grantEvent"))
            val reqNow = input.getValue("requestNow").jsonPrimitive.long
            val grantNow = input.getValue("grantNow").jsonPrimitive.long

            val decodedReq = requireNotNull(decodeInvitationRequest(reqEvent, invitation, reqNow))
            assertNotNull(decodedReq.pqEk)
            val admission = requireNotNull(decodeRoomAdmissionGrant(grantEvent, invitation, reqSk, decodedReq.requestId, grantNow, pqSeed = ephSeed))
            assertEquals(input.getValue("roomSecretHex").jsonPrimitive.content, admission.secret.toHex())
        }
    }

    @Test
    fun `negative security checks fail closed for PQ seal, roster, DM, and live persistent`() = withBackends { _ ->
        val pSk = Entropy.bytes(32)
        val dSk = Entropy.bytes(32)
        val sKey = generateSealKey()
        val pqKey = generatePqSealKey()
        val roomSecret = Entropy.bytes(32)
        val room = deriveRoom(roomSecret)
        val now = 1800000000L
        val cred = createDeviceCredential(pSk, Schnorr.publicKeyHex(dSk), room.roomId, now + 3600, now, seal = sKey.pubkey, pqSeal = pqKey.commitment)

        // Mismatched uncommitted PQ key fails verification against credential.
        val roguePq = generatePqSealKey()
        assertNull(verifiedPqSealEk(roguePq.ek, cred))

        // Roster strips mismatched pqSeal while preserving the entry.
        val tamperedEntry = RosterEntry(Schnorr.publicKeyHex(pSk), Schnorr.publicKeyHex(dSk), cred, updatedAt = now, pqSeal = roguePq.ekBase64)
        val rosterEv = encodeRosterEvent(tamperedEntry, room.roomId, room.roomKey, dSk)
        val decodedRoster = requireNotNull(decodeRosterEvent(rosterEv, room.roomId, room.roomKey, now))
        assertNull(decodedRoster.pqSeal)

        // DM PQ roundtrip and fail-closed on wrong recipient or seed.
        val inner = "{\"v\":1,\"text\":\"hello\"}"
        val invite = wrapPqDmInvite(inner, roguePq.ek)
        assertTrue(invite.startsWith("pqdm1."))
        assertEquals(inner, unwrapPqDmInvite(invite, listOf(roguePq.seed)))
        assertNull(unwrapPqDmInvite(invite, listOf(pqKey.seed)))

        // Live persistent 0-RTT PQ roundtrip.
        val lpInviterSk = Entropy.bytes(32)
        val lpReqSk = Entropy.bytes(32)
        val lpBearer = Entropy.bytes(32)
        val lpInv = RoomInvitation(lpBearer, Schnorr.publicKeyHex(lpInviterSk), persistent = true)
        val lpCtx = LivePersistentContext(lpInv, room.roomId)
        val lpReq = encodeLivePersistentRequest(lpCtx, lpReqSk, now, pqEk = pqKey.ek)
        val rawLpReq = requireNotNull(parseLivePersistentEvent(lpReq.toCompactJson(), true))
        val parsedLpReq = requireNotNull(decodeLivePersistentRequest(rawLpReq, lpCtx, now))
        assertEquals(pqKey.ekBase64, parsedLpReq.pqEk)
        val persistentInvite = encodePersistentInvitation(RoomInvitationHost(lpInv, lpInviterSk), roomSecret, now)
        val lpAns = encodeLivePersistentAnswer(lpCtx, lpReq, persistentInvite, lpInviterSk, 0L, now)
        assertTrue(lpAns.content.startsWith("pq1."))
        val decodedAns = requireNotNull(decodeLivePersistentAnswer(lpAns, lpCtx, lpReq, lpReqSk, now, pqSeed = pqKey.seed))
        assertArrayEquals(roomSecret, decodedAns.admission.secret)
    }
}

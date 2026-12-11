package dev.forgesworn.kithmoot.ui

import android.os.Bundle
import android.os.Process
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.protocol.Events
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.relay.RoomRoute
import dev.forgesworn.kithmoot.session.SecondaryIdentity
import dev.forgesworn.kithmoot.storage.EncryptedRoomStorage
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** The external driver kills a_prepare while the actual native source owns
 * its journals. b_recover must run in a new process using those actual stores. */
class NativeHostRestartTest {
    @get:Rule val compose = createComposeRule()
    private fun checkpoint(f: NativeHostFixture) = EncryptedRoomStorage(f.app, "kithmoot.lab.native-host-restart", 64 * 1024)
    private fun welcome(source: JsonObject) = NostrEvent.fromJson(source.getValue("welcomeDelivery").jsonObject.getValue("event"))
    private fun attempts(source: JsonObject) = source.getValue("welcomeDelivery").jsonObject.getValue("attempts").jsonPrimitive.int
    private fun bytes(event: NostrEvent) = event.toJson().toString().toByteArray(Charsets.UTF_8).size
    private fun nextAttempt(source: JsonObject) = source.getValue("welcomeDelivery").jsonObject.getValue("nextAt").jsonPrimitive.long
    private fun welcomeCharges(source: JsonObject, original: NostrEvent): List<Long> {
        val charges = source.getValue("spends").jsonArray.map { it.jsonObject }
            .filter { it["lane"]?.jsonPrimitive?.content == "INTERNET" }
        assertTrue(charges.size in 1..attempts(source))
        assertTrue(charges.all { it.getValue("bytes").jsonPrimitive.int == bytes(original) })
        val times = charges.map { it.getValue("at").jsonPrimitive.long }
        assertTrue(times.zipWithNext().all { (first, second) -> first < second })
        val high = source.getValue("high").jsonPrimitive.long
        if (high - original.createdAt <= 60) assertEquals(attempts(source), times.size)
        return times
    }
    private fun assertWelcomeChargesCarried(
        before: List<Long>, beforeAttempts: Int, earliestRetry: Long, after: JsonObject, original: NostrEvent,
    ) {
        val times = welcomeCharges(after, original)
        // The lifetime retry counter outlives the rolling 60-second Internet
        // budget. Only charges still in that window must survive another send.
        val floor = after.getValue("high").jsonPrimitive.long - 60
        assertEquals(before.filter { it >= floor }, times.filter { it in floor..before.last() })
        val added = times.count { it > before.last() }
        val retries = attempts(after) - beforeAttempts
        assertTrue(added in 0..retries)
        if (earliestRetry >= floor) assertEquals(retries, added)
        else if (retries > 0) assertTrue(added > 0)
    }
    private fun deviceBindings(source: JsonObject) = JsonArray(source.getValue("devices").jsonArray.map { raw ->
        val device = raw.jsonObject
        buildJsonObject {
            put("participant", device.getValue("participant")); put("device", device.getValue("device"))
            put("credential", device.getValue("credential").jsonObject.getValue("id"))
            put("verifiedAt", device.getValue("verifiedAt")); put("removed", device.getValue("removed"))
        }
    })
    private fun identities(devices: JsonArray) = JsonArray(devices.map { raw ->
        JsonObject(raw.jsonObject.filterKeys { it in setOf("participant", "device", "removed") })
    })

    @Test fun a_prepare(): Unit = runBlocking {
        val f = NativeHostFixture()
        val checkpoint = checkpoint(f)
        var ready = false
        try {
            assertNull("An old lab checkpoint cannot become a fresh preparation", checkpoint.read())
            f.welcomeAccepted = false
            f.startModel(); compose.showNativeHost(f)
            compose.onNodeWithText("Start nearby + Internet chat").performScrollTo().performClick()
            val saved = f.opened()
            val at = System.currentTimeMillis() / 1000
            val who = f.identity(saved, at)
            val joining = async { f.join(saved, at) }
            NativeHostFixture.await("unknown member waits for the rendered approval") {
                f.model.room.value.letInAsks.any { it.participant == who.participant }
            }
            assertFalse(joining.isCompleted)
            compose.onNodeWithText("Let in").performClick()
            val peer = joining.await()
            f.main { f.model.sendChat("host before active kill") }
            peer.sendChat("member before active kill")
            NativeHostFixture.await("both directions work before active host death") {
                peer.chat.value.count { it.body == "host before active kill" } == 1 &&
                    f.model.room.value.chat.count { it.body == "member before active kill" } == 1
            }
            // A second qualified device of the approved peer goes offline
            // before death. Its binding must outlive the request/online roster.
            val offlineKey = ByteArray(32).apply { this[31] = 5 }
            val offlineCredential = who.enrol(Schnorr.publicKeyHex(offlineKey), saved.id, at + 3600, at)
            val offlineIdentity = requireNotNull(SecondaryIdentity.adopt(offlineCredential, offlineKey, saved.id, at))
            try {
                val offline = withTimeout(30_000) { f.join(saved, at, who = offlineIdentity) }
                offline.leave()
            } finally { offlineKey.fill(0) }
            NativeHostFixture.await("all three qualified devices are durable without another participant approval") {
                deviceBindings(f.source(saved)).size == 3 && f.model.room.value.letInAsks.isEmpty()
            }
            NativeHostFixture.await("original welcome has a durable ambiguous handoff") {
                f.source(saved)["welcomeDelivery"] != JsonNull && f.relayWrites.any { it.kind == 1463 }
            }
            val source = f.source(saved)
            val original = welcome(source)
            assertTrue(Events.verify(original))
            assertEquals(NostrEvent.fromJson(source.getValue("welcome")), original)
            assertFalse(source.getValue("welcomeDelivery").jsonObject.getValue("accepted").jsonPrimitive.boolean)
            assertTrue(attempts(source) in 1..7)
            val charges = welcomeCharges(source, original)
            assertTrue(source.getValue("members").jsonArray.any { it.jsonPrimitive.content == who.participant })
            assertTrue(source.getValue("courierReady").jsonPrimitive.boolean)
            assertNull(saved.host(at))
            assertEquals(RoomRoute.MIXED, saved.route)
            // Only public expected metadata and the original signed ciphertext.
            // Never copy source signer/base/bearer into a second recovery store.
            val expected = buildJsonObject {
                put("pid", Process.myPid()); put("port", f.server.port); put("room", saved.id)
                put("pin", saved.nativeAuthority!!.pin); put("participant", saved.participant); put("device", saved.devicePubkey)
                put("route", saved.route.stored); put("relays", JsonArray(saved.relays.map(::JsonPrimitive)))
                put("welcome", original.toJson()); put("peerCreatedAt", at); put("peer", who.participant)
                put("attempts", attempts(source)); put("nextAt", nextAttempt(source)); put("high", source.getValue("high"))
                put("charges", JsonArray(charges.map(::JsonPrimitive)))
                put("devices", deviceBindings(source))
            }
            val checkpointBytes = expected.toString().toByteArray(Charsets.UTF_8)
            try { checkpoint.write(checkpointBytes) } finally { checkpointBytes.fill(0) }
            assertEquals(1, f.radios.count { !it.closed })
            assertEquals(Stage.ROOM, f.model.stage.value)
            InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
                putString("native_host_restart_pid", Process.myPid().toString())
                putString("native_host_restart_checkpoint", "ready")
            })
            ready = true
            awaitCancellation() // No leave, source close or graceful cleanup before SIGKILL.
        } finally {
            if (!ready) { try { f.close() } finally { checkpoint.reset() } }
        }
    }

    @Test fun b_recover() = runBlocking {
        check(InstrumentationRegistry.getArguments().getString("requireRestart") == "true") {
            "Use the guarded external active-process driver"
        }
        // Read metadata before binding the retained exact relay endpoint.
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<dev.forgesworn.kithmoot.KithMootApplication>()
        val checkpoint = EncryptedRoomStorage(app, "kithmoot.lab.native-host-restart", 64 * 1024)
        val checkpointBytes = requireNotNull(checkpoint.read()) { "No active native host checkpoint" }
        val expected = try { Json.parseToJsonElement(checkpointBytes.toString(Charsets.UTF_8)).jsonObject }
            finally { checkpointBytes.fill(0) }
        require(expected.keys == setOf("pid", "port", "room", "pin", "participant", "device", "route", "relays",
            "welcome", "peerCreatedAt", "peer", "attempts", "nextAt", "charges", "high", "devices"))
        assertNotEquals(expected.getValue("pid").jsonPrimitive.int, Process.myPid())
        val f = NativeHostFixture(relayPort = expected.getValue("port").jsonPrimitive.int)
        try {
            val saved = requireNotNull(f.app.savedRooms.get(expected.getValue("room").jsonPrimitive.content))
            f.savedRoom = saved
            assertEquals(expected.getValue("pin").jsonPrimitive.content, saved.nativeAuthority!!.pin)
            assertEquals(expected.getValue("participant").jsonPrimitive.content, saved.participant)
            assertEquals(expected.getValue("device").jsonPrimitive.content, saved.devicePubkey)
            assertEquals(expected.getValue("route").jsonPrimitive.content, saved.route.stored)
            assertEquals(expected.getValue("relays").jsonArray.map { it.jsonPrimitive.content }, f.relays)
            assertEquals(f.relays, saved.relays)
            val original = NostrEvent.fromJson(expected.getValue("welcome"))
            val held = f.source(saved) // No application owner, routes or source reconstruction yet.
            assertEquals(expected.getValue("devices"), deviceBindings(held))
            assertEquals(3, deviceBindings(held).size)
            assertEquals(original, welcome(held))
            assertEquals(original, NostrEvent.fromJson(held.getValue("welcome")))
            assertEquals(saved.nativeAuthority!!.pin, held.getValue("pin").jsonPrimitive.content)
            assertEquals(0, held.getValue("epoch").jsonPrimitive.int)
            assertEquals("ACTIVE", held.getValue("phase").jsonPrimitive.content)
            assertEquals(JsonNull, held.getValue("pending"))
            assertTrue(held.getValue("courierReady").jsonPrimitive.boolean)
            assertFalse(held.getValue("welcomeDelivery").jsonObject.getValue("accepted").jsonPrimitive.boolean)
            val deathAttempts = attempts(held)
            val checkpointAttempts = expected.getValue("attempts").jsonPrimitive.int
            assertTrue(deathAttempts in checkpointAttempts..7)
            val checkpointCharges = expected.getValue("charges").jsonArray.map { it.jsonPrimitive.long }
            assertWelcomeChargesCarried(
                checkpointCharges, checkpointAttempts, expected.getValue("nextAt").jsonPrimitive.long, held, original,
            )
            val heldCharges = welcomeCharges(held, original)
            assertTrue(held.getValue("high").jsonPrimitive.long >= expected.getValue("high").jsonPrimitive.long)
            assertTrue(held.getValue("members").jsonArray.any { it.jsonPrimitive.content == expected.getValue("peer").jsonPrimitive.content })
            f.startModel(); compose.showNativeHost(f)
            f.main { f.model.reopenRoom(saved.id) }; f.opened()
            assertEquals(saved.participant, f.model.room.value.selfParticipant)
            assertEquals(saved.devicePubkey, f.model.room.value.selfDevice)
            try {
                NativeHostFixture.await("the same welcome retries at its original endpoint and is accepted") {
                    f.relayWrites.any { it.id == original.id } &&
                        f.source(saved).getValue("welcomeDelivery").jsonObject.getValue("accepted").jsonPrimitive.boolean
                }
            } catch (failure: AssertionError) {
                // Only typed public counters: the fixture's general publicStatus can
                // stringify Pending.originals, so this failure deliberately avoids it.
                val snapshot = runCatching { f.source(saved) }.getOrNull()
                val delivery = snapshot?.get("welcomeDelivery") as? JsonObject
                fun number(key: String) = (delivery?.get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.toString() ?: "unavailable"
                fun flag(value: JsonElement?) = (value as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull?.toString() ?: "unavailable"
                val phase = (snapshot?.get("phase") as? JsonPrimitive)?.contentOrNull
                    ?.takeIf { it in setOf("ACTIVE", "RETIRED", "CLOSED") } ?: "unavailable"
                val counters = "matchingWelcomeWrites=${f.relayWrites.count { it.kind == 1463 && it.id == original.id }} " +
                    "attempts=${number("attempts")} nextAt=${number("nextAt")} " +
                    "accepted=${flag(delivery?.get("accepted"))} courierReady=${flag(snapshot?.get("courierReady"))} phase=$phase"
                throw AssertionError("the same welcome retries at its original endpoint and is accepted; $counters", failure)
            }
            assertEquals(listOf(original), f.relayWrites.filter { it.id == original.id }.distinct())
            val after = f.source(saved)
            // Reopening may qualify a fresh owner credential. It must preserve
            // every binding/tombstone; the pre-open read above proves exact
            // frozen qualification survived process death before any refresh.
            assertEquals(identities(expected.getValue("devices").jsonArray), identities(deviceBindings(after)))
            assertEquals(original, welcome(after))
            assertTrue(attempts(after) > deathAttempts)
            assertWelcomeChargesCarried(heldCharges, deathAttempts, nextAttempt(held), after, original)
            assertTrue(after.getValue("high").jsonPrimitive.long >= held.getValue("high").jsonPrimitive.long)
            val at = expected.getValue("peerCreatedAt").jsonPrimitive.long
            val peer = withTimeout(30_000) { f.join(saved, at) }
            assertTrue("Prior approval survives actual process death", f.model.room.value.letInAsks.isEmpty())
            f.main { f.model.sendChat("host after active kill") }
            peer.sendChat("member after active kill")
            NativeHostFixture.await("fresh native chat works in both directions after process death") {
                peer.chat.value.count { it.body == "host after active kill" } == 1 &&
                    f.model.room.value.chat.count { it.body == "member after active kill" } == 1
            }
            val guest = f.identity(saved, at, guest = true)
            val joining = async { f.join(saved, at, guest = true) }
            NativeHostFixture.await("new unknown member still needs a rendered approval") {
                f.model.room.value.letInAsks.any { it.participant == guest.participant }
            }
            assertFalse(joining.isCompleted)
            compose.onNodeWithText("Let in").performClick()
            val newcomer = joining.await()
            newcomer.sendChat("new member after explicit approval")
            NativeHostFixture.await("new member reaches the recovered host once") {
                f.model.room.value.chat.count { it.body == "new member after explicit approval" } == 1
            }
            InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
                putString("native_host_recovery_pid", Process.myPid().toString())
                putString("native_host_recovery_attempts_at_death", deathAttempts.toString())
                putString("native_host_recovery_attempts_after_reopen", attempts(after).toString())
                putString("native_host_recovery_debt_at_death", (bytes(original) * heldCharges.size).toString())
                putString("native_host_recovery_debt_after_reopen", (bytes(original) * welcomeCharges(after, original).size).toString())
                putString("native_host_recovery_devices_at_death", deviceBindings(held).size.toString())
                putString("native_host_recovery_devices_after_reopen", deviceBindings(after).size.toString())
            })
        } finally { try { f.close() } finally { checkpoint.reset() } }
        assertNull(checkpoint.read())
    }
}

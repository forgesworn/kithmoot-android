package dev.forgesworn.kithmoot.mls

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.forgesworn.kithmoot.KithMootApplication
import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.account.RendezvousReceipt
import dev.forgesworn.kithmoot.account.StoredRendezvousChild
import dev.forgesworn.kithmoot.account.VaultResult
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.storage.FakeEd25519Witness
import dev.forgesworn.kithmoot.storage.MemoryRoomStorage
import dev.forgesworn.kithmoot.storage.RoomStorage
import dev.forgesworn.kithmoot.storage.VmlsLab
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VmlsRoomHistoryDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val random = SecureRandom()
    private fun id() = ByteArray(32).also(random::nextBytes).toHex()
    private val alice = id()
    private val bob = id()
    private val session = id()

    private fun open(persona: String) = VmlsRoomHistory(persona, session) { localRoomHistory(context, persona, session) }
    private fun file(persona: String) = File(context.noBackupFilesDir, VmlsRoomHistory.alias(persona, session) + ".vault")
    private fun keyExists(persona: String) = KeyStore.getInstance("AndroidKeyStore").run {
        load(null)
        containsAlias(VmlsRoomHistory.alias(persona, session))
    }

    @Test fun forgetWithoutEngineErasesOnlyTheEndedRoom() = runBlocking<Unit> {
        val prefix = "kithmoot.history-test." + id().take(16)
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val vault = VmlsLab.coordinatedVault(context, prefix, FakeEd25519Witness(), alice, random)
            val rooms = VmlsRoomStore(MemoryRoomStorage())
            rooms.put(VmlsRoom(alice, session, "Local", id(), VmlsRole.GUEST, joined = true, stop = RoomStop.Removed))
            val runtime = VmlsRuntime(vault, (context.applicationContext as KithMootApplication).linkEngine,
                rooms, VmlsGrantLedger(MemoryRoomStorage()), VmlsInviteStore(MemoryRoomStorage()),
                { error("No carrier in this fixture") }, { null }, AtomicBoolean(false), scope,
                historyStorage = { owner, room -> localRoomHistory(context, owner, room) })
            val message = VmlsMessageView(false, bob, "local", 10)
            open(alice).append(listOf(message))
            open(bob).append(listOf(message))
            assertTrue(file(alice).exists() && keyExists(alice))
            runtime.forgetRoom(alice, session)
            VmlsLab.eventually { rooms.room(alice, session)?.closing == Closing.DROPPING &&
                !file(alice).exists() && !keyExists(alice) && !runtime.state.value.busy }
            assertEquals(listOf(message), open(bob).snapshot.messages)
        } finally {
            scope.cancel()
            localRoomHistory(context, alice, session).reset()
            localRoomHistory(context, bob, session).reset()
            context.noBackupFilesDir.listFiles().orEmpty().filter { it.name.startsWith(prefix) }.forEach { it.delete() }
            val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            keys.aliases().toList().filter { it.startsWith(prefix) }.forEach(keys::deleteEntry)
        }
    }

    @Test fun leaveAndRestartEraseLocalHistoryEvenWithoutAnEngine() = runBlocking<Unit> {
        val prefix = "kithmoot.history-test." + id().take(16)
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val vault = VmlsLab.coordinatedVault(context, prefix, FakeEd25519Witness(), alice, random)
            val rooms = VmlsRoomStore(MemoryRoomStorage())
            rooms.put(VmlsRoom(alice, session, "Local", id(), VmlsRole.GUEST, joined = true))
            fun runtime() = VmlsRuntime(vault, (context.applicationContext as KithMootApplication).linkEngine,
                rooms, VmlsGrantLedger(MemoryRoomStorage()), VmlsInviteStore(MemoryRoomStorage()),
                { error("No carrier in this fixture") }, { null }, AtomicBoolean(false), scope,
                historyStorage = { owner, room -> localRoomHistory(context, owner, room) })
            val message = VmlsMessageView(false, bob, "local", 10)
            open(bob).append(listOf(message))
            open(alice).append(listOf(message))
            assertTrue(file(alice).exists() && keyExists(alice))
            runtime().leaving(alice, session)
            assertEquals(Closing.DROPPING, rooms.room(alice, session)?.closing)
            assertFalse(file(alice).exists() || keyExists(alice))
            // Model an interruption between saving the closing marker and erasing the history.
            open(alice).append(listOf(message))
            runtime().foregroundRounds(alice)
            assertFalse(file(alice).exists() || keyExists(alice))
            assertEquals(Closing.DROPPING, rooms.room(alice, session)?.closing)
            assertEquals(listOf(message), open(bob).snapshot.messages)
        } finally {
            scope.cancel()
            localRoomHistory(context, alice, session).reset()
            localRoomHistory(context, bob, session).reset()
            context.noBackupFilesDir.listFiles().orEmpty().filter { it.name.startsWith(prefix) }.forEach { it.delete() }
            val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            keys.aliases().toList().filter { it.startsWith(prefix) }.forEach(keys::deleteEntry)
        }
    }

    @Test fun sessionEndClearsTheViewAndAnInterruptedForgetRetriesBeforeDroppingMetadata() = runBlocking<Unit> {
        val prefix = "kithmoot.history-test." + id().take(16)
        val signer = LocalSigner(ByteArray(32).also(random::nextBytes))
        val persona = signer.pubkey
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val now = System.currentTimeMillis() / 1000
        val child = ByteArray(32).also(random::nextBytes)
        val receipt = RendezvousReceipt(persona, id(), Schnorr.publicKey(child).toHex(), 1, now + 86400)
        val fail = AtomicBoolean(true)
        try {
            val vault = VmlsLab.coordinatedVault(context, prefix, FakeEd25519Witness(), persona, random)
            assertTrue(vault.enrol(vault.context(VmlsRuntime.PRINCIPAL, persona), signer, now + 86400) is VaultResult.Ok)
            val rooms = VmlsRoomStore(MemoryRoomStorage())
            // The engine already dropped the session. Only the local tombstone and history remain.
            rooms.put(VmlsRoom(persona, session, "Local", id(), VmlsRole.GUEST, joined = true, stop = RoomStop.Removed))
            open(persona).append(listOf(VmlsMessageView(false, bob, "history", now)))
            val runtime = VmlsRuntime(vault, (context.applicationContext as KithMootApplication).linkEngine,
                rooms, VmlsGrantLedger(MemoryRoomStorage()), VmlsInviteStore(MemoryRoomStorage()),
                { error("No carrier in this fixture") }, { StoredRendezvousChild(receipt, child.copyOf()) },
                AtomicBoolean(false), scope, historyStorage = { owner, room ->
                    val store = localRoomHistory(context, owner, room)
                    object : RoomStorage by store {
                        override fun reset() {
                            if (fail.get()) throw IOException("Simulated deletion failure")
                            store.reset()
                        }
                    }
                })
            runtime.foregroundRounds(persona)
            assertEquals(session, runtime.rooms.value.single().session)
            assertTrue(runtime.rooms.value.single().messages.isEmpty())
            runtime.sessionEnded()
            assertTrue(runtime.rooms.value.isEmpty())
            assertTrue(keyExists(persona))
            runtime.foregroundRounds(persona)
            runtime.forgetRoom(persona, session)
            VmlsLab.eventually { runtime.state.value.error }
            assertEquals(Closing.DROPPING, rooms.room(persona, session)?.closing)
            assertTrue(file(persona).exists() && keyExists(persona))
            fail.set(false)
            runtime.foregroundRounds(persona)
            assertTrue(rooms.rooms().isEmpty())
            assertTrue(runtime.rooms.value.isEmpty())
            assertFalse(file(persona).exists() || keyExists(persona))
        } finally {
            scope.cancel()
            child.fill(0)
            localRoomHistory(context, persona, session).reset()
            context.noBackupFilesDir.listFiles().orEmpty().filter { it.name.startsWith(prefix) }.forEach { it.delete() }
            val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            keys.aliases().toList().filter { it.startsWith(prefix) }.forEach(keys::deleteEntry)
        }
    }

    @Test fun encryptedHistoryReopensPerAccountAndResetDeletesOnlyThatFileAndKey() {
        val message = VmlsMessageView(false, bob, "history-fixture-" + id(), 10)
        val other = VmlsMessageView(true, bob, "separate-fixture-" + id(), 20)
        try {
            open(alice).append(listOf(message))
            assertEquals(listOf(message), open(alice).snapshot.messages)
            assertTrue(open(bob).snapshot.messages.isEmpty())
            open(bob).append(listOf(other))
            assertTrue(keyExists(alice) && keyExists(bob))
            assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
            assertTrue(file(alice).isFile)
            assertFalse(file(alice).readText().contains(message.body))
            localRoomHistory(context, alice, session).reset()
            assertFalse(file(alice).exists())
            assertFalse(keyExists(alice))
            assertTrue(open(alice).snapshot.messages.isEmpty())
            assertTrue(keyExists(bob))
            assertEquals(listOf(other), open(bob).snapshot.messages)
        } finally {
            localRoomHistory(context, alice, session).reset()
            localRoomHistory(context, bob, session).reset()
        }
    }

    @Test fun unreadableFileAndMissingFileWithRetainedKeyNeverBecomeEmptyReplacements() {
        val message = VmlsMessageView(false, bob, "history-fixture-" + id(), 10)
        val file = file(alice)
        try {
            open(alice).append(listOf(message))
            val broken = file.readBytes().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
            file.writeBytes(broken)
            val held = open(alice)
            assertEquals(VmlsHistoryMode.UNAVAILABLE, held.snapshot.mode)
            assertTrue(held.snapshot.messages.isEmpty())
            held.append(listOf(message))
            assertArrayEquals(broken, file.readBytes())
            assertTrue(file.delete())
            assertTrue(keyExists(alice))
            val missing = open(alice)
            missing.append(listOf(message))
            assertEquals(VmlsHistoryMode.UNAVAILABLE, missing.snapshot.mode)
            assertFalse(file.exists())
        } finally {
            localRoomHistory(context, alice, session).reset()
        }
    }
}

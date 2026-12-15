package dev.forgesworn.kithmoot.ui.settings

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.forgesworn.kithmoot.KithMootApplication
import dev.forgesworn.kithmoot.media.SpryClient
import dev.forgesworn.kithmoot.media.SpryRevoke
import dev.forgesworn.kithmoot.media.SpryWithdrawalWords
import dev.forgesworn.kithmoot.media.SpryPairing
import dev.forgesworn.kithmoot.media.SpryPairingStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI

/**
 * Settings, Calls, Your Spry node. Pairing itself happens in Spry, which hands
 * the pairing to this app, so there is no link field here (the web has one).
 * [failedAt] is this run's last refused credential request from the node.
 */
@Composable
internal fun SpryPage(
    account: String?, syncStatus: String, syncAvailable: Boolean, hideIp: Boolean, failedAt: Long?,
    onSync: () -> Unit, onUnpairAccount: () -> Unit,
    onForget: (allDevices: Boolean, done: (String?) -> Unit) -> Unit = { _, done -> done(null) },
) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { SpryPairingStore(context) }
    val withdrawals = remember(context) { (context as KithMootApplication).spryWithdrawals }
    val scope = rememberCoroutineScope()
    var pairing by remember { mutableStateOf<SpryPairing?>(null) }
    var unreadable by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirming by rememberSaveable { mutableStateOf(false) }
    var forgetting by rememberSaveable { mutableStateOf(false) }
    var reads by remember { mutableIntStateOf(0) }
    LaunchedEffect(account, syncStatus, reads) {
        try {
            pairing = withContext(Dispatchers.IO) { store.read(account) }
            unreadable = false
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { pairing = null; unreadable = true }
        finally { busy = false }
    }
    // A pairing loaded from the account is revoked or forgotten for every device by the account's own flow.
    val synced = pairing != null && account != null && syncAvailable
    fun unpair() {
        val pair = pairing
        if (synced) { onUnpairAccount(); return }
        busy = true
        scope.launch {
            try {
                // In the worker's scope, so leaving this page does not cut it short.
                val revoked = withdrawals.run {
                    val answer = if (pair != null) SpryClient.revoke(pair) else SpryRevoke.REMOVED
                    store.remove()
                    if (pair != null) withdrawals.forgetPairing(pair.id)
                    answer
                }.await()
                pairing = null; unreadable = false
                message = if (revoked == SpryRevoke.REMOVED) SpryWithdrawalWords.S9 else SpryWithdrawalWords.S10
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = SpryWithdrawalWords.S11 }
            finally { busy = false }
        }
    }
    fun forget() {
        busy = true
        if (synced) onForget(true) { said -> message = said; busy = false; reads++ }
        else scope.launch {
            try {
                withdrawals.run {
                    val id = runCatching { store.readId() }.getOrNull()
                    store.remove()
                    id?.let { withdrawals.forgetPairing(it) }
                }.await()
                pairing = null; unreadable = false; message = null
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = "The Spry pairing could not be forgotten. Try again." }
            finally { busy = false; reads++ }
        }
    }
    val paired = pairing
    SettingsSection(null) {
        SettingsNote(CallPathWords.SPRY_LEAD)
        when {
            paired != null -> {
                val host = if (paired.endpoint.startsWith("spry:")) null else runCatching { URI(paired.endpoint).host }.getOrNull()
                SettingsStaticRow(host?.let(CallPathWords::spryHost) ?: CallPathWords.SPRY_ON_HEAD, CallPathWords.SPRY_ON, live = true)
                failedAt?.let { SettingsNote(CallPathWords.spryNoAnswerLine(it, System.currentTimeMillis(), java.time.ZoneId.systemDefault(), hideIp), live = true) }
            }
            unreadable -> SettingsStaticRow(CallPathWords.SPRY_BAD_HEAD, CallPathWords.SPRY_BAD, live = true)
            else -> {
                SettingsNote(CallPathWords.SPRY_HOW)
                SettingsNote(CallPathWords.SPRY_EXCL)
            }
        }
        if (account != null) SettingsNote(syncStatus.ifBlank { CallPathWords.SPRY_ACCT_IN }, live = true)
        else SettingsNote(CallPathWords.SPRY_ACCT_OUT)
        if (paired != null && account != null && syncAvailable) SettingsActionRow(CallPathWords.SPRY_SYNC, enabled = !busy, onClick = onSync)
        if (paired != null || unreadable) SettingsActionRow(CallPathWords.SPRY_UNPAIR, destructive = true, enabled = !busy) {
            if (synced) confirming = true else unpair()
        }
        if (paired != null || unreadable) SettingsActionRow(if (synced) SpryWithdrawalWords.FORGET_ALL else SpryWithdrawalWords.FORGET_HERE,
            destructive = true, enabled = !busy) { forgetting = true }
        message?.let { SettingsNote(it, live = true) }
    }
    if (confirming) AlertDialog(onDismissRequest = { confirming = false },
        title = { Text("Unpair Spry on all your devices?") },
        text = { Text(SpryWithdrawalWords.S12) },
        confirmButton = { TextButton(onClick = { confirming = false; unpair() }) { Text("Unpair Spry", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text(CallPathWords.CANCEL) } })
    if (forgetting) AlertDialog(onDismissRequest = { forgetting = false },
        title = { Text(if (synced) "Forget Spry on all your devices?" else "Forget Spry on this phone?") },
        text = { Text(if (synced) SpryWithdrawalWords.S13 + "\n\n" + SpryWithdrawalWords.S14 else SpryWithdrawalWords.S13) },
        confirmButton = { TextButton(onClick = { forgetting = false; forget() }) {
            Text(if (synced) SpryWithdrawalWords.FORGET_ALL else SpryWithdrawalWords.FORGET_HERE, color = MaterialTheme.colorScheme.error)
        } },
        dismissButton = { TextButton(onClick = { forgetting = false }) { Text(CallPathWords.CANCEL) } })
}

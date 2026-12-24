package dev.forgesworn.kithmoot.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.media.CallIceServers
import dev.forgesworn.kithmoot.media.CallStunConfig
import dev.forgesworn.kithmoot.media.CallStunStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The old Connections row's line, kept for the build's own words: the person's own servers, or who answers when [own] is null because they set none. */
internal fun stunServerSummary(own: List<String>? = null): String =
    if (own == null) CallIceServers.defaultStunWords()
    else if (own.isEmpty()) "Off"
    else "Your own: " + own.joinToString(", ") { it.substringAfter(':').replace(Regex(":[0-9]+$"), "") }

/** The explanation for a build whose default is not the stock Google and Cloudflare pair. Words for the default come from the build, so a build that names another server says so. */
internal fun stunServerExplanation(defaults: List<String> = CallIceServers.DEFAULT_STUN_URLS): String {
    val fallback = when {
        defaults.isEmpty() -> "This build has no default STUN server."
        defaults == CallIceServers.STOCK_STUN -> "The defaults are Google (stun.l.google.com:19302) and Cloudflare (stun.cloudflare.com:3478)."
        defaults == listOf(CallIceServers.CLOUDFLARE_STUN) -> "The default is Cloudflare (stun.cloudflare.com:3478)."
        else -> "The default servers are " + defaults.joinToString(", ") + "."
    }
    return "STUN helps calls connect directly. The server sees your public IP address, port and when you connect to it. " +
        "It carries no call audio or video. $fallback A call relay you choose can supply its own STUN server. " +
        "A public STUN server scores no points in your privacy score. Your own server scores some, and STUN off scores them all."
}

/** The page's status line: who answers STUN now. */
internal fun stunPageStatus(own: List<String>?, defaults: List<String> = CallIceServers.DEFAULT_STUN_URLS): String = when {
    own?.isEmpty() == true -> "STUN is off on this device."
    own != null -> CallPathWords.advUsing(own.joinToString(", ") { CallPathWords.hostOf(it) ?: it })
    defaults == CallIceServers.STOCK_STUN -> CallPathWords.ADV_USING_DEFAULT
    defaults.isEmpty() -> "Using no STUN server."
    else -> "Using " + CallIceServers.defaultStunWords(defaults).removeSuffix(" unless you set your own") + "."
}

/** Settings, Calls, STUN settings. */
@Composable
internal fun CallAdvancedPage() {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { CallStunStore(context) }
    val scope = rememberCoroutineScope()
    var urls by rememberSaveable { mutableStateOf("") }
    var own by remember { mutableStateOf<List<String>?>(null) }
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var problem by rememberSaveable { mutableStateOf(false) }
    var unreadable by remember { mutableStateOf(false) }
    LaunchedEffect(store) {
        try {
            val saved = withContext(Dispatchers.IO) { store.read() }
            own = saved?.urls
            if (urls.isEmpty()) urls = saved?.urls?.joinToString(", ") ?: ""
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { unreadable = true; problem = true; message = CallPathWords.ADV_UNREADABLE }
        finally { loading = false }
    }
    fun save(value: CallStunConfig?) {
        saving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { store.save(value) }
                own = value?.urls
                unreadable = false
                urls = value?.urls?.joinToString(", ") ?: ""
                problem = false
                message = null
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { problem = true; message = "The STUN server could not be saved. Try again." }
            finally { saving = false }
        }
    }
    val idle = !loading && !saving
    SettingsSection(null) {
        if (!loading && !unreadable) SettingsStaticRow(stunPageStatus(own), live = true)
        SettingsNote(stunServerExplanation())
        Column(Modifier.fillMaxWidth().padding(horizontal = RowHorizontal, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(urls, { urls = it; message = null }, Modifier.fillMaxWidth(),
                label = { Text(CallPathWords.ADV_STUN) },
                supportingText = { Text("Enter an address like stun:stun.example.org:3478 to replace all STUN servers on this device. Separate addresses with commas.") },
                isError = problem && message != null, enabled = idle,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done))
            Button({
                try {
                    val value = requireNotNull(CallStunConfig.parse(urls)) { CallStunConfig.FORMAT_HELP }
                    save(value)
                } catch (error: IllegalArgumentException) {
                    message = error.message
                    problem = true
                }
            }, Modifier.heightIn(min = 48.dp), enabled = idle && urls.isNotBlank()) { Text(CallPathWords.ADV_SAVE) }
        }
        message?.let { SettingsNote(it, live = true) }
        if (own?.isEmpty() != true) SettingsActionRow("Turn off STUN", enabled = idle) { save(CallStunConfig.OFF) }
        if (own != null || unreadable) SettingsActionRow(CallPathWords.ADV_USE_DEFAULT, enabled = idle) { save(null) }
        SettingsNote("With STUN off, some calls may need a call relay. People on direct calls can still see your IP address. For changes to take effect, leave and reopen the room.")
    }
}

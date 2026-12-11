package dev.forgesworn.kithmoot.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.account.AccountNetworkMode
import dev.forgesworn.kithmoot.media.CallIceServers
import dev.forgesworn.kithmoot.media.CallStunStore
import dev.forgesworn.kithmoot.session.FileDestination
import dev.forgesworn.kithmoot.session.FileServerVia
import dev.forgesworn.kithmoot.session.publicFileServer
import dev.forgesworn.kithmoot.ui.StartState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class PrivacyStun { DEFAULT, CHOSEN, UNREADABLE }
internal enum class PrivacyCheckId { CALLS, STUN, PROFILES, FILES, DELIVERY }

internal data class PrivacyCheck(
    val id: PrivacyCheckId, val label: String, val points: Int, val max: Int, val detail: String, val action: String,
)

internal const val PRIVACY_PROMPT = "Help me make my KithMoot calls more private. Explain how to choose a STUN server I trust or use relay-only calls with a TURN server I control. Walk me through Settings › Calls › Advanced and Relay server, and explain how to test a call. Use example hostnames and credentials, and do not ask for my real credentials or IP address."

/** Scores device preferences without opening a connection or checking a room. */
internal fun privacyChecks(state: StartState, stun: PrivacyStun, defaultStun: String): List<PrivacyCheck> {
    val discovery = when {
        state.hideIpOnCalls -> 20 to "Relay-only calls skip separate STUN discovery."
        stun == PrivacyStun.CHOSEN -> 10 to "You chose a STUN server. Its operator can still see your public IP address and when you connect."
        stun == PrivacyStun.UNREADABLE -> 0 to "Your discovery setting could not be read."
        else -> 0 to "Default STUN: $defaultStun. Calls can also use a relay’s STUN listener or one set by a room. The operator can see your public IP address and when you connect."
    }
    val uploads = when (val destination = state.files.destination) {
        is FileDestination.Off -> if (destination.chosen)
            15 to "You chose Nowhere for this device’s uploads. Rooms can have their own storage settings."
        else 0 to "There’s no explicit file storage choice on this device. Choose Nowhere to turn device uploads off."
        is FileDestination.Server -> if (destination.via == FileServerVia.TYPED && publicFileServer(destination.origin) == null)
            10 to "You chose a file server. Its operator can see when you connect."
        else 0 to "This device can send encrypted uploads to a public file server."
        is FileDestination.Default -> 0 to "This device can send encrypted uploads to a public file server."
    }
    val publicProfiles = state.accountNetworkMode == AccountNetworkMode.NOSTR && state.publicProfiles
    return listOf(
        PrivacyCheck(PrivacyCheckId.CALLS, "IP address on calls", if (state.hideIpOnCalls) 35 else 0, 35,
            if (state.hideIpOnCalls) "Calls using this preference require a working relay. Its operator can still see your IP address."
            else "People you connect to directly can see your IP address. In Calls, turn on Hide my IP address and choose a relay you trust.",
            "Open call settings"),
        PrivacyCheck(PrivacyCheckId.STUN, "STUN address discovery", discovery.first, 20, discovery.second, "Change STUN server"),
        PrivacyCheck(PrivacyCheckId.PROFILES, "Public profile lookups", if (publicProfiles) 0 else 20, 20,
            if (publicProfiles) "Public relays and picture hosts can see lookups for other people’s profiles."
            else "Automatic lookups for other people’s public profiles are off on this device.", "Go to profile lookups"),
        PrivacyCheck(PrivacyCheckId.FILES, "File uploads", uploads.first, 15, uploads.second, "Choose where files go"),
        PrivacyCheck(PrivacyCheckId.DELIVERY, "Delivery confirmations", if (state.sendDeliveryReceipts) 0 else 10, 10,
            if (state.sendDeliveryReceipts) "Senders can see when a message reaches this device."
            else "This device has delivery confirmations turned off.", "Go to delivery confirmations"),
    )
}

private val publicStunHost = Regex("^stun:(stun\\.l\\.google\\.com|stun\\.cloudflare\\.com)\\.?(?::|$)", RegexOption.IGNORE_CASE)

@Composable
internal fun rememberPrivacyChecks(state: StartState): List<PrivacyCheck>? {
    val context = LocalContext.current.applicationContext
    val saves by CallStunStore.saves.collectAsState()
    val stun by produceState<PrivacyStun?>(null, context, saves) {
        value = withContext(Dispatchers.IO) {
            try {
                val urls = CallStunStore(context).read()?.urls
                when {
                    urls != null && urls.none(publicStunHost::containsMatchIn) -> PrivacyStun.CHOSEN
                    else -> PrivacyStun.DEFAULT
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { PrivacyStun.UNREADABLE }
        }
    }
    return stun?.let {
        privacyChecks(state, it, CallIceServers.defaultStunWords())
    }
}

private fun scoreHue(score: Int): Float = 2f + score * 1.26f

internal fun privacyScoreDescription(score: Int?, label: String = "Privacy score"): String =
    if (score == null) label else "$label $score out of 100"

@Composable
internal fun PrivacyScoreCircle(score: Int?) {
    val hue = scoreHue(score ?: 0)
    val spread = if (score == null) 0f else .65f * minOf(score, 100 - score)
    val neutral = MaterialTheme.colorScheme.surfaceVariant
    val from = if (score == null) neutral else Color.hsl(hue - spread, .76f, .70f)
    val to = if (score == null) neutral else Color.hsl(hue + spread, .76f, .70f)
    Box(Modifier.size(32.dp).background(Brush.linearGradient(listOf(from, to)), CircleShape),
        contentAlignment = Alignment.Center) {
        Text(score?.toString() ?: "…", Modifier.clearAndSetSemantics {},
            style = MaterialTheme.typography.labelLarge,
            color = if (score == null) MaterialTheme.colorScheme.onSurfaceVariant else Color(0xff1b2126))
    }
}

@Composable
internal fun PrivacyScoreButton(score: Int, onClick: () -> Unit) {
    IconButton(onClick, Modifier.size(48.dp).semantics {
        contentDescription = privacyScoreDescription(score, "Room privacy score")
    }) { PrivacyScoreCircle(score) }
}

@Composable
internal fun PrivacyScoreBreakdown(checks: List<PrivacyCheck>?, onCheck: (PrivacyCheckId) -> Unit) {
    val clipboard = LocalClipboardManager.current
    var showPrompt by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    val score = checks?.sumOf { it.points }
    SettingsSection(if (score == null) "Privacy score" else "Privacy score · $score / 100") {
        if (score == null) SettingsNote("Reading this device’s privacy settings…")
        else LinearProgressIndicator(progress = { score / 100f },
            modifier = Modifier.fillMaxWidth().padding(horizontal = RowHorizontal, vertical = 8.dp),
            color = Color.hsl(scoreHue(score), .68f, .45f))
        SettingsNote("This score covers five settings on this device. At 100, all five checks are met. Room settings and network operators still matter.")
        for (check in checks.orEmpty()) {
            Row(Modifier.fillMaxWidth().padding(start = RowHorizontal, end = RowHorizontal, top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(check.label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Text("${check.points} / ${check.max}", style = MaterialTheme.typography.labelLarge)
            }
            SettingsNote(check.detail)
            TextButton({ onCheck(check.id) }, Modifier.padding(horizontal = 12.dp)) { Text(check.action) }
            HorizontalDivider(Modifier.padding(horizontal = RowHorizontal))
        }
        TextButton({ showPrompt = !showPrompt }, Modifier.padding(horizontal = 12.dp)) {
            Text(if (showPrompt) "Hide AI prompt" else "Ask an AI for help with private calls")
        }
        if (showPrompt) {
            SelectionContainer { SettingsNote(PRIVACY_PROMPT) }
            TextButton({ clipboard.setText(AnnotatedString(PRIVACY_PROMPT)); copied = true }, Modifier.padding(horizontal = 12.dp)) {
                Text(if (copied) "Prompt copied" else "Copy prompt")
            }
        }
    }
}

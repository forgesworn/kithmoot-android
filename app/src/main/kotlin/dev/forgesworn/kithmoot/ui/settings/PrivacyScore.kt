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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import dev.forgesworn.kithmoot.media.CallRelayStore
import dev.forgesworn.kithmoot.protocol.storageNodeServer
import dev.forgesworn.kithmoot.session.FileDestination
import dev.forgesworn.kithmoot.session.FileServerVia
import dev.forgesworn.kithmoot.session.PUBLIC_FILE_SERVERS
import dev.forgesworn.kithmoot.session.publicFileServer
import dev.forgesworn.kithmoot.ui.StartState
import dev.forgesworn.kithmoot.relay.PUBLIC_RELAYS
import dev.forgesworn.kithmoot.session.fileHost
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class PrivacyCheckId { CALLS, STUN, TURN, RELAYS, NETWORK, PROFILES, FILES, DELIVERY }

internal data class PrivacyCheck(
    val id: PrivacyCheckId, val label: String, val points: Int, val max: Int, val detail: String, val action: String,
)

internal const val PRIVACY_PROMPT = "Help me reduce metadata exposure in KithMoot. Explain how to review public and private STUN, TURN, Nostr relays and Wildbloom or Blossom storage. Walk me through Privacy, Calls and Relay settings. Cover who sees my IP address, connection times, activity and upload sizes. Use example hostnames and credentials, and do not ask for my real credentials, invitation links or IP address."

enum class PrivacyTrust { OFF, CONTROLLED, CONTROLLED_FALLBACK, CHOSEN, PUBLIC, UNKNOWN }

data class PrivacyRoute(val trust: PrivacyTrust, val service: String) {
    internal fun points(max: Int, storage: Boolean = false): Int = when (trust) {
        PrivacyTrust.OFF -> max
        PrivacyTrust.CONTROLLED -> if (storage) max * 80 / 100 else max
        PrivacyTrust.CONTROLLED_FALLBACK -> max * 75 / 100
        PrivacyTrust.CHOSEN -> max * 55 / 100
        PrivacyTrust.PUBLIC, PrivacyTrust.UNKNOWN -> 0
    }

    internal fun detail(metadata: String): String = if (trust == PrivacyTrust.OFF) service else "$service $metadata"
}

data class CallPrivacy(
    val hideIp: Boolean = false,
    val stun: PrivacyRoute = PrivacyRoute(PrivacyTrust.UNKNOWN, "No STUN address is visible in these settings."),
    val turn: PrivacyRoute = PrivacyRoute(PrivacyTrust.UNKNOWN, "This device has no confirmed call relay for this route."),
    val ipDetail: String? = null,
)

internal const val RELAY_METADATA = "Relays can see your connection and traffic timing even when messages are encrypted."
internal const val FILE_METADATA = "Storage can see connections, upload times and encrypted file sizes."

internal fun routePrivacyCheck(id: PrivacyCheckId, label: String, route: PrivacyRoute, max: Int, metadata: String, action: String): PrivacyCheck =
    PrivacyCheck(id, label, route.points(max, id == PrivacyCheckId.FILES), max, route.detail(metadata), action)

internal fun callPrivacyChecks(call: CallPrivacy, peers: Int, stun: Int, turn: Int): List<PrivacyCheck> = listOf(
    PrivacyCheck(PrivacyCheckId.CALLS, "IP address on calls", if (call.hideIp) peers else 0, peers,
        call.ipDetail ?: if (call.hideIp) "This route keeps your IP address out of direct connections to other callers."
        else "Direct calls can disclose your IP address to the people you connect to.", "Open call settings"),
    routePrivacyCheck(PrivacyCheckId.STUN, "STUN address discovery",
        if (call.hideIp && call.stun.trust != PrivacyTrust.OFF) PrivacyRoute(PrivacyTrust.OFF, "Relay-only calls skip separate STUN discovery.")
        else call.stun, stun,
        "A STUN operator can see your IP address and when you connect.", "Change STUN server"),
    routePrivacyCheck(PrivacyCheckId.TURN, "TURN and call relays", call.turn, turn,
        "A call relay can see your IP address and call timing.", "See call relay options"),
)

internal fun privacyRelayRoute(urls: List<String>, controlled: Boolean = false): PrivacyRoute {
    val hosts = urls.mapNotNull { runCatching { URI(it).host?.lowercase()?.trimEnd('.') }.getOrNull() }.distinct()
    val publicHosts = PUBLIC_RELAYS.mapNotNull { URI(it.url).host?.lowercase() }
    val shown = hosts.joinToString()
    return when {
        hosts.isEmpty() -> PrivacyRoute(PrivacyTrust.UNKNOWN, "No message relay route has been established.")
        hosts.any { it in publicHosts } -> PrivacyRoute(PrivacyTrust.PUBLIC, "Includes public relays · $shown.")
        controlled -> PrivacyRoute(PrivacyTrust.CONTROLLED, "Verified circle relays · $shown.")
        else -> PrivacyRoute(PrivacyTrust.CHOSEN, "Configured relays · $shown. Operator control is unconfirmed.")
    }
}

internal fun privacyFiles(destination: FileDestination): PrivacyRoute = when (destination) {
    is FileDestination.Off -> if (destination.chosen) PrivacyRoute(PrivacyTrust.OFF, "File uploads are off for this route.")
        else PrivacyRoute(PrivacyTrust.UNKNOWN, "No upload server is set.")
    is FileDestination.Default -> PrivacyRoute(PrivacyTrust.PUBLIC, "Public storage · ${fileHost(destination.origin)}.")
    is FileDestination.Server -> {
        val host = fileHost(destination.origin)
        if (publicFileServer(destination.origin) != null || destination.via == FileServerVia.DEFAULT)
            PrivacyRoute(PrivacyTrust.PUBLIC, "Public storage · $host.")
        else PrivacyRoute(PrivacyTrust.CHOSEN, "Your chosen Wildbloom or Blossom server · $host. Operator control is unconfirmed.")
    }
}

internal fun privacyRoomFiles(nodes: List<String>): PrivacyRoute {
    if (nodes.isEmpty()) return PrivacyRoute(PrivacyTrust.OFF, "File uploads are off for this room.")
    val hosts = nodes.mapNotNull(::storageNodeServer)
    val publicHosts = PUBLIC_FILE_SERVERS.map { URI(it.origin).host }
    val shown = hosts.joinToString()
    return when {
        hosts.any { it in publicHosts } -> PrivacyRoute(PrivacyTrust.PUBLIC, "Room storage includes a public server · $shown.")
        hosts.size != nodes.size -> PrivacyRoute(PrivacyTrust.UNKNOWN, "The room names storage whose address could not be read.")
        else -> PrivacyRoute(PrivacyTrust.CHOSEN, "Room storage · $shown. Operator control is unconfirmed.")
    }
}

internal fun privacyChecks(state: StartState, call: CallPrivacy): List<PrivacyCheck> {
    val account = state.accountNetworkMode == AccountNetworkMode.NOSTR
    val publicProfiles = account && state.publicProfiles
    val relayUrls = if (state.relayChoices.isEmpty()) state.relays.lines().filter { it.isNotBlank() }
        else state.relayChoices.filter { it.read || it.write }.map { it.url }
    val relays = if (account) privacyRelayRoute(relayUrls)
        else PrivacyRoute(PrivacyTrust.OFF, "Default public account relay traffic is paused by Private invitations.")
    return callPrivacyChecks(call, peers = 15, stun = 10, turn = 15) + listOf(
        routePrivacyCheck(PrivacyCheckId.RELAYS, "Default message relays", relays, 20, RELAY_METADATA, "Open relay settings"),
        routePrivacyCheck(PrivacyCheckId.FILES, "File uploads", privacyFiles(state.files.destination), 15, FILE_METADATA, "Choose where files go"),
        PrivacyCheck(PrivacyCheckId.NETWORK, "Public account networking", if (account) 0 else 15, 15,
            if (account) "Account lookups, discovery and sync can reach Nostr relays."
            else "Private invitations pauses public account discovery and sync.", "Go to account networking"),
        PrivacyCheck(PrivacyCheckId.PROFILES, "Public profile lookups", if (publicProfiles) 0 else 5, 5,
            if (publicProfiles) "Public relays and picture hosts can see lookups for other people’s profiles."
            else "Automatic lookups for other people’s public profiles are off on this device.", "Go to profile lookups"),
        PrivacyCheck(PrivacyCheckId.DELIVERY, "Delivery confirmations", if (state.sendDeliveryReceipts) 0 else 5, 5,
            if (state.sendDeliveryReceipts) "Senders can see when a message reaches this device."
            else "This device has delivery confirmations turned off.", "Go to delivery confirmations"),
    )
}

private val publicStunHosts = setOf("stun.l.google.com", "stun.cloudflare.com")

@Composable
internal fun rememberCallPrivacy(state: StartState, path: CallPathView): CallPrivacy? {
    val context = LocalContext.current.applicationContext
    val saves by CallStunStore.saves.collectAsState()
    val relaySaves by CallRelayStore.saves.collectAsState()
    var stun by remember(context) { mutableStateOf<PrivacyRoute?>(null) }
    LaunchedEffect(context, saves, relaySaves) {
        stun = withContext(Dispatchers.IO) {
            try {
                val own = CallStunStore(context).read()
                val relay = if (own == null) CallRelayStore(context).read() else null
                val urls = CallIceServers.stunUrls(relay, own)
                val hosts = urls.mapNotNull(CallPathWords::hostOf).map { it.lowercase().trimEnd('.') }.distinct()
                val label = hosts.joinToString { host -> when (host) {
                    "stun.cloudflare.com" -> "Cloudflare ($host)"
                    "stun.l.google.com" -> "Google ($host)"
                    else -> host
                } }
                val public = hosts.any { it in publicStunHosts }
                if (hosts.isEmpty()) CallPrivacy().stun
                else PrivacyRoute(if (public) PrivacyTrust.PUBLIC else PrivacyTrust.CHOSEN,
                    "${if (public) "Includes public STUN" else "Configured STUN"} · $label.")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { PrivacyRoute(PrivacyTrust.UNKNOWN, "Your discovery setting could not be read.") }
        }
    }
    return stun?.let { CallPrivacy(state.hideIpOnCalls, it, path.privacyTurn) }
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
        SettingsNote("This score reflects the services this device is set to use and the metadata they may see. Public and unknown services earn no points. A score of 0 means none of these checks earned points. At 100, all measured protections are in place.")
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
            Text(if (showPrompt) "Hide AI prompt" else "Ask an AI for help with privacy")
        }
        if (showPrompt) {
            SelectionContainer { SettingsNote(PRIVACY_PROMPT) }
            TextButton({ clipboard.setText(AnnotatedString(PRIVACY_PROMPT)); copied = true }, Modifier.padding(horizontal = 12.dp)) {
                Text(if (copied) "Prompt copied" else "Copy prompt")
            }
        }
    }
}

package dev.forgesworn.kithmoot.ui.settings

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Privacy: whether public profiles are looked up, who is blocked on this
 *  phone, and what the app keeps private. [blocked] is (key, name) pairs,
 *  newest first; null hides the section (nobody signed in). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PrivacyPage(publicProfiles: Boolean, onPublicProfiles: (Boolean) -> Unit,
    blocked: List<Pair<String, String>>? = null, onUnblock: (String) -> Unit = {},
    hideIpOnCalls: Boolean = false, onCalls: () -> Unit = {},
    sendDeliveryReceipts: Boolean = true, onSendDeliveryReceipts: (Boolean) -> Unit = {},
    /** The Where files go row's subtitle; null hides the row. */
    filesSummary: String? = null, onFiles: () -> Unit = {},
    accountNetworkError: String? = null,
    accountNetworkMode: dev.forgesworn.kithmoot.account.AccountNetworkMode = dev.forgesworn.kithmoot.account.AccountNetworkMode.NOSTR,
    onAccountNetworkMode: (dev.forgesworn.kithmoot.account.AccountNetworkMode) -> Unit = {},
    privacyChecks: List<PrivacyCheck>? = null, milestones: List<PrivacyMilestone>? = null,
    onStun: () -> Unit = {}, onRelays: () -> Unit = {},
    onHideIpOnCalls: ((Boolean) -> Unit)? = null,
    preview: MutableState<Int?> = rememberSaveable { mutableStateOf(null) },
) {
    val profiles = remember { BringIntoViewRequester() }
    val delivery = remember { BringIntoViewRequester() }
    val account = remember { BringIntoViewRequester() }
    var details by remember { mutableStateOf(false) }
    var reveal by remember { mutableStateOf<BringIntoViewRequester?>(null) }
    fun showSetting(requester: BringIntoViewRequester) {
        details = true
        reveal = requester
    }
    LaunchedEffect(reveal) {
        reveal?.bringIntoView()
        reveal = null
    }
    if (milestones != null) {
        val networkOn = accountNetworkMode == dev.forgesworn.kithmoot.account.AccountNetworkMode.NOSTR
        PrivacyDial(milestones, preview = preview, actions = mapOf(
            PrivacyAction.AccountNetwork to { showSetting(account) },
            PrivacyAction.Calls to onCalls,
            PrivacyAction.CallRelays to onCalls,
            PrivacyAction.MessageRelays to onRelays,
            PrivacyAction.Files to onFiles,
        )) { action, pin ->
            when (action) {
                PrivacyAction.Profiles -> if (networkOn) {
                    SettingsSwitchRow("Show other people’s profile names and pictures", checked = publicProfiles) {
                        pin()
                        onPublicProfiles(it)
                    }
                } else Text("Private invitations has paused profile lookups.", style = MaterialTheme.typography.bodySmall)
                PrivacyAction.Messages -> SettingsSwitchRow(dev.forgesworn.kithmoot.ui.DeliveryWords.SETTING_LABEL,
                    checked = sendDeliveryReceipts) {
                    pin()
                    onSendDeliveryReceipts(it)
                }
                PrivacyAction.Calls -> if (onHideIpOnCalls != null) {
                    SettingsSwitchRow(CallPathWords.HIDE_IP, CallPathWords.HIDE_IP_NOTE, checked = hideIpOnCalls) {
                        pin()
                        onHideIpOnCalls(it)
                    }
                }
                else -> Unit
            }
        }
        PrivacyDetails(details) { details = it }
        if (!details) return
    }

    PrivacyScoreBreakdown(privacyChecks) { check ->
        when (check) {
            PrivacyCheckId.CALLS, PrivacyCheckId.TURN -> onCalls()
            PrivacyCheckId.RELAYS -> onRelays()
            PrivacyCheckId.NETWORK -> showSetting(account)
            PrivacyCheckId.STUN -> onStun()
            PrivacyCheckId.PROFILES -> showSetting(profiles)
            PrivacyCheckId.FILES -> onFiles()
            PrivacyCheckId.DELIVERY -> showSetting(delivery)
        }
    }
    SettingsSection("Account networking", Modifier.bringIntoViewRequester(account)) {
        accountNetworkError?.let { SettingsNote(it) }
        val nostr = accountNetworkMode == dev.forgesworn.kithmoot.account.AccountNetworkMode.NOSTR
        SettingsSwitchRow("Use Nostr account networking",
            "Enabling connects to your chosen Nostr relays using account and room identities. Relays can see which keys you look up and where you connect. " +
                "Public profile pictures contact each picture's host. This choice applies to every account on this installation.",
            checked = nostr, onCheckedChange = { onAccountNetworkMode(if (it)
                dev.forgesworn.kithmoot.account.AccountNetworkMode.NOSTR else dev.forgesworn.kithmoot.account.AccountNetworkMode.PRIVATE_INVITATIONS) })
        SettingsNote(if (nostr) "Nostr account networking is enabled. Your saved profile preference applies."
            else "Private invitations: Nostr contacts, inbox discovery, room sync and public profile lookups are paused. " +
                "Your keys, saved rooms and pending changes stay on this device. Private groups and paired nodes keep working. " +
                "Signer connections and update checks are separate.")
    }
    SettingsSection("Profiles", Modifier.bringIntoViewRequester(profiles)) {
        SettingsSwitchRow("Show other people’s profile names and pictures", PROFILES_SUMMARY, checked = publicProfiles, onCheckedChange = onPublicProfiles)
        SettingsNote("Your signed-in account’s own name and picture are loaded separately while Nostr account networking is enabled. Turning off other people’s profiles keeps your own account name. Private invitations pauses these lookups too.")
        SettingsNote("A name search in People asks relay.ditto.pub. Looking up a Nostr address asks the domain you entered, then the public profile relays.")
    }
    if (filesSummary != null) SettingsSection("Files") {
        SettingsNavRow(dev.forgesworn.kithmoot.ui.room.WHERE_FILES_GO, filesSummary, onClick = onFiles)
    }
    SettingsSection(dev.forgesworn.kithmoot.ui.DeliveryWords.SETTING_SECTION, Modifier.bringIntoViewRequester(delivery)) {
        SettingsSwitchRow(dev.forgesworn.kithmoot.ui.DeliveryWords.SETTING_LABEL, dev.forgesworn.kithmoot.ui.DeliveryWords.SETTING_SUMMARY,
            checked = sendDeliveryReceipts, onCheckedChange = onSendDeliveryReceipts)
    }
    SettingsSection("Calls") {
        SettingsNavRow(CallPathWords.HIDE_IP, if (hideIpOnCalls) HIDE_IP_ON else HIDE_IP_OFF, onClick = onCalls)
    }
    if (blocked != null) SettingsSection("Blocked on this phone") {
        SettingsNote("They can’t invite you or ask to join your rooms on this phone. They aren’t told, and nothing is published. " +
            "A private chat already open with them stays until you leave it.")
        if (blocked.isEmpty()) SettingsNote("Nobody. Block somebody from an invitation’s ⋮ or from People.")
        for ((key, name) in blocked) Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = RowHorizontal, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            TextButton({ onUnblock(key) }, Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Unblock $name" }) { Text("Unblock") }
        }
    }
    SettingsSection("What stays private") {
        SettingsNote("The rooms you have saved and the identities you use in them are encrypted on this phone and left out of backups.")
        SettingsNote("Messages travel through relays encrypted. Forgetting a room on this phone does not delete its messages from relays.")
    }
}

const val HIDE_IP_ON = "On"
const val HIDE_IP_OFF = "Off"

/** Also the summary of the same switch in Room details, which writes the same preference. */
const val PROFILES_SUMMARY = "Looks up public Nostr profiles for people in rooms and your private chat list. The room's relays see whose profiles you look up, " +
    "and pictures load from wherever each person keeps them. People choose their own names and pictures."

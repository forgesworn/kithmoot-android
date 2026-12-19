package dev.forgesworn.kithmoot.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.BuildConfig
import dev.forgesworn.kithmoot.ui.settings.SettingsNote
import dev.forgesworn.kithmoot.ui.settings.SettingsSwitchRow
import dev.forgesworn.kithmoot.update.AppUpdates.State

/** The Updates switch's title: a Zapstore copy only checks, a direct install also installs. */
internal fun updateSwitchTitle(from: InstalledFrom): String =
    if (from == InstalledFrom.ZAPSTORE) "Check for updates automatically" else "Update automatically"

/**
 * What the Updates switch tells the person it does: how often it asks, what
 * it fetches and when it installs. A copy Zapstore installed only checks;
 * Zapstore does the rest.
 */
internal fun updateSwitchWords(from: InstalledFrom): String {
    val origin = UpdateFlow.ORIGIN.removePrefix("https://")
    val checks = "Asks $origin for the signed list of releases when KithMoot opens, whenever you come back to it, and about every 30 minutes while it is open. "
    val trust = "An update installs only if its signature and checksum match the keys built into the app."
    if (from == InstalledFrom.ZAPSTORE) return checks + "Zapstore installed this copy, so KithMoot never downloads an update itself. " + trust
    return checks +
        "On Wi-Fi or another unmetered connection, with battery saver off and installing apps allowed for KithMoot, it downloads a new version quietly, without asking. " +
        "It installs only when KithMoot is idle (no call, ringing, unsent message or file, voice note, board, recording, sign-in or running call relay), after a 10 second countdown. Cancel pauses it for an hour. " +
        "Where Android needs it, you are asked to confirm the install. " + trust
}

/** The countdown's line: "Updating in 10 s", beside its Cancel and Update now buttons. */
internal fun countdownCaption(seconds: Int): String = "Updating in $seconds s"

/** Said once, when the countdown starts, to a screen reader: the number changing every second is not announced. */
internal fun countdownAnnouncement(versionName: String): String =
    "KithMoot $versionName will update in ${AutomaticApply.COUNTDOWN_MS / 1000} seconds. Cancel to stop it."

/**
 * The update notice above the rooms list: only once there is something to
 * act on, and Later puts it away until the next launch. Checks that fail
 * quietly are for Settings, not here.
 */
@Composable
fun UpdateNotice(updates: AppUpdates, modifier: Modifier = Modifier) {
    val state by updates.state.collectAsState()
    val dismissed by updates.dismissed.collectAsState()
    val shown = updateNoticeShown(state, dismissed)
    if (!shown) return
    Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val version = (state as? State.Available)?.versionName ?: (state as? State.Failed)?.versionName
            UpdateProgress(updates, state, later = version?.let { { updates.dismiss(it) } })
        }
    }
}

/** The Chats header yields its top inset while the notice occupies it. */
internal fun updateNoticeShown(state: State, dismissed: String?): Boolean = when (state) {
    is State.Available -> state.versionName != dismissed
    is State.Downloading, is State.Ready, is State.Installing -> true
    is State.Failed -> state.versionName != null && state.versionName != dismissed
    else -> false
}

/** Where the countdown is shown: inside a notice that carries it, or in the overlay when none is on screen. */
internal enum class CountdownSurface { NONE, INLINE, OVERLAY }

internal fun countdownSurface(state: State, counting: Int?, inlineOnScreen: Boolean): CountdownSurface = when {
    state !is State.Ready || counting == null -> CountdownSurface.NONE
    inlineOnScreen -> CountdownSurface.INLINE
    else -> CountdownSurface.OVERLAY
}

/** "Updating in 10 s", its explanation, and Cancel and Update now: the same wherever it is shown. */
@Composable
internal fun CountdownNotice(updates: AppUpdates, versionName: String, counting: Int) {
    // One announcement when the countdown starts: the description stays the same as the number
    // changes, so a screen reader is not read a new line every second.
    Column(
        Modifier.clearAndSetSemantics {
            liveRegion = LiveRegionMode.Polite
            contentDescription = countdownAnnouncement(versionName)
        },
    ) {
        Text(countdownCaption(counting), style = MaterialTheme.typography.titleSmall)
        Text("KithMoot $versionName installs when you are not using it. Touch the screen to wait.", style = MaterialTheme.typography.bodyMedium)
    }
    Actions(null) {
        TextButton({ updates.cancelCountdown() }, Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
        Button({ updates.updateNow() }, Modifier.heightIn(min = 48.dp)) { Text("Update now") }
    }
}

/**
 * The countdown over whatever screen the person is on, rooms included: idle
 * means no call and no unfinished work wherever they are, so the countdown
 * is not kept to the Chats list. Composed once, at the root of the app. It is
 * what lets a countdown start at all (see [AppUpdates.setCountdownSurface]),
 * and it steps aside while a notice that carries the countdown is on screen.
 */
@Composable
fun UpdateCountdownOverlay(updates: AppUpdates, modifier: Modifier = Modifier) {
    DisposableEffect(updates) {
        updates.setCountdownSurface(true)
        onDispose { updates.setCountdownSurface(false) }
    }
    val state by updates.state.collectAsState()
    val seconds by updates.countdown.collectAsState()
    val inline by updates.inlineCountdown.collectAsState()
    val counting = seconds ?: return
    val ready = state as? State.Ready ?: return
    if (countdownSurface(state, counting, inline) != CountdownSurface.OVERLAY) return
    Surface(
        modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        tonalElevation = 6.dp,
        shadowElevation = 6.dp,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CountdownNotice(updates, ready.versionName, counting)
        }
    }
}

@Composable
internal fun InstalledReleaseNotes() {
    var open by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { open = true }, modifier = Modifier.padding(horizontal = 12.dp).heightIn(min = 48.dp)) {
        Text("What’s new in ${BuildConfig.VERSION_NAME}")
    }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(BuildConfig.INSTALLED_RELEASE_TITLE) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Android ${BuildConfig.VERSION_NAME} · Build ${BuildConfig.VERSION_CODE}",
                    style = MaterialTheme.typography.labelLarge)
                Text(BuildConfig.INSTALLED_RELEASE_SUMMARY)
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Close") } },
    )
}

/** Settings' Updates section. */
@Composable
fun UpdateSettings(updates: AppUpdates) {
    val state by updates.state.collectAsState()
    val automatic by updates.automatic.collectAsState()
    Text("Version ${updates.versionName}", style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp))
    InstalledReleaseNotes()
    if (updates.installedFrom == InstalledFrom.ZAPSTORE) {
        SettingsNote("Zapstore installed this copy, so updates come through Zapstore.")
    }
    SettingsSwitchRow(
        updateSwitchTitle(updates.installedFrom),
        (if (updates.automaticByDefault) "" else "Off by default in this build. ") + updateSwitchWords(updates.installedFrom),
        checked = automatic,
    ) { updates.setAutomatic(it) }
    val live = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (val s = state) {
            State.Checking -> Text("Checking for updates…", modifier = live)
            State.Current -> Text("KithMoot is up to date.", modifier = live)
            is State.Failed -> if (s.versionName == null) Text(s.message, modifier = live)
            else -> Unit
        }
        when (state) {
            is State.Available, is State.Downloading, is State.Ready, is State.Installing -> UpdateProgress(updates, state, later = null)
            is State.Failed -> if ((state as State.Failed).versionName != null) UpdateProgress(updates, state, later = null)
            else -> Unit
        }
        val busy = state is State.Checking || state is State.Downloading || state is State.Installing
        OutlinedButton({ updates.checkNow() }, Modifier.heightIn(min = 48.dp), enabled = !busy) { Text("Check now") }
    }
}

@Composable
private fun UpdateProgress(updates: AppUpdates, state: State, later: (() -> Unit)?) {
    val callActive by updates.callActive.collectAsState()
    var zapstoreMissing by remember { mutableStateOf(false) }
    val live = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    when (state) {
        is State.Available -> {
            if (state.viaZapstore) {
                Text("KithMoot ${state.versionName} is available in Zapstore.", style = MaterialTheme.typography.titleSmall, modifier = live)
                if (zapstoreMissing) Text("Open Zapstore to update.", style = MaterialTheme.typography.bodyMedium)
            } else {
                Text("KithMoot ${state.versionName} is available.", style = MaterialTheme.typography.titleSmall, modifier = live)
                if (callActive) Text("Finish the call to install.", style = MaterialTheme.typography.bodyMedium)
            }
            UpdateReleaseNotes(state.releaseNotes)
            Actions(later) {
                if (state.viaZapstore) Button({ zapstoreMissing = !updates.openZapstore() }, Modifier.heightIn(min = 48.dp)) { Text("Open Zapstore") }
                else Button({ updates.install() }, Modifier.heightIn(min = 48.dp), enabled = !callActive) { Text("Install") }
            }
        }
        is State.Downloading -> {
            Text("Downloading KithMoot ${state.versionName}… ${(state.fraction * 100).toInt()}%", style = MaterialTheme.typography.titleSmall)
            LinearProgressIndicator({ state.fraction }, Modifier.fillMaxWidth())
        }
        is State.Ready -> {
            val seconds by updates.countdown.collectAsState()
            val counting = seconds
            if (counting != null) {
                // The overlay over the whole app shows the countdown wherever this is not on screen.
                val token = remember { Any() }
                DisposableEffect(updates, token) {
                    updates.setInlineCountdown(token, true)
                    onDispose { updates.setInlineCountdown(token, false) }
                }
                CountdownNotice(updates, state.versionName, counting)
            } else {
                Text("KithMoot ${state.versionName} is ready to install.", style = MaterialTheme.typography.titleSmall, modifier = live)
                if (callActive) Text("Finish the call to install.", style = MaterialTheme.typography.bodyMedium)
                Actions(null) { Button({ updates.install() }, Modifier.heightIn(min = 48.dp), enabled = !callActive) { Text("Install") } }
            }
        }
        is State.Installing -> Text("Installing KithMoot ${state.versionName}…", style = MaterialTheme.typography.titleSmall, modifier = live)
        is State.Failed -> {
            Text(state.message, style = MaterialTheme.typography.bodyMedium, modifier = live)
            if (state.retry || later != null) Actions(later, laterLabel = "Dismiss") {
                if (state.retry) Button({ updates.install() }, Modifier.heightIn(min = 48.dp), enabled = !callActive) { Text("Try again") }
            }
        }
        else -> Unit
    }
}

@Composable
internal fun UpdateReleaseNotes(notes: List<String>) {
    if (notes.isEmpty()) return
    Column(Modifier.fillMaxWidth().heightIn(max = 240.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        notes.forEach { note ->
            Row {
                Text("•", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(end = 8.dp))
                Text(note, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun Actions(later: (() -> Unit)?, laterLabel: String = "Later", primary: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
        later?.let { TextButton(it, Modifier.heightIn(min = 48.dp)) { Text(laterLabel) } }
        primary()
    }
}

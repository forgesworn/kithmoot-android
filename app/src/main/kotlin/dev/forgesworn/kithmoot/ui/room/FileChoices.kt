package dev.forgesworn.kithmoot.ui.room

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.forgesworn.kithmoot.session.*
import dev.forgesworn.kithmoot.ui.FileChoice
import dev.forgesworn.kithmoot.ui.FileNotice
import dev.forgesworn.kithmoot.ui.share

/** Settings › Privacy › Where files go, and the same choices from a room: what each option does. */
class FileChoiceActions(
    /** One of the public servers, by its origin. */
    val onPublic: (String) -> Unit = {},
    /** Use this server, and Check again: what it finds comes back in [FileChoice.setup]. */
    val onOwn: (String) -> Unit = {},
    val onNowhere: () -> Unit = {},
    /** The address is being changed, or another choice is being made. */
    val onOwnEdited: () -> Unit = {},
)

/** Everything the composer needs to know and do about files. */
class ComposerFiles(
    val choice: FileChoice = FileChoice(),
    val notice: FileNotice? = null,
    val off: FileDestination.Off? = null,
    /** The person's own server refused what they sent, and the composer is saying so. */
    val refused: Boolean = false,
    val onPick: (Uri) -> Unit = {},
    val onAcceptNotice: () -> Unit = {},
    val onDismissNotice: () -> Unit = {},
    val onDismissOff: () -> Unit = {},
    val actions: FileChoiceActions = FileChoiceActions(),
    /** The room's own storage (S5): where its files go, when it names any. */
    val roomLine: String? = null,
    /** Files waiting for the group's storage. */
    val waiting: List<dev.forgesworn.kithmoot.session.WaitingFile> = emptyList(),
    val onRemoveWaiting: (String) -> Unit = {},
    /** A file is being sealed or uploaded, and this ends it. */
    val uploading: Boolean = false,
    val onCancelUpload: () -> Unit = {},
    val voiceStaged: Boolean = false,
    val discardVoice: () -> Unit = {},
    val voiceNote: @Composable () -> Unit = {},
)

/** Settings text for the page (spec 9.5, with section 16's added sentence). */
const val WHERE_FILES_GO = "Where files go"
const val WHERE_FILES_GO_NOTE = "Hidden location, author and device tags are removed locally before sharing. Files up to 64 MiB can be cleaned; " +
    "unsupported files stay unsent. Your original, visible words and file names are kept. Files are then encrypted on this device. The server you choose sees your IP address, " +
    "when files are uploaded and opened, and how big they are, and decides how long to keep them. Opening a file connects you to the " +
    "server it’s on. Changing this doesn’t move or delete files you’ve already sent."
const val OWN_SERVER_DISCLOSURE = "People who open your files connect to your server. It sees their IP addresses, and its address shows where it runs."

/**
 * Store files I send on: one of the public servers, my own server, or nowhere.
 * Choosing a public server or Nowhere takes effect at once; my own server takes effect
 * on Use this server. Nothing here uploads anything.
 */
@Composable
fun WhereFilesGo(choice: FileChoice, actions: FileChoiceActions, modifier: Modifier = Modifier) {
    val uriHandler = LocalUriHandler.current
    val current = choice.destination
    val publicOrigin = when (current) {
        is FileDestination.Default -> current.origin
        is FileDestination.Server -> publicFileServer(current.origin)?.origin
        is FileDestination.Off -> null
    }
    val publicChosen = publicOrigin != null
    val ownChosen = current is FileDestination.Server && !publicChosen
    val setup = choice.setup
    // A server still waiting for its line is where Settings opens again.
    var own by rememberSaveable(ownChosen) { mutableStateOf(ownChosen || setup.letIn != null || (current is FileDestination.Off && !current.chosen)) }
    var address by rememberSaveable(choice.ownServer) { mutableStateOf(setup.letIn ?: choice.ownServer) }
    // Coming back from giving the line to Wildbloom Node asks again without another press.
    var taken by rememberSaveable(setup.letIn) { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { if (taken && setup.letIn != null && !setup.checking) actions.onOwn(address) }
    val nowhere = !own && current is FileDestination.Off && current.chosen
    val ownSelected = own || (!nowhere && !publicChosen)
    Column(modifier) {
        Text("Store files I send on", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(bottom = 4.dp))
        Column(Modifier.selectableGroup()) {
            PUBLIC_FILE_SERVERS.forEachIndexed { index, server ->
                Option(if (index == 0) "${server.name} (default)" else server.name, server.detail(),
                    !ownSelected && server.origin == publicOrigin) { own = false; actions.onPublic(server.origin) }
            }
            Option("My own server", "A Wildbloom Node or any other Blossom server, by its address.", ownSelected) { own = true; actions.onOwnEdited() }
            if (ownSelected) Column(Modifier.padding(start = 48.dp, end = 8.dp, bottom = 8.dp)) {
                OutlinedTextField(address, { address = it; actions.onOwnEdited() }, label = { Text("Server address") }, singleLine = true,
                    placeholder = { Text("https://files.example") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
                setup.said?.let { Text(it, Modifier.padding(top = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall) }
                if (setup.letIn != null) LetThisDeviceIn(setup, onTaken = { taken = true })
                Button(onClick = { actions.onOwn(address) }, Modifier.padding(top = 8.dp), enabled = !setup.checking) {
                    Text(if (setup.letIn != null) "Check again" else "Use this server")
                }
                Text(OWN_SERVER_DISCLOSURE, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                // No browser to open the page is not a reason to fail.
                TextButton(onClick = { runCatching { uriHandler.openUri(RUN_YOUR_OWN_FILES_URL) } }) { Text("How to run your own file server") }
            }
            Option("Nowhere", "You can still open files other people send.", nowhere) { own = false; actions.onNowhere() }
        }
        Text(WHERE_FILES_GO_NOTE, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
    }
}

/** How to let this device into a Wildbloom Node: the line it takes, and where it goes. The node is on a computer, so the line can be sent there. */
@Composable
private fun LetThisDeviceIn(setup: OwnServerSetup, onTaken: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var copied by rememberSaveable(setup.line) { mutableStateOf(false) }
    Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("If it’s your Wildbloom Node, let this device in:", style = MaterialTheme.typography.titleSmall)
        val line = setup.line
        if (line == null) {
            Text("This device couldn’t save its key, so there is no line to copy. Free some space and check again.", style = MaterialTheme.typography.bodyMedium)
            return@Column
        }
        Text("1. Copy this line, or send it to the computer that runs Wildbloom Node. It lets this device store up to 5 GB for a year.", style = MaterialTheme.typography.bodyMedium)
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { clipboard.setText(AnnotatedString(line)); copied = true; onTaken() }) { Text("Copy line for Wildbloom") }
            OutlinedButton(onClick = { onTaken(); share(context, line, "Send line") }) { Text("Send line") }
        }
        if (copied) Text("Copied.", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall)
        Text(if (setup.renewing) "2. In Wildbloom Node, paste it under Friend grants in place of this device’s old line, which starts with the same letters."
            else "2. In Wildbloom Node, paste it on a line of its own under Friend grants.", style = MaterialTheme.typography.bodyMedium)
        Text("3. Press Save and restart there, then come back here.", style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Option(title: String, detail: String, selected: Boolean, onSelect: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).selectable(selected, role = Role.RadioButton, onClick = onSelect).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick = null, modifier = Modifier.padding(horizontal = 12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * The one-time notice (spec 9.1, with section 16's body): where files go and
 * who runs it, before the first file leaves this device. The button is the
 * person's choice: [action] says what it does, "Upload to {host}" for a picked
 * file and "Send" for a long paste. Why an earlier choice was [retired] is said first.
 */
@Composable
fun FileNoticeDialog(notice: FileNotice, retired: String?, action: String, onAccept: () -> Unit, onChooseAnother: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(fileNoticeTitle(notice.origin), fontWeight = FontWeight.SemiBold) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            retired?.let { Text(it, Modifier.padding(bottom = 8.dp)) }
            Text(fileNoticeBody(notice.origin))
            TextButton(onClick = onChooseAnother, Modifier.padding(top = 4.dp)) { Text("Choose another server") }
        } },
        confirmButton = { Button(onClick = onAccept) { Text(action) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

/** The same choices as Settings › Privacy › Where files go, without leaving the room. */
@Composable
fun WhereFilesGoDialog(choice: FileChoice, actions: FileChoiceActions, onDone: () -> Unit) {
    AlertDialog(onDismissRequest = onDone, title = { Text(WHERE_FILES_GO) },
        text = { WhereFilesGo(choice, actions, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = onDone) { Text("Done") } })
}

/** Why a picked file was held, with the way to change it (spec 9.1 S4 and S5). */
@Composable
fun FilesOffLine(off: FileDestination.Off, onChoose: () -> Unit, onDismiss: () -> Unit) {
    val (line, action) = fileOffLine(off)
    // The buttons have a line of their own: beside them, large text left the words one letter wide.
    Column(Modifier.fillMaxWidth()) {
        Text(line, Modifier.padding(horizontal = 20.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall)
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(Modifier.padding(horizontal = 12.dp)) {
            TextButton(onClick = onChoose) { Text(action) }
            TextButton(onClick = onDismiss) { Text("Dismiss") }
        }
    }
}

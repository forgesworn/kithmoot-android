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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.session.*
import dev.forgesworn.kithmoot.ui.FileChoice
import dev.forgesworn.kithmoot.ui.FileNotice

/** Settings › Privacy › Where files go, and the same choices from a room: what each option does. */
class FileChoiceActions(
    /** One of the public servers, by its origin. */
    val onPublic: (String) -> Unit = {},
    /** Null when the server is saved, else what to say. */
    val onOwn: (String) -> String? = { null },
    val onNowhere: () -> Unit = {},
)

/** Everything the composer needs to know and do about files. */
class ComposerFiles(
    val choice: FileChoice = FileChoice(),
    val notice: FileNotice? = null,
    val off: FileDestination.Off? = null,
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
    var own by rememberSaveable(ownChosen) { mutableStateOf(ownChosen || (current is FileDestination.Off && !current.chosen)) }
    var address by rememberSaveable(choice.ownServer) { mutableStateOf(choice.ownServer) }
    var check by rememberSaveable { mutableStateOf<String?>(null) }
    val nowhere = !own && current is FileDestination.Off && current.chosen
    val ownSelected = own || (!nowhere && !publicChosen)
    Column(modifier) {
        Text("Store files I send on", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(bottom = 4.dp))
        Column(Modifier.selectableGroup()) {
            PUBLIC_FILE_SERVERS.forEachIndexed { index, server ->
                Option(if (index == 0) "${server.name} (default)" else server.name, server.detail(),
                    !ownSelected && server.origin == publicOrigin) { own = false; check = null; actions.onPublic(server.origin) }
            }
            Option("My own server", "A Wildbloom Node or any other Blossom server, by its address.", ownSelected) { own = true; check = null }
            if (ownSelected) Column(Modifier.padding(start = 48.dp, end = 8.dp, bottom = 8.dp)) {
                OutlinedTextField(address, { address = it; check = null }, label = { Text("Server address") }, singleLine = true,
                    placeholder = { Text("https://files.example") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
                check?.let { Text(it, Modifier.padding(top = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall) }
                Button(onClick = {
                    val refused = actions.onOwn(address)
                    check = refused ?: "Files you send go to ${fileHost(runCatching { mediaStorageOrigin(address) }.getOrDefault(address))}."
                }, Modifier.padding(top = 8.dp)) { Text("Use this server") }
                Text(OWN_SERVER_DISCLOSURE, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                // No browser to open the page is not a reason to fail.
                TextButton(onClick = { runCatching { uriHandler.openUri(RUN_YOUR_OWN_FILES_URL) } }) { Text("How to run your own file server") }
            }
            Option("Nowhere", "You can still open files other people send.", nowhere) { own = false; check = null; actions.onNowhere() }
        }
        Text(WHERE_FILES_GO_NOTE, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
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
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(line, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onChoose) { Text(action) }
        TextButton(onClick = onDismiss) { Text("Dismiss") }
    }
}

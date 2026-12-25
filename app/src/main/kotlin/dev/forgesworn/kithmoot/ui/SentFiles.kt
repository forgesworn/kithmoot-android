package dev.forgesworn.kithmoot.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

/**
 * Leaving a room, or removing it from this phone, and asking the servers to
 * delete the files this phone sent there. Removing a room takes away the last
 * place that could ask, so both offer it. What asks is `MediaUploadLedger`,
 * in the background: nothing here waits for a server.
 */
class SentFileActions(
    /** How many files this phone sent in a room and can still ask a server to delete. */
    val count: suspend (roomId: String) -> Int,
    /** Leave the open room and ask for its files to be deleted. */
    val leave: () -> Unit,
    /** Remove a room from this phone and ask for its files to be deleted. */
    val remove: (roomId: String) -> Unit,
)

/** What the box, and the line after it, say. Never "deleted": a server is asked, some minutes later, and may refuse. */
object SentFileWords {
    fun box(files: Int): String = if (files == 1) "Also delete 1 file this phone sent here" else "Also delete $files files this phone sent here"
    fun detail(files: Int): String = "Voice notes, long messages sent as files and board files count too. " +
        (if (files == 1) "KithMoot asks the server that holds it. It stops opening for everyone in the room, but anyone who opened it"
        else "KithMoot asks the server that holds them. They stop opening for everyone in the room, but anyone who opened one") + " may have kept a copy."
    /** [kept]: files left alone because the message that carries them is still waiting on this phone. */
    fun asked(files: Int, kept: Int = 0): String = listOfNotNull(
        when (files) {
            0 -> if (kept == 0) "There were no files left to delete." else null
            1 -> "Asking the server to delete 1 file this phone sent. $LATER"
            else -> "Asking the server to delete $files files this phone sent. $LATER"
        },
        when (kept) {
            0 -> null
            1 -> "1 file was kept, because its message hasn’t been sent yet. Open the room to send it."
            else -> "$kept files were kept, because their messages haven’t been sent yet. Open the room to send them."
        },
    ).joinToString(" ")
    private const val LATER = "It can take a few minutes, and carries on next time if KithMoot is closed."
    const val NOT_LEFT = "The files this phone sent couldn’t be marked for deletion. Open the room and leave it again to retry."
    const val NOT_REMOVED = "The files this phone sent couldn’t be marked for deletion, so the room is still here. Try again."
}

/** A leave or remove dialog's own words, then the box when this phone sent files in [roomId]. */
@Composable
internal fun WithSentFiles(roomId: String?, actions: SentFileActions?, checked: Boolean, onChecked: (Boolean) -> Unit, words: String) {
    var files by remember(roomId) { mutableIntStateOf(0) }
    LaunchedEffect(roomId, actions) {
        files = if (roomId == null || actions == null) 0
            else try { actions.count(roomId) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { 0 }
    }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Text(words)
        if (files > 0) {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp).toggleable(checked, role = Role.Checkbox, onValueChange = onChecked),
                verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked, onCheckedChange = null)
                Text(SentFileWords.box(files), Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
            }
            // Under the label: past the 24 dp box and its 12 dp gap.
            Text(SentFileWords.detail(files), Modifier.padding(start = 36.dp, top = 4.dp), style = MaterialTheme.typography.bodySmall)
        }
    }
}

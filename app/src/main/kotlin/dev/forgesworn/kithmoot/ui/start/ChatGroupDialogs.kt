package dev.forgesworn.kithmoot.ui.start

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.account.ChatGroup
import dev.forgesworn.kithmoot.account.ChatGroupEdit
import dev.forgesworn.kithmoot.account.ChatLayout
import dev.forgesworn.kithmoot.account.chatGroupName
import dev.forgesworn.kithmoot.account.isChatGroupColour
import dev.forgesworn.kithmoot.ui.room.decodeLogoSource
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private fun String?.headerColour() = this?.takeIf(::isChatGroupColour)?.let { Color(android.graphics.Color.parseColor(it)) }

@Composable
internal fun ChatGroupBar(group: ChatGroup, modifier: Modifier = Modifier, count: Int? = null, expanded: Boolean = true, onClick: () -> Unit) {
    val art = remember(group.image) {
        group.image?.let {
            runCatching {
                val bytes = Base64.decode(it.substringAfter(','), Base64.DEFAULT)
                val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
                if (info.outWidth in 1..640 && info.outHeight in 1..224) BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() else null
            }.getOrNull()
        }
    }
    val fill = group.background.headerColour() ?: MaterialTheme.colorScheme.surfaceContainerHigh
    val ink = group.text.headerColour() ?: if (art == null) MaterialTheme.colorScheme.onSurface else Color.White
    Box(modifier.clip(RoundedCornerShape(14.dp)).background(fill).clickable(role = Role.Button, onClick = onClick)
        .semantics {
            if (count != null) {
                heading()
                stateDescription = if (expanded) "Expanded" else "Collapsed"
            }
        }.heightIn(min = 48.dp)) {
        if (art != null) {
            Image(art, null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            Box(Modifier.matchParentSize().background(Brush.horizontalGradient(listOf(Color.Black.copy(alpha = .7f), Color.Black.copy(alpha = .26f)))))
        }
        Row(Modifier.fillMaxWidth().align(Alignment.Center).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(group.name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (count != null) {
                Text(count.toString(), color = ink, style = MaterialTheme.typography.labelMedium)
                Icon(if (expanded) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowRight, null, tint = ink)
            }
        }
    }
}

@Composable
internal fun ChatGroupManager(layout: ChatLayout, onEdit: (ChatGroupEdit) -> Unit, dismiss: () -> Unit) {
    var edit by remember { mutableStateOf<ChatGroup?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<ChatGroup?>(null) }
    if (creating || edit != null) {
        ChatGroupEditor(edit, cancel = { creating = false; edit = null }) { change ->
            onEdit(change)
            creating = false
            edit = null
        }
        return
    }

    AlertDialog(onDismissRequest = dismiss, title = { Text("Chat groups") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(layout.error ?: when {
                layout.waiting -> "Waiting to sync with your account…"
                layout.online -> "Syncs privately through your Nostr account."
                else -> "Saved here. Account sync is paused."
            }, style = MaterialTheme.typography.bodySmall)
            layout.groups.forEachIndexed { index, group ->
                fun move(at: Int) {
                    val ids = layout.groups.map { it.id }.toMutableList()
                    ids.removeAt(index)
                    ids.add(at, group.id)
                    onEdit(ChatGroupEdit.Order(ids))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ChatGroupBar(group, Modifier.weight(1f)) { edit = group }
                    IconButton({ move(index - 1) }, enabled = index > 0) { Icon(Icons.Default.KeyboardArrowUp, "Move ${group.name} up") }
                    IconButton({ move(index + 1) }, enabled = index < layout.groups.lastIndex) { Icon(Icons.Default.KeyboardArrowDown, "Move ${group.name} down") }
                    IconButton({ deleting = group }) { Icon(Icons.Default.Delete, "Delete ${group.name}") }
                }
            }
        }
    }, confirmButton = { Button({ creating = true }, enabled = layout.groups.size < 250) { Text("New group") } },
        dismissButton = { TextButton(dismiss) { Text("Done") } })

    deleting?.let { group ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Delete ${group.name}?") },
            text = { Text("Its chats will appear in the main list.") },
            confirmButton = { TextButton({ onEdit(ChatGroupEdit.Delete(group.id)); deleting = null }) { Text("Delete group") } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } })
    }
}

@Composable
internal fun ChatGroupEditor(group: ChatGroup?, cancel: () -> Unit,
    pair: List<Pair<String, String>> = emptyList(), canCreate: Boolean = true, save: (ChatGroupEdit.Save) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(group?.name.orEmpty()) }
    var background by remember { mutableStateOf(group?.background.orEmpty()) }
    var text by remember { mutableStateOf(group?.text.orEmpty()) }
    var image by remember { mutableStateOf(group?.image) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            loading = true
            error = null
            try {
                val source = decodeLogoSource(context.contentResolver, uri)
                try { image = withContext(Dispatchers.Default) { encodeChatHeader(source) } } finally { source.recycle() }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = "Choose a smaller header image." }
            finally { loading = false }
        }
    }
    val valid = chatGroupName(name).isNotEmpty() && listOf(background, text).all { it.isBlank() || isChatGroupColour(it) }
    AlertDialog(onDismissRequest = cancel, title = { Text(if (group == null) "New chat group" else "Customise chat group") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (pair.isNotEmpty()) Text(pair.joinToString(" · ") { it.second })
            OutlinedTextField(name, { name = it.take(120) }, label = { Text("Group name") }, singleLine = true)
            if (!canCreate) Text("The chat list has reached 250 groups.", color = MaterialTheme.colorScheme.error)
            if (group != null) {
                ChatGroupBar(group.copy(name = chatGroupName(name).ifBlank { "Header preview" }, background = background, text = text, image = image)) {}
                ColourField("Background colour", background) { background = it }
                ColourField("Text colour", text) { text = it }
                TextButton({ background = ""; text = "" }, enabled = background.isNotEmpty() || text.isNotEmpty()) { Text("Use theme colours") }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton({ picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, enabled = !loading) { Text("Header image") }
                    if (image != null) TextButton({ image = null }, enabled = !loading) { Text("Remove image") }
                }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }
    }, confirmButton = {
        Button({ save(ChatGroupEdit.Save(group?.id, name, background.ifBlank { null }, text.ifBlank { null }, image,
            original = group, chats = pair.map { it.first }.toSet())) },
            enabled = valid && !loading && canCreate) {
            Text(if (pair.isNotEmpty()) "Create group" else if (group == null) "Add group" else "Save group")
        }
    }, dismissButton = { TextButton(cancel) { Text("Cancel") } })
}

@Composable
private fun ColourField(label: String, colour: String, onChange: (String) -> Unit) {
    OutlinedTextField(colour, { onChange(it.take(7)) }, label = { Text(label) }, singleLine = true,
        placeholder = { Text("#RRGGBB") }, isError = colour.isNotEmpty() && !isChatGroupColour(colour),
        trailingIcon = {
            colour.headerColour()?.let { tint -> Box(Modifier.size(24.dp).clip(RoundedCornerShape(8.dp)).background(tint)) }
        })
}

private fun encodeChatHeader(source: Bitmap): String {
    val scale = minOf(1f, 640f / source.width, 224f / source.height)
    val bitmap = Bitmap.createScaledBitmap(source, (source.width * scale).roundToInt().coerceAtLeast(1),
        (source.height * scale).roundToInt().coerceAtLeast(1), true)
    try {
        for (quality in listOf(82, 65, 45, 25)) {
            val output = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, quality, output)) continue
            val data = "data:image/webp;base64," + Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
            if (data.length <= 24000) return data
        }
        error("That header image is too large.")
    } finally { if (bitmap !== source) bitmap.recycle() }
}

@Composable
internal fun ChatMoveDialog(title: String, selected: String?, groups: List<ChatGroup>, cancel: () -> Unit,
    createWithChat: (() -> Unit)? = null, move: (String?) -> Unit) {
    var destination by remember { mutableStateOf(selected) }
    val options = listOf(null to "Ungrouped") + groups.map { it.id to it.name }
    AlertDialog(onDismissRequest = cancel, title = { Text("Move to group") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            for ((id, label) in options) {
                val active = id == destination
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .selectable(active, role = Role.RadioButton, onClick = { destination = id }),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    RadioButton(active, onClick = null)
                    Text(label)
                }
            }
            if (createWithChat != null) TextButton(createWithChat, Modifier.heightIn(min = 48.dp)) {
                Text("Create group with another chat…")
            }
        }
    }, confirmButton = {
        Button({ move(destination) }, enabled = options.any { it.first == destination }) { Text("Move chat") }
    }, dismissButton = { TextButton(cancel) { Text("Cancel") } })
}

@Composable
internal fun ChatPairPicker(rooms: List<Pair<String, String>>, cancel: () -> Unit, choose: (String) -> Unit) {
    AlertDialog(onDismissRequest = cancel, title = { Text("Choose another chat") }, text = {
        Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
            for ((id, label) in rooms) {
                TextButton({ choose(id) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(label) }
            }
        }
    }, confirmButton = {}, dismissButton = { TextButton(cancel) { Text("Cancel") } })
}

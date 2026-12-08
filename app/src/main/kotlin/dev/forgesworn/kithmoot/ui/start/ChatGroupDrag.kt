package dev.forgesworn.kithmoot.ui.start

import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private const val GROUP_KEY = "heading-group-"

internal fun chatGroupItemKey(id: String) = GROUP_KEY + id

internal sealed interface ChatDrop {
    val id: String

    data class Group(override val id: String) : ChatDrop
    data class Chat(override val id: String) : ChatDrop
}

internal class ChatGroupDrag {
    val handles = mutableMapOf<String, LayoutCoordinates>()
    var listCoordinates: LayoutCoordinates? = null
    var source by mutableStateOf<String?>(null)
    var position by mutableStateOf(Offset.Zero)
    var target by mutableStateOf<ChatDrop?>(null)
}

private fun hitChatTarget(list: LazyListState, point: Offset, drag: ChatGroupDrag,
    chats: Map<String, String>, groups: Map<String, String>): ChatDrop? {
    val viewport = list.layoutInfo
    if (point.x !in 0f..<viewport.viewportSize.width.toFloat() ||
        point.y !in 0f..<viewport.viewportSize.height.toFloat()) return null
    val y = point.y + viewport.viewportStartOffset
    val key = viewport.visibleItemsInfo.firstOrNull { y >= it.offset && y < it.offset + it.size }?.key as? String
        ?: return null
    val group = key.removePrefix(GROUP_KEY)
    return when {
        group != key && group in groups -> ChatDrop.Group(group)
        key in chats && key != drag.source -> ChatDrop.Chat(key)
        else -> null
    }
}

@Composable
internal fun chatDragModifier(drag: ChatGroupDrag, list: LazyListState,
    chats: Map<String, String>, groups: Map<String, String>, onDrop: (String, ChatDrop) -> Unit): Modifier {
    val currentChats by rememberUpdatedState(chats)
    val currentGroups by rememberUpdatedState(groups)
    val complete by rememberUpdatedState(onDrop)
    val source = drag.source
    val scrollEdge = with(LocalDensity.current) { 56.dp.toPx() }
    LaunchedEffect(drag, source, scrollEdge) {
        if (source == null) return@LaunchedEffect
        while (true) {
            withFrameNanos { }
            val height = list.layoutInfo.viewportSize.height
            val width = list.layoutInfo.viewportSize.width
            val (x, y) = drag.position
            if (x < 0f || x >= width || y < 0f || y >= height) continue
            val edge = minOf(scrollEdge, height / 4f)
            val distance = (y - height + edge).coerceAtLeast(0f) - (edge - y).coerceAtLeast(0f)
            if (distance != 0f) list.scrollBy(distance / 5f)
            drag.target = hitChatTarget(list, drag.position, drag, currentChats, currentGroups)
        }
    }
    return Modifier.onGloballyPositioned { drag.listCoordinates = it }
        .pointerInput(drag) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val coordinates = drag.listCoordinates?.takeIf { it.isAttached } ?: return@awaitEachGesture
                val root = coordinates.localToRoot(down.position)
                val chat = drag.handles.entries.firstOrNull { (id, handle) ->
                    id in currentChats && handle.isAttached && handle.boundsInRoot().contains(root)
                }?.key ?: return@awaitEachGesture
                try {
                    while (true) {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                            ?: break
                        if (change.isConsumed || chat !in currentChats) break
                        if (!change.pressed) {
                            if (drag.source != null) {
                                change.consume()
                                hitChatTarget(list, change.position, drag, currentChats, currentGroups)?.let { complete(chat, it) }
                            }
                            break
                        }
                        if (drag.source == null && (change.position - down.position).getDistance() < viewConfiguration.touchSlop) continue
                        change.consume()
                        drag.source = chat
                        drag.position = change.position
                        drag.target = hitChatTarget(list, change.position, drag, currentChats, currentGroups)
                    }
                } finally {
                    drag.source = null
                    drag.target = null
                }
            }
        }
}

@Composable
internal fun ChatDragLabel(drag: ChatGroupDrag, chats: Map<String, String>, groups: Map<String, String>,
    modifier: Modifier = Modifier) {
    val label = when (val target = drag.target) {
        is ChatDrop.Chat -> chats[target.id]?.let { "Create group with $it" }
        is ChatDrop.Group -> groups[target.id]?.let { "Move to $it" }
        null -> drag.source?.let(chats::get)
    } ?: return
    val coordinates = drag.listCoordinates?.takeIf { it.isAttached } ?: return
    val inset = with(LocalDensity.current) { 12.dp.toPx() }
    val bottomInset = with(LocalDensity.current) { 64.dp.toPx() }
    val origin = coordinates.parentLayoutCoordinates?.localPositionOf(coordinates, Offset.Zero) ?: Offset.Zero
    val y = if (drag.position.y < coordinates.size.height - bottomInset) drag.position.y + inset
        else drag.position.y - bottomInset
    Surface(modifier.absoluteOffset {
        IntOffset((origin.x + inset).roundToInt(), (origin.y + y.coerceAtLeast(0f)).roundToInt())
    }.widthIn(max = 260.dp).clearAndSetSemantics {}, shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary, shadowElevation = 4.dp) {
        Text(label, Modifier.padding(horizontal = 14.dp, vertical = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun chatDropOutline(target: Boolean, source: Boolean = false): Modifier = when {
    target -> Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp))
    source -> Modifier.alpha(.62f)
    else -> Modifier
}

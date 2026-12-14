package dev.forgesworn.kithmoot.ui.room

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.forgesworn.kithmoot.media.MAX_COMPOSED_AREAS
import dev.forgesworn.kithmoot.media.ScreenMask
import dev.forgesworn.kithmoot.media.ScreenRedactionPreview
import dev.forgesworn.kithmoot.media.ScreenShareRedaction
import dev.forgesworn.kithmoot.media.ScreenTile
import dev.forgesworn.kithmoot.media.screenComposition
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ScreenRedactionEditor(
    controller: ScreenShareRedaction,
    onApproved: () -> Boolean,
    onClose: () -> Unit,
) {
    val state by controller.state.collectAsState()
    val currentPreview by controller.preview.collectAsState()
    val preview = currentPreview?.takeIf { it.geometry == state.geometry }
    val context = LocalContext.current
    var requested by remember { mutableStateOf(false) }
    var startControlUnavailable by remember { mutableStateOf(false) }
    val compose = controller.composeAreas
    val maximum = if (compose) MAX_COMPOSED_AREAS else ScreenShareRedaction.MAX_MASKS
    val editGeometry = state.geometry.takeIf { compose }
    var draft by remember(controller, editGeometry) { mutableStateOf(state.masks) }
    var selected by remember(controller, editGeometry) { mutableStateOf(-1) }
    val tiles = if (compose && preview != null) {
        remember(preview, draft) {
            screenComposition(preview.geometry.uprightWidth, preview.geometry.uprightHeight, draft)
        }
    } else emptyList()
    val close = {
        controller.clearPreview()
        onClose()
    }

    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn, usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.padding(12.dp).widthIn(max = 660.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(if (compose) "Combine screen areas" else "Redact your screen share", style = MaterialTheme.typography.titleLarge)
                Text("Your share is covered while you edit.")
                if (startControlUnavailable) {
                    Text("Allow KithMoot to display over other apps so you can start the share from the apps you chose.")
                    TextButton(onClick = {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                        }
                    }) { Text("Open Android settings") }
                }
                if (preview == null) {
                    Text("Take a preview, then open the content you want to share. Return to KithMoot after five seconds.")
                    if (requested) Text("If the preview shows the wrong content, take it again.")
                    Button(onClick = { controller.requestPreview(); requested = true }) { Text("Take preview in 5 seconds") }
                } else {
                    Text(if (compose) "Mark two to four areas to show together. The areas stay in place when apps move. Cover the share before moving your windows."
                        else "Drag to cover an area, or drag an existing area to move it. Use the corner handles to resize. Areas stay in place if the content moves.")
                    RedactionPicture(preview, draft, selected, maximum, compose) { masks, index ->
                        draft = masks
                        selected = index
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            enabled = draft.size < maximum,
                            onClick = {
                                val inset = .04f * draft.size
                                draft = draft + ScreenMask(.18f + inset, .18f + inset, .48f + inset, .38f + inset)
                                selected = draft.lastIndex
                            },
                        ) { Text("Add area") }
                        TextButton(
                            enabled = draft.isNotEmpty(),
                            onClick = {
                                val index = selected.takeIf { it in draft.indices } ?: draft.lastIndex
                                draft = draft.filterIndexed { i, _ -> i != index }
                                selected = draft.lastIndex
                            },
                        ) { Text("Remove area") }
                        TextButton(onClick = { controller.clearPreview(); requested = false }) { Text("Retake preview") }
                    }
                    if (tiles.isNotEmpty()) {
                        Text("What the room will see")
                        CompositionPreview(preview, tiles)
                        Text("Return to your split-screen apps and tap Start area share when both are visible. The room sees a cover until you start.")
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = close) { Text("Keep covered") }
                    Button(
                        enabled = preview != null && (if (compose) tiles.isNotEmpty() else draft.isNotEmpty() && draft.all { it.valid }),
                        onClick = {
                            if (preview != null && controller.approve(preview, draft)) {
                                if (onApproved()) onClose() else startControlUnavailable = true
                            }
                        },
                    ) { Text(if (compose) "Confirm areas" else "Show my share") }
                }
            }
        }
    }
}

@Composable
private fun RedactionPicture(
    preview: ScreenRedactionPreview,
    masks: List<ScreenMask>,
    selected: Int,
    maximum: Int,
    showSelected: Boolean,
    onChange: (List<ScreenMask>, Int) -> Unit,
) {
    val configuration = LocalConfiguration.current
    val (width, height) = fitPicture(
        (configuration.screenWidthDp - 56f).coerceIn(1f, 628f),
        (configuration.screenHeightDp * .47f).coerceAtLeast(1f),
        preview.geometry.aspect,
    )
    val currentMasks = androidx.compose.runtime.rememberUpdatedState(masks)
    val update = androidx.compose.runtime.rememberUpdatedState(onChange)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(Modifier.size(width.dp, height.dp)) {
            val picture = remember(preview) { preview.picture.asImageBitmap() }
            Image(picture, "Private screen preview", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
            Canvas(
                Modifier.fillMaxSize().pointerInput(preview) {
                    var initial = emptyList<ScreenMask>()
                    var origin = Offset.Zero
                    var index = -1
                    var handle = 0
                    var replacement: ScreenMask? = null
                    val targetRadius = 24.dp.toPx()
                    detectDragGestures(
                        onDragStart = { point ->
                            initial = currentMasks.value
                            origin = Offset(point.x / size.width, point.y / size.height).inPicture()
                            index = initial.indexOfLast { mask ->
                                mask.contains(origin) ||
                                    near(point, mask.left, mask.top, size.width, size.height, targetRadius) ||
                                    near(point, mask.right, mask.bottom, size.width, size.height, targetRadius)
                            }
                            handle = 0
                            replacement = null
                            initial.getOrNull(index)?.let { mask ->
                                handle = when {
                                    near(point, mask.left, mask.top, size.width, size.height, targetRadius) -> -1
                                    near(point, mask.right, mask.bottom, size.width, size.height, targetRadius) -> 1
                                    else -> 0
                                }
                                update.value(initial, index)
                            }
                        },
                        onDragEnd = {
                            if (replacement?.valid != true) update.value(initial, index)
                        },
                        onDragCancel = { update.value(initial, index) },
                        onDrag = { change, _ ->
                            change.consume()
                            val point = Offset(change.position.x / size.width, change.position.y / size.height).inPicture()
                            val existing = initial.getOrNull(index)
                            val mask = when {
                                existing == null -> ScreenMask(
                                    minOf(origin.x, point.x), minOf(origin.y, point.y),
                                    maxOf(origin.x, point.x), maxOf(origin.y, point.y),
                                )
                                handle < 0 -> existing.copy(
                                    left = point.x.coerceAtMost(existing.right - MIN_EDGE).coerceAtLeast(0f),
                                    top = point.y.coerceAtMost(existing.bottom - MIN_EDGE).coerceAtLeast(0f),
                                )
                                handle > 0 -> existing.copy(
                                    right = point.x.coerceAtLeast(existing.left + MIN_EDGE).coerceAtMost(1f),
                                    bottom = point.y.coerceAtLeast(existing.top + MIN_EDGE).coerceAtMost(1f),
                                )
                                else -> existing.movedBy(point - origin)
                            }
                            if (existing != null) {
                                replacement = mask
                                update.value(initial.mapIndexed { i, previous -> if (i == index) mask else previous }, index)
                            } else if (initial.size < maximum && mask.valid) {
                                replacement = mask
                                update.value(initial + mask, initial.size)
                            }
                        },
                    )
                },
            ) {
                for ((index, mask) in masks.withIndex()) {
                    val top = Offset(mask.left * size.width, mask.top * size.height)
                    val bottom = Offset(mask.right * size.width, mask.bottom * size.height)
                    val bounds = Size(bottom.x - top.x, bottom.y - top.y)
                    if (!showSelected) drawRect(Color.Black.copy(alpha = .82f), top, bounds)
                    drawRect(Color.White, top, bounds, style = Stroke(width = 2.dp.toPx()))
                    if (index == selected) {
                        drawCircle(Color.White, 5.dp.toPx(), top)
                        drawCircle(Color.White, 5.dp.toPx(), bottom)
                    }
                }
            }
        }
    }
}

@Composable
private fun CompositionPreview(preview: ScreenRedactionPreview, tiles: List<ScreenTile>) {
    val picture = remember(preview) { preview.picture.asImageBitmap() }
    val configuration = LocalConfiguration.current
    val (width, height) = fitPicture(
        (configuration.screenWidthDp - 56f).coerceIn(1f, 628f),
        (configuration.screenHeightDp * .28f).coerceAtLeast(1f),
        preview.geometry.aspect,
    )
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(width.dp, height.dp)) {
            // The ground behind a picture of the screen: fixed, not themed.
            drawRect(Color(0xff131313))
            val scaleX = size.width / picture.width
            val scaleY = size.height / picture.height
            for ((source, destination) in tiles) {
                val left = (destination.left * scaleX).roundToInt()
                val top = (destination.top * scaleY).roundToInt()
                val tileWidth = (destination.right * scaleX).roundToInt() - left
                val tileHeight = (destination.bottom * scaleY).roundToInt() - top
                if (tileWidth <= 0 || tileHeight <= 0) continue
                drawImage(
                    picture,
                    srcOffset = IntOffset(source.left, source.top),
                    srcSize = IntSize(source.width, source.height),
                    dstOffset = IntOffset(left, top),
                    dstSize = IntSize(tileWidth, tileHeight),
                )
            }
        }
    }
}

private const val MIN_EDGE = .015f

private fun Offset.inPicture() = Offset(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))

private fun ScreenMask.contains(point: Offset) = point.x in left..right && point.y in top..bottom

private fun ScreenMask.movedBy(delta: Offset): ScreenMask {
    val dx = delta.x.coerceIn(-left, 1f - right)
    val dy = delta.y.coerceIn(-top, 1f - bottom)
    return ScreenMask(left + dx, top + dy, right + dx, bottom + dy)
}

private fun near(point: Offset, x: Float, y: Float, width: Int, height: Int, radius: Float) =
    (point - Offset(x * width, y * height)).getDistanceSquared() <= radius * radius

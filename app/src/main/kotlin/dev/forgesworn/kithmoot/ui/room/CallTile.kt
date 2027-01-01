package dev.forgesworn.kithmoot.ui.room

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import dev.forgesworn.kithmoot.ui.theme.kithMoot
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.account.npubOf
import dev.forgesworn.kithmoot.account.shortNpub
import dev.forgesworn.kithmoot.media.CallVolume
import dev.forgesworn.kithmoot.media.CallAudioActivity
import kotlinx.coroutines.flow.StateFlow
import dev.forgesworn.kithmoot.session.Roles
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.webrtc.EglBase
import org.webrtc.VideoTrack
import kotlin.math.roundToInt

/**
 * Whether a pane is drawn as a mirror. Only this person's own cameras, and
 * only while the device keeps its mirrored self-view: a phone filming you,
 * seen on the tablet beside it, is a self-view too, or left and right swap.
 * Screens and everybody else's cameras keep their true orientation.
 */
internal fun mirroredPane(isSelf: Boolean, role: String, mirrorSelf: Boolean): Boolean =
    mirrorSelf && isSelf && role == Roles.CAMERA

/** What every box on the call view needs to draw a person, gathered once. */
internal class CallTileContext(
    val videos: Map<String, VideoTrack>,
    val eglBase: EglBase?,
    val profiles: Map<String, PublicProfile>,
    val connectionStates: Map<String, String>,
    val mirrorSelf: Boolean,
    val selfDevice: String,
    val speaking: Set<String>,
    val shareMarks: Map<String, List<LiveMark>>,
    /** Agents this person has let hear them: their tiles say so. */
    val agentsHearing: Set<String> = emptySet(),
    /** People sharing a name with somebody else here: see [sameNamed]. */
    val sameNamed: Set<String> = emptySet(),
    val audioActivity: StateFlow<CallAudioActivity>? = null,
    val showAudio: Boolean = false,
    val roomId: String = "",
    val micOn: Boolean = false,
    val micMuted: Boolean = false,
    val microphoneGate: dev.forgesworn.kithmoot.media.MicrophoneGateSettings? = null,
) {
    fun videoFor(track: TileTrack): VideoTrack? = videos["${track.device}|${track.role}"]
    /** The tile's name, keyed only when somebody else here claims it too;
     *  this person's own tile says "(you)" instead. */
    fun nameOf(tile: ParticipantTile): String {
        val name = ownName(tile, profiles, tile.participant) ?: return NAMELESS
        return if (tile.isSelf) name else keyedName(name, tile.participant, sameNamed)
    }
}

/**
 * One box on the call view: a person's camera, or their shared screen.
 *
 * Every box is drawn by this, whatever its size, so a camera-off tile is the
 * same box as a camera-on one with initials in it, and the speaking cue is
 * the same everywhere.
 *
 * @param large the stage: a bigger avatar, a status line, and the short key
 *   under the name, because names are self-reported.
 * @param overlay drawn over another video, as the floating picture is.
 * @param onTap the box itself was tapped: controls, swap or pin, by caller.
 * @param onTapLabel what [onTap] does, for TalkBack.
 */
/** A pane and the track drawing it. */
private class HeldPicture(val pane: TileTrack, val track: VideoTrack)

/**
 * The picture a tile shows, held through a short gap.
 *
 * Presence arrives on every heartbeat and the track map is rebuilt from it,
 * so a pane or its track can be missing for a beat. Dropping the renderer for
 * that beat released its SurfaceView, and the replacement is black until its
 * first frame: a flash of two or three frames. Keyed to the tile's person, so
 * a tile that now shows somebody else never shows the last person's picture.
 */
@Composable
private fun rememberHeldPicture(item: CallItem, pane: TileTrack?, track: VideoTrack?): HeldPicture? {
    val live = if (pane != null && track != null) HeldPicture(pane, track) else null
    var held by remember(item.participant, item.screen?.device, item.screen?.role) { mutableStateOf(live) }
    LaunchedEffect(item.participant, item.screen?.device, item.screen?.role, live?.pane?.device, live?.pane?.role, live?.track) {
        if (live != null) held = live
        else { delay(PICTURE_GRACE_MS); held = null }
    }
    return live ?: held
}

/** Long enough to cover a missed heartbeat; a picture that has really gone
 *  freezes on its last frame for this long before the tile says so. */
private const val PICTURE_GRACE_MS = 1_500L

@Composable
internal fun CallTile(
    tile: ParticipantTile,
    item: CallItem,
    context: CallTileContext,
    modifier: Modifier = Modifier,
    large: Boolean = false,
    overlay: Boolean = false,
    shape: Shape = RoundedCornerShape(14.dp),
    onTap: (() -> Unit)? = null,
    onTapLabel: String? = null,
    onExpandScreen: (TileTrack) -> Unit = {},
    onSetVolume: (String, Float) -> Unit = { _, _ -> },
    showLabel: Boolean = true,
    /** Offers the zoomable viewer on a shared screen. Not in picture-in-picture. */
    showExpand: Boolean = true,
    /** Keeps the label and buttons clear of the system bars on a full-bleed stage. */
    insets: WindowInsets = WindowInsets(0, 0, 0, 0),
    labelFraction: Float = 1f,
    /** Bounds of a movable preview over the featured tile, in root coordinates. */
    previewBounds: State<Rect?>? = null,
    placeholderPadding: PaddingValues = PaddingValues(0.dp),
    cardSize: DpSize? = null,
    galleryCamera: Boolean = false,
    onCameraAspectChanged: ((Float?) -> Unit)? = null,
    fitCamera: Boolean = false,
    thumbnail: Boolean = false,
) {
    val name = context.nameOf(tile)
    val speaking = tile.participant in context.speaking && !item.isScreen
    val cue = speakingCue(speaking)
    var personOpen by remember { mutableStateOf(false) }
    var labelHeightPx by remember { mutableIntStateOf(0) }
    if (personOpen) PersonDialog(tile, name, context, onSetVolume) { personOpen = false }

    val livePane = item.screen ?: tile.videos.firstOrNull { it.role == Roles.CAMERA && context.videoFor(it) != null }
        ?: tile.videos.firstOrNull { it.role == Roles.CAMERA }
    val held = rememberHeldPicture(item, livePane, livePane?.let(context::videoFor))
    val pane = held?.pane ?: livePane
    val track = held?.track
    val eglBase = context.eglBase
    val hasSurface = track != null && eglBase != null
    val cameraAspect = remember(tile.participant, pane?.device, pane?.role, hasSurface) { mutableFloatStateOf(0f) }
    val aspect = cameraAspect.floatValue
    if (onCameraAspectChanged != null) SideEffect { onCameraAspectChanged(aspect.takeIf { pane != null }) }
    val upright = aspect > 0f && aspect < 1f
    val narrowThumbnail = thumbnail && upright
    val compactCamera = galleryCamera || cardSize != null
    val tileSize = cardSize?.let { size ->
        val (width, height) = when {
            galleryCamera -> frameGalleryCamera(size.width.value, size.height.value, aspect)
            upright -> frameCamera(minOf(size.width, size.height * maxOf(.75f, aspect)).value,
                size.height.value, aspect, compactCamera = true)
            else -> size.width.value to size.height.value
        }
        Modifier.size(width.dp, height.dp)
    } ?: Modifier
    val border = if (cue.solidLabel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    val card = Modifier.background(MaterialTheme.kithMoot.tileBg, shape).border(cue.borderWidth, border, shape)
    var tileBounds by remember { mutableStateOf(IntSize.Zero) }
    // Draw the card and label on the same rectangle as the camera. The portrait
    // thumbnail already uses that rectangle as its size, even during a turn.
    val (horizontalInset, verticalInset) = if (!item.isScreen && !narrowThumbnail && aspect > 0f && tileBounds != IntSize.Zero) {
        val width = tileBounds.width.toFloat()
        val height = tileBounds.height.toFloat()
        val (pictureWidth, pictureHeight) = if (fitCamera) fitPicture(width, height, aspect)
            else frameCamera(width, height, aspect, compactCamera)
        with(LocalDensity.current) {
            ((width - pictureWidth).coerceAtLeast(0f) / 2).toDp() to
                ((height - pictureHeight).coerceAtLeast(0f) / 2).toDp()
        }
    } else 0.dp to 0.dp
    val hasPictureInsets = horizontalInset > 0.dp || verticalInset > 0.dp
    val picturePadding = Modifier.padding(horizontal = horizontalInset, vertical = verticalInset)
    Box(
        modifier.then(tileSize)
            .onSizeChanged { tileBounds = it }
            .then(if (hasPictureInsets) Modifier else card)
            .then(
                if (onTap != null) Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = onTapLabel,
                    onClick = onTap,
                ) else Modifier,
            )
            .semantics { cue.stateDescription?.let { stateDescription = it } },
    ) {
        if (hasPictureInsets) Box(Modifier.matchParentSize().then(picturePadding).then(card))
        var renderedTrack by remember(tile.participant, pane?.device, pane?.role, hasSurface) {
            mutableStateOf<VideoTrack?>(null)
        }
        // Keep the existing picture while the replacement track is starting.
        LaunchedEffect(track, renderedTrack) {
            if (renderedTrack != null && renderedTrack !== track) {
                delay(PICTURE_GRACE_MS)
                // The renderer may have presented the replacement just
                // before this delay ended, before Compose restarts the effect.
                if (renderedTrack !== track) renderedTrack = null
            }
        }
        if (pane != null && track != null && eglBase != null) {
            key(tile.participant, pane.device, pane.role) {
                VideoSurface(
                    track = track,
                    eglBase = eglBase,
                    modifier = Modifier.fillMaxSize(),
                    mirror = mirroredPane(tile.isSelf, pane.role, context.mirrorSelf),
                    isScreenShare = item.isScreen,
                    fitCamera = fitCamera,
                    compactCamera = compactCamera,
                    shape = if (item.isScreen) RectangleShape else shape,
                    // Every call tile can resize between frames. A texture
                    // carries the last complete buffer into the new bounds.
                    useTexture = true,
                    onFirstFrame = { renderedTrack = track },
                    onAspectChanged = if (item.isScreen) null else { ratio -> cameraAspect.floatValue = ratio },
                    // Marks are zero to one in the shared image, so they sit
                    // on the letterboxed picture, not across the whole tile.
                    pictureOverlay = if (item.isScreen) {
                        { ShareMarksOverlay(context.shareMarks[pane.trackId] ?: emptyList(), Modifier.fillMaxSize()) }
                    } else null,
                )
            }
        }
        if (renderedTrack == null) {
            val status = when {
                pane == null -> if (item.isScreen) "Screen share" else "Camera off"
                context.connectionStates[pane.device] in setOf("failed", "closed") -> "Video connection failed"
                else -> "Connecting video…"
            }
            val labelHeight = if (showLabel) with(LocalDensity.current) { labelHeightPx.toDp() } else 0.dp
            val direction = LocalLayoutDirection.current
            Initials(tile, name, context.profiles[tile.participant], large, status.takeIf { large },
                Modifier.windowInsetsPadding(insets).absolutePadding(
                    left = placeholderPadding.calculateLeftPadding(direction),
                    top = placeholderPadding.calculateTopPadding(),
                    right = placeholderPadding.calculateRightPadding(direction),
                    bottom = maxOf(labelHeight, placeholderPadding.calculateBottomPadding()),
                ))
        }
        if (item.isScreen && pane != null) {
            if (showExpand) TextButton(
                onClick = { onExpandScreen(pane) },
                modifier = Modifier.align(Alignment.TopStart).windowInsetsPadding(insets).padding(8.dp)
                    .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(8.dp)),
            ) { Text("Expand screen share") }
        }
        if (showLabel) {
            @Composable
            fun Label(modifier: Modifier) {
                NameLabel(
                    name = when {
                        tile.isSelf && item.isScreen ->
                            if (item.screen?.device == context.selfDevice) "Your screen" else "Your screen (other device)"
                        tile.isSelf && thumbnail -> "You"
                        // "Ada (you)", as the web's tiles say; "You" with no name to give.
                        tile.isSelf -> if (name != NAMELESS) "$name (you)" else "You"
                        item.isScreen -> "$name’s screen"
                        else -> name
                    },
                    // No key on the call (design-calm-shell check 13): it is in the person's sheet.
                    detail = "can hear you".takeIf { tile.participant in context.agentsHearing && !item.isScreen },
                    muted = tile.hasMic && if (context.showAudio && tile.micIsThisDevice && tile.micDevice == context.selfDevice)
                        context.micMuted else tile.micMuted,
                    silenced = tile.isSilencedForYou,
                    solid = cue.solidLabel,
                    speaking = speaking,
                    compact = !large,
                    narrowThumbnail = narrowThumbnail,
                    clickLabel = if (tile.isSelf && context.microphoneGate != null) "My microphone settings" else "Who this is and their volume",
                    onClick = { personOpen = true },
                    modifier = modifier.onSizeChanged { labelHeightPx = it.height }
                        .then(if (context.showAudio && !item.isScreen) Modifier.widthIn(max = 320.dp).fillMaxWidth(labelFraction)
                            else Modifier.widthIn(max = 280.dp))
                        .then(if (narrowThumbnail) Modifier.padding(horizontal = 2.dp, vertical = 4.dp)
                            else Modifier.padding(if (large) 12.dp else 6.dp)),
                    audio = if (context.showAudio && !item.isScreen) {
                        { TileMicrophone(tile, context, inlineMeter = overlay || (compactCamera && upright), compactStatus = narrowThumbnail) }
                    } else null,
                )
            }
            if (previewBounds == null) {
                Label(Modifier.align(Alignment.BottomStart).windowInsetsPadding(insets).then(picturePadding))
            } else {
                var areaOrigin by remember { mutableStateOf<Offset?>(null) }
                val alignment = remember(previewBounds) {
                    Alignment { size, space, direction ->
                        val bottom = Alignment.BottomStart.align(size, space, direction)
                        val preview = previewBounds.value
                        val origin = areaOrigin
                        if (preview == null || origin == null) return@Alignment bottom
                        fun overlapsPreview(position: IntOffset): Boolean {
                            val left = origin.x + position.x
                            val top = origin.y + position.y
                            return preview.overlaps(Rect(left, top, left + size.width, top + size.height))
                        }
                        if (!overlapsPreview(bottom)) return@Alignment bottom
                        val otherSide = Alignment.BottomEnd.align(size, space, direction)
                        if (!overlapsPreview(otherSide)) return@Alignment otherSide
                        // Both lower corners are covered. Use the edge with more room.
                        val roomAbove = preview.top - origin.y
                        val roomBelow = origin.y + space.height - preview.bottom
                        if (roomAbove > roomBelow) Alignment.TopStart.align(size, space, direction)
                        else bottom
                    }
                }
                Box(Modifier.matchParentSize().windowInsetsPadding(insets).then(picturePadding)) {
                    // Read the preview's live bounds during placement so dragging the picture
                    // can move the name without recomposing the video tile on each frame.
                    Box(Modifier.fillMaxSize().onGloballyPositioned { areaOrigin = it.positionInRoot() },
                        contentAlignment = alignment) {
                        Label(Modifier)
                    }
                }
            }
        }
    }
}

/** The person's initials or picture, centred, with an optional status line. */
@Composable
private fun Initials(tile: ParticipantTile, name: String, profile: PublicProfile?, large: Boolean, status: String?, modifier: Modifier) {
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val size: Dp = if (large) minOf(maxWidth, maxHeight) * 0.32f else minOf(maxWidth, maxHeight) * 0.42f
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            ProfileAvatar(tile.participant, name, profile, Modifier.size(size.coerceIn(28.dp, 160.dp)))
            if (status != null) {
                Spacer(Modifier.height(12.dp))
                Text(status, modifier = Modifier.padding(horizontal = 8.dp), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * The name on a box. Tapping it opens who the person is and how loud they
 * are here. See [speakingCue]: solid while they talk, see-through otherwise.
 */
@Composable
private fun NameLabel(
    name: String,
    detail: String?,
    muted: Boolean,
    silenced: Boolean,
    solid: Boolean,
    speaking: Boolean,
    compact: Boolean,
    narrowThumbnail: Boolean,
    clickLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    audio: (@Composable () -> Unit)? = null,
) {
    val background = if (solid) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.55f)
    val content = if (solid) MaterialTheme.colorScheme.onPrimary else Color.White
    Column(
        modifier
            .background(background, RoundedCornerShape(8.dp))
            .clickable(onClickLabel = clickLabel, onClick = onClick)
            .padding(horizontal = if (narrowThumbnail) 2.dp else 8.dp, vertical = 4.dp),
    ) {
        Row(if (audio != null) Modifier.fillMaxWidth() else Modifier, verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            // Measure the status icons first, even on a shared screen where
            // the label wraps its content instead of filling the audio strip.
            Column(Modifier.weight(1f, fill = audio != null)) {
                Text(
                    name,
                    style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.titleSmall,
                    color = content, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (detail != null) Text(detail, style = MaterialTheme.typography.labelSmall, color = content.copy(alpha = 0.85f), maxLines = 1)
            }
            // Keep the name the same width as speakers change. Even the narrowest
            // gallery card has room for one status column. A muted mic and local
            // silence can both apply, and the portrait strip has its own mic cue.
            if (!narrowThumbnail && (muted || silenced)) {
                Column {
                    if (muted) Icon(Icons.Filled.MicOff, "Muted", tint = content, modifier = Modifier.size(16.dp))
                    if (silenced) Icon(Icons.AutoMirrored.Filled.VolumeOff, "Silenced for you", tint = content, modifier = Modifier.size(16.dp))
                }
            } else if (!narrowThumbnail || audio == null) {
                if (speaking) Icon(Icons.AutoMirrored.Filled.VolumeUp, null, tint = content, modifier = Modifier.size(16.dp))
                else if (audio != null) Spacer(Modifier.size(16.dp))
            }
        }
        audio?.invoke()
    }
}

/** Who this is, their key in full, and how loud they are on this device. */
@Composable
private fun PersonDialog(
    tile: ParticipantTile,
    name: String,
    context: CallTileContext,
    onSetVolume: (String, Float) -> Unit,
    onDone: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(if (tile.isSelf) "You" else name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SelectionContainer { Text(npubOf(tile.participant)) }
                Text(micLine(tile), style = MaterialTheme.typography.bodyMedium)
                if (tile.isSelf && tile.deviceCount > 1) {
                    Text("Your ${tile.deviceCount} devices are in. You're one person to everyone else.", style = MaterialTheme.typography.bodyMedium)
                }
                val cardName = tile.cardName
                if (cardName != null && !tile.isSelf) Text(if (cardName.isEmpty()) "You hold their card." else "You hold their card: $cardName", style = MaterialTheme.typography.bodyMedium)
                if (tile.isSelf) context.microphoneGate?.let { settings ->
                    LiveMicrophoneGateControls(settings, context.audioActivity, context.roomId, context.micOn && !context.micMuted)
                }
                if (!tile.isSelf) VolumeRow(tile, name, onSetVolume)
            }
        },
        confirmButton = { TextButton(onDone) { Text("Done") } },
    )
}

@Composable
internal fun AudioStageParticipant(
    tile: ParticipantTile,
    context: CallTileContext,
    onStage: Boolean,
    onSetVolume: (String, Float) -> Unit,
) {
    val name = context.nameOf(tile)
    val speaking = onStage && tile.participant in context.speaking
    val shape = RoundedCornerShape(14.dp)
    var detailsOpen by remember { mutableStateOf(false) }
    if (detailsOpen) PersonDialog(tile, name, context, onSetVolume) { detailsOpen = false }

    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .background(MaterialTheme.colorScheme.surfaceContainer, shape)
            .border(1.dp, if (speaking) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, shape)
            .clickable(onClickLabel = if (tile.isSelf) "My microphone settings" else "Details and volume for $name") { detailsOpen = true }
            .semantics { if (speaking) stateDescription = "Speaking" }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ProfileAvatar(tile.participant, name, context.profiles[tile.participant], Modifier.size(38.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                // The border colour is not the only cue: speaking has a shape too.
                if (speaking) Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(
                    if (tile.isSelf) "You" else name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (onStage) TileMicrophone(tile, context, textColor = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun micLine(tile: ParticipantTile): String = when {
    // A muted microphone is still live - the room can turn it back on
    // without a renegotiation - so it reads differently from "off".
    tile.hasMic && tile.micMuted -> "Microphone muted"
    tile.isSelf && tile.micIsThisDevice -> "Mic on this device"
    tile.isSelf && tile.hasMic -> "Mic on your other device"
    tile.hasMic -> "Mic on"
    else -> "Mic off"
}

/**
 * How loud this one person is, on this device only - never published, never
 * seen by anyone else in the room. A level of zero shows the same "silenced
 * for you" wording the web client uses, so it never reads as if they left.
 */
@Composable
private fun VolumeRow(tile: ParticipantTile, name: String, onSetVolume: (String, Float) -> Unit) {
    val percent = CallVolume.gainToPercent(tile.callVolume)
    Column {
        Text(
            text = if (tile.isSilencedForYou) "Silenced for you" else "Volume for you: $percent%",
            style = MaterialTheme.typography.labelMedium,
            color = if (tile.isSilencedForYou) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = tile.callVolume,
            onValueChange = { onSetVolume(tile.participant, it) },
            valueRange = CallVolume.MIN_GAIN..CallVolume.MAX_GAIN,
            modifier = Modifier.fillMaxWidth()
                .semantics { contentDescription = "Volume for $name, this device only" },
        )
    }
}

internal val CALL_PREVIEW_MARGIN = 12.dp

/**
 * The small picture that can be moved out of the way.
 *
 * Dragged anywhere, it settles in the nearest corner of [area] - which the
 * caller has already kept clear of the controls and the system bars - and
 * this device remembers the corner. TalkBack gets a "move to" action per
 * corner, since dragging is not something everybody can do.
 */
@Composable
internal fun FloatingPicture(
    size: DpSize,
    corner: Corner,
    onMove: (Corner) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (Modifier) -> Unit,
) {
    val currentCorner by rememberUpdatedState(corner)
    val movePicture by rememberUpdatedState(onMove)
    BoxWithConstraints(modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val tileWidth = with(density) { size.width.toPx() }
        val tileHeight = with(density) { size.height.toPx() }
        val margin = with(density) { CALL_PREVIEW_MARGIN.toPx() }
        val areaWidth = constraints.maxWidth.toFloat()
        val areaHeight = constraints.maxHeight.toFloat()
        fun rest(c: Corner) = cornerPosition(c, tileWidth, tileHeight, areaWidth, areaHeight, margin).let { Offset(it.first, it.second) }
        val position = remember { Animatable(rest(corner), Offset.VectorConverter) }
        var dragging by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        // The area changes when the controls come and go, or the phone turns:
        // the picture follows its corner rather than staying where it was.
        LaunchedEffect(corner, areaWidth, areaHeight, tileWidth, tileHeight) {
            if (!dragging) position.animateTo(rest(corner), spring(stiffness = Spring.StiffnessMediumLow))
        }
        val moves = Corner.entries.map { target ->
            CustomAccessibilityAction("Move my picture to the ${target.name.lowercase().replace('_', ' ')}") { movePicture(target); true }
        }
        content(
            Modifier
                .absoluteOffset { IntOffset(position.value.x.roundToInt(), position.value.y.roundToInt()) }
                .size(size.width, size.height)
                .semantics { customActions = moves }
                .pointerInput(areaWidth, areaHeight, tileWidth, tileHeight) {
                    val tracker = VelocityTracker()
                    detectDragGestures(
                        onDragStart = { dragging = true; tracker.resetTracking() },
                        onDragEnd = {
                            val velocity = tracker.calculateVelocity()
                            val here = position.value
                            val target = nearestCorner(here.x, here.y, tileWidth, tileHeight, areaWidth, areaHeight, velocity.x, velocity.y)
                            movePicture(target)
                            dragging = false
                            scope.launch {
                                position.animateTo(rest(target), spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow), Offset(velocity.x, velocity.y))
                            }
                        },
                        onDragCancel = {
                            dragging = false
                            scope.launch { position.animateTo(rest(currentCorner)) }
                        },
                    ) { change, drag ->
                        change.consume()
                        val next = Offset(
                            (position.value.x + drag.x).coerceIn(0f, (areaWidth - tileWidth).coerceAtLeast(0f)),
                            (position.value.y + drag.y).coerceIn(0f, (areaHeight - tileHeight).coerceAtLeast(0f)),
                        )
                        tracker.addPosition(change.uptimeMillis, next)
                        scope.launch { position.snapTo(next) }
                    }
                },
        )
    }
}

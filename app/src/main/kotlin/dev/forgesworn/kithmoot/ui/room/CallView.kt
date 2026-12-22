package dev.forgesworn.kithmoot.ui.room

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.ui.RoomState
import kotlin.math.sqrt
import kotlinx.coroutines.delay
import org.webrtc.EglBase
import org.webrtc.VideoTrack

private const val PREVIEW_CORNER_KEY = "selfTileCorner"

/**
 * Whether anything on the call is a moving picture. The controls only get
 * out of the way of something worth looking at.
 */
internal fun videoShowing(state: RoomState, videos: Map<String, VideoTrack>): Boolean =
    state.tiles.any { tile -> tile.videos.any { videos["${it.device}|${it.role}"] != null } }

/** Who [ActiveSpeaker] has settled on, re-read a few times a second. */
@Composable
internal fun rememberActiveSpeaker(speaking: Set<String>, present: List<String>): String? {
    val tracker = remember { ActiveSpeaker() }
    val latestSpeaking by rememberUpdatedState(speaking)
    val latestPresent by rememberUpdatedState(present)
    var current by remember { mutableStateOf(tracker.update(speaking, present, android.os.SystemClock.elapsedRealtime())) }
    // Driven by changes to who is speaking. The hold is measured in time, so
    // it ticks as well, but only while a challenger is waiting: a quiet call
    // leaves nothing running and nothing to recompose.
    LaunchedEffect(speaking, present) {
        current = tracker.update(latestSpeaking, latestPresent, android.os.SystemClock.elapsedRealtime())
        while (tracker.pending) {
            delay(250)
            current = tracker.update(latestSpeaking, latestPresent, android.os.SystemClock.elapsedRealtime())
        }
    }
    return current?.takeIf { it in present }
}

@Composable
private fun rememberGallerySpeakers(roomId: String, speaking: Set<String>, present: List<String>): List<String> {
    val tracker = remember(roomId) { GallerySpeakerPriority() }
    var priority by remember(tracker) { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(tracker, speaking, present) {
        do {
            val now = android.os.SystemClock.elapsedRealtime()
            priority = tracker.update(speaking, present, now)
            val next = tracker.recheckAt ?: break
            delay((next - now).coerceAtLeast(1L))
        } while (true)
    }
    return priority
}

/**
 * Draws [arrangeCall]'s stage, strip or gallery, with a movable preview in
 * one-to-one calls.
 *
 * @param alone one line over your own picture while nobody else is
 *   here.
 */
@Composable
internal fun CallView(
    state: RoomState,
    videos: Map<String, VideoTrack>,
    eglBase: EglBase?,
    chrome: CallChrome,
    layout: CallLayoutChoice,
    swapped: Boolean,
    onSwap: () -> Unit,
    hideSelf: Boolean,
    onExpandScreen: (SharedScreen) -> Unit,
    onSetVolume: (String, Float) -> Unit,
    alone: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    audioActivity: kotlinx.coroutines.flow.StateFlow<dev.forgesworn.kithmoot.media.CallAudioActivity>? = null,
    voiceRoster: Boolean = true,
    audioStage: Boolean = false,
    microphoneGate: dev.forgesworn.kithmoot.media.MicrophoneGateSettings? = null,
    notices: @Composable () -> Unit = {},
    onOffPageCameras: (Set<String>) -> Unit = {},
) {
    val context = CallTileContext(
        videos = videos,
        eglBase = eglBase,
        profiles = if (state.profilesEnabled) state.profiles else emptyMap(),
        connectionStates = state.mediaConnections,
        mirrorSelf = state.mirrorSelf,
        selfDevice = state.selfDevice,
        speaking = state.speaking,
        shareMarks = state.shareMarks,
        agentsHearing = if (state.agentsMayHear) state.agentParticipants else emptySet(),
        sameNamed = sameNamed(state.tiles, if (state.profilesEnabled) state.profiles else emptyMap()),
        audioActivity = audioActivity, showAudio = true, roomId = state.roomId, micOn = state.micOn, micMuted = state.micMuted,
        microphoneGate = microphoneGate,
    )
    val callerIds = state.currentCall?.participants?.toSet()
    val callers = state.tiles.filter { it.isSelf || (callerIds?.contains(it.participant) ?: true) }
    if (audioStage) {
        val people = callers.filter { !it.isSelf || !hideSelf }
        val (speakers, audience) = people.partition { it.participant in state.meetingSpeakers }
        LazyColumn(
            modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLowest)
                .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal)),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { notices() } }
            for ((onStage, group) in listOf(true to speakers, false to audience)) {
                if (group.isEmpty()) continue
                val label = if (onStage) "Speakers" else "Audience"
                item(key = label) {
                    Text(label, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
                }
                items(group, key = { it.participant }) { tile ->
                    AudioStageParticipant(
                        tile = tile,
                        context = context,
                        onStage = onStage,
                        onSetVolume = onSetVolume,
                    )
                }
            }
        }
        return
    }
    val present = state.tiles.filter { !it.isSelf }.map { it.participant }
    val speaker = rememberActiveSpeaker(state.speaking, present)
    val gallerySpeakers = rememberGallerySpeakers(state.roomId, state.speaking, present)
    val galleryPages = remember(state.roomId) { CallGalleryPages() }
    var galleryPage by rememberSaveable(state.roomId) { mutableStateOf(0) }

    // A strip tile tapped in a large call stays on the stage until tapped
    // again or they leave, whoever is talking.
    var pinned by rememberSaveable(state.roomId, state.onCall) { mutableStateOf<String?>(null) }
    var shareDevice by rememberSaveable(state.roomId, state.onCall) { mutableStateOf<String?>(null) }
    val pin = pinned?.takeIf { it in present }
    val voiceOnly = voiceRoster && state.onCall && callers.size >= 2 &&
        !state.cameraOn && !state.screenOn && state.tiles.none { it.hasVideo }
    val arrangement = if (voiceOnly) CallArrangement(
        CallLayoutMode.GRID,
        grid = callers.filter { !hideSelf || !it.isSelf }.map { CallItem(it.participant) },
    ) else arrangeCall(state.tiles, pin ?: speaker, layout, swapped, hideSelf, state.selfDevice, shareDevice)
    val previewBounds = remember(arrangement.floating?.participant) { mutableStateOf<Rect?>(null) }
    SideEffect { shareDevice = arrangement.stage?.screen?.device }
    val byId = state.tiles.associateBy { it.participant }
    // With the bars showing, the header and the controls already keep the
    // call clear of the system bars; with them gone, the call runs under the
    // status and navigation bars and only its labels and tiles step in.
    val safe = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val insets = if (chrome.visible) safe.only(WindowInsetsSides.Horizontal) else safe
    val none = WindowInsets(0, 0, 0, 0)
    val androidContext = LocalContext.current
    val displayPreferences = remember(androidContext) {
        androidContext.getSharedPreferences("kithmoot.display", android.content.Context.MODE_PRIVATE)
    }
    var previewCorner by remember(displayPreferences) {
        mutableStateOf(Corner.parse(displayPreferences.getString(PREVIEW_CORNER_KEY, null)))
    }

    @Composable
    fun Tile(
        item: CallItem,
        modifier: Modifier,
        large: Boolean = false,
        fullBleed: Boolean = false,
        onTap: (() -> Unit)? = chrome::toggle,
        tapLabel: String? = "Show or hide call controls",
        placeholderPadding: PaddingValues = PaddingValues(0.dp),
        cardSize: DpSize? = null,
        onCameraAspectChanged: ((Float?) -> Unit)? = null,
        fitCamera: Boolean = false,
        thumbnail: Boolean = false,
    ) {
        val tile = byId[item.participant] ?: return
        CallTile(
            tile = tile,
            item = item,
            context = context,
            modifier = modifier,
            large = large,
            shape = if (fullBleed && !fitCamera) RectangleShape else androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
            onTap = onTap,
            onTapLabel = tapLabel,
            onExpandScreen = { track -> onExpandScreen(SharedScreen(tile.participant, track.device)) },
            onSetVolume = onSetVolume,
            insets = if (fullBleed) insets else none,
            labelFraction = if (fullBleed && arrangement.floating != null) 0.5f else 1f,
            previewBounds = previewBounds.takeIf { fullBleed && arrangement.floating != null },
            placeholderPadding = placeholderPadding,
            cardSize = cardSize,
            galleryCamera = arrangement.mode == CallLayoutMode.GRID,
            onCameraAspectChanged = onCameraAspectChanged,
            fitCamera = fitCamera,
            thumbnail = thumbnail,
        )
    }

    BoxWithConstraints(modifier.fillMaxSize().background(Color.Black)) {
        val landscape = maxWidth > maxHeight
        val preferredPreview = if (landscape) DpSize(212.dp, 140.dp) else DpSize(168.dp, 190.dp)
        var previewAspect by remember(arrangement.floating?.participant) { mutableFloatStateOf(0f) }
        var stageAspect by remember(arrangement.stage?.participant) { mutableFloatStateOf(0f) }
        val insetPreview = if (previewAspect > 0f) {
            val widthLimit = minOf(preferredPreview.width, maxWidth * .42f)
            val heightLimit = minOf(if (landscape) 166.dp else 250.dp, maxHeight * .46f)
            val (width, height) = fitPicture(widthLimit.value, heightLimit.value, previewAspect)
            DpSize(width.dp, height.dp)
        } else {
            val scale = minOf(1f, maxWidth * .42f / preferredPreview.width, maxHeight * .46f / preferredPreview.height)
            DpSize(preferredPreview.width * scale, preferredPreview.height * scale)
        }
        val horizontalInsets = insets.only(WindowInsetsSides.Horizontal)
        val direction = LocalLayoutDirection.current
        val density = LocalDensity.current
        val safeWidth = maxWidth - with(density) {
            (horizontalInsets.getLeft(this, direction) + horizontalInsets.getRight(this, direction)).toDp()
        }
        val safeHeight = maxHeight - with(density) { (insets.getTop(this) + insets.getBottom(this)).toDp() }
        val canPair = arrangement.mode == CallLayoutMode.ONE_TO_ONE && arrangement.floating != null &&
            previewAspect > 0f && stageAspect > 0f && stageAspect < 1f
        // Match the two portrait heights when the pair can keep most of the stage.
        val pairHeight = if (canPair && previewAspect < 1f) {
            minOf(safeHeight - CALL_PREVIEW_MARGIN * 2,
                (safeWidth - CALL_PREVIEW_MARGIN * 3) / (stageAspect + previewAspect))
                .takeIf { it > 0.dp && it >= safeHeight * .85f }
        } else null
        val pairVerticalMargin = pairHeight?.let { (safeHeight - it) / 2f }
        // Centre the two pictures when the portrait caller can use the full stage height.
        val spareWidth = safeWidth - (pairHeight ?: maxHeight) * stageAspect
        val pairedPreview = if (pairHeight != null) DpSize(pairHeight * previewAspect, pairHeight)
        else if (canPair && spareWidth >= insetPreview.width + CALL_PREVIEW_MARGIN * 3) {
            val availableWidth = spareWidth - CALL_PREVIEW_MARGIN * 3
            // Use the space beside the portrait caller for a landscape
            // self-view, keeping the caller's picture larger by area.
            val widthLimit = if (previewAspect >= 1f) {
                val widthByArea = maxHeight * sqrt(stageAspect * previewAspect * .8f)
                minOf(availableWidth, maxOf(insetPreview.width, widthByArea))
            } else minOf(preferredPreview.width, availableWidth)
            val heightLimit = if (previewAspect >= 1f) maxHeight * (2f / 3f)
                else minOf(250.dp, maxHeight * .56f)
            val (width, height) = fitPicture(widthLimit.value, heightLimit.value, previewAspect)
            DpSize(width.dp, height.dp)
        }
        else null
        val previewSize = pairedPreview ?: insetPreview
        val previewReserve = previewSize.width + CALL_PREVIEW_MARGIN
        val pairMargin = pairedPreview?.let { (spareWidth - previewReserve) / 2f }
        val previewVerticalMargin = pairVerticalMargin ?: pairedPreview?.takeIf { previewAspect >= 1f }?.let {
            // Keep the saved top or bottom position on its side of centre.
            ((safeHeight - it.height) / 3f).coerceAtLeast(CALL_PREVIEW_MARGIN)
        }
        val previewBottomPadding = 4.dp
        // Keep the avatar and its message in the part of the stage beside the
        // preview in landscape, or above or below it on an upright phone.
        val placeholderPadding = when {
            arrangement.floating == null -> PaddingValues(0.dp)
            landscape && previewCorner.left -> PaddingValues.Absolute(left = previewSize.width + CALL_PREVIEW_MARGIN)
            landscape -> PaddingValues.Absolute(right = previewSize.width + CALL_PREVIEW_MARGIN)
            previewCorner.top -> PaddingValues(top = previewSize.height + CALL_PREVIEW_MARGIN)
            else -> PaddingValues(bottom = previewSize.height + CALL_PREVIEW_MARGIN + previewBottomPadding)
        }
        when (arrangement.mode) {
            CallLayoutMode.ALONE -> Box(Modifier.fillMaxSize()) {
                arrangement.stage?.let { Tile(it, Modifier.fillMaxSize(), large = true, fullBleed = true) }
                // With no tiles there is still somewhere to tap for controls.
                if (arrangement.stage == null) Box(Modifier.fillMaxSize()
                    .pointerInput(chrome) { detectTapGestures { chrome.toggle() } })
            }
            CallLayoutMode.ONE_TO_ONE ->
                arrangement.stage?.let {
                    val stage = if (pairMargin != null) (if (pairVerticalMargin != null) {
                        Modifier.windowInsetsPadding(insets).padding(vertical = pairVerticalMargin)
                    } else Modifier.windowInsetsPadding(horizontalInsets))
                        .absolutePadding(
                            left = if (previewCorner.left) previewReserve else 0.dp,
                            right = if (previewCorner.left) 0.dp else previewReserve,
                        ) else Modifier
                    Tile(it, stage.fillMaxSize(), large = true, fullBleed = true,
                        placeholderPadding = placeholderPadding,
                        onCameraAspectChanged = { stageAspect = it ?: 0f }, fitCamera = pairMargin != null)
                }
            CallLayoutMode.GRID -> Gallery(
                state, arrangement.grid, galleryPages, galleryPage, { galleryPage = it }, gallerySpeakers, onOffPageCameras,
                Modifier.fillMaxSize().windowInsetsPadding(insets).padding(8.dp),
            ) { item, tileModifier, size, onAspectChanged ->
                Tile(item, tileModifier, cardSize = size, onCameraAspectChanged = onAspectChanged)
            }
            CallLayoutMode.SPEAKER, CallLayoutMode.SHARE -> {
                val stage = arrangement.stage
                // In a large call a strip tile is pinned to the stage by a
                // tap; beside a share, a tap is just a tap on the call.
                @Composable
                fun Thumbnail(item: CallItem) {
                    val canPin = arrangement.mode == CallLayoutMode.SPEAKER && item.participant != state.selfParticipant
                    Tile(
                        item, Modifier.testTag("call-thumbnail-${item.participant}"),
                        onTap = if (canPin) ({ pinned = item.participant }) else chrome::toggle,
                        tapLabel = if (canPin) "Show large" else "Show or hide call controls",
                        cardSize = DpSize(STRIP_WIDTH, STRIP_HEIGHT),
                        thumbnail = true,
                    )
                }
                val stageTap: () -> Unit = if (pin != null) ({ pinned = null; chrome.show() }) else chrome::toggle
                val hasStrip = arrangement.strip.isNotEmpty()
                val gap = 8.dp
                Box(Modifier.fillMaxSize().windowInsetsPadding(insets).padding(8.dp)) {
                    // Keep the stage in the same composition slot when the
                    // strip moves, so a turn doesn't release its live surface.
                    stage?.let {
                        Tile(
                            it,
                            Modifier.fillMaxSize().padding(
                                end = if (hasStrip && landscape) STRIP_WIDTH + gap else 0.dp,
                                bottom = if (hasStrip && !landscape) STRIP_HEIGHT + gap else 0.dp,
                            ),
                            large = true,
                            onTap = stageTap,
                        )
                    }
                    if (hasStrip) {
                        val scroll = rememberLazyListState()
                        val shown = scroll.layoutInfo.visibleItemsInfo.map { it.key }.toSet()
                        val hidden = if (shown.isEmpty()) emptySet() else arrangement.strip
                            .map { it.participant }.filterNot { it in shown }.toSet()
                        CameraPage(state, hidden, onOffPageCameras)
                        if (landscape) LazyColumn(
                            Modifier.align(Alignment.CenterEnd).width(STRIP_WIDTH).fillMaxHeight(),
                            state = scroll,
                            verticalArrangement = Arrangement.spacedBy(gap),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            items(arrangement.strip, key = { it.participant }) { Thumbnail(it) }
                        } else LazyRow(
                            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(STRIP_HEIGHT),
                            state = scroll,
                            horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally),
                        ) {
                            items(arrangement.strip, key = { it.participant }) { Thumbnail(it) }
                        }
                    }
                }
            }
        }
        arrangement.floating?.let { item ->
            val tile = byId[item.participant] ?: return@let
            FloatingPicture(
                size = previewSize,
                corner = previewCorner,
                onMove = {
                    previewCorner = it
                    displayPreferences.edit().putString(PREVIEW_CORNER_KEY, it.name).apply()
                },
                modifier = Modifier.windowInsetsPadding(insets)
                    .padding(horizontal = pairMargin?.minus(CALL_PREVIEW_MARGIN) ?: 0.dp)
                    .then(if (previewVerticalMargin != null) Modifier.padding(vertical = previewVerticalMargin - CALL_PREVIEW_MARGIN)
                        else Modifier.padding(bottom = previewBottomPadding)),
            ) { placed ->
                CallTile(
                    tile = tile,
                    item = item,
                    context = context,
                    modifier = placed.onGloballyPositioned { previewBounds.value = it.boundsInRoot() }
                        .testTag("call-floating-picture"),
                    overlay = true,
                    // Only a one-to-one call has two pictures to swap.
                    onTap = if (arrangement.mode == CallLayoutMode.ONE_TO_ONE) onSwap else chrome::toggle,
                    onTapLabel = if (arrangement.mode == CallLayoutMode.ONE_TO_ONE) "Swap pictures" else "Show or hide call controls",
                    onSetVolume = onSetVolume,
                    onCameraAspectChanged = { previewAspect = it ?: 0f },
                )
            }
        }
        Column(
            Modifier.align(Alignment.TopCenter).widthIn(max = 560.dp).fillMaxWidth()
                .windowInsetsPadding(insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            notices()
            if (arrangement.mode == CallLayoutMode.ALONE) alone()
            if (state.cameraOn && state.background.face != dev.forgesworn.kithmoot.media.effects.FacePrivacyMode.OFF) {
                Text(
                    state.facePrivacyStatus.ifBlank {
                        if (state.background.face == dev.forgesworn.kithmoot.media.effects.FacePrivacyMode.AVATAR)
                            "Avatar replaces the whole camera picture." else "Picture covered while face masking starts."
                    },
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.background(Color.Black.copy(alpha = 0.8f), androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
    }
}

/** Notify the engine only after the visible set settles. */
@Composable
private fun CameraPage(state: RoomState, hidden: Set<String>, publish: (Set<String>) -> Unit) {
    val current by rememberUpdatedState(publish)
    val devices = if (state.nativeRecording || state.nativeRecordingPreparing || state.broadcastOutput != null) {
        emptySet()
    } else offPageCameraDevices(state.tiles, hidden)
    DisposableEffect(state.roomId) { onDispose { current(emptySet()) } }
    LaunchedEffect(state.roomId, devices, state.mediaRunning) {
        // Coalesce a swipe or a strip fling into a single preference per pair.
        delay(150)
        current(devices)
    }
}

/** Larger galleries keep pictures readable by showing a bounded set at a time. */
@Composable
private fun Gallery(
    state: RoomState,
    items: List<CallItem>,
    pages: CallGalleryPages,
    selection: Int,
    onSelect: (Int) -> Unit,
    speakers: List<String>,
    onOffPageCameras: (Set<String>) -> Unit,
    modifier: Modifier,
    tile: @Composable (CallItem, Modifier, DpSize, ((Float?) -> Unit)?) -> Unit,
) {
    if (items.isEmpty()) return
    val cameraAspects = if (items.size in 3..MAX_GALLERY_PAGE_SIZE) {
        remember(state.roomId, items.map { it.participant }) { mutableStateMapOf<String, Float?>() }
    } else null
    val pageStyle = MaterialTheme.typography.labelMedium
    val speakerStyle = MaterialTheme.typography.bodySmall
    // Reserve both lines once, so a speaker appearing never resizes the pictures.
    val pagerHeight = with(LocalDensity.current) {
        maxOf(CALL_GALLERY_PAGER_HEIGHT.dp, pageStyle.lineHeight.toDp() + speakerStyle.lineHeight.toDp() + 8.dp)
    }
    BoxWithConstraints(modifier) {
        val grid = callGalleryGrid(maxWidth.value, maxHeight.value, items.size, pagerHeight.value)
        val page = remember(items, grid.capacity, selection, speakers) {
            pages.update(items.map { it.participant }, grid.capacity, selection, speakers)
        }
        SideEffect { if (page.index != selection) onSelect(page.index) }
        val byId = items.associateBy { it.participant }
        CameraPage(state, byId.keys - page.visible.toSet(), onOffPageCameras)
        Column(Modifier.fillMaxSize()) {
            GalleryRows(
                page.visible.mapNotNull(byId::get), grid, cameraAspects.takeIf { page.count == 1 },
                Modifier.weight(1f).fillMaxWidth(),
            ) { item, modifier, size ->
                val onAspectChanged = cameraAspects?.let { aspects ->
                    { ratio: Float? -> aspects[item.participant] = ratio }
                }
                tile(item, modifier, size, onAspectChanged)
            }
            if (page.count > 1) {
                val pagerColors = IconButtonDefaults.iconButtonColors(
                    contentColor = Color.White,
                    disabledContentColor = Color.LightGray.copy(alpha = 0.65f),
                )
                Row(
                    Modifier.fillMaxWidth().height(pagerHeight),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { onSelect(page.index - 1) }, enabled = page.index > 0, colors = pagerColors) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Previous page")
                    }
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Page ${page.index + 1} of ${page.count}", color = Color.White, style = pageStyle, maxLines = 1)
                        SpeakingLine(state, offPage = byId.keys - page.visible)
                    }
                    IconButton(onClick = { onSelect(page.index + 1) }, enabled = page.index + 1 < page.count, colors = pagerColors) {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Next page")
                    }
                }
            }
        }
    }
}

@Composable
private fun GalleryRows(
    items: List<CallItem>,
    grid: CallGalleryGrid,
    cameraAspects: Map<String, Float?>?,
    modifier: Modifier,
    tile: @Composable (CallItem, Modifier, DpSize) -> Unit,
) {
    val cardSize = DpSize(grid.width.dp, grid.height.dp)
    // All tiles share a parent, so moving between rows preserves the live video view.
    Layout(
        modifier = modifier,
        content = {
            for (item in items) key(item.participant) {
                tile(item, Modifier.testTag("gallery-${item.participant}"), cardSize)
            }
        },
    ) { measurables, constraints ->
        val gap = CALL_GALLERY_GAP.dp.roundToPx()
        val columns = grid.columns
        val rowsPerPage = (grid.capacity + columns - 1) / columns
        val cardConstraints = Constraints(
            maxWidth = ((constraints.maxWidth - gap * (columns - 1)) / columns).coerceAtLeast(0),
            maxHeight = ((constraints.maxHeight - gap * (rowsPerPage - 1)) / rowsPerPage).coerceAtLeast(0),
        )
        val fitted = cameraAspects?.let { aspects ->
            fittedGalleryRows(constraints.maxWidth, constraints.maxHeight, gap, FITTED_GALLERY_MIN_CARD_WIDTH.dp.roundToPx(),
                items.map { aspects.getOrDefault(it.participant, 0f) })
        }
        val rows = if (fitted != null) {
            var index = 0
            fitted.map { row ->
                row.widths.map { width -> measurables[index++].measure(Constraints.fixed(width, row.height)) }
            }
        } else {
            measurables.map { it.measure(cardConstraints) }.chunked(columns)
        }
        val rowHeights = fitted?.map { it.height }
            ?: List(rows.size) { minOf(cardSize.height.roundToPx(), cardConstraints.maxHeight) }
        val galleryHeight = rowHeights.sum() + gap * (rows.size - 1).coerceAtLeast(0)
        layout(constraints.maxWidth, constraints.maxHeight) {
            var top = (constraints.maxHeight - galleryHeight) / 2
            for ((index, row) in rows.withIndex()) {
                val rowHeight = rowHeights[index]
                val rowWidth = row.sumOf { it.width } + gap * (row.size - 1)
                var start = (constraints.maxWidth - rowWidth) / 2
                for (card in row) {
                    card.placeRelative(start, top + (rowHeight - card.height) / 2)
                    start += card.width + gap
                }
                top += rowHeight + gap
            }
        }
    }
}

/**
 * What picture-in-picture shows: a shared screen (not the one this device is sending), else whoever
 * is talking, else the one other person. Never yourself unless you are alone,
 * which is the one thing you do not need a window to see.
 */
@Composable
internal fun PipCall(state: RoomState, videos: Map<String, VideoTrack>, eglBase: EglBase?, modifier: Modifier = Modifier) {
    val present = state.tiles.filter { !it.isSelf }.map { it.participant }
    val speaker = rememberActiveSpeaker(state.speaking, present)
    val share = stageableShare(state.tiles, state.selfDevice)
    val item = share ?: (speaker ?: present.firstOrNull() ?: state.self?.participant)?.let { CallItem(it) }
    val tile = item?.let { chosen -> state.tiles.firstOrNull { it.participant == chosen.participant } }
    Box(modifier.fillMaxSize().background(Color.Black)) {
        if (item != null && tile != null) CallTile(
            tile = tile,
            item = item,
            context = CallTileContext(videos, eglBase, if (state.profilesEnabled) state.profiles else emptyMap(), state.mediaConnections,
                state.mirrorSelf, state.selfDevice, state.speaking, state.shareMarks,
                if (state.agentsMayHear) state.agentParticipants else emptySet(),
                sameNamed(state.tiles, if (state.profilesEnabled) state.profiles else emptyMap())),
            modifier = Modifier.fillMaxSize(),
            shape = RectangleShape,
            showLabel = false,
            showExpand = false,
        )
    }
}

private val STRIP_WIDTH = 132.dp
private val STRIP_HEIGHT = 88.dp

package dev.forgesworn.kithmoot.ui.room

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items as listItems
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.ui.RoomState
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

/**
 * The call itself: the arrangement [arrangeCall] chose, drawn edge to edge,
 * with your own picture floating over it.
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
    preferGrid: Boolean,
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
                listItems(group, key = { it.participant }) { tile ->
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
    ) else arrangeCall(state.tiles, pin ?: speaker, preferGrid, swapped, hideSelf, state.selfDevice, shareDevice)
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
    ) {
        val tile = byId[item.participant] ?: return
        CallTile(
            tile = tile,
            item = item,
            context = context,
            modifier = modifier,
            large = large,
            shape = if (fullBleed) RectangleShape else androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
            onTap = onTap,
            onTapLabel = tapLabel,
            onExpandScreen = { track -> onExpandScreen(SharedScreen(tile.participant, track.device)) },
            onSetVolume = onSetVolume,
            insets = if (fullBleed) insets else none,
            labelFraction = if (fullBleed && arrangement.floating != null) 0.5f else 1f,
            placeholderPadding = placeholderPadding,
        )
    }

    BoxWithConstraints(modifier.fillMaxSize().background(Color.Black)) {
        val landscape = maxWidth > maxHeight
        val preferredPreview = if (landscape) DpSize(160.dp, 120.dp) else DpSize(128.dp, 172.dp)
        val previewScale = minOf(1f, maxWidth / (preferredPreview.width * 2f), maxHeight / (preferredPreview.height * 2f))
        val previewSize = DpSize(preferredPreview.width * previewScale, preferredPreview.height * previewScale)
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
                    Tile(it, Modifier.fillMaxSize(), large = true, fullBleed = true,
                        placeholderPadding = placeholderPadding)
                }
            CallLayoutMode.GRID -> EqualGrid(arrangement.grid, landscape, Modifier.fillMaxSize().windowInsetsPadding(insets).padding(6.dp)) { item, tileModifier ->
                Tile(item, tileModifier)
            }
            CallLayoutMode.SPEAKER, CallLayoutMode.SHARE -> {
                val stage = arrangement.stage
                // In a large call a strip tile is pinned to the stage by a
                // tap; beside a share, a tap is just a tap on the call.
                val stripTap: (CallItem) -> (() -> Unit) = { item ->
                    if (arrangement.mode == CallLayoutMode.SPEAKER) ({ pinned = item.participant }) else chrome::toggle
                }
                val stripLabel = if (arrangement.mode == CallLayoutMode.SPEAKER) "Show large" else "Show or hide call controls"
                val stageTap: () -> Unit = if (pin != null) ({ pinned = null; chrome.show() }) else chrome::toggle
                if (landscape) Row(Modifier.fillMaxSize().windowInsetsPadding(insets).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    stage?.let { Tile(it, Modifier.weight(1f).fillMaxHeight(), large = true, onTap = stageTap) }
                    Column(Modifier.width(STRIP_LONG).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        arrangement.strip.forEach { key(it.participant, it.screen?.device, it.screen?.role) { Tile(it, Modifier.size(STRIP_LONG, STRIP_SHORT), onTap = stripTap(it), tapLabel = stripLabel) } }
                    }
                } else Column(Modifier.fillMaxSize().windowInsetsPadding(insets).padding(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    stage?.let { Tile(it, Modifier.weight(1f).fillMaxWidth(), large = true, onTap = stageTap) }
                    if (arrangement.strip.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        arrangement.strip.forEach { key(it.participant, it.screen?.device, it.screen?.role) { Tile(it, Modifier.size(STRIP_SHORT, STRIP_LONG), onTap = stripTap(it), tapLabel = stripLabel) } }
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
                modifier = Modifier.windowInsetsPadding(insets).padding(bottom = previewBottomPadding),
            ) { placed ->
                CallTile(
                    tile = tile,
                    item = item,
                    context = context,
                    modifier = placed,
                    overlay = true,
                    // Only a one-to-one call has two pictures to swap.
                    onTap = if (arrangement.mode == CallLayoutMode.ONE_TO_ONE) onSwap else chrome::toggle,
                    onTapLabel = if (arrangement.mode == CallLayoutMode.ONE_TO_ONE) "Swap pictures" else "Show or hide call controls",
                    onSetVolume = onSetVolume,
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

/** Equal tiles that share the space, or scroll once there are too many to share it. */
@Composable
private fun EqualGrid(
    items: List<CallItem>,
    landscape: Boolean,
    modifier: Modifier,
    tile: @Composable (CallItem, Modifier) -> Unit,
) {
    val (columns, rows) = gridShape(items.size, landscape)
    if (items.size > MAX_SHARED_GRID) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns.coerceAtMost(if (landscape) 4 else 2)),
            modifier = modifier,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(items, key = { it.participant }) { tile(it, Modifier.fillMaxWidth().aspectRatio(if (landscape) 16f / 10f else 3f / 4f)) }
        }
        return
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (row in 0 until rows) {
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (column in 0 until columns) {
                    val index = row * columns + column
                    // Keyed, so a reordered roster moves a tile and its surface
                    // rather than handing the surface to somebody else.
                    if (index < items.size) key(items[index].participant) { tile(items[index], Modifier.weight(1f).fillMaxHeight()) }
                    else Spacer(Modifier.weight(1f))
                }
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

private val STRIP_SHORT = 104.dp
private val STRIP_LONG = 140.dp

/** Past this many equal tiles, they get a fixed shape and scroll. */
private const val MAX_SHARED_GRID = 6

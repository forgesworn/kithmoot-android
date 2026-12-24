package dev.forgesworn.kithmoot.ui.room

import dev.forgesworn.kithmoot.session.Roles

/**
 * How the call view is arranged, decided without Compose so it can be tested.
 *
 * In one-to-one calls the other person fills the screen, with a movable
 * preview of yourself. In group layouts, your picture has its own slot.
 */
enum class CallLayoutMode {
    /** Nobody else here: your own picture and one line saying so. */
    ALONE,
    /** One other person, full screen. */
    ONE_TO_ONE,
    /** Two to three others, equal tiles. Also the grid toggle for larger calls. */
    GRID,
    /** Four or more others: whoever is talking is large, everyone else in a strip. */
    SPEAKER,
    /** Somebody is sharing a screen: the share is large, people in a strip. */
    SHARE,
}

enum class CallLayoutChoice { AUTOMATIC, GALLERY, SPEAKER }

internal fun offPageCameraDevices(tiles: List<ParticipantTile>, hidden: Set<String>): Set<String> =
    tiles.asSequence().filter { it.participant in hidden }.flatMap { it.videos.asSequence() }
        .filter { it.role == Roles.CAMERA }.map { it.device }.toSet()

/** One box on the call view: a person's camera, or one of their shared screens. */
data class CallItem(val participant: String, val screen: TileTrack? = null) {
    val isScreen: Boolean get() = screen != null
}

data class CallArrangement(
    val mode: CallLayoutMode,
    /** What is large. Null in [CallLayoutMode.GRID]. */
    val stage: CallItem? = null,
    /** Equal tiles, in [CallLayoutMode.GRID]. */
    val grid: List<CallItem> = emptyList(),
    /** The row of small equal tiles beside a stage. */
    val strip: List<CallItem> = emptyList(),
    /** The small picture that can be dragged about. Usually you. */
    val floating: CallItem? = null,
)

/** Past this many other people, a large speaker beats a grid of postage stamps. */
const val SPEAKER_LAYOUT_FROM: Int = 4

/**
 * The share that belongs on the stage, if any: every share except the one
 * this device is itself sending (you would be looking at your screen, inside
 * your screen). The rule is per device, as on the web client, so a share from
 * the same person's other device is staged like anyone else's. Other people's
 * shares come first.
 */
fun stageableShare(tiles: List<ParticipantTile>, selfDevice: String, preferredDevice: String? = null): CallItem? {
    val shares = tiles.sortedBy { it.isSelf }.flatMap { tile ->
        tile.videos.filter { it.role == Roles.SCREEN && !(tile.isSelf && it.device == selfDevice) }
            .map { CallItem(tile.participant, it) }
    }
    return shares.firstOrNull { it.screen?.device == preferredDevice } ?: shares.firstOrNull()
}

/**
 * Arranges the call.
 *
 * @param activeSpeaker whoever [ActiveSpeaker] has settled on, if anyone.
 * @param layout the selected layout for groups of at least three.
 * @param swapped in a one-to-one call, your picture is large and theirs small.
 * @param selfDevice this device's own key, so that only the share it is itself
 *   sending is kept off its stage; see [stageableShare].
 * @param hideSelf hides your own picture from the preview, gallery or strip.
 *   You stay on the stage when you have chosen to put yourself there.
 */
fun arrangeCall(
    tiles: List<ParticipantTile>,
    activeSpeaker: String? = null,
    layout: CallLayoutChoice = CallLayoutChoice.AUTOMATIC,
    swapped: Boolean = false,
    hideSelf: Boolean = false,
    selfDevice: String = "",
    preferredShareDevice: String? = null,
): CallArrangement {
    val self = tiles.firstOrNull { it.isSelf }
    val others = tiles.filter { !it.isSelf }
    val selfItem = self?.let { CallItem(it.participant) }
    val visibleSelf = selfItem.takeIf { !hideSelf }

    val share = stageableShare(tiles, selfDevice, preferredShareDevice)
    if (share != null) {
        val people = others.sortedBy { it.participant != activeSpeaker }.map { CallItem(it.participant) } + listOfNotNull(visibleSelf)
        return CallArrangement(CallLayoutMode.SHARE, stage = share, strip = people)
    }

    return when {
        others.isEmpty() -> CallArrangement(CallLayoutMode.ALONE, stage = selfItem)
        others.size == 1 -> {
            val other = CallItem(others.single().participant)
            if (swapped && selfItem != null) CallArrangement(CallLayoutMode.ONE_TO_ONE, stage = selfItem, floating = other)
            else CallArrangement(CallLayoutMode.ONE_TO_ONE, stage = other, floating = visibleSelf)
        }
        layout == CallLayoutChoice.GALLERY ||
            (layout == CallLayoutChoice.AUTOMATIC && others.size < SPEAKER_LAYOUT_FROM) ->
            CallArrangement(CallLayoutMode.GRID, grid = listOfNotNull(visibleSelf) + others.map { CallItem(it.participant) })
        else -> {
            val lead = others.firstOrNull { it.participant == activeSpeaker } ?: others.first()
            CallArrangement(
                CallLayoutMode.SPEAKER,
                stage = CallItem(lead.participant),
                strip = others.filter { it !== lead }.map { CallItem(it.participant) } + listOfNotNull(visibleSelf),
            )
        }
    }
}

/** The gallery keeps its tile slots until the caller opens the first page.
 * Then sustained talkers can replace lower-priority first-page tiles. */
internal class CallGalleryPages {
    private val order = mutableListOf<String>()
    private var previous: Page? = null

    data class Page(val index: Int, val count: Int, val visible: List<String>)

    fun update(ids: List<String>, capacity: Int, selection: Int, speakers: List<String>): Page {
        val present = ids.toSet()
        order.retainAll(present)
        order.addAll(present - order.toSet())
        val count = ((order.size + capacity - 1) / capacity).coerceAtLeast(1)
        // On a later page, preserve a visible tile when the gallery is resized
        // or somebody leaves. An explicit page selection takes precedence.
        val anchor = previous?.takeIf { it.index == selection && selection > 0 }
            ?.visible?.firstOrNull { it in present }
        val page = if (anchor == null) selection.coerceIn(0, count - 1) else order.indexOf(anchor) / capacity
        if (page == 0 && count > 1) {
            val priority = speakers.asSequence().filter { it in present }.distinct().take(capacity).toSet()
            var slot = capacity - 1
            for (id in priority) {
                val from = order.indexOf(id)
                if (from < capacity) continue
                while (order[slot] in priority) slot--
                order[from] = order[slot]
                order[slot--] = id
            }
        }
        return Page(page, count, order.drop(page * capacity).take(capacity)).also { previous = it }
    }
}

private const val SPEAKER_HOLD_MS = 1_500L

/** Who earns space on the first gallery page. A continuous turn outranks
 * past turns after the same hold used by the featured speaker. */
internal class GallerySpeakerPriority(private val holdMs: Long = SPEAKER_HOLD_MS) {
    private data class Turn(val since: Long, var sustained: Boolean = false)

    private val turns = mutableMapOf<String, Turn>()
    private var recent = emptyList<String>()

    var recheckAt: Long? = null
        private set

    fun update(speaking: Set<String>, present: List<String>, now: Long): List<String> {
        val participants = present.toSet()
        val audible = speaking.intersect(participants)
        turns.keys.retainAll(audible)
        recheckAt = null
        val promoted = linkedSetOf<String>()
        for (id in audible) {
            val turn = turns.getOrPut(id) { Turn(now) }
            if (turn.sustained) continue
            val deadline = turn.since + holdMs
            if (now >= deadline) {
                turn.sustained = true
                promoted.add(id)
            } else {
                recheckAt = minOf(recheckAt ?: deadline, deadline)
            }
        }
        recent = promoted.toList() + recent.filter { it !in promoted && it in participants }
        val (active, resting) = recent.partition { turns[it]?.sustained == true }
        return active + resting
    }
}

internal const val CALL_GALLERY_GAP = 8
internal const val CALL_GALLERY_PAGER_HEIGHT = 48
internal const val FITTED_GALLERY_MIN_CARD_WIDTH = 88
internal const val MAX_GALLERY_PAGE_SIZE = 9

internal data class CallGalleryGrid(val capacity: Int, val columns: Int, val width: Float, val height: Float)

internal data class FittedGalleryRow(val widths: List<Int>, val height: Int)

/** Fit decoded camera shapes in up to three rows without changing their order.
 * A camera-off placeholder (null) gets a card suited to the stage. Zero means
 * the camera is still starting, so wait for its shape before fitting the row.
 * Prefer the tallest shortest row, then give any remaining height to the
 * other row, within its available width and without a lone tile dominating. */
internal fun fittedGalleryRows(
    width: Int, height: Int, gap: Int, minCardWidth: Int, aspects: List<Float?>,
): List<FittedGalleryRow>? {
    val cameras = aspects.filterNotNull()
    if (aspects.size !in 3..MAX_GALLERY_PAGE_SIZE || cameras.any { !it.isFinite() || it <= 0f }) return null
    if (cameras.size < 2 || cameras.none { it < 1f }) return null
    val placeholderAspect = if (width < height) .8f else 1f
    var bestRows = emptyList<List<Float>>()
    var rowLimits = emptyList<Int>()
    var commonHeight = 0
    fun consider(rows: List<List<Float>>) {
        val limits = rows.map { row ->
            ((width - gap * (row.size - 1)) / row.sumOf { it.toDouble() }).toInt()
        }
        val candidate = minOf((height - gap * (rows.size - 1)) / rows.size, limits.min())
        if (candidate <= commonHeight || rows.any { row -> row.any { (candidate * it.toDouble()).toInt() < minCardWidth } }) return
        bestRows = rows
        rowLimits = limits
        commonHeight = candidate
    }
    fun fitRows(ratios: List<Float>) {
        consider(listOf(ratios))
        for (split in ratios.lastIndex downTo 1) {
            val first = ratios.subList(0, split)
            consider(listOf(first, ratios.subList(split, ratios.size)))
            if (ratios.size <= 4) continue
            for (next in ratios.lastIndex downTo split + 1) {
                consider(listOf(first, ratios.subList(split, next), ratios.subList(next, ratios.size)))
            }
        }
    }
    fitRows(aspects.map { it ?: placeholderAspect })
    // A wide camera can make the portrait beside it too narrow on a phone.
    // Use a centred crop to keep both cards readable and within the frame.
    if (bestRows.isEmpty() && cameras.any { it >= 1f }) {
        fitRows(aspects.map { aspect ->
            when {
                aspect == null -> placeholderAspect
                aspect < 1f -> maxOf(aspect, minOf(5f / 8f, aspect / .9f))
                else -> minOf(aspect, maxOf(1.5f, aspect * .8f))
            }
        })
    }
    if (bestRows.isEmpty()) return null

    var remaining = height - gap * (bestRows.size - 1) - commonHeight * bestRows.size
    val largerRowLimit = (commonHeight * 1.6f).toInt()
    return bestRows.mapIndexed { index, row ->
        val extra = minOf(remaining, minOf(rowLimits[index], largerRowLimit) - commonHeight)
        remaining -= extra
        val rowHeight = commonHeight + extra
        FittedGalleryRow(row.map { (rowHeight * it.toDouble()).toInt() }, rowHeight)
    }
}

/** Fit equal, named tiles in the view. A partial final page uses the same
 *  dimensions as the full page, with its shorter rows centred. */
internal fun callGalleryGrid(
    width: Float, height: Float, count: Int, pagerHeight: Float = CALL_GALLERY_PAGER_HEIGHT.toFloat(),
): CallGalleryGrid {
    val landscape = width > height
    val aspect = if (landscape) 1.5f else .8f
    val floor = if (landscape) 128f else maxOf(118f, width * .39f)
    val maxColumns = if (landscape) 4 else 2
    val gap = CALL_GALLERY_GAP

    fun fit(availableHeight: Float, tiles: Int): CallGalleryGrid =
        (1..minOf(maxColumns, tiles)).map { columns ->
            val rows = (tiles + columns - 1) / columns
            val byWidth = (width - (columns - 1) * gap) / columns
            val byHeight = (availableHeight - (rows - 1) * gap) / rows * aspect
            val tileWidth = minOf(byWidth, byHeight).coerceAtLeast(0f)
            CallGalleryGrid(tiles, columns, tileWidth, tileWidth / aspect)
        }.maxBy { it.width }

    val whole = fit(height, count.coerceIn(1, MAX_GALLERY_PAGE_SIZE))
    if (count <= MAX_GALLERY_PAGE_SIZE && (whole.width >= floor || count == 1)) return whole
    val pageHeight = (height - pagerHeight).coerceAtLeast(0f)
    return (minOf(MAX_GALLERY_PAGE_SIZE, count - 1) downTo 2).asSequence()
        .map { fit(pageHeight, it) }
        .firstOrNull { it.width >= floor }
        ?: fit(pageHeight, 1)
}

/**
 * Who is on the stage of a large call, with some reluctance to change.
 *
 * A stage that follows every "mm" and cough is worse than one that never
 * moves. The rule: somebody new takes the stage once they have spoken for
 * [holdMs] without a break, while whoever holds it is quiet. Crosstalk
 * leaves it where it is. A person who leaves hands it on at once.
 */
class ActiveSpeaker(private val holdMs: Long = SPEAKER_HOLD_MS) {
    var current: String? = null
        private set
    private var candidate: String? = null

    /** Somebody is working towards the stage: only then does the answer
     *  change with time alone, and only then does a caller need to tick. */
    val pending: Boolean get() = candidate != null
    private var candidateSince = 0L

    fun update(speaking: Set<String>, present: List<String>, now: Long): String? {
        if (present.isEmpty()) {
            current = null
            candidate = null
            return null
        }
        val holder = current
        if (holder == null || holder !in present) {
            current = present.firstOrNull { it in speaking } ?: present.first()
            candidate = null
            return current
        }
        val challenger = candidate?.takeIf { it in speaking && it in present && it != holder }
            ?: present.firstOrNull { it != holder && it in speaking }
        if (challenger == null) {
            candidate = null
            return holder
        }
        if (challenger != candidate) {
            candidate = challenger
            candidateSince = now
        }
        if (holder !in speaking && now - candidateSince >= holdMs) {
            current = challenger
            candidate = null
        }
        return current
    }
}

/**
 * Whether the controls and the top bar may fade away on their own.
 *
 * Only while there is a picture to look at: on an audio-only call there is
 * nothing to make room for, and a hidden mute button is a hazard. Never while
 * a sheet or dialog has the window, and never for somebody using an
 * accessibility service, who may not be able to find a control that is not
 * there.
 */
fun controlsMayAutoHide(videoShowing: Boolean, windowFocused: Boolean, accessibilityOn: Boolean): Boolean =
    videoShowing && windowFocused && !accessibilityOn

/** How long the controls stay after the last touch. */
const val CONTROLS_HIDE_AFTER_MS: Long = 4_000

/** The corners the floating picture settles into, in absolute (not RTL-mirrored) terms. */
enum class Corner(val top: Boolean, val left: Boolean) {
    TOP_LEFT(true, true),
    TOP_RIGHT(true, false),
    BOTTOM_LEFT(false, true),
    BOTTOM_RIGHT(false, false),
    ;

    companion object {
        val DEFAULT = BOTTOM_RIGHT
        fun parse(name: String?): Corner = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}

/**
 * Where a dragged picture comes to rest.
 *
 * The drop point is carried on by the fling for a fifth of a second, so a
 * flick towards a corner lands there even if the finger lifted short of the
 * middle line. All values are pixels within the area the picture may occupy.
 */
fun nearestCorner(
    x: Float,
    y: Float,
    tileWidth: Float,
    tileHeight: Float,
    areaWidth: Float,
    areaHeight: Float,
    velocityX: Float = 0f,
    velocityY: Float = 0f,
): Corner {
    val centreX = x + tileWidth / 2 + velocityX * FLING_PROJECTION_S
    val centreY = y + tileHeight / 2 + velocityY * FLING_PROJECTION_S
    val left = centreX < areaWidth / 2
    val top = centreY < areaHeight / 2
    return Corner.entries.first { it.left == left && it.top == top }
}

/** The top-left position of the picture resting in [corner], [margin] in from the edges. */
fun cornerPosition(
    corner: Corner,
    tileWidth: Float,
    tileHeight: Float,
    areaWidth: Float,
    areaHeight: Float,
    margin: Float,
): Pair<Float, Float> {
    val x = if (corner.left) margin else areaWidth - tileWidth - margin
    val y = if (corner.top) margin else areaHeight - tileHeight - margin
    // A window too small for the tile and its margins pins it to the start
    // rather than pushing it off the top or left edge.
    return x.coerceAtLeast(0f) to y.coerceAtLeast(0f)
}

private const val FLING_PROJECTION_S = 0.2f

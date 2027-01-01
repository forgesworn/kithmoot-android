package dev.forgesworn.kithmoot.ui.room

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Done
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Schedule
import dev.forgesworn.kithmoot.mls.PrivateGroupTransfer
import dev.forgesworn.kithmoot.ui.DeliveryWords
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import dev.forgesworn.kithmoot.ui.theme.kithMoot
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextOverflow
import dev.forgesworn.kithmoot.session.PendingChat
import dev.forgesworn.kithmoot.session.PendingChatState
import dev.forgesworn.kithmoot.account.shortNpub
import dev.forgesworn.kithmoot.account.npubOf
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.protocol.Lane
import dev.forgesworn.kithmoot.session.QuietTransport
import dev.forgesworn.kithmoot.session.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun ChatAttachment.isVoiceNote() = name in setOf("Voice note.m4a", "Voice note.webm", "Voice note.ogg") &&
    dev.forgesworn.kithmoot.session.recordingPlaybackMime(type)?.startsWith("audio/") == true

/** [copy] is set when Copy text on a long paste opened the document to copy all of it. */
internal data class ExpandedAttachment(val message: MessageRef, val index: Int, val attachment: ChatAttachment, val copy: CopyOnOpen? = null)

internal fun expandedAttachmentMessage(selection: ExpandedAttachment, conversation: Conversation): ResolvedMessage? =
    conversation.byKey[selection.message.key]?.takeIf { resolved ->
        !resolved.retracted && resolved.shown.attachments.getOrNull(selection.index) == selection.attachment
    }

/** Text to put in the composer once, such as a card's title from the board's Discuss in chat: added after
 *  whatever is already typed, never in place of it, and [taken] is told when it has been. */
class ChatPrefill(val text: String?, val taken: () -> Unit)

/** Provided around [ChatPane] rather than passed to it: its parameter list is long enough already. */
val LocalChatPrefill = androidx.compose.runtime.compositionLocalOf<ChatPrefill?> { null }

data class ComposerRecordings(
    val drafts: List<dev.forgesworn.kithmoot.media.recording.RecordingShareDraft> = emptyList(),
    val handoffs: Map<String, dev.forgesworn.kithmoot.cadence.RecordingNodeHandoffState> = emptyMap(),
    val onRetryWithdrawal: (String) -> Unit = {},
    val onRemove: (String) -> Unit = {},
    val onSend: (String) -> Unit = {},
    val storageChoice: dev.forgesworn.kithmoot.media.recording.RecordingStorageChoice? = null,
    val onPrepareStorage: (String, String) -> Unit = { _, _ -> },
    val onUpload: (String, String, Boolean) -> Unit = { _, _, _ -> },
    val uploadRunning: Boolean = false,
    val onCancelUpload: () -> Unit = {},
    val scheduleBusy: Boolean = false,
)

data class ComposerDelivery(
    /** Messages kept on this phone and not yet in the log: shown after the last message, as the sender's own. */
    val pending: List<PendingChat> = emptyList(),
    /** Automatic retries have stopped: a kept message waits for Retry. */
    val retriesStopped: Boolean = false,
    /** A Retry pressed during a running attempt is waiting to run: its button says so. */
    val retryWaiting: Boolean = false,
    /** The room has moved to its node and this device has not followed yet: kept messages wait for it. */
    val heldForMove: Boolean = false,
    /** The end of a room that self-destructs: a kept message that cannot leave before it says so. */
    val destructEndsAt: Long? = null,
    val onRetry: () -> Unit = {},
    /** Puts the message's text back in the composer through the callback, dropping the kept message. */
    val onEdit: (String, (String) -> Unit) -> Unit = { _, _ -> },
    val onDelete: (String) -> Unit = {},
    val onRemove: (String) -> Unit = {},
    /** The tick on each of this device's own messages, by message id; no entry means no tick. */
    val ticks: Map<String, TickState> = emptyMap(),
    /** Two ticks on each of this person's own messages somebody's device confirmed, by message id. Supersede [ticks]. */
    val confirmed: Map<String, dev.forgesworn.kithmoot.session.DeliveredTick> = emptyMap(),
    /** The room has a fixed member list; otherwise it is a link room, whose details sheet says so. */
    val membersFixed: Boolean = false,
    /** The one other person the room has named in "Sent · no confirmation from Ann yet"; null for none or several. */
    val soleOtherPerson: String? = null,
    /** Retry on a message the relays took and did not keep, by message id. */
    val onRetryNotKept: (String) -> Unit = {},
)

/** Text for the current visit survives switching panes and never enters saved instance state. */
internal class ChatVisitState {
    val draft = mutableStateOf(TextFieldValue(""))
    val reply = mutableStateOf<MessageRef?>(null)
    val query = mutableStateOf("")
}

internal val LocalChatVisit = androidx.compose.runtime.staticCompositionLocalOf<ChatVisitState?> { null }

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun ChatPane(
    messages: List<ChatMessage>,
    selfParticipant: String,
    onSend: (String, () -> Unit) -> Unit,
    modifier: Modifier = Modifier,
    onReact: (ChatMessage, String) -> Unit = { _, _ -> },
    /** Sends the text as a reply to a message, as received, then calls back once it is kept; null offers no Reply. */
    onReply: ((String, ChatMessage, () -> Unit) -> Unit)? = null,
    /** Publishes an edit replacing this person's own message; null offers no Edit. */
    onEditMessage: ((ChatMessage, String, () -> Unit) -> Unit)? = null,
    /** Publishes a cooperative retraction for this person's own message; null offers no Retract. */
    onRetractMessage: ((ChatMessage) -> Unit)? = null,
    onOpenPrivateConversation: (ChatMessage) -> Unit = {},
    /** The name of a room this phone has saved, by room id: for the sender's own invitation card. */
    savedRoomName: (String) -> String? = { null },
    memberPackAvailable: () -> Boolean = { false },
    unlockMemberPacks: suspend () -> Boolean = { false },
    attachments: List<ChatAttachment> = emptyList(),
    recordings: ComposerRecordings = ComposerRecordings(),
    artwork: List<ChatArtwork> = emptyList(),
    onAddArtwork: (ChatArtwork) -> Unit = {},
    allowShortcutMedia: Boolean = true,
    onRemoveArtwork: (Int) -> Unit = {},
    mediaBusy: Boolean = false,
    /** Where files go, the one-time notice and the uploads-off line (kithmoot #527). */
    files: ComposerFiles = ComposerFiles(),
    /** Reads a file on the room's own storage with a signed token; null for any other file (S5b). */
    fetchGroupAttachment: (suspend (ChatAttachment) -> ByteArray?)? = null,
    /** Reads a received file held on the room's own storage; null when the room names none. */
    groupFileSource: GroupFileSource? = null,
    onRemoveAttachment: (String) -> Unit = {},
    privateConversationPeers: List<String> = emptyList(),
    onMessagePrivately: (String) -> Unit = {},
    /** People here who may be invited to another room, and how: see [dev.forgesworn.kithmoot.ui.RoomViewModel.openRoomInvite]. */
    roomInvitePeers: List<String> = emptyList(),
    onInviteToRoom: (String) -> Unit = {},
    profilesEnabled: Boolean = false,
    profiles: Map<String, PublicProfile> = emptyMap(),
    onProfilesEnabled: (Boolean) -> Unit = {},
    /** The lane the next message will take; null when the room cannot say. */
    lane: Lane? = null,
    /** A Tor-only (anonymous) room: said beside the lane, which stays public. */
    torOnly: Boolean = false,
    /** A room on a KithMoot node: its messages go to the node, not public relays. */
    nodeRoom: Boolean = false,
    internetAllowed: Boolean = true,
    voicePlaybackAllowed: Boolean = true,
    /** Relays the room has reached; with none, an empty chat is not yet known to be empty. */
    relaysUp: Int = 1,
    /** Honest per-relay catch-up state; null when the caller does not monitor relays. */
    catchUp: dev.forgesworn.kithmoot.relay.HistoryCatchUpView? = null,
    /** Targeted retry for unfinished relays only; leaves working relays untouched. */
    onRetryCatchUp: (() -> Unit)? = null,
    /** A nearby room reaches its members over Bluetooth and has no relays to wait for. */
    nearby: Boolean = false,
    /** A quiet room, and whether this device may post in it. See session/QuietTransport.kt. */
    quiet: Boolean = false,
    quietCanSend: Boolean = true,
    /** False while a room key transition is incomplete or terminal. */
    canSend: Boolean = true,
    sending: Boolean = false,
    /** Pre-decision lookalike context for a 1:1 DM with a new key before our first sent message. */
    dmLookalikeContext: dev.forgesworn.kithmoot.ui.PreDecisionContext? = null,
    /** Pre-decision identity context for ParticipantDetails inspection. */
    participantIdentityContext: ((participant: String, name: String?, nip05: String?) -> dev.forgesworn.kithmoot.ui.PreDecisionContext)? = null,
    onMarkIdentityChecked: ((pubkey: String, name: String, nip05: String?) -> Unit)? = null,
    onForgetIdentityCheck: ((pubkey: String) -> Unit)? = null,
    /** The send has waited a few seconds on the signer to renew this device's access to the room. */
    waitingForSigner: Boolean = false,
    delivery: ComposerDelivery = ComposerDelivery(),
    sendError: String? = null,
    onMessageDiagnostics: ((String?) -> Unit)? = null,
    showTitle: Boolean = true,
    searchOpen: Boolean = false,
    onCloseSearch: () -> Unit = {},
    onReadingChanged: (Boolean) -> Unit = {},
    /** Bumped when a notification for this room is tapped: back to the latest message. */
    latestRequest: Int = 0,
    /** Lines nobody typed, such as who renamed the room, shown in time order. */
    notes: List<dev.forgesworn.kithmoot.ui.RoomNote> = emptyList(),
    /** Participants who say they are agents: their name carries an outlined "Agent" label. */
    agentParticipants: Set<String> = emptySet(),
    /** Present room participants, used for local pre-Send agent attachment guidance (G9). */
    participants: List<Participant> = emptyList(),
    /** Active room disappearing-message timer in seconds (0 = off). */
    disappearingSeconds: Long = 0L,
    targetMessage: dev.forgesworn.kithmoot.session.MessageRef? = null,
    targetRequest: Int = 0,
    onClearTarget: () -> Unit = {},
    composerDraft: ChatComposerDraft? = null,
    history: dev.forgesworn.kithmoot.storage.SavedConversation? = null,
    historyOnly: Boolean = false,
    onPosition: (MessageRef) -> Unit = {},
    bothy: dev.forgesworn.kithmoot.ui.Nip77ViewState? = null,
    onCompareHistory: () -> Unit = {},
    onFetchHistory: () -> Unit = {},
    onPoll: ((ChatPoll, () -> Unit) -> Unit)? = null,
    isParticipantBlocked: (String) -> Boolean = { false },
    channel: String? = null,
) {
    var expandedImage by remember { mutableStateOf<ExpandedAttachment?>(null) }
    var voice by remember { mutableStateOf<ExpandedAttachment?>(null) }
    val constrainedTransport = isConstrainedChatTransport(
        anonymous = torOnly,
        internet = internetAllowed,
        quiet = quiet,
        nearby = nearby,
    )
    var expandedLongMessages by remember(selfParticipant) { mutableStateOf(emptySet<String>()) }

    val visit = LocalChatVisit.current ?: remember(selfParticipant) { ChatVisitState() }
    var creatingPoll by remember(visit) { mutableStateOf(false) }
    var visitDraft by visit.draft
    fun currentDraft() = composerDraft?.value ?: visitDraft
    var privateCodeWarning by remember(visit) { mutableStateOf(false) }
    fun replaceDraft(next: TextFieldValue) {
        privateCodeWarning = PrivateGroupTransfer.inRoomText(next.text)
        if (privateCodeWarning) return
        if (composerDraft == null) visitDraft = next else composerDraft.edit(next)
    }
    val draft = currentDraft()
    val prefill = LocalChatPrefill.current
    LaunchedEffect(prefill?.text) {
        val text = prefill?.text ?: return@LaunchedEffect
        val current = currentDraft()
        val joined = if (current.text.isBlank()) text else current.text.trimEnd() + " " + text
        replaceDraft(TextFieldValue(joined, androidx.compose.ui.text.TextRange(joined.length)))
        prefill.taken()
    }
    var deletePendingId by remember { mutableStateOf<String?>(null) }
    var removePendingId by remember { mutableStateOf<String?>(null) }
    var editPendingId by remember { mutableStateOf<String?>(null) }
    var query by visit.query
    var emojiOpen by remember { mutableStateOf(false) }
    var artworkSearchOpen by remember { mutableStateOf(false) }
    var artworkStartTab by remember { mutableStateOf(ArtworkTab.EMOJI) }
    var emojiSkinTone by rememberSaveable { mutableIntStateOf(0) }
    var mediaOpen by remember { mutableStateOf(false) }
    var privacyOpen by remember { mutableStateOf(false) }
    var localSearchOpen by rememberSaveable { mutableStateOf(false) }
    var moreReactionTarget by remember { mutableStateOf<ChatMessage?>(null) }
    var profileTarget by remember { mutableStateOf<ChatMessage?>(null) }
    var reactionTarget by remember { mutableStateOf<ChatMessage?>(null) }
    var editingKey by remember { mutableStateOf<MessageRef?>(null) }
    var retractConfirmTarget by remember { mutableStateOf<ChatMessage?>(null) }
    // The own message whose two ticks were opened, by id.
    var deliveredTarget by remember { mutableStateOf<String?>(null) }
    // The message the next send answers, by its key in the conversation.
    var visitReply by visit.reply
    fun currentReply() = if (composerDraft != null) composerDraft.reply else visitReply
    val replyKey = currentReply()?.key
    fun answer(target: MessageRef?) {
        if (target != null) editingKey = null
        if (composerDraft != null) composerDraft.answer(target) else visitReply = target
    }
    fun startEditing(target: ResolvedMessage) {
        answer(null)
        editingKey = refOf(target.original)
        val existing = target.shown.body
        replaceDraft(TextFieldValue(existing, TextRange(existing.length)))
    }
    fun cancelEditing() {
        editingKey = null
    }
    var replyFocusRequest by remember { mutableIntStateOf(0) }
    val inputFocus = rememberChatInputFocus(replyFocusRequest)
    // A followed quote: where to go, and the message marked for a moment once there.
    var jumpTo by remember { mutableStateOf<MessageRef?>(null) }
    var jumpRequest by remember { mutableIntStateOf(0) }
    var jumpMarked by remember { mutableStateOf<String?>(null) }
    val searching = searchOpen || localSearchOpen
    LaunchedEffect(searching) { if (!searching) query = "" }
    val listState = rememberLazyListState()
    val readingCallback by rememberUpdatedState(onReadingChanged)
    LaunchedEffect(listState, searching) {
        snapshotFlow { !searching && !listState.canScrollForward }.collect { readingCallback(it) }
    }
    DisposableEffect(Unit) { onDispose { readingCallback(false) } }
    var lastMessageId by rememberSaveable { mutableStateOf<String?>(null) }
    // The log as a person reads it: the latest edit's words on each message,
    // a retracted one shown as such, and every message in time order, a reply
    // among them with a quote of the message it answers. See Messages.kt and
    // docs/messages.md in the reference implementation.
    val all = remember(history?.messages, messages) {
        if (history == null) messages else (messages + history.messages).distinctBy(::refOf)
    }
    val resolved = remember(all) { resolveConversation(all) }
    val playing = voice?.takeIf { internetAllowed && voicePlaybackAllowed && expandedImage == null &&
        expandedAttachmentMessage(it, resolved) != null }
    if (voice != null && playing == null) LaunchedEffect(voice) { voice = null }
    val polls = remember(all, selfParticipant) { chatPollResults(all, selfParticipant) }
    val mayPostPoll = !historyOnly && canSend && (!quiet || quietCanSend)
    if (creatingPoll && onPoll != null) {
        CreateChatPollDialog(mayPostPoll, sending, sendError, onDismiss = { creatingPoll = false },
            onPost = { poll -> onPoll(poll) { creatingPoll = false } })
    }
    val reactionIndex = remember(messages) { reactionUpdatesByTarget(messages) }
    // A reply's target that has gone (retracted, or another conversation) is let go.
    val replyTarget = replyKey?.let { resolved.byKey[it] }?.takeIf { !it.retracted }
    val editingTarget = editingKey?.let { resolved.byKey[it.key] }?.takeIf { canEditMessage(it, selfParticipant, canSend, historyOnly) }
    LaunchedEffect(replyKey, resolved) { if (replyKey?.let { resolved.byKey[it]?.retracted } == true) answer(null) }
    LaunchedEffect(editingKey, resolved) { if (editingKey != null && editingTarget == null) cancelEditing() }
    val privateInvitations = remember(messages, selfParticipant) {
        messages.asReversed().filter { message ->
            val invite = message.invite
            invite != null && (message.participant == selfParticipant || invite.to == selfParticipant)
        }.distinctBy { it.invite!!.room }.take(5).reversed()
    }
    /** [participant]'s name as this chat knows it: their profile's, else the one they last gave here. */
    fun nameIn(participant: String): String? = profiles[participant]?.name?.takeIf { it.isNotBlank() }
        ?: messages.lastOrNull { it.participant == participant && !it.name.isNullOrBlank() }?.name
    /** Who wrote the message a quote names: "You", the name it was sent under, else the one this chat knows. */
    fun quoteWho(quote: ReplyQuote): String {
        if (quote.ref.participant.equals(selfParticipant, ignoreCase = true)) return "You"
        val sentAs = when (quote) {
            is ReplyQuote.Ready -> quote.target.original.name
            is ReplyQuote.Deleted -> quote.target.original.name
            is ReplyQuote.Missing -> null
        }
        return sentAs?.takeIf { it.isNotBlank() } ?: nameIn(quote.ref.participant) ?: NAMELESS
    }
    var allSaved by remember { mutableStateOf(false) }
    val allRows = remember(resolved) { resolved.byKey.values.sortedWith(compareBy(compareMessages) { it.original }) }
    val initialRead = remember { history?.read }
    val rows = remember(allRows, allSaved, initialRead, targetMessage) {
        if (history == null || allSaved || targetMessage != null) allRows else {
            val marker = initialRead?.let { ref -> allRows.indexOfFirst { refOf(it.original) == ref } } ?: -1
            allRows.drop(minOf(if (marker >= 0) marker else allRows.size, (allRows.size - 500).coerceAtLeast(0)))
        }
    }
    val conversation = remember(rows) { rows.map { it.shown } }
    // Who confirmed one of this person's messages, by the name the room shows them by.
    val deliveredNameOf: (String) -> String = remember(messages, profiles) {
        val named = HashMap<String, String>()
        for (m in messages) m.name?.takeIf { it.isNotBlank() }?.let { named[m.participant] = it }
        val nameOf: (String) -> String = { p -> named[p] ?: profiles[p]?.name ?: dev.forgesworn.kithmoot.account.shortNpub(p) }
        nameOf
    }
    // The one message that carries a line of words under it: this person's newest that can carry ticks.
    val newestOwnId = remember(rows, selfParticipant) {
        rows.lastOrNull { !it.retracted && it.shown.participant == selfParticipant && isTickMessage(it.shown) }?.original?.id
    }
    val visible = remember(rows, query, profiles) {
        rows.filter { r ->
            val message = r.shown
            when {
                r.retracted -> query.isBlank()
                query.isBlank() -> true
                else -> (listOf(message.body, message.name.orEmpty(), message.participant, profiles[message.participant]?.name.orEmpty()) + message.attachments.mapNotNull { it.name })
                    .any { it.contains(query.trim(), ignoreCase = true) }
            }
        }
    }
    val visibleRefs = remember(visible) {
        visible.map { dev.forgesworn.kithmoot.session.refOf(it.original) }
    }
    // A kept message leaves the end of the chat once the log itself shows it, not on a relay's say-so.
    val shownPending = remember(messages, delivery.pending) {
        delivery.pending.filter { kept -> messages.none { it.id == kept.id || it.id == kept.messageId } }
    }
    val lastIndex = visible.lastIndex + shownPending.size
    // A note follows the last message sent no later than it; notes from
    // before the first message lead. Hidden while searching, which looks for
    // what people said.
    val shownNotes = if (query.isBlank()) notes.sortedWith(compareBy({ it.sentAt }, { it.id })) else emptyList()
    val notesAfter = mutableMapOf<Int, MutableList<dev.forgesworn.kithmoot.ui.RoomNote>>()
    val leadingNotes = mutableListOf<dev.forgesworn.kithmoot.ui.RoomNote>()
    for (note in shownNotes) {
        val after = visible.indexOfLast { it.shown.sentAt <= note.sentAt }
        if (after < 0) leadingNotes += note else notesAfter.getOrPut(after) { mutableListOf() } += note
    }
    fun noteText(note: dev.forgesworn.kithmoot.ui.RoomNote): String {
        val who = if (note.participant == selfParticipant) "You" else
            messages.lastOrNull { it.participant == note.participant && it.name != null }?.name
                ?: profiles[note.participant]?.name ?: NAMELESS
        return "$who renamed the room to “${note.name}”"
    }
    @Composable fun NoteLine(note: dev.forgesworn.kithmoot.ui.RoomNote) {
        Text(noteText(note), Modifier.fillMaxWidth().padding(vertical = 4.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    // Opening a conversation shows its latest message, and keeps showing it
    // while history loads in around it and new messages arrive, until the
    // person scrolls up to read. History arrives in batches from several
    // relays, and the list keeps whatever was on screen in place as each
    // lands, so scrolling once at the first message used to leave a long
    // conversation open somewhere near its start.
    var following by rememberSaveable { mutableStateOf(true) }
    var anchorEstablished by remember { mutableStateOf(false) }
    var targetWaited by remember(targetMessage, targetRequest) { mutableStateOf(false) }
    var targetLocated by remember(targetMessage, targetRequest) { mutableStateOf(false) }
    LaunchedEffect(targetMessage, targetRequest) {
        if (targetMessage != null) { query = ""; following = false; kotlinx.coroutines.delay(10_000); targetWaited = true }
    }
    LaunchedEffect(targetMessage, targetRequest, visibleRefs) {
        if (targetMessage != null && !targetLocated) {
            val index = visible.indexOfFirst { dev.forgesworn.kithmoot.session.refOf(it.original) == targetMessage }
            if (index >= 0) {
                following = false
                listState.scrollToItem(index)
                targetLocated = true
                anchorEstablished = true
            }
        }
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
            if (!scrolling && anchorEstablished) following = !listState.canScrollForward
        }
    }
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val chatClipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    // Following a quote: the original about a third of the way down, smoothly
    // unless animations are off, marked for two seconds. The latest button
    // then shows the way back.
    LaunchedEffect(jumpTo, jumpRequest) {
        val ref = jumpTo ?: return@LaunchedEffect
        val index = visible.indexOfFirst { refOf(it.original) == ref }
        if (index >= 0) {
            following = false
            val offset = -(listState.layoutInfo.viewportSize.height / 3)
            val still = android.provider.Settings.Global.getFloat(context.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
            if (still) listState.scrollToItem(index, offset) else listState.animateScrollToItem(index, offset)
            anchorEstablished = true
            jumpMarked = ref.key
            kotlinx.coroutines.delay(2_000)
            if (jumpMarked == ref.key) jumpMarked = null
        }
        jumpTo = null
    }
    var restored by remember { mutableStateOf(false) }
    LaunchedEffect(visible.size, shownPending.size, conversation.lastOrNull()?.id, query) {
        if (!restored && visible.isNotEmpty() && query.isBlank() && targetMessage == null) {
            restored = true
            val index = initialRead?.let { ref -> visibleRefs.indexOf(ref) } ?: -1
            if (index >= 0 && index < visible.lastIndex) {
                following = false
                listState.scrollToItem(index)
                anchorEstablished = true
            }
        }
        val latest = conversation.lastOrNull()
        if (targetMessage == null && query.isBlank() && latest != null && visible.isNotEmpty()) {
            if (latest.id != lastMessageId && latest.participant == selfParticipant && lastMessageId != null) following = true
            if (following) listState.scrollToItem(lastIndex)
            lastMessageId = latest.id
        } else if (targetMessage == null && query.isBlank() && shownPending.isNotEmpty() && following) listState.scrollToItem(lastIndex)
        if (targetMessage == null && query.isBlank() && (visible.isNotEmpty() || shownPending.isNotEmpty())) anchorEstablished = true
    }
    val markPosition by rememberUpdatedState(onPosition)
    LaunchedEffect(listState, visibleRefs, searching, restored) {
        if (history != null && !searching && restored) {
            snapshotFlow {
                val layout = listState.layoutInfo.visibleItemsInfo
                val index = if (listState.canScrollForward) layout.firstOrNull()?.index else layout.lastOrNull()?.index
                index?.let { visibleRefs.getOrNull(it.coerceAtMost(visibleRefs.lastIndex)) }
            }.collectLatest { ref ->
                if (ref != null) { kotlinx.coroutines.delay(200); markPosition(ref) }
            }
        }
    }
    LaunchedEffect(latestRequest) {
        if (latestRequest > 0 && query.isBlank()) {
            following = true
            if (visible.isNotEmpty() || shownPending.isNotEmpty()) {
                listState.scrollToItem(lastIndex)
                anchorEstablished = true
            }
        }
    }
    var choosingFiles by rememberSaveable { mutableStateOf(false) }
    fun send() {
        val editing = editingTarget
        val hasStagedMedia = attachments.isNotEmpty() || files.voiceStaged || artwork.isNotEmpty()
        if (editing != null && onEditMessage != null) {
            if (!canSubmitComposer(canSend, sending, mediaBusy, privateCodeWarning, editing = true, replyReady = true, draftText = currentDraft().text, hasStagedMedia = false)) return
            val submitted = currentDraft().text
            if (submitted.isBlank()) return
            if (privateCodeWarning || PrivateGroupTransfer.inRoomText(submitted)) {
                privateCodeWarning = true
                return
            }
            if (isUnchangedChatEdit(submitted, editing.shown.body)) {
                cancelEditing()
                replaceDraft(TextFieldValue(""))
                return
            }
            val editRef = refOf(editing.original)
            onEditMessage(editing.original, submitted) {
                if (editingKey == editRef && currentDraft().text == submitted) {
                    cancelEditing()
                    replaceDraft(TextFieldValue(""))
                }
            }
            return
        }
        if (canSubmitComposer(canSend, sending, mediaBusy, privateCodeWarning, editing = false, replyReady = replyKey == null || replyTarget != null, draftText = draft.text, hasStagedMedia = hasStagedMedia)) {
            val submitted = currentDraft().text
            if (privateCodeWarning || PrivateGroupTransfer.inRoomText(submitted)) {
                privateCodeWarning = true
                return
            }
            val answering = replyTarget
            val answeringKey = replyKey
            val clear = {
                if (currentDraft().text == submitted && currentReply()?.key == answeringKey) {
                    replaceDraft(TextFieldValue(""))
                    answer(null)
                }
            }
            if (answering != null && onReply != null) onReply(submitted, answering.original, clear)
            else if (replyKey == null) onSend(submitted, clear)
        }
    }
    // The one-time notice, for a picked image or a long paste waiting at Send; hidden while the choices are open over it.
    files.notice?.takeIf { !choosingFiles }?.let { notice ->
        FileNoticeDialog(notice, files.choice.retired,
            action = if (notice.file != null) "Upload to ${dev.forgesworn.kithmoot.session.fileHost(notice.origin)}" else "Send",
            onAccept = { files.onAcceptNotice(); if (notice.file == null) send() },
            onChooseAnother = { choosingFiles = true }, onDismiss = files.onDismissNotice)
    }
    if (choosingFiles) WhereFilesGoDialog(files.choice, files.actions, onDone = { choosingFiles = false })
    BoxWithConstraints(modifier.fillMaxWidth().imePadding()) {
    val compactArtworkSearch = emojiOpen && artworkSearchOpen && maxHeight < 300.dp
    val trayHeight = if (compactArtworkSearch) maxHeight else (maxHeight * 0.48f).coerceIn(160.dp, 320.dp)
    Column(Modifier.fillMaxSize()) {
        var sawDegradedCatchUp by remember(selfParticipant) { mutableStateOf(false) }
        var catchUpDismissed by remember(selfParticipant) { mutableStateOf(false) }
        LaunchedEffect(catchUp?.status) {
            when (catchUp?.status) {
                dev.forgesworn.kithmoot.relay.HistoryCatchUpStatus.OFFLINE,
                dev.forgesworn.kithmoot.relay.HistoryCatchUpStatus.PARTIALLY_SYNCHRONISED -> {
                    sawDegradedCatchUp = true
                    catchUpDismissed = false
                }
                else -> Unit
            }
        }
        val showCatchUpBanner = !historyOnly && !nearby && catchUp != null && (
            catchUp.status != dev.forgesworn.kithmoot.relay.HistoryCatchUpStatus.UP_TO_DATE ||
                (sawDegradedCatchUp && !catchUpDismissed)
        )
        if (showCatchUpBanner && catchUp != null) {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                shape = RoundedCornerShape(12.dp),
                tonalElevation = 1.dp,
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(catchUp.label, style = MaterialTheme.typography.labelLarge)
                        if (catchUp.detail.isNotBlank()) {
                            Text(catchUp.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (catchUp.relayDetail.isNotBlank()) {
                        var showDetails by remember(selfParticipant, catchUp.unfinishedRelays) { mutableStateOf(false) }
                        TextButton(onClick = { showDetails = true }) { Text("Details") }
                        if (showDetails) AlertDialog(
                            onDismissRequest = { showDetails = false },
                            title = { Text("Relay details") },
                            text = { Text(catchUp.relayDetail, Modifier.verticalScroll(rememberScrollState())) },
                            confirmButton = { TextButton(onClick = { showDetails = false }) { Text("Close") } },
                        )
                    }
                    if (catchUp.canRetry && onRetryCatchUp != null) {
                        TextButton(onClick = onRetryCatchUp) { Text("Retry") }
                    }
                    if (catchUp.status == dev.forgesworn.kithmoot.relay.HistoryCatchUpStatus.UP_TO_DATE) {
                        TextButton(onClick = { catchUpDismissed = true }) { Text("Dismiss") }
                    }
                }
            }
        }
        if (history != null && (historyOnly || relaysUp == 0)) Text(
            "Saved on this device · " + (history.checkedAt?.let { "last relay sync check " + messageTime(it) }
                ?: history.updatedAt?.let { "updated " + messageTime(it) + " · full sync unconfirmed" } ?: "sync unconfirmed"),
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall)
        if (targetMessage != null) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (targetLocated) "Message opened from workspace" else if (targetWaited)
                "The message is not in the history loaded here." else "Loading the originating message…",
                modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            TextButton(onClearTarget) { Text("Done") }
        }
        if (privateInvitations.isNotEmpty() && !compactArtworkSearch) {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                privateInvitations.forEach { message ->
                    val invite = message.invite ?: return@forEach
                    val sentByMe = message.participant == selfParticipant
                    // Names only, never a key (design-calm-shell C7): the
                    // sender's own, else their profile's, else Somebody.
                    val card = dev.forgesworn.kithmoot.ui.inviteCard(message.body, sentByMe,
                        sender = message.name?.takeIf { it.isNotBlank() } ?: nameIn(message.participant),
                        recipient = nameIn(invite.to), room = if (sentByMe) savedRoomName(invite.room) else null,
                        time = messageTime(message.sentAt))
                    OutlinedCard(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                                Text(card.title, style = MaterialTheme.typography.titleSmall)
                                Text(card.detail, style = MaterialTheme.typography.bodySmall)
                            }
                            Button(onClick = { onOpenPrivateConversation(message) }, Modifier.heightIn(min = 48.dp)) { Text(card.action) }
                        }
                    }
                }
            }
        }
        if (showTitle && !compactArtworkSearch) Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Chat", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            IconButton(onClick = { localSearchOpen = !localSearchOpen }) { Icon(Icons.Filled.Search, "Search messages") }
        }
        if (!historyOnly && !compactArtworkSearch && !LocalBoardChatShown.current) Row(Modifier.fillMaxWidth().clickable(onClick = { privacyOpen = true }).padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Lock, null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(6.dp))
            Text(if (!internetAllowed) "Nearby Bluetooth · delivery unconfirmed" else privacyLine(lane, torOnly, quiet, nodeRoom),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { contentDescription = "Message privacy. " + (privacyMeaning(lane, torOnly, nodeRoom) ?: "Transport unknown.") })
        }
        if (quiet && !quietCanSend) Text(QuietTransport.CANNOT_SEND, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
        if (searching && !compactArtworkSearch) {
            OutlinedTextField(query, { query = it.take(200) }, Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                label = { Text("Search messages or people") }, singleLine = true,
                trailingIcon = {
                    if (query.isNotEmpty()) TextButton(onClick = { query = "" }) { Text("Clear") }
                    else IconButton(onClick = { localSearchOpen = false; onCloseSearch() }) { Icon(Icons.Filled.Close, "Close search") }
                })
            val first = rows.firstOrNull()?.original?.sentAt
            val last = rows.lastOrNull()?.original?.sentAt
            Text(if (history == null) "Searches messages loaded on this device" else
                "${if (allSaved || rows.size == allRows.size) "All saved history" else "Recent history"} on this device · ${rows.size} messages" +
                    if (first != null && last != null) " · ${messageDate(first)} – ${messageDate(last)}" else "",
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall)
            if (history != null && !allSaved && allRows.size > rows.size)
                TextButton(onClick = { allSaved = true }) { Text("Search all saved messages") }
            if (bothy?.available == true) {
                Text(bothy.detail, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelSmall)
                if (bothy.fetchAvailable) TextButton(onFetchHistory, enabled = !bothy.busy) { Text("Fetch compared messages from Bothy") }
                else TextButton(onCompareHistory, enabled = !bothy.busy) { Text("Compare encrypted history with Bothy (30 days)") }
            }
        }
        Box(Modifier.weight(1f)) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                // Inside the first row rather than an item of their own, so a
                // row's index stays its item index for the scrolling below.
                if (visible.isEmpty() && leadingNotes.isNotEmpty()) item(key = "room-notes-leading") { Column { leadingNotes.forEach { NoteLine(it) } } }
                itemsIndexed(visible, key = { _, row -> refOf(row.original).key }) { index, r ->
                    if (index == 0) leadingNotes.forEach { NoteLine(it) }
                    val message = r.shown
                    if (searching && query.isNotBlank()) TextButton(onClick = {
                        following = false; allSaved = true; query = ""; localSearchOpen = false; onCloseSearch()
                        jumpTo = refOf(r.original); jumpRequest++
                    }) { Text("Show in conversation") }
                    val mine = message.participant == selfParticipant
                    // Only this device's own messages have one; another device's, or one from before ticks, has none.
                    val tick = if (mine) delivery.ticks[r.original.id] else null
                    // Two ticks supersede whatever the relays said, and need no tick of ours: the
                    // message may have been sent from another of this person's devices.
                    val twoTicks = if (mine && !quiet && !r.retracted) delivery.confirmed[r.original.id] else null
                    val statusLine = if (mine && !r.retracted && r.original.id == newestOwnId)
                        DeliveryWords.statusLine(tick, twoTicks, deliveredNameOf, quiet, delivery.soleOtherPerson, ::messageClock) else null
                    val addressed = !r.retracted && mentionedBy(message, selfParticipant)
                    val previous = visible.getOrNull(index - 1)?.shown
                    // A run is one sender within five minutes on one day: one name, closer gaps, the avatar at its end.
                    val senderHeader = previous == null || !joinsRun(previous, message)
                    val nextShown = visible.getOrNull(index + 1)?.shown
                    val runEnd = nextShown == null || !joinsRun(message, nextShown)
                    val tokens = MaterialTheme.kithMoot
                    val poll = if (r.retracted) null else polls[refOf(r.original).key]
                    val ownTextBubble = mine && poll == null
                    val bubbleInk = if (ownTextBubble) tokens.onMine else MaterialTheme.colorScheme.onSurface
                    val metaInk = if (ownTextBubble) tokens.onMine.copy(alpha = 0.85f) else MaterialTheme.colorScheme.onSurfaceVariant
                    if (index == 0 || messageDate(visible[index - 1].shown.sentAt) != messageDate(message.sentAt)) {
                        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                            Text(messageDate(message.sentAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Column(Modifier.fillMaxWidth().padding(top = if (senderHeader) 10.dp else 0.dp),
                        horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
                      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = if (mine) Arrangement.End else Arrangement.spacedBy(8.dp)) {
                        if (!mine) {
                            // The avatar sits at the bottom of the run; the rest of it keeps the column.
                            if (runEnd) ProfileAvatar(message.participant, message.name, profiles[message.participant],
                                Modifier.size(32.dp).clearAndSetSemantics { })
                            else Spacer(Modifier.size(32.dp))
                        }
                        Column(horizontalAlignment = if (mine) Alignment.End else Alignment.Start, modifier = Modifier.weight(1f, fill = false)) {
                        if (!mine && senderHeader) Row(modifier = Modifier.heightIn(min = 44.dp).clickable(
                            onClickLabel = "View participant details", onClick = { profileTarget = message }), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(message.name ?: profiles[message.participant]?.name ?: NAMELESS,
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            if (message.participant in agentParticipants) AgentLabel()
                        }
                        val marked = jumpMarked == refOf(r.original).key
                        val actionsLabel = if (onReply != null && canSend) "Reply, react and more" else null
                        val markInk = MaterialTheme.colorScheme.primary
                        Surface(shape = RoundedCornerShape(12.dp),
                            color = when {
                                poll != null -> MaterialTheme.colorScheme.surface
                                mine -> tokens.mine
                                else -> tokens.bubble
                            },
                            contentColor = bubbleInk,
                            border = when {
                                tokens.highContrast -> androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                                poll != null -> androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                else -> null
                            },
                            // A followed quote's original is ringed just outside its bubble, clear of
                            // its edge, so the ring shows whatever colour the bubble is.
                            modifier = Modifier.widthIn(max = 320.dp).drawWithContent {
                                drawContent()
                                if (marked) {
                                    val gap = 4.dp.toPx(); val stroke = 3.dp.toPx()
                                    drawRoundRect(markInk, topLeft = androidx.compose.ui.geometry.Offset(-gap, -gap),
                                        size = androidx.compose.ui.geometry.Size(size.width + 2 * gap, size.height + 2 * gap),
                                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(12.dp.toPx() + gap),
                                        style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
                                }
                            }.combinedClickable(
                                onClick = { reactionTarget = r.original }, onClickLabel = actionsLabel ?: "Message details and reactions",
                                onLongClick = { reactionTarget = r.original }, onLongClickLabel = actionsLabel ?: "React to message",
                            )) {
                            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                // The message this one answers, before its words, so it is heard first too.
                                val quote = if (r.retracted) null else replyQuoteOf(r, resolved.byKey)
                                if (quote != null) {
                                    val who = quoteWho(quote)
                                    ReplyQuoteBlock(who, quote.words(), inMine = mine,
                                        go = if (quote is ReplyQuote.Ready && quote.snippet.isNotEmpty()) ({
                                            query = ""; jumpTo = quote.ref; jumpRequest++
                                        }) else null,
                                        goLabel = quoteGoLabel(who, who == "You", quote.words()),
                                        onHold = { reactionTarget = r.original }, holdLabel = actionsLabel ?: "React to message")
                                }
                                if (addressed) Text("Mentioned you", style = MaterialTheme.typography.labelMedium, color = if (mine) tokens.onMine else MaterialTheme.colorScheme.primary)
                                // A link takes its own tap; anywhere else the bubble's tap and hold still open reactions.
                                val messageKey = refOf(r.original).key
                                val messageText = if (r.retracted) "Message retracted" else artworkMessageText(message.body, message.artwork)
                                val collapsibleLong = !r.retracted && poll == null && isCollapsibleLongChat(messageText)
                                val longExpanded = collapsibleLong && messageKey in expandedLongMessages
                                val shownMessageText = if (collapsibleLong && !longExpanded) collapsedLongChatPreview(messageText) else messageText
                                // Keep the controls reachable when the full message grows beyond the screen.
                                if (collapsibleLong) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        OpenFileLabel(if (longExpanded) "Show less" else "Read more", ownTextBubble, enabled = true) {
                                            expandedLongMessages = if (longExpanded) expandedLongMessages - messageKey else expandedLongMessages + messageKey
                                        }
                                        OpenFileLabel("Copy", ownTextBubble, enabled = true) {
                                            copyPlainMessageText(context, chatClipboard, message.body)
                                        }
                                    }
                                }
                                if (poll != null) {
                                    InlineChatPoll(poll, mayPostPoll && !sending,
                                        onPoll?.takeIf { !historyOnly }?.let { sendPoll ->
                                            { index -> sendPoll(ChatPoll.Vote(refOf(r.original), index)) {} }
                                        })
                                } else if (collapsibleLong && !longExpanded) {
                                    // A link cut in the middle is not a safe target for a tap.
                                    Text(shownMessageText, style = MaterialTheme.typography.bodyLarge, color = bubbleInk)
                                } else if (shownMessageText.isNotEmpty()) PackMessageText(shownMessageText, modifier = Modifier.onGloballyPositioned { dev.forgesworn.kithmoot.StartupTiming.readable() }, style = MaterialTheme.typography.bodyLarge,
                                    color = if (r.retracted) metaInk else bubbleInk, linkColor = if (mine) tokens.onMine else MaterialTheme.colorScheme.primary,
                                    allowStandaloneEmoji = message.attachments.isEmpty() && message.artwork.isEmpty())
                                if (!r.retracted) message.attachments.forEachIndexed { attachmentIndex, attachment ->
                                    val open = { expandedImage = ExpandedAttachment(refOf(r.original), attachmentIndex, attachment) }
                                    when (attachmentPresentation(attachment)) {
                                        // Any other file is a compact item: name, size and type, then Save or Open with.
                                        AttachmentPresentation.FILE -> FileAttachmentRow(attachment, enabled = internetAllowed, ink = bubbleInk, metaInk = metaInk,
                                            boundary = if (mine) tokens.onMine.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outline, onOpen = open)
                                        AttachmentPresentation.RECORDING -> if (attachment.isVoiceNote()) {
                                            val selection = ExpandedAttachment(refOf(r.original), attachmentIndex, attachment)
                                            if (playing == selection) key(selection) {
                                                DisposableEffect(selection) {
                                                    onDispose { if (voice == selection) voice = null }
                                                }
                                                RecordingAttachmentViewer(attachment, { voice = null },
                                                    groupSource = groupFileSource, inline = true,
                                                    senderPubkey = message.participant, isBlocked = isParticipantBlocked)
                                            } else TextButton(enabled = internetAllowed && voicePlaybackAllowed,
                                                onClick = { voice = selection }) {
                                                Text("Play voice note · " + android.net.Uri.parse(attachment.url).host.orEmpty(),
                                                    color = bubbleInk)
                                            }
                                        } else OpenFileLabel("Show recording: ${attachment.name ?: "Recording"}", ownTextBubble, internetAllowed, open)
                                        AttachmentPresentation.DOCUMENT -> OpenFileLabel("Open document: ${attachment.name ?: "Text"}", ownTextBubble, internetAllowed, open)
                                        AttachmentPresentation.IMAGE -> OpenFileLabel("Open attachment: ${attachment.name ?: "Image"}", ownTextBubble, internetAllowed, open)
                                    }
                                }
                                if (!r.retracted) message.artwork.forEach { reference ->
                                    val image = resolveCatalogueArtwork(reference)
                                    if (image == null) {
                                        if (message.body != artworkFallback(message.artwork)) Text(artworkFallback(listOf(reference)), style = MaterialTheme.typography.bodySmall)
                                    } else CatalogueThumbnail(image, Modifier.fillMaxWidth().height(200.dp)
                                        .semantics { contentDescription = "${reference.kind}: ${reference.label}" })
                                }
                                val meta = listOfNotNull(messageClock(message.sentAt), r.original.lane?.chip?.takeUnless { nodeRoom },
                                    if (r.edited && !r.retracted) "edited" else null)
                                Row(Modifier.align(Alignment.End).padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(meta.joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = metaInk)
                                    // Full ink, not the faded metadata colour: they are the answer to "did it arrive?".
                                    if (twoTicks != null) DeliveredTicks(twoTicks, deliveredNameOf, bubbleInk) { deliveredTarget = r.original.id }
                                    else if (tick != null) DeliveryTick(tick, bubbleInk)
                                }
                            }
                        }
                        }
                      }
                        if (twoTicks == null && tick == TickState.NOT_KEPT && !r.retracted) NotKeptLine(canSend) { delivery.onRetryNotKept(r.original.id) }
                        if (statusLine != null) StatusLine(statusLine)
                        if (!r.retracted) {
                            val updates = reactionIndex[refOf(r.original).key].orEmpty()
                            FlowRow(modifier = Modifier.padding(start = if (mine) 0.dp else 40.dp, top = 4.dp, end = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                updates.map { it.reaction!!.emoji }.distinct().forEach { emoji ->
                                    val active = updates.filter { it.reaction!!.emoji == emoji && it.reaction.active }
                                    if (active.isNotEmpty()) {
                                        val selected = active.any { it.participant == selfParticipant }
                                        FilterChip(selected = selected, onClick = { onReact(r.original, emoji) }, enabled = canSend,
                                            shape = RoundedCornerShape(24.dp), colors = FilterChipDefaults.filterChipColors(containerColor = MaterialTheme.colorScheme.surface),
                                            label = { Row(verticalAlignment = Alignment.CenterVertically) { PackEmoji(emoji, Modifier.size(24.dp)); Text(" ${active.size}") } },
                                            modifier = Modifier.semantics { contentDescription = "${if (selected) "Remove" else "Add"} $emoji reaction, ${active.size}" })
                                    }
                                }
                            }
                        }
                    }
                    notesAfter[index]?.forEach { NoteLine(it) }
                }
                items(shownPending, key = { "pending-" + it.id }) { kept ->
                    val doomed = delivery.destructEndsAt != null && dev.forgesworn.kithmoot.session.pendingDoomed(
                        delivery.destructEndsAt, true, kept.state == PendingChatState.SENDING, rememberNow())
                    val expired = rememberNow() >= kept.autoUntil
                    PendingRow(kept, internetAllowed = internetAllowed, retriesStopped = delivery.retriesStopped, retryWaiting = delivery.retryWaiting, canSend = canSend, onRetry = delivery.onRetry, doomed = doomed, expired = expired,
                        heldForMove = delivery.heldForMove,
                        onEdit = { if (draft.text.isBlank()) delivery.onEdit(kept.id) { replaceDraft(TextFieldValue(it, TextRange(it.length))) } else editPendingId = kept.id },
                        onDelete = { deletePendingId = kept.id }, onRemove = { removePendingId = kept.id })
                    if (kept.state in setOf(PendingChatState.REFUSED, PendingChatState.UNKNOWN)) onMessageDiagnostics?.let { run ->
                        TextButton({ run(kept.messageId) }, Modifier.padding(horizontal = 12.dp)) { Text("Run diagnostics") }
                    }
                }
            }
            // Drawn after the list, so it sits above it. Under the empty list
            // filling the box, the text was missing from the accessibility
            // tree that UI Automator reads.
            if (visible.isEmpty() && shownNotes.isEmpty() && shownPending.isEmpty() && !(LocalEmptyRoomShown.current && query.isBlank())) {
                Text(emptyChat(query, torOnly, relaysUp, nearby, catchUp?.status), Modifier.align(Alignment.Center).padding(20.dp))
            }
        }
        if (!following && query.isBlank() && visible.isNotEmpty()) {
            Box(Modifier.fillMaxWidth().padding(end = 12.dp, top = 4.dp, bottom = 4.dp), contentAlignment = Alignment.CenterEnd) {
                SmallFloatingActionButton(
                    onClick = { following = true; scope.launch { listState.scrollToItem(lastIndex) } },
                ) { Icon(Icons.Filled.KeyboardArrowDown, "Jump to the latest message") }
            }
        }
        if (historyOnly) return@Column
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        if (emojiOpen) ArtworkTray(
            onClose = { emojiOpen = false }, memberPackAvailable = memberPackAvailable, unlockMemberPacks = unlockMemberPacks,
            skinTone = emojiSkinTone, onSkinTone = { emojiSkinTone = it },
            chooseEmoji = { emoji ->
                val start = draft.selection.min; val end = draft.selection.max
                val text = draft.text.replaceRange(start, end, emoji)
                replaceDraft(TextFieldValue(text, TextRange(start + emoji.length)))
            }, chooseMedia = { image -> onAddArtwork(catalogueArtwork(image)); emojiOpen = false },
            modifier = Modifier.fillMaxWidth().height(trayHeight), initialTab = artworkStartTab,
            mediaEnabled = canSend && artwork.size < MAX_CHAT_ARTWORK,
            compactSearch = compactArtworkSearch, onSearchChanged = { artworkSearchOpen = it },
        )
        var sharingRecording by rememberSaveable { mutableStateOf<String?>(null) }
        val chosenRecording = recordings.drafts.firstOrNull { it.id == sharingRecording }
        if (chosenRecording != null && chosenRecording.uploaded == null) {
            var storage by rememberSaveable(chosenRecording.id) { mutableStateOf(chosenRecording.storageOrigin.orEmpty()) }
            var consent by rememberSaveable(chosenRecording.id, storage) { mutableStateOf(false) }
            // Only to match the prepared choice: the view model decides whether the server may be used.
            val canonical = runCatching { mediaStorageOrigin(storage) }.getOrNull()
            val choice = recordings.storageChoice?.takeIf { it.draft == chosenRecording.id &&
                it.room == chosenRecording.origin.room && it.origin == canonical }
            val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
            AlertDialog(onDismissRequest = { if (!mediaBusy) sharingRecording = null },
                title = { Text("Upload recording privately") },
                text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Choose your HTTPS storage server. Only the encrypted file is uploaded; sending a chat message is a separate action.")
                    OutlinedTextField(storage, { storage = it }, label = { Text("Recording storage server") },
                        enabled = !mediaBusy && chosenRecording.storageOrigin == null, singleLine = true,
                        modifier = Modifier.fillMaxWidth())
                    choice?.let {
                        Text("Authorise this public storage key on your private node before Upload. It cannot access room messages or decrypt recordings.")
                        androidx.compose.foundation.text.selection.SelectionContainer { Text(it.publicKey) }
                        TextButton(onClick = { clipboard.setText(AnnotatedString(it.publicKey)) }) { Text("Copy storage key") }
                        Text("KithMoot keeps this storage identity to retry server deletion after you forget the room. Cleanup requires this device to run and reach the server.")
                        Row(Modifier.fillMaxWidth().toggleable(value = consent, enabled = !mediaBusy,
                            role = androidx.compose.ui.semantics.Role.Checkbox, onValueChange = { consent = it }),
                            verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(consent, onCheckedChange = null, enabled = !mediaBusy)
                            Text("Allow this encrypted recording to be uploaded to ${it.origin}", Modifier.weight(1f))
                        }
                    }
                    sendError?.let {
                        Text(it, color = MaterialTheme.colorScheme.error)
                        onMessageDiagnostics?.let { run -> TextButton({ run(null) }) { Text("Run diagnostics") } }
                    }
                } },
                confirmButton = {
                    if (choice == null) TextButton(enabled = !mediaBusy && storage.isNotBlank(),
                        onClick = { recordings.onPrepareStorage(chosenRecording.id, storage) }) { Text("Get storage key") }
                    else TextButton(enabled = !mediaBusy && consent && internetAllowed && !torOnly && canSend,
                        onClick = { recordings.onUpload(chosenRecording.id, choice.origin, consent) }) { Text(if (mediaBusy) "Uploading…" else "Upload") }
                }, dismissButton = {
                    if (recordings.uploadRunning) TextButton(onClick = recordings.onCancelUpload) { Text("Cancel upload") }
                    else TextButton(enabled = !mediaBusy, onClick = { sharingRecording = null }) { Text("Cancel") }
                })
        }
        recordings.drafts.forEach { recording ->
            val custody = recordings.handoffs[recording.id]
            val cancellationPending = custody == dev.forgesworn.kithmoot.cadence.RecordingNodeHandoffState.CANCEL_PENDING
            val cancelled = custody == dev.forgesworn.kithmoot.cadence.RecordingNodeHandoffState.WITHDRAWN
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Text("Recording draft: ${recording.sealed.name}. " + when {
                    cancellationPending -> "Cancellation unconfirmed. Your recording is retained."
                    cancelled -> "Sending cancelled. Your recording is retained."
                    recording.preparedSend != null -> "Send started. A retry uses the same message."
                    recording.uploaded == null -> "Not uploaded."
                    else -> "Uploaded privately. Not sent."
                }, maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                FlowRow {
                    if (recording.uploaded == null) TextButton(enabled = !mediaBusy && internetAllowed && !torOnly && canSend,
                        onClick = { sharingRecording = recording.id }) { Text("Upload recording") }
                    if (cancellationPending) TextButton(enabled = !mediaBusy && !recordings.scheduleBusy,
                        onClick = { recordings.onRetryWithdrawal(recording.id) }) { Text("Retry cancellation") }
                    if (recording.uploaded != null && !cancellationPending && !cancelled) TextButton(enabled = !mediaBusy && !recordings.scheduleBusy && canSend,
                        onClick = { recordings.onSend(recording.id) }) { Text(if (recording.preparedSend == null) "Send recording" else "Retry Send") }
                    if (recording.preparedSend == null) TextButton(enabled = !mediaBusy,
                        onClick = { recordings.onRemove(recording.id) }) { Text("Remove draft") }
                }
            }
        }
        files.off?.let { FilesOffLine(it, onChoose = { choosingFiles = true }, onDismiss = files.onDismissOff) }
        if (!compactArtworkSearch && !historyOnly && editingTarget == null) {
            if (files.voiceStaged) {
                InputChip(selected = true, enabled = !sending && !mediaBusy, onClick = files.discardVoice,
                    label = { Text("Voice note · on this device ×") })
            } else if (canSend && !torOnly && internetAllowed && !sending && !mediaBusy &&
                files.roomLine != GROUP_NO_STORAGE) files.voiceNote()
        }
        MediaComposer(canSend && !torOnly && internetAllowed, mediaBusy, attachments, files.onPick, onRemoveAttachment,
            showFiles = mediaOpen, showControls = !compactArtworkSearch, artworkEnabled = canSend && artwork.size < MAX_CHAT_ARTWORK, onOpenArtwork = { inputFocus.leaveField(); artworkStartTab = ArtworkTab.STICKERS; emojiOpen = true },
            waiting = files.waiting, onRemoveWaiting = files.onRemoveWaiting, roomLine = files.roomLine,
            uploading = files.uploading, onCancelUpload = files.onCancelUpload)
        if (!compactArtworkSearch && artwork.isNotEmpty()) FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            artwork.forEachIndexed { index, reference ->
                InputChip(selected = true, onClick = { onRemoveArtwork(index) }, label = { Text("${reference.label} ×") },
                    modifier = Modifier.semantics { contentDescription = "Remove ${reference.label} from message" },
                    avatar = { resolveCatalogueArtwork(reference)?.let { CatalogueThumbnail(it, Modifier.size(32.dp)) } })
            }
        }
        if (!compactArtworkSearch) {
            if (disappearingSeconds > 0L) {
                Text(
                    dev.forgesworn.kithmoot.protocol.disappearingRoomNotice(disappearingSeconds),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                )
            }
            val stagedInfo = remember(attachments, files.waiting) {
                attachments.map { dev.forgesworn.kithmoot.protocol.StagedFileInfo(it.name ?: "Encrypted file", it.type, it.size) } +
                    files.waiting.map { dev.forgesworn.kithmoot.protocol.StagedFileInfo(it.name) }
            }
            if (stagedInfo.isNotEmpty() && participants.any { it.agent }) {
                val inputLower = draft.text.lowercase()
                val agentSubjects = participants.filter { it.agent }.map { p ->
                    val label = p.devices.mapNotNull { it.name }.firstOrNull()
                    dev.forgesworn.kithmoot.protocol.RoomAgentCapabilitySubject(
                        participant = p.participant,
                        name = label,
                        present = true,
                        targeted = !label.isNullOrBlank() && inputLower.contains("@${label.lowercase()}"),
                        capabilities = p.fileCapabilities,
                    )
                }
                val humanCount = participants.count { !it.agent && !it.participant.equals(selfParticipant, ignoreCase = true) }
                val guidance = dev.forgesworn.kithmoot.protocol.assessStagedFilesForAgents(
                    files = stagedInfo,
                    agents = agentSubjects,
                    nowSeconds = System.currentTimeMillis() / 1000L,
                    humanRecipientCount = humanCount,
                )
                if (guidance.lines.isNotEmpty()) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                        guidance.lines.forEach { line ->
                            Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        guidance.memberNotice?.let { notice ->
                            Text(notice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            val canAddFile = canSend && !torOnly && internetAllowed
            if (replyKey != null && replyTarget == null) ReplyingBar("Reply target unavailable", "Wait for history or cancel this reply.", onCancel = { answer(null) })
            if (privateCodeWarning) {
                Text("Private group codes cannot be posted here. Open Private invitations or edit your message.",
                    color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 12.dp))
            }
            val hasStagedMedia = editingTarget == null && (attachments.isNotEmpty() || files.voiceStaged || artwork.isNotEmpty())
            val canPost = canSubmitComposer(
                canSend = canSend,
                sending = sending,
                mediaBusy = mediaBusy,
                privateCodeWarning = privateCodeWarning,
                editing = editingTarget != null,
                replyReady = replyKey == null || replyTarget != null,
                draftText = draft.text,
                hasStagedMedia = hasStagedMedia,
            )
            editingTarget?.let { target ->
                ReplyingBar("Editing your message", quoteSnippet(target.shown).ifEmpty { target.shown.body }, onCancel = {
                    cancelEditing()
                    replaceDraft(TextFieldValue(""))
                })
            }
            replyTarget?.let { target ->
                val mineToo = target.original.participant.equals(selfParticipant, ignoreCase = true)
                val who = if (mineToo) "yourself" else target.original.name?.takeIf { it.isNotBlank() } ?: nameIn(target.original.participant) ?: NAMELESS
                ReplyingBar("Replying to $who", quoteSnippet(target.shown).ifEmpty { target.shown.body }, onCancel = { answer(null) })
            }
        var dmLookalikeConfirmed by remember(selfParticipant, dmLookalikeContext?.provedPubkey) { mutableStateOf(false) }
        var inspectingDmLookalike by remember(selfParticipant, dmLookalikeContext?.provedPubkey) { mutableStateOf<Boolean?>(null) }
        val sentAnyBySelf = messages.any { it.participant.equals(selfParticipant, ignoreCase = true) }
        val activeDmLookalike = dmLookalikeContext?.takeIf {
            !sentAnyBySelf && (it.requiresConfirmation || it.lookalike.status == dev.forgesworn.kithmoot.protocol.LookalikeStatus.WARNING)
        }
        fun sendWithLookalikeGuard() {
            if (activeDmLookalike?.requiresConfirmation == true && !dmLookalikeConfirmed) {
                inspectingDmLookalike = true
                return
            }
            send()
        }
        activeDmLookalike?.let { ctx ->
            dev.forgesworn.kithmoot.ui.NewKeyLookalikeBanner(ctx, onInspect = { inspectingDmLookalike = false })
        }
        inspectingDmLookalike?.let { confirming ->
            val ctx = activeDmLookalike
            if (ctx != null) {
                dev.forgesworn.kithmoot.ui.IdentityInspectDialog(
                    context = ctx,
                    title = "Check identity before sending",
                    onDismiss = { inspectingDmLookalike = null },
                    onMarkChecked = onMarkIdentityChecked?.let { mark -> { pk, label -> mark(pk, label, null) } },
                    onForgetCheck = onForgetIdentityCheck,
                    proceedLabel = if (confirming) "Send anyway" else null,
                    onProceed = if (confirming) ({ dmLookalikeConfirmed = true; send() }) else null,
                )
            } else inspectingDmLookalike = null
        }
        val mediaAllowed = editingTarget == null && artwork.size < MAX_CHAT_ARTWORK && allowShortcutMedia
        var hiddenShortcuts by remember(draft.text, draft.selection) { mutableStateOf(false) }
        val member = memberPackAvailable()
        val shortcuts = remember(draft, canSend, sending, emojiOpen, hiddenShortcuts, mediaAllowed, member) {
            if (!canSend || sending || emojiOpen || hiddenShortcuts) null
            else ChatShortcuts.complete(draft, member, mediaAllowed)
        }
        var shortcutIndex by remember(shortcuts) { mutableIntStateOf(0) }
        fun chooseShortcut(row: ChatShortcut) {
            if (currentDraft() != draft || shortcuts == null || row !in shortcuts.options || (row.member && !memberPackAvailable())) return
            val next = shortcuts.insert(draft, row, emojiSkinTone, channel = channel, constrainedTransport = constrainedTransport) ?: return
            replaceDraft(next)
            if (currentDraft().text == next.text) row.media?.let { onAddArtwork(catalogueArtwork(it)) }
        }
        if (shortcuts != null) ChatShortcutRow(shortcuts, emojiSkinTone, shortcutIndex, ::chooseShortcut) { hiddenShortcuts = true }
        ChatComposerRow(draft, inputFocus.requester, canSend, sending, canAddFile, canPost,
            onShortcutKey = { key ->
                if (shortcuts == null || draft.composition != null) false else when (key) {
                    Key.Escape -> { hiddenShortcuts = true; true }
                    Key.DirectionDown, Key.DirectionUp -> {
                        shortcutIndex = (shortcutIndex + if (key == Key.DirectionDown) 1 else -1).mod(shortcuts.options.size)
                        true
                    }
                    Key.Tab, Key.Enter -> {
                        if (key == Key.Enter && shortcuts.passive) false
                        else { chooseShortcut(shortcuts.options[shortcutIndex]); true }
                    }
                    else -> false
                }
            },
            onEdit = { next ->
                val closing = next.composition == null && next.selection.collapsed && next.text.length == draft.text.length + 1 &&
                    next.text.getOrNull(next.selection.start - 1) == ':'
                val match = if (closing) ChatShortcuts.complete(next, memberPackAvailable(), false, true) else null
                replaceDraft(match?.insert(next, match.options.first(), emojiSkinTone, channel = channel, constrainedTransport = constrainedTransport) ?: next)
            }, onAddFile = { mediaOpen = !mediaOpen },
            onCreatePoll = if (onPoll == null) null else ({
                inputFocus.leaveField()
                creatingPoll = true
            }),
            canCreatePoll = mayPostPoll && !sending,
            onEmoji = {
                inputFocus.leaveField()
                artworkStartTab = ArtworkTab.EMOJI
                emojiOpen = !emojiOpen
            },
            onSend = ::sendWithLookalikeGuard,
            onImeSend = {
                if (shortcuts != null && !shortcuts.passive) chooseShortcut(shortcuts.options[shortcutIndex])
                else sendWithLookalikeGuard()
            },
        )
        }
        // Kept messages release the composer at once; only an upload or a wait for a relay lasts long enough to explain.
        var slowSend by remember { mutableStateOf(false) }
        LaunchedEffect(sending) { slowSend = false; if (sending) { kotlinx.coroutines.delay(1_000); slowSend = true } }
        if (sending && waitingForSigner) Text(dev.forgesworn.kithmoot.session.CredentialWords.WAITING_FOR_SIGNER,
            Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodySmall)
        else if (sending && slowSend) Text("Sending… no need to press Send again.",
            Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodySmall)
        val editingDraft = editingTarget != null
        longChatPasteNote(
            draft.text,
            channel = channel,
            constrainedTransport = constrainedTransport,
            editing = editingDraft,
        )?.let { note ->
            val editBlocked = editingDraft && chatTextNeedsDocument(draft.text, channel = channel, constrainedTransport = constrainedTransport)
            Text(
                note,
                Modifier.padding(horizontal = 20.dp),
                color = if (editBlocked) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        sendError?.let {
            Text(it, Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            @OptIn(ExperimentalLayoutApi::class)
            if (files.refused) FlowRow(Modifier.padding(horizontal = 12.dp)) {
                TextButton({ files.actions.onOwn(files.choice.ownServer); choosingFiles = true }) { Text("Let this device in") }
                TextButton({ choosingFiles = true }) { Text("Choose another server") }
            }
            onMessageDiagnostics?.let { run -> TextButton({ run(null) }, Modifier.padding(horizontal = 12.dp)) { Text("Run diagnostics") } }
        }
    }
    }
    deletePendingId?.let { id ->
        AlertDialog(onDismissRequest = { deletePendingId = null },
            title = { Text("Delete this message?") },
            text = { Text("It has not left this phone. Nobody will see it.") },
            confirmButton = { TextButton(onClick = { deletePendingId = null; delivery.onDelete(id) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deletePendingId = null }) { Text("Keep") } })
    }
    removePendingId?.let { id ->
        AlertDialog(onDismissRequest = { removePendingId = null },
            title = { Text("Remove from the list?") },
            text = { Text("A relay may have received this message, and people may still see it. Removing it here does not unsend it.") },
            confirmButton = { TextButton(onClick = { removePendingId = null; delivery.onRemove(id) }) { Text("Remove from list") } },
            dismissButton = { TextButton(onClick = { removePendingId = null }) { Text("Keep") } })
    }
    editPendingId?.let { id ->
        AlertDialog(onDismissRequest = { editPendingId = null },
            title = { Text("Replace what you have typed?") },
            text = { Text("Editing this message puts it in the box below, in place of your unsent text.") },
            confirmButton = { TextButton(onClick = { editPendingId = null; delivery.onEdit(id) { replaceDraft(TextFieldValue(it, TextRange(it.length))) } }) { Text("Replace") } },
            dismissButton = { TextButton(onClick = { editPendingId = null }) { Text("Keep typing") } })
    }
    expandedImage?.let { selection ->
        val message = expandedAttachmentMessage(selection, resolved)
        if (internetAllowed && message != null) {
            key(selection.message.key, selection.index) {
                if (attachmentPresentation(selection.attachment) == AttachmentPresentation.FILE) {
                    FileAttachmentDialog(selection.attachment, onClose = { expandedImage = null }, groupSource = groupFileSource,
                        sender = message.shown.name ?: nameIn(message.shown.participant),
                        senderPubkey = message.shown.participant, isBlocked = isParticipantBlocked)
                } else AttachmentViewer(selection.attachment, onClose = { expandedImage = null }, fetchGroup = fetchGroupAttachment, groupSource = groupFileSource,
                    sender = message.shown.name ?: nameIn(message.shown.participant), copyOnOpen = selection.copy,
                    senderPubkey = message.shown.participant, isBlocked = isParticipantBlocked)
            }
        } else LaunchedEffect(selection) { expandedImage = null }
    }
    profileTarget?.let { target ->
        val peerProfile = if (profilesEnabled) profiles[target.participant] else null
        ParticipantDetails(
            target.participant,
            target.name,
            peerProfile,
            onClose = { profileTarget = null },
            onMessage = if (target.participant in privateConversationPeers) ({ profileTarget = null; onMessagePrivately(target.participant) }) else null,
            onInvite = if (target.participant in roomInvitePeers) ({ profileTarget = null; onInviteToRoom(target.participant) }) else null,
            identityContext = participantIdentityContext?.invoke(target.participant, target.name, peerProfile?.nip05),
            onMarkChecked = onMarkIdentityChecked,
            onForgetCheck = onForgetIdentityCheck,
        )
    }
    if (privacyOpen) AlertDialog(onDismissRequest = { privacyOpen = false }, title = { Text("Message privacy") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Messages are encrypted to the room.")
            Text(if (!internetAllowed) "This room uses nearby Bluetooth. Messages remain encrypted to the room; handing bytes to Bluetooth does not confirm that another member received them."
                else privacyMeaning(lane, torOnly, nodeRoom) ?: "The transport for the next message is not yet known.")
            if (quiet) Text(QuietTransport.MEANING)
            Text("Public profiles are optional. Lookups share participant keys with room relays; picture hosts see image requests. Names and pictures are self-reported.")
            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(profilesEnabled, onProfilesEnabled, enabled = internetAllowed); Text("Show other people’s public profiles") }
        } }, confirmButton = { TextButton(onClick = { privacyOpen = false }) { Text("Done") } })
    deliveredTarget?.let { id ->
        val confirmed = if (quiet) null else delivery.confirmed[id]
        if (confirmed == null) LaunchedEffect(id) { deliveredTarget = null }
        else DeliveredSheet(confirmed, deliveredNameOf, linkRoom = !delivery.membersFixed) { deliveredTarget = null }
    }
    moreReactionTarget?.let { target ->
        if (!canSend || resolved.byKey[MessageRef(target.id, target.participant).key]?.retracted == true) {
            LaunchedEffect(target) { moreReactionTarget = null }
        } else EmojiDialog(onDismiss = { moreReactionTarget = null }, memberPackAvailable, unlockMemberPacks, emojiSkinTone, { emojiSkinTone = it }) { emoji ->
            onReact(target, emoji); moreReactionTarget = null
        }
    }
    reactionTarget?.let { target ->
        val targetKey = resolved.byKey.entries.firstOrNull { it.value.original == target }?.key
        val resolvedTarget = targetKey?.let { resolved.byKey[it] }
        val bodyText = if (resolvedTarget?.retracted == true) null else resolvedTarget?.shown?.body ?: target.body
        val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
        val context = androidx.compose.ui.platform.LocalContext.current
        AlertDialog(onDismissRequest = { reactionTarget = null }, title = { Text("Message") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (target.participant == selfParticipant) "You" else target.name ?: profiles[target.participant]?.name ?: "Participant", style = MaterialTheme.typography.titleSmall)
                Text(npubOf(target.participant), style = MaterialTheme.typography.bodySmall)
                Text(messageTime(target.sentAt), style = MaterialTheme.typography.bodySmall)
                val confirmed = if (target.participant == selfParticipant && !quiet) delivery.confirmed[target.id] else null
                if (confirmed != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(DeliveryWords.delivered(confirmed.view, deliveredNameOf, confirmed.knownOthers).label,
                        Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { deliveredTarget = target.id; reactionTarget = null }) { Text(DeliveryWords.DELIVERED_DETAILS) }
                } else if (target.participant == selfParticipant) delivery.ticks[target.id]?.let {
                    Text(DeliveryWords.of(it).title, style = MaterialTheme.typography.bodySmall)
                }
                target.lane?.let { Text(it.meaning, style = MaterialTheme.typography.bodySmall) }
                if (bodyText != null) androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(bodyText, style = MaterialTheme.typography.bodyMedium)
                }
                if (canSend && resolvedTarget?.retracted != true) FlowRow {
                    val favourites = context.getSharedPreferences("local-artwork-recents", android.content.Context.MODE_PRIVATE)
                        .getString("favourites", "").orEmpty().split('|')
                    quickReactions(favourites, memberPackAvailable(), emojiSkinTone).forEach { emoji ->
                        val active = reactionIndex[refOf(target).key].orEmpty().filter { it.reaction!!.emoji == emoji && it.reaction.active }
                        val selected = active.any { it.participant == selfParticipant }
                        TextButton(onClick = { onReact(target, emoji); reactionTarget = null },
                            modifier = Modifier.semantics { contentDescription = "${if (selected) "Remove" else "Add"} $emoji reaction, ${active.size}" }) { PackEmoji(emoji, Modifier.size(28.dp)) }
                    }
                    TextButton(onClick = { moreReactionTarget = target; reactionTarget = null }) { Text("More emoji…") }
                }
            }
        }, dismissButton = { FlowRow {
            if (onReply != null && canSend && targetKey != null && resolvedTarget?.retracted != true) TextButton(onClick = {
                answer(refOf(target)); reactionTarget = null; replyFocusRequest++
            }) { Text("Reply") }
            if (onEditMessage != null && resolvedTarget != null && canEditMessage(resolvedTarget, selfParticipant, canSend, historyOnly)) TextButton(onClick = {
                startEditing(resolvedTarget); reactionTarget = null; replyFocusRequest++
            }) { Text("Edit") }
            if (onRetractMessage != null && resolvedTarget != null && canRetractMessage(resolvedTarget, selfParticipant, canSend, historyOnly)) TextButton(onClick = {
                retractConfirmTarget = resolvedTarget.original; reactionTarget = null
            }) { Text(RetractMessageWords.ACTION, color = MaterialTheme.colorScheme.error) }
            if (bodyText != null) TextButton(onClick = {
                // A long paste shows only its first lines; the whole text is in
                // its encrypted document, which the viewer opens and copies.
                val held = resolvedTarget
                val share = held?.let { longTextShare(bodyText, it.shown.attachments) }
                val document = if (held != null && share != null) held.shown.attachments[share.index] else null
                if (held != null && share != null && document != null && targetKey != null && internetAllowed &&
                    attachmentPresentation(document) == AttachmentPresentation.DOCUMENT) {
                    expandedImage = ExpandedAttachment(refOf(held.original), share.index, document, CopyOnOpen(share, bodyText))
                } else if (share != null) {
                    clipboard.setText(androidx.compose.ui.text.AnnotatedString(bodyText))
                    android.widget.Toast.makeText(context,
                        "Copied the preview only. Open the attached document to copy everything.", android.widget.Toast.LENGTH_LONG).show()
                } else {
                    copyPlainMessageText(context, clipboard, bodyText)
                }
                reactionTarget = null
            }) { Text("Copy text") }
        } }, confirmButton = { TextButton(onClick = { reactionTarget = null }) { Text("Done") } })
    }
    retractConfirmTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { retractConfirmTarget = null },
            title = { Text(RetractMessageWords.TITLE) },
            text = { Text(RetractMessageWords.BODY) },
            confirmButton = {
                TextButton(onClick = {
                    retractConfirmTarget = null
                    onRetractMessage?.invoke(target)
                }) { Text(RetractMessageWords.CONFIRM, color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { retractConfirmTarget = null }) { Text("Cancel") }
            },
        )
    }
}

internal object RetractMessageWords {
    const val ACTION = "Retract message"
    const val TITLE = "Retract this message?"
    const val BODY = "It will be marked retracted. People who already received it may still have a copy."
    const val CONFIRM = "Retract message"
}

/** Matches Web/Desktop editableBy: own un-retracted conversation message, never a poll or invitation. */
internal fun canEditMessage(
    resolved: ResolvedMessage?,
    selfParticipant: String,
    canSend: Boolean,
    historyOnly: Boolean = false,
): Boolean = canSend && !historyOnly && resolved != null && !resolved.retracted &&
    resolved.original.participant.equals(selfParticipant, ignoreCase = true) &&
    resolved.original.isConversation() && resolved.original.poll == null && resolved.original.invite == null

/** Matches Web/Desktop retraction eligibility: any editable message, plus open polls authored by this person. */
internal fun canRetractMessage(
    resolved: ResolvedMessage?,
    selfParticipant: String,
    canSend: Boolean,
    historyOnly: Boolean = false,
): Boolean = canEditMessage(resolved, selfParticipant, canSend, historyOnly) ||
    (canSend && !historyOnly && resolved != null && !resolved.retracted &&
        resolved.original.participant.equals(selfParticipant, ignoreCase = true) &&
        resolved.original.poll is ChatPoll.Open)

private class ChatInputFocus(val requester: FocusRequester, val leaveField: () -> Unit)

@Composable
private fun rememberChatInputFocus(replyRequest: Int): ChatInputFocus {
    val requester = remember { FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(replyRequest) {
        if (replyRequest > 0) {
            runCatching { requester.requestFocus() }
            keyboard?.show()
        }
    }
    return remember(requester, focus, keyboard) {
        ChatInputFocus(requester) {
            focus.clearFocus()
            keyboard?.hide()
        }
    }
}

@Composable
private fun ChatComposerRow(
    draft: TextFieldValue,
    focusRequester: FocusRequester,
    enabled: Boolean,
    sending: Boolean,
    canAddFile: Boolean,
    canPost: Boolean,
    onImeSend: () -> Unit,
    onShortcutKey: (Key) -> Boolean,
    onEdit: (TextFieldValue) -> Unit,
    onAddFile: () -> Unit,
    onCreatePoll: (() -> Unit)?,
    canCreatePoll: Boolean,
    onEmoji: () -> Unit,
    onSend: () -> Unit,
) {
    // Keep the controls centred on the same line at any text size.
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onAddFile, enabled = canAddFile, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Filled.Add, "Add a file")
        }
        if (onCreatePoll != null) {
            TextButton(onClick = onCreatePoll, enabled = canCreatePoll,
                modifier = Modifier.semantics { contentDescription = "Create a poll" }) { Text("Poll") }
        }
        Row(
            Modifier.weight(1f).heightIn(min = 48.dp)
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(24.dp)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Keep the submitted text stable while Send is keeping or confirming the message.
            androidx.compose.foundation.text.BasicTextField(
                value = draft,
                onValueChange = { if (!sending) onEdit(it) },
                modifier = Modifier.weight(1f).padding(start = 16.dp, top = 8.dp, bottom = 8.dp).focusRequester(focusRequester)
                    .onPreviewKeyEvent { event ->
                        event.type == KeyEventType.KeyDown && !event.isShiftPressed && !event.isCtrlPressed && onShortcutKey(event.key)
                    },
                enabled = enabled,
                readOnly = sending,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
                maxLines = 6,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onImeSend() }),
                decorationBox = { field ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (draft.text.isEmpty()) Text(if (LocalBoardChatShown.current) "Message" else "Say something", style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        field()
                    }
                },
            )
            IconButton(onClick = onEmoji, enabled = enabled, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Filled.EmojiEmotions, "Emoji")
            }
        }
        FilledIconButton(onClick = onSend, enabled = canPost, modifier = Modifier.size(48.dp)) {
            if (sending) Icon(Icons.Filled.HourglassTop, "Sending")
            else Icon(Icons.AutoMirrored.Filled.Send, "Send")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EmojiDialog(onDismiss: () -> Unit, memberPackAvailable: () -> Boolean, unlockMemberPacks: suspend () -> Boolean, skinTone: Int, onSkinTone: (Int) -> Unit, choose: (String) -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        BoxWithConstraints(Modifier.fillMaxWidth().heightIn(max = 340.dp)) {
            ArtworkTray(onDismiss, memberPackAvailable, unlockMemberPacks, skinTone, onSkinTone, choose, {},
                Modifier.fillMaxWidth().height(maxHeight), reactionsOnly = true, compactSearch = maxHeight < 250.dp)
        }
    }
}

internal fun messageTime(seconds: Long): String = SimpleDateFormat("d MMM yyyy · HH:mm", Locale.getDefault()).format(Date(seconds * 1000))

/** [next] continues [first]'s run: the same sender, within five minutes, on the same day. */
private fun joinsRun(first: ChatMessage, next: ChatMessage): Boolean =
    first.participant == next.participant && next.sentAt - first.sentAt <= 300 && messageDate(first.sentAt) == messageDate(next.sentAt)

/**
 * "Agent" beside a name: the word in an outlined pill, so it reads without
 * colour, and in forced colours and high contrast as well. TalkBack says "agent".
 */
@Composable
internal fun AgentLabel(modifier: Modifier = Modifier) {
    val ink = MaterialTheme.kithMoot.agent
    Text("Agent", modifier.border(1.dp, ink, androidx.compose.foundation.shape.CircleShape)
        .padding(horizontal = 8.dp, vertical = 1.dp).clearAndSetSemantics { contentDescription = "agent" },
        style = MaterialTheme.typography.labelMedium, color = ink, maxLines = 1)
}

private fun messageDate(seconds: Long): String = SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(seconds * 1000))
private fun messageClock(seconds: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(seconds * 1000))

/**
 * What an empty chat says. Never claims "Nothing said yet." until every
 * required read relay has confirmed a genuine loss-free uncapped catch-up
 * (or the room uses nearby Bluetooth with no relays).
 */
internal fun emptyChat(
    query: String,
    torOnly: Boolean,
    relaysUp: Int,
    nearby: Boolean = false,
    catchUpStatus: dev.forgesworn.kithmoot.relay.HistoryCatchUpStatus? = null,
): String = when {
    query.isNotBlank() -> "No matching messages."
    nearby -> "Nothing said yet."
    catchUpStatus == dev.forgesworn.kithmoot.relay.HistoryCatchUpStatus.UP_TO_DATE -> "Nothing said yet."
    catchUpStatus == dev.forgesworn.kithmoot.relay.HistoryCatchUpStatus.PARTIALLY_SYNCHRONISED ->
        "Some relays have not finished checking yet."
    catchUpStatus == dev.forgesworn.kithmoot.relay.HistoryCatchUpStatus.OFFLINE ->
        if (torOnly) "This Tor-only room keeps no messages on this phone. Earlier messages come from its relays and show once one answers."
        else "Messages show once the room connects."
    catchUpStatus == dev.forgesworn.kithmoot.relay.HistoryCatchUpStatus.CATCHING_UP ->
        if (torOnly && relaysUp == 0) "This Tor-only room keeps no messages on this phone. Earlier messages come from its relays and show once one answers."
        else "Checking relays for earlier messages…"
    torOnly && relaysUp == 0 -> "This Tor-only room keeps no messages on this phone. Earlier messages come from its relays and show once one answers."
    relaysUp > 0 -> "Checking relays for earlier messages…"
    else -> "Messages show once the room connects."
}


/** The Retry button's words while a press waits for the running attempt to end. */
internal const val RETRYING = "Retrying…"

/** What a kept message says about itself, with the same honesty as the web app: nothing is called unsent that may have gone.
 *  [expired]: past its automatic offers, so only Retry sends it. */
internal fun pendingStatus(state: PendingChatState, internetAllowed: Boolean = true, retriesStopped: Boolean = false,
    expired: Boolean = false, heldForMove: Boolean = false): String =
    // Held for the room's node: nothing has left this phone, and it goes once this device has moved.
    if (heldForMove && !expired && (state == PendingChatState.WAITING || state == PendingChatState.REFUSED)) dev.forgesworn.kithmoot.node.NodeFollowWords.WAITING_TO_MOVE
    else if (expired && state == PendingChatState.WAITING) "Not sent."
    // Retry signs it afresh now, so it no longer keeps the same message.
    else if (expired && !internetAllowed && state == PendingChatState.UNKNOWN) "Offered over nearby Bluetooth. Delivery is not confirmed. Retry to try again."
    // Refused or unconfirmed say so as before, with no promise of another try.
    else if (expired && state != PendingChatState.SENDING && state != PendingChatState.MOVED) pendingStatus(state, internetAllowed, retriesStopped = true)
    else if (!internetAllowed && state == PendingChatState.UNKNOWN)
    "Offered over nearby Bluetooth. Delivery is not confirmed; retry keeps the same message."
    else if (!internetAllowed && state == PendingChatState.REFUSED) "Not offered to Bluetooth. Retry when a nearby link is available."
    else when (state) {
    PendingChatState.WAITING -> "Pending: will send when you are connected."
    PendingChatState.SENDING -> "Sending…"
    PendingChatState.REFUSED -> "Not sent: the relays turned it down. " + if (retriesStopped) "Retry to try again." else "Trying again shortly."
    PendingChatState.UNKNOWN -> "Not confirmed: no relay answered in time. " + if (retriesStopped) "Retry to try again." else "Trying again shortly."
    PendingChatState.MOVED -> "Not sent: this conversation changed its key before it went. Copy it into the conversation to send it."
}

/** A tick's size: a third and a bit larger than the time beside it, so it reads at a glance and still follows the chosen text size. */
@Composable
internal fun tickSize(): androidx.compose.ui.unit.Dp =
    with(androidx.compose.ui.platform.LocalDensity.current) { MaterialTheme.typography.labelMedium.fontSize.toDp() } * TICK_SCALE

private const val TICK_SCALE = 1.35f

/**
 * The tick beside the time on a message this device sent: a clock while the relays have not
 * said whether they kept it, one tick once they have, a warning when one took it and did not
 * return it. Drawn in the bubble's full-strength ink, not the faded metadata colour, and
 * larger than the time beside it, but still outline only and never a highlight colour: there
 * is no tick for "read". Sized from the time's text size, so it follows the chosen text size.
 * This person's newest message also carries a line of words, [StatusLine].
 */
@Composable
internal fun DeliveryTick(state: TickState, tint: androidx.compose.ui.graphics.Color) {
    val size = tickSize()
    Icon(when (state) {
        TickState.CHECKING -> Icons.Outlined.Schedule
        TickState.SENT -> Icons.Outlined.Done
        TickState.NOT_KEPT -> Icons.Outlined.ErrorOutline
    },
        // A message that was not kept says so on the line below it, whose Retry carries the label.
        contentDescription = if (state == TickState.NOT_KEPT) null else DeliveryWords.of(state).label,
        tint = tint, modifier = Modifier.size(size))
}

/**
 * Two ticks: at least one other person's device confirmed the message. Full-strength ink and
 * sized like the one tick, outline only and never a highlight colour; there is no "read". Opens
 * the sheet of who confirmed and when; the message's own dialog offers the same sheet, for
 * anybody who cannot reach so small a target.
 */
@Composable
private fun DeliveredTicks(tick: dev.forgesworn.kithmoot.session.DeliveredTick, nameOf: (String) -> String,
    tint: androidx.compose.ui.graphics.Color, onOpen: () -> Unit) {
    val size = tickSize()
    val words = DeliveryWords.delivered(tick.view, nameOf, tick.knownOthers)
    Icon(Icons.Outlined.DoneAll, contentDescription = null, tint = tint,
        modifier = Modifier.size(size)
            .semantics { contentDescription = words.label }
            .clickable(onClickLabel = DeliveryWords.DELIVERED_OPEN, role = androidx.compose.ui.semantics.Role.Button, onClick = onOpen))
}

/**
 * Who confirmed one of this person's messages, and when: people first, then agents, then, where
 * the room has a fixed member list, who has not confirmed yet. Times are each receipt's own. A
 * link room says that people not listed may be away or on an app that does not confirm.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DeliveredSheet(tick: dev.forgesworn.kithmoot.session.DeliveredTick, nameOf: (String) -> String,
    linkRoom: Boolean, onDismiss: () -> Unit) {
    val view = tick.view
    val words = DeliveryWords.delivered(view, nameOf, tick.knownOthers)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(DeliveryWords.deliveredHeading(view, words), style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() })
            view.people.forEach { DeliveredLine(nameOf(it.participant), it.at) }
            if (view.agents.isNotEmpty()) {
                DeliveredSection(DeliveryWords.AGENTS)
                view.agents.forEach { DeliveredLine(nameOf(it.participant), it.at) }
            }
            view.waiting?.takeIf { it.isNotEmpty() }?.let { waiting ->
                DeliveredSection(DeliveryWords.NOT_CONFIRMED_YET)
                waiting.forEach { DeliveredLine(nameOf(it), null) }
            }
            Text(if (linkRoom) "${DeliveryWords.DELIVERED_FOOTNOTE} ${DeliveryWords.DELIVERED_LINK_ROOM_NOTE}" else DeliveryWords.DELIVERED_FOOTNOTE,
                Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** One person in the delivered sheet: their name, and when their device confirmed, if it has. */
@Composable
private fun DeliveredLine(name: String, at: Long?) {
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (at != null) Text(messageClock(at), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun DeliveredSection(title: String) {
    Text(title, Modifier.padding(top = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Under a message the relays took and did not keep: why, and Retry, which offers the same signed message again. */
@Composable
private fun NotKeptLine(enabled: Boolean, onRetry: () -> Unit) {
    val words = DeliveryWords.of(TickState.NOT_KEPT)
    Column(horizontalAlignment = Alignment.End) {
        Text(words.title, Modifier.widthIn(max = 320.dp).padding(horizontal = 4.dp, vertical = 2.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.End)
        TextButton(onClick = onRetry, enabled = enabled, modifier = Modifier.semantics { contentDescription = words.label }) {
            Text(DeliveryWords.RETRY)
        }
    }
}

/**
 * The line of words under this person's newest message, saying who has it ([DeliveryWords.statusLine]).
 * Right-aligned under the bubble like [NotKeptLine], in the muted colour of text outside a bubble. Not a
 * live region: a change is not announced.
 */
@Composable
private fun StatusLine(words: String) {
    Text(words, Modifier.widthIn(max = 320.dp).padding(horizontal = 4.dp, vertical = 2.dp),
        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = androidx.compose.ui.text.style.TextAlign.End)
}

/** A message the person wrote that no relay has confirmed, at the end of the chat in the shape of their own. */
@Composable
private fun PendingRow(kept: PendingChat, internetAllowed: Boolean = true, retriesStopped: Boolean = false, retryWaiting: Boolean = false, canSend: Boolean, onRetry: () -> Unit, doomed: Boolean = false, expired: Boolean = false, heldForMove: Boolean = false, onEdit: () -> Unit, onDelete: () -> Unit, onRemove: () -> Unit) {
    val sending = kept.state == PendingChatState.SENDING
    val tokens = MaterialTheme.kithMoot
    var expanded by remember(kept.id) { mutableStateOf(false) }
    val pendingText = kept.text.ifEmpty { "Message kept on this phone" }
    val collapsible = isCollapsibleLongChat(pendingText)
    val shownText = if (collapsible && !expanded) collapsedLongChatPreview(pendingText) else pendingText
    Column(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalAlignment = Alignment.End) {
        // Mine, with a boundary: the one bubble that no relay has confirmed.
        Surface(shape = RoundedCornerShape(12.dp), color = tokens.mine, contentColor = tokens.onMine,
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.widthIn(max = 320.dp)) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                if (collapsible) {
                    val context = androidx.compose.ui.platform.LocalContext.current
                    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        OpenFileLabel(if (expanded) "Show less" else "Read more", own = true, enabled = true) {
                            expanded = !expanded
                        }
                        OpenFileLabel("Copy", own = true, enabled = true) {
                            copyPlainMessageText(context, clipboard, pendingText)
                        }
                    }
                }
                Text(shownText, style = MaterialTheme.typography.bodyLarge, color = tokens.onMine)
                Text(messageClock(kept.sentAt), Modifier.align(Alignment.End).padding(top = 3.dp), style = MaterialTheme.typography.labelMedium,
                    color = tokens.onMine.copy(alpha = 0.85f))
            }
        }
        Text(if (doomed) dev.forgesworn.kithmoot.session.WILL_NOT_BE_SENT else pendingStatus(kept.state, internetAllowed, retriesStopped, expired, heldForMove), Modifier.widthIn(max = 320.dp).padding(horizontal = 4.dp, vertical = 2.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.End)
        if (!sending) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            // A tap during a running attempt is kept: say it is on its way rather than look ignored.
            if (kept.state != PendingChatState.MOVED) TextButton(onClick = onRetry, enabled = canSend && !retryWaiting) {
                Text(if (retryWaiting) RETRYING else "Retry")
            }
            // Nothing has left the phone: it can be taken back or dropped, and dropping it means nobody sees it.
            if (kept.state.clean && kept.editable) TextButton(onClick = onEdit) { Text("Edit") }
            if (kept.state.clean) TextButton(onClick = onDelete) { Text("Delete") }
            else TextButton(onClick = onRemove) { Text("Remove from list") }
        }
    }
}

/** The words that open a file. In light the accent is the ground of my own bubble, so there they take the ink of its words. */
@Composable
private fun OpenFileLabel(words: String, own: Boolean, enabled: Boolean, onOpen: () -> Unit) {
    val ink = MaterialTheme.kithMoot.onMine
    TextButton(onClick = onOpen, enabled = enabled, colors = if (own) ButtonDefaults.textButtonColors(
        contentColor = ink, disabledContentColor = ink.copy(alpha = 0.75f)) else ButtonDefaults.textButtonColors()) { Text(words) }
}

/**
 * The quote at the top of a reply's bubble: an accent bar, who wrote the
 * message it answers and one line of what it says now. With [go] it is a
 * button to the original; without, a note. Holding it does what holding
 * the bubble does.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ReplyQuoteBlock(who: String, words: String, inMine: Boolean, go: (() -> Unit)?, goLabel: String,
    onHold: () -> Unit, holdLabel: String) {
    val tokens = MaterialTheme.kithMoot
    val ink = if (inMine) tokens.onMine else MaterialTheme.colorScheme.onSurface
    val accent = if (inMine) tokens.onMine else MaterialTheme.colorScheme.primary
    val shape = RoundedCornerShape(8.dp)
    val surface = if (tokens.highContrast) Modifier.border(1.dp, ink, shape) else Modifier.background(ink.copy(alpha = 0.08f), shape)
    val action = if (go == null) Modifier else Modifier
        .combinedClickable(onClick = go, onClickLabel = "Go to message", role = androidx.compose.ui.semantics.Role.Button,
            onLongClick = onHold, onLongClickLabel = holdLabel)
        .semantics { contentDescription = goLabel }
    // The words go unread inside a button, whose name already says them.
    val inner = if (go == null) Modifier else Modifier.clearAndSetSemantics { }
    Row(Modifier.padding(bottom = 6.dp).clip(shape).then(surface).then(action)
        .heightIn(min = if (go == null) 0.dp else 48.dp).height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(accent))
        Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            Text(who, inner, style = MaterialTheme.typography.labelMedium, color = accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(words, inner, style = MaterialTheme.typography.bodySmall, color = ink.copy(alpha = 0.85f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Above the message box while a reply is being written: what it answers, and a way out. */
@Composable
internal fun ReplyingBar(title: String, words: String, onCancel: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp).height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
        Column(Modifier.weight(1f).padding(horizontal = 8.dp).semantics(mergeDescendants = true) { }) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(words, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Stop replying" }) { Text("Cancel") }
    }
}

/**
 * Pure composer-submission rule: an in-flight media upload (`mediaBusy`) gates
 * sending additional staged media, but never blocks plain-text messages or edits.
 */
internal fun canSubmitComposer(
    canSend: Boolean,
    sending: Boolean,
    mediaBusy: Boolean,
    privateCodeWarning: Boolean,
    editing: Boolean,
    replyReady: Boolean,
    draftText: String,
    hasStagedMedia: Boolean,
): Boolean {
    if (!canSend || sending || privateCodeWarning) return false
    if (editing) return draftText.isNotBlank()
    if (!replyReady) return false
    val hasContent = draftText.isNotBlank() || hasStagedMedia
    if (!hasContent) return false
    return !hasStagedMedia || !mediaBusy
}

private fun copyPlainMessageText(
    context: android.content.Context,
    clipboard: androidx.compose.ui.platform.ClipboardManager,
    text: String,
) {
    val ok = runCatching { clipboard.setText(AnnotatedString(text)) }.isSuccess
    if (!ok) {
        android.widget.Toast.makeText(
            context,
            "This text is too large to copy in one go. Select part of it instead.",
            android.widget.Toast.LENGTH_LONG,
        ).show()
    } else if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) {
        // Android 13+ shows its own clipboard confirmation toast; a second one here would just be noise.
        android.widget.Toast.makeText(context, "Copied", android.widget.Toast.LENGTH_SHORT).show()
    }
}

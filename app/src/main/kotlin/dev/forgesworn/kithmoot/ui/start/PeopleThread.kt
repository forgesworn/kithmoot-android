package dev.forgesworn.kithmoot.ui.start

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.GroupAdd
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.repeatOnLifecycle
import dev.forgesworn.kithmoot.account.NostrDirectMessage
import dev.forgesworn.kithmoot.account.NostrPeopleThread
import dev.forgesworn.kithmoot.account.SendOutcome
import dev.forgesworn.kithmoot.account.npubOf
import dev.forgesworn.kithmoot.account.shortNpub
import dev.forgesworn.kithmoot.session.TickState
import dev.forgesworn.kithmoot.ui.DeliveryWords
import dev.forgesworn.kithmoot.ui.StartState
import dev.forgesworn.kithmoot.ui.room.DeliveryTick
import dev.forgesworn.kithmoot.ui.room.PublicProfile
import dev.forgesworn.kithmoot.ui.theme.kithMoot
import java.text.DateFormat
import java.util.Date

internal const val MAX_NOSTR_BYTES = 4096

/** Bytes a message may still use; below zero it is too long to send. */
internal fun bytesLeft(text: String): Int = MAX_NOSTR_BYTES - text.toByteArray(Charsets.UTF_8).size

/** What one own message says under its bubble, or null for no line. */
internal fun outcomeWords(message: NostrDirectMessage): String = when (message.outcome) {
    SendOutcome.SENT -> PeopleWords.OUTCOME_SENT
    SendOutcome.COPY_WAITING -> PeopleWords.OUTCOME_COPY_WAITING
    SendOutcome.UNCONFIRMED -> PeopleWords.OUTCOME_UNCONFIRMED
    null -> PeopleWords.OUTCOME_NOT_KEPT
}

/** The web's `dayWords`: Today, Yesterday, a weekday within the week, then a date (with the year when it is not this one). */
internal fun dayWords(at: Long, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault(), locale: java.util.Locale = java.util.Locale.getDefault()): String {
    val then = java.time.Instant.ofEpochSecond(at).atZone(zone).toLocalDate()
    val today = java.time.Instant.ofEpochSecond(now).atZone(zone).toLocalDate()
    val days = java.time.temporal.ChronoUnit.DAYS.between(then, today)
    return when {
        days <= 0 -> "Today"
        days == 1L -> "Yesterday"
        days < 7 -> then.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, locale)
        else -> then.format(java.time.format.DateTimeFormatter.ofPattern(if (then.year == today.year) "d MMM" else "d MMM yyyy", locale))
    }
}

private fun dayLabel(at: Long, now: Long): String = dayWords(at, now)

private fun timeLabel(at: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at * 1000))

/** The newest words, as a row in Messages shows them. */
internal fun previewOf(message: NostrDirectMessage, self: String): String {
    val text = message.text.replace(Regex("\\s+"), " ").trim()
    return if (message.author == self) PeopleWords.youPreview(text) else text
}

/** A row's time: today's time, else the day. */
internal fun rowTime(at: Long, now: Long): String = if (dayLabel(at, now) == "Today") timeLabel(at) else dayLabel(at, now)

/**
 * The person's page: a Nostr conversation with a header, bubbles, and a composer that is
 * always the same field. [onBack] is null beside the list (two-pane).
 */
@Composable
internal fun PeopleThreadPane(
    state: StartState,
    person: Person,
    label: String,
    profile: PublicProfile?,
    actions: PeopleActions,
    onBack: (() -> Unit)?,
    onContactInfo: () -> Unit,
    onInvite: () -> Unit,
    onSetUp: () -> Unit,
    onOpenSettings: () -> Unit,
    insets: WindowInsets,
    now: () -> Long,
    modifier: Modifier = Modifier,
) {
    val self = state.account?.pubkey ?: return
    val inbox = state.nostrPeople
    val thread = inbox.threads.find { it.peer == person.pubkey }
    var menuOpen by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val reachable = canReach(state, person)
    val large = LocalDensity.current.fontScale >= 1.5f
    // Below 600 dp the name and its subline need the room: Invite moves into the overflow.
    val compactBar = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 600
    val request = person.request

    // Read only while this page is on screen: it is composed only then, so the first
    // draw is "on screen". One write per change; a failed or skipped write waits for
    // the next arrival rather than looping.
    val unread = thread?.unread ?: 0
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(person.pubkey, unread, thread?.messages?.size) {
        // Only while the app is started: a message arriving in the background stays unread.
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            if (thread != null && unread > 0) actions.markNostrRead(thread.messages.mapTo(HashSet()) { it.id })
        }
    }

    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        PeopleBar(
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PersonAvatar(person.pubkey, label, profile, size = 36.dp)
                    Column {
                        Text(label, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { heading() })
                        Text(if (request) PeopleWords.REQUEST else PeopleWords.SUBLINE, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            },
            navigationIcon = {
                if (onBack != null) IconButton(onBack, Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, PeopleWords.BACK) }
            },
            actions = {
                if (!large) {
                    IconButton({ actions.call(person.pubkey, false) }, Modifier.size(48.dp), enabled = reachable) { Icon(Icons.Outlined.Call, PeopleWords.VOICE_CALL) }
                    IconButton({ actions.call(person.pubkey, true) }, Modifier.size(48.dp), enabled = reachable) { Icon(Icons.Outlined.Videocam, PeopleWords.VIDEO_CALL) }
                    if (!compactBar) IconButton(onInvite, Modifier.size(48.dp)) { Icon(Icons.Outlined.GroupAdd, PeopleWords.INVITE) }
                }
                Box {
                    IconButton({ menuOpen = true }, Modifier.size(48.dp)) { Icon(Icons.Filled.MoreVert, PeopleWords.MORE) }
                    DropdownMenu(menuOpen, { menuOpen = false }) {
                        DropdownMenuItem({ Text(PeopleWords.CONTACT_INFO) }, { menuOpen = false; onContactInfo() })
                        if (person.chatId != null) DropdownMenuItem({ Text(PeopleWords.OPEN_PRIVATE_CHAT) }, { menuOpen = false; actions.openChat(person.chatId) })
                        if (large) {
                            DropdownMenuItem({ Text(PeopleWords.VOICE_CALL) }, { menuOpen = false; actions.call(person.pubkey, false) }, enabled = reachable)
                            DropdownMenuItem({ Text(PeopleWords.VIDEO_CALL) }, { menuOpen = false; actions.call(person.pubkey, true) }, enabled = reachable)
                        }
                        if (large || compactBar) DropdownMenuItem({ Text(PeopleWords.INVITE) }, { menuOpen = false; onInvite() })
                        DropdownMenuItem({ Text(PeopleWords.COPY_KEY) }, { menuOpen = false; clipboard.setText(AnnotatedString(npubOf(person.pubkey))) })
                        DropdownMenuItem({ Text(PeopleWords.block(label), color = MaterialTheme.colorScheme.error) }, { menuOpen = false; actions.block(person.pubkey) })
                    }
                }
            },
            insets = insets,
        )
        val listState = rememberLazyListState()
        val messages = thread?.messages.orEmpty()
        LaunchedEffect(person.pubkey, messages.size) { listState.scrollToItem(messages.size) }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item(key = "intro") { IntroCard(person, label, profile, request, onContactInfo, actions, onInvite) }
            itemsIndexed(messages, key = { _, message -> message.id }) { index, message ->
                val previous = messages.getOrNull(index - 1)
                val clock = now()
                if (previous == null || dayLabel(previous.sentAt, clock) != dayLabel(message.sentAt, clock)) {
                    Text(dayLabel(message.sentAt, clock), Modifier.fillMaxWidth().padding(vertical = 8.dp), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
                val newestOwn = messages.lastOrNull { it.author == self }?.id == message.id
                Bubble(message, who = if (message.author == self) "You" else label, mine = message.author == self, showOutcome = newestOwn || message.outcome.let { it != null && it != SendOutcome.SENT },
                    actions = actions)
            }
        }
        Composer(state, person, label, thread, request, actions, onSetUp, onOpenSettings, onInvite)
    }
}

@Composable
private fun IntroCard(person: Person, label: String, profile: PublicProfile?, request: Boolean, onContactInfo: () -> Unit, actions: PeopleActions, onInvite: () -> Unit) {
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // A request is named by its short key alone, and its picture is never fetched (P6).
                PersonAvatar(person.pubkey, label, if (request) null else profile, size = 48.dp)
                Column {
                    Text(label, style = MaterialTheme.typography.titleMedium)
                    if (!request) Text(person.address ?: shortNpub(person.pubkey), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (request) Text(PeopleWords.REQUEST, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
            if (!request) person.about?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            Text(PeopleWords.INTRO, style = MaterialTheme.typography.bodyMedium)
            Text(PeopleWords.INTRO_OLDER, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (request) Text(PeopleWords.INTRO_REQUEST, style = MaterialTheme.typography.bodyMedium)
            Text(PeopleWords.callsLine(label), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (person.chatId != null) TextButton({ actions.openChat(person.chatId) }, Modifier.heightIn(min = 48.dp)) { Text(PeopleWords.OPEN_PRIVATE_CHAT) }
                else TextButton(onInvite, Modifier.heightIn(min = 48.dp)) { Text(PeopleWords.INVITE) }
                TextButton(onContactInfo, Modifier.heightIn(min = 48.dp)) { Text(PeopleWords.CONTACT_INFO) }
            }
        }
    }
}

@Composable
private fun Bubble(message: NostrDirectMessage, who: String, mine: Boolean, showOutcome: Boolean, actions: PeopleActions) {
    val tokens = MaterialTheme.kithMoot
    val container = if (mine) tokens.mine else tokens.bubble
    val ink = if (mine) tokens.onMine else MaterialTheme.colorScheme.onSurface
    // TalkBack reads only this description for the bubble, not the time or tick inside it, so it carries
    // the time and, for an older sent message with no line under it, what the tick means.
    val spoken = PeopleWords.bubble(who, message.text, timeLabel(message.sentAt),
        PeopleWords.OUTCOME_SENT.takeIf { mine && !showOutcome && message.outcome == SendOutcome.SENT })
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
        Surface(shape = RoundedCornerShape(16.dp), color = container, contentColor = ink,
            modifier = Modifier.widthIn(max = 520.dp).semantics(mergeDescendants = true) { contentDescription = spoken }) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text(message.text, style = MaterialTheme.typography.bodyLarge)
                Row(Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(timeLabel(message.sentAt), style = MaterialTheme.typography.labelMedium, color = ink.copy(alpha = 0.8f))
                    if (mine) when (message.outcome) {
                        SendOutcome.SENT, SendOutcome.COPY_WAITING -> DeliveryTick(TickState.SENT, ink)
                        SendOutcome.UNCONFIRMED -> DeliveryTick(TickState.NOT_KEPT, ink)
                        null -> {}
                    }
                }
            }
        }
        if (mine && showOutcome) {
            Text(outcomeWords(message), Modifier.padding(top = 2.dp, end = 4.dp).semantics {
                if (message.outcome == SendOutcome.SENT) contentDescription = PeopleWords.OUTCOME_SENT_DETAIL
            }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            when (message.outcome) {
                SendOutcome.COPY_WAITING -> TextButton({ actions.sendNostr("", "", null) }, Modifier.heightIn(min = 48.dp)) { Text(PeopleWords.RETRY_SYNC) }
                SendOutcome.UNCONFIRMED -> TextButton({ actions.sendNostr("", "", null) }, Modifier.heightIn(min = 48.dp)) { Text(PeopleWords.RETRY) }
                else -> {}
            }
        }
    }
}

@Composable
private fun BarLine(words: String, action: String?, onAction: () -> Unit, live: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(words, Modifier.weight(1f).then(if (live) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (action != null) TextButton(onAction, Modifier.heightIn(min = 48.dp)) { Text(action) }
    }
}

@Composable
private fun Composer(
    state: StartState, person: Person, label: String, thread: NostrPeopleThread?, request: Boolean, actions: PeopleActions,
    onSetUp: () -> Unit, onOpenSettings: () -> Unit, onInvite: () -> Unit,
) {
    val inbox = state.nostrPeople
    var draft by rememberSaveable(person.pubkey) { mutableStateOf("") }
    // The field empties only when the engine has kept the message: sent, or saved and waiting.
    // A refusal leaves the words where they are.
    var lastSent by remember(person.pubkey) { mutableStateOf(inbox.sent) }
    var lastPending by remember(person.pubkey) { mutableStateOf(inbox.pending) }
    LaunchedEffect(inbox.sent, inbox.pending) {
        if (inbox.sent != lastSent || inbox.pending && !lastPending) draft = ""
        lastSent = inbox.sent; lastPending = inbox.pending
    }
    val bar = composerBar(state)
    // Edit puts the failed words back to work: they never left the field, so it clears the line and
    // returns the cursor there. The next send, which counts again, brings a new line if it fails.
    var editedAt by remember(person.pubkey) { mutableStateOf(-1) }
    val field = remember { androidx.compose.ui.focus.FocusRequester() }
    val notSent = inbox.notSentTo == person.pubkey && inbox.sendStatus.isNotEmpty() && editedAt != inbox.sends
    val selfPubkey = state.account?.pubkey
    val alreadySentToPeer = thread?.messages?.any { it.author == selfPubkey } == true
    val lookalikeCtx = remember(person.pubkey, label, person.address, state.localIdentityChecks, state.signetContacts, state.contactCards, alreadySentToPeer) {
        if (alreadySentToPeer) null
        else actions.lookalikeContext?.invoke(person.pubkey, if (request) null else label, person.address)
            ?.takeIf { it.requiresConfirmation || it.lookalike.status == dev.forgesworn.kithmoot.protocol.LookalikeStatus.WARNING }
    }
    var lookalikeConfirmed by remember(person.pubkey) { mutableStateOf(false) }
    var inspectingLookalike by remember(person.pubkey) { mutableStateOf<Boolean?>(null) }
    fun submitDraft() {
        if (draft.isBlank() || bytesLeft(draft) < 0 || inbox.sending) return
        if (lookalikeCtx?.requiresConfirmation == true && !lookalikeConfirmed) {
            inspectingLookalike = true
            return
        }
        actions.sendNostr(person.pubkey, draft, thread?.messages?.lastOrNull()?.id)
    }
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).navigationBarsPadding().imePadding()) {
        lookalikeCtx?.let { ctx ->
            dev.forgesworn.kithmoot.ui.NewKeyLookalikeBanner(ctx, onInspect = { inspectingLookalike = false })
        }
        if (request) BarLine(PeopleWords.requestBar(shortNpub(person.pubkey)), PeopleWords.BLOCK, { actions.block(person.pubkey) })
        if (inbox.sending && !notSent) BarLine(PeopleWords.OUTCOME_SENDING, null, {}, live = true)
        if (notSent) {
            BarLine(PeopleWords.notSent(inbox.sendStatus), null, {}, live = true)
            Row(Modifier.padding(horizontal = 8.dp)) {
                if (draft.isNotBlank() && bar == null && !inbox.pending) TextButton({ actions.sendNostr(person.pubkey, draft, thread?.messages?.lastOrNull()?.id) },
                    Modifier.heightIn(min = 48.dp), enabled = !inbox.sending) { Text(PeopleWords.RETRY) }
                if (draft.isNotBlank() && bar == null && !inbox.pending) TextButton({ editedAt = inbox.sends; field.requestFocus() },
                    Modifier.heightIn(min = 48.dp)) { Text(PeopleWords.EDIT) }
                // Our own inbox is the gap: offer the way to the fix. Theirs is not ours to fix: offer the invitation.
                if (inbox.sendStatus.startsWith("You need usable inbox relays") || inbox.sendStatus.startsWith("Neither of you"))
                    TextButton(onSetUp, Modifier.heightIn(min = 48.dp)) { Text(PeopleWords.SET_UP) }
                else if (inbox.sendStatus.startsWith("This person needs usable inbox relays"))
                    TextButton(onInvite, Modifier.heightIn(min = 48.dp)) { Text(PeopleWords.INVITE) }
            }
        }
        if (bar != null) {
            BarLine(bar.words, when (bar.action) {
                BarAction.OPEN_SETTINGS -> PeopleWords.OPEN_SETTINGS
                BarAction.TURN_ON_INBOX -> PeopleWords.TURN_ON_INBOX
                BarAction.SET_UP -> PeopleWords.SET_UP
                null -> null
            }, onAction = {
                when (bar.action) {
                    BarAction.OPEN_SETTINGS -> onOpenSettings()
                    BarAction.TURN_ON_INBOX -> actions.enableNostrInbox(true)
                    BarAction.SET_UP -> onSetUp()
                    null -> {}
                }
            })
        } else if (inbox.pending) {
            BarLine(PeopleWords.RETRY_WAITING, PeopleWords.RETRY, { actions.sendNostr("", "", null) })
        } else {
            val left = bytesLeft(draft)
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(draft, { draft = it }, Modifier.weight(1f).focusRequester(field).semantics { contentDescription = PeopleWords.fieldName(label) },
                        placeholder = { Text(PeopleWords.placeholder(label), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        prefix = { Text(PeopleWords.LANE, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(end = 8.dp)) },
                        maxLines = 5, shape = RoundedCornerShape(24.dp),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default))
                    IconButton({ submitDraft() }, Modifier.size(48.dp),
                        enabled = draft.isNotBlank() && left >= 0 && !inbox.sending) {
                        Icon(Icons.AutoMirrored.Filled.Send, PeopleWords.SEND)
                    }
                }
                if (left <= 200) Text(PeopleWords.bytesLeft(left), style = MaterialTheme.typography.bodySmall,
                    color = if (left < 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, top = 2.dp).semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
    }
    inspectingLookalike?.let { confirming ->
        val ctx = lookalikeCtx
        if (ctx != null) {
            dev.forgesworn.kithmoot.ui.IdentityInspectDialog(
                context = ctx,
                title = "Check identity before messaging",
                onDismiss = { inspectingLookalike = null },
                onMarkChecked = actions.onMarkIdentityChecked,
                onForgetCheck = actions.onForgetIdentityCheck,
                proceedLabel = if (confirming) "Send anyway" else null,
                onProceed = if (confirming) ({
                    lookalikeConfirmed = true
                    actions.sendNostr(person.pubkey, draft, thread?.messages?.lastOrNull()?.id)
                }) else null,
            )
        } else inspectingLookalike = null
    }
}

/** What this person is to you, and the controls that act on them. Full screen on a phone, a side panel beside the thread. */
@Composable
internal fun PeopleContactInfo(
    person: Person, label: String, profile: PublicProfile?, actions: PeopleActions, onBack: () -> Unit, onInvite: () -> Unit,
    insets: WindowInsets, modifier: Modifier = Modifier,
) {
    val clipboard = LocalClipboardManager.current
    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        PeopleBar(
            title = { Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() }) },
            navigationIcon = { IconButton(onBack, Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, PeopleWords.backTo(label)) } },
            insets = insets,
        )
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                PersonAvatar(person.pubkey, label, profile, size = 64.dp)
                Text(person.address ?: shortNpub(person.pubkey), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!person.request) person.about?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            Text(PeopleWords.PRIVATE_CHAT, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
            if (person.chatId != null) TextButton({ actions.openChat(person.chatId) }, Modifier.heightIn(min = 48.dp)) { Text(PeopleWords.OPEN_PRIVATE_CHAT) }
            else TextButton(onInvite, Modifier.heightIn(min = 48.dp)) { Text(PeopleWords.INVITE) }
            TextButton({ clipboard.setText(AnnotatedString(npubOf(person.pubkey))) }, Modifier.heightIn(min = 48.dp)) { Text(PeopleWords.COPY_KEY) }
            Column(Modifier.fillMaxWidth().clickable(onClickLabel = PeopleWords.BLOCK, role = Role.Button) { actions.block(person.pubkey) }
                .semantics(mergeDescendants = true) {}.heightIn(min = 48.dp).padding(vertical = 8.dp)) {
                Text(PeopleWords.block(label), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.error)
                Text(PeopleWords.BLOCK_SUB, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** A top bar that grows with its title: a fixed-height bar clips a two-line name at the largest text size. */
@Composable
private fun PeopleBar(title: @Composable () -> Unit, navigationIcon: @Composable () -> Unit = {}, actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
    insets: WindowInsets) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.windowInsetsPadding(insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).heightIn(min = 64.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            navigationIcon()
            Box(Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 8.dp)) { title() }
            actions()
        }
    }
}

package dev.forgesworn.kithmoot.ui.start

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.GroupAdd
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.account.shortNpub
import dev.forgesworn.kithmoot.ui.StartState
import dev.forgesworn.kithmoot.account.AccountNetworkMode
import dev.forgesworn.kithmoot.ui.directChatName
import dev.forgesworn.kithmoot.ui.peopleSearchKey
import dev.forgesworn.kithmoot.ui.peopleSearchQuery
import dev.forgesworn.kithmoot.ui.peopleSearchAddress
import dev.forgesworn.kithmoot.ui.PeopleSearchResult
import dev.forgesworn.kithmoot.ui.room.PublicProfile
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** One person People lists: under Messages, Contacts or Following, or found on Nostr. */
internal data class Person(
    val pubkey: String,
    /** The name this app was given for them: Signet's, else the one on their card. */
    val name: String?,
    val signet: Boolean = false,
    val card: Boolean = false,
    val follow: Boolean = false,
    /** Kin, Kith or Ken, when Signet shared it. */
    val tier: String? = null,
    /** Signet says their key is checked. */
    val checked: Boolean = false,
    val chatId: String? = null,
    val chatName: String? = null,
    val unread: Int = 0,
    val hasNostrThread: Boolean = false,
    /** Their newest Nostr message, for the Messages row. */
    val last: dev.forgesworn.kithmoot.account.NostrDirectMessage? = null,
    /** Someone unknown who wrote first and has not been written to: named by short key, nothing looked up (P6). */
    val request: Boolean = false,
    val publicResult: Boolean = false,
    val searchName: String? = null,
    val about: String? = null,
    val address: String? = null,
)

/**
 * A row's second line, as on the web: a Signet contact's tier and "checked"
 * when the directory shares them, else "Signet"; a card's "Contact card".
 * A public search result shows its verified address or a shortened key.
 */
internal fun personSubline(person: Person): String? = when {
    person.publicResult -> person.address ?: person.name?.let { shortNpub(person.pubkey) }
    person.signet -> listOfNotNull(person.tier, "checked".takeIf { person.checked }).joinToString(" · ").ifEmpty { "Signet" }
    person.card -> "Contact card"
    person.chatId != null -> PeopleWords.PRIVATE_CHAT
    else -> null
}

/** People's three lists, filtered by [query]; a person is listed once, and Messages claims them first. */
internal data class PeopleSections(val messages: List<Person>, val contacts: List<Person>, val following: List<Person>)

/** Imported address placeholders are not a person's chosen contact name. */
internal fun givenPersonName(pubkey: String, name: String?): String? = name?.trim()?.takeIf { clean ->
    clean.isNotEmpty() && clean != shortNpub(pubkey) &&
        dev.forgesworn.kithmoot.account.publicKeyFrom(clean.removePrefix("nostr:")) != pubkey
}

/** What a row says: the given name, else the public profile's, else a short key (never a full npub). A request is only ever its short key. */
internal fun personLabel(person: Person, profiles: Map<String, PublicProfile>): String =
    if (person.request) shortNpub(person.pubkey)
    else givenPersonName(person.pubkey, person.name) ?: profiles[person.pubkey]?.name ?: person.searchName ?: person.chatName ?: shortNpub(person.pubkey)

/**
 * People's lists: Messages are the people with a Nostr thread, newest first with unread on top;
 * Contacts are the Signet directory, the cards on this phone and everyone with a private chat,
 * A to Z; Following is the account's public follow list without anyone already above. Anyone
 * blocked, in Signet or on this phone, is in none; Settings › Privacy lists this phone's blocks.
 */
internal fun peopleSections(state: StartState, query: String = "", discovered: Map<String, String?> = emptyMap()): PeopleSections {
    val self = state.account?.pubkey
    val blocked = state.signetContacts.blocked + state.blockedHere.map { it.participant } + listOfNotNull(self)
    val signet = state.signetContacts.contacts.filter { it.pubkey !in blocked }
    val cards = state.contactCards.filter { it.p !in blocked }
    val byKey = linkedMapOf<String, Person>()
    for (c in signet) byKey[c.pubkey] = Person(c.pubkey, givenPersonName(c.pubkey, c.name), signet = true, tier = c.tier, checked = c.checked)
    for (c in cards) byKey[c.p] = byKey[c.p]?.let { it.copy(card = true, name = it.name ?: givenPersonName(c.p, c.name)) }
        ?: Person(c.p, givenPersonName(c.p, c.name), card = true)
    val follows = state.follows.orEmpty().toSet()
    for (peer in follows) {
        if (peer in blocked) continue
        val existing = byKey[peer] ?: Person(peer, null)
        byKey[peer] = existing.copy(follow = true)
    }
    val order = ArrayList<String>()
    if (self != null) {
        for (room in mergeRooms(state.savedRooms, state.roomBookmarks.rooms, true, self)
            .filterNot { it.quiet }.sortedWith(compareByDescending<HomeRoom> { it.openedAt }.thenBy { it.id })) {
            val peer = room.privatePeer ?: continue
            if (peer in blocked || byKey[peer]?.chatId != null) continue
            val person = byKey[peer] ?: Person(peer, null)
            val chatName = directChatName(room.chatLabel, rememberedName = room.label, selfName = state.account?.name)
            byKey[peer] = person.copy(chatId = room.id, chatName = chatName.takeUnless { it == "Private chat" })
        }
        for (thread in state.nostrPeople.threads) {
            if (thread.peer in blocked) continue
            val person = byKey[thread.peer] ?: Person(thread.peer, null)
            val replied = thread.messages.any { it.author == self }
            val known = person.signet || person.card || person.follow || person.chatId != null
            byKey[thread.peer] = person.copy(hasNostrThread = true, unread = thread.unread, last = thread.messages.lastOrNull(),
                request = !known && !replied)
            order += thread.peer
        }
    }
    val profiles = if (state.publicProfiles) state.privateChatProfiles + state.followProfiles else emptyMap()
    val claimed = HashSet<String>()
    fun claim(people: List<Person>) = people.filter { claimed.add(it.pubkey) }
    val messages = claim(order.mapNotNull(byKey::get))
    val contacts = claim(byKey.values.filter { it.signet || it.card || it.chatId != null }
        .sortedWith(compareBy<Person>({ personLabel(it, profiles).lowercase() }, { it.pubkey })))
    // A to Z by the name on their public profile, as on the web; anyone not
    // yet named goes last, by key, and moves up as names arrive.
    val following = claim(byKey.values.filter { it.follow }
        .sortedWith(compareBy<Person>({ profiles[it.pubkey]?.name == null && it.chatName == null },
            { personLabel(it, profiles).lowercase() }, { it.pubkey })))
    val q = query.trim()
    val key = peopleSearchKey(q)
    fun matches(person: Person): Boolean {
        if (q.isEmpty() || person.pubkey == key || person.pubkey in discovered) return true
        return personLabel(person, profiles).contains(q, true) || person.chatName?.contains(q, true) == true ||
            dev.forgesworn.kithmoot.account.npubOf(person.pubkey).startsWith(q, true) || person.pubkey.startsWith(q, true)
    }
    fun matching(people: List<Person>) = people.filter(::matches).map { it.copy(searchName = discovered[it.pubkey]) }
    return PeopleSections(matching(messages), matching(contacts), matching(following))
}

/**
 * Whether Voice and Video can reach [person] on today's plumbing: a private
 * inbox open, and either a Signet-granted contact or someone the account
 * follows (the owner's rule; the view model enforces the same rule in
 * `mayReachContact`). A card alone is not enough.
 */
internal fun canReach(state: StartState, person: Person): Boolean {
    if (!state.contactInbox.ready || person.pubkey in state.signetContacts.blocked || state.blockedHere.any { it.participant == person.pubkey }) return false
    val granted = person.signet && state.signetContacts.status in setOf("ready", "stale")
    return granted || person.pubkey in state.follows.orEmpty()
}

/** What People does: the Signet contact actions, the follow list, the cards on this phone, calls, and Nostr messages. */
data class PeopleActions(
    val setPublicProfiles: (Boolean) -> Unit = {},
    val contacts: SignetContactActions = SignetContactActions(),
    val lookUpFollows: (Boolean) -> Unit = {},
    val lookUpProfiles: (List<String>) -> Unit = {},
    val refreshCards: () -> Unit = {},
    val addCard: (String) -> Unit = {},
    val forgetCard: (String) -> Unit = {},
    val checkBox: (String, String, String, Boolean) -> Unit = { _, _, _, _ -> },
    val showMyCard: () -> Unit = {},
    val dismissMyCard: () -> Unit = {},
    /** Opens or creates the private chat, then starts a call: the microphone on, and the camera too when true. */
    val call: (String, Boolean) -> Unit = { _, _ -> },
    /** Blocks on this phone: never published, and they are not told. They leave People. */
    val block: (String) -> Unit = {},
    /** Opens the room-invite picker for them (design-calm-shell 6.4). */
    val invite: (String) -> Unit = {},
    val enableNostrInbox: (Boolean) -> Unit = {},
    val refreshNostrInbox: () -> Unit = {},
    val markNostrRead: (Set<String>) -> Unit = {},
    val sendNostr: (String, String, String?) -> Unit = { _, _, _ -> },
    val invitePrivateChat: (String, String) -> Unit = { _, _ -> },
    val loadNostrRelays: () -> Unit = {},
    val saveNostrRelays: (List<String>) -> Unit = {},
    val openChat: (String) -> Unit = {},
    val searchNostr: suspend (String) -> List<PeopleSearchResult> = { emptyList() },
    val lookalikeContext: ((pubkey: String, name: String?, nip05: String?) -> dev.forgesworn.kithmoot.ui.PreDecisionContext)? = null,
    val onMarkIdentityChecked: ((pubkey: String, name: String) -> Unit)? = null,
    val onForgetIdentityCheck: ((pubkey: String) -> Unit)? = null,
)

/** One line of the list, in order, so the A to Z strip can point at where a row really sits. */
private sealed interface ListLine {
    val key: String
    data class Heading(val text: String) : ListLine { override val key get() = "heading-$text" }
    data class Row(val person: Person, val section: String) : ListLine { override val key get() = "$section-person-${person.pubkey}" }
    data class Item(override val key: String) : ListLine
}

/**
 * People: the signed-in account's people, and a Nostr conversation with any of them. The list
 * is the whole page on a phone; a tap on a person opens their thread as a full-screen page with
 * its own top bar. Where there is room ([listWidth] set) the list stays and the thread sits beside it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PeopleDestination(
    state: StartState,
    actions: PeopleActions,
    insets: WindowInsets = TopAppBarDefaults.windowInsets,
    accountButton: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
    /** Opens with this person's thread; for previews and captures. */
    initialSelected: String? = null,
    /** Opens Settings, for the bar that says Nostr networking is off. */
    onOpenSettings: () -> Unit = {},
    /** Set to put the list and the thread side by side; null is one pane. */
    listWidth: androidx.compose.ui.unit.Dp? = null,
    /** Whether a thread fills the page, so the shell can step its bottom bar out of the way. */
    onThreadShown: (Boolean) -> Unit = {},
    now: () -> Long = { System.currentTimeMillis() / 1000 },
    /** Whether the phone has a network; the inbox line says so when it has not. */
    online: Boolean = rememberOnline(),
) {
    var query by rememberSaveable(state.account?.pubkey) { mutableStateOf("") }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var thread by rememberSaveable(state.account?.pubkey) { mutableStateOf(initialSelected) }
    var infoOpen by rememberSaveable(state.account?.pubkey) { mutableStateOf(false) }
    var inviteFor by rememberSaveable(state.account?.pubkey) { mutableStateOf<String?>(null) }
    var relaysOpen by rememberSaveable { mutableStateOf(false) }
    var addOpen by rememberSaveable { mutableStateOf(false) }
    var cardsOpen by rememberSaveable { mutableStateOf(false) }
    var linkOpen by rememberSaveable { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var notice by remember(state.account?.pubkey) { mutableStateOf("") }
    val canSearchNostr = state.account != null && state.publicProfiles && state.accountNetworkMode == AccountNetworkMode.NOSTR
    var submitted by remember(state.account?.pubkey, canSearchNostr) { mutableStateOf<String?>(null) }
    var publicResults by remember(state.account?.pubkey, canSearchNostr, query) { mutableStateOf<List<PeopleSearchResult>>(emptyList()) }
    var searchNote by remember(state.account?.pubkey, canSearchNostr, query) { mutableStateOf("") }
    var lastSearch by remember { mutableStateOf(-1_500L) }
    LaunchedEffect(state.account?.pubkey, canSearchNostr, submitted) {
        val term = submitted ?: return@LaunchedEffect
        if (!canSearchNostr) return@LaunchedEffect
        val address = peopleSearchAddress(term)
        searchNote = if (address == null) "Searching Nostr…" else "Looking up Nostr address…"
        try {
            publicResults = actions.searchNostr(term)
            searchNote = when {
                publicResults.isNotEmpty() -> ""
                address != null -> "No profile found for that Nostr address."
                else -> "No matching Nostr profiles found."
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { searchNote = if (address == null) "The Nostr search relay could not be reached. Try again."
            else "Could not look up that Nostr address. Try again." }
        submitted = null
    }
    val twoPane = listWidth != null
    val shown = thread != null && !twoPane
    androidx.compose.runtime.SideEffect { onThreadShown(shown) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { onThreadShown(false) } }

    val sorted = peopleSections(state, query, publicResults.associate { it.pubkey to it.profile?.name })
    val everyone = peopleSections(state).let { it.messages + it.contacts + it.following }.associateBy { it.pubkey }
    val localKeys = (sorted.messages + sorted.contacts + sorted.following).mapTo(HashSet()) { it.pubkey }
    val blocked = state.signetContacts.blocked + state.blockedHere.map { it.participant }
    val pastedKey = peopleSearchKey(query.trim())?.takeIf { it !in everyone && it !in blocked && it != state.account?.pubkey }
    val discovered = publicResults.filter { it.pubkey !in localKeys && it.pubkey !in blocked && it.pubkey != state.account?.pubkey }
        .map { Person(it.pubkey, it.profile?.name, publicResult = true, address = it.profile?.nip05) }
        .ifEmpty { listOfNotNull(pastedKey?.let { Person(it, null, publicResult = true) }) }
    // Someone blocked leaves People, and their thread closes with a line in the list's status.
    val blockedOpen = thread?.takeIf { it in blocked }
    LaunchedEffect(blockedOpen) {
        if (blockedOpen != null) { thread = null; infoOpen = false }
    }
    // Back: Contact info first, then the thread, then People itself. A menu or sheet takes its own back first.
    PredictiveBackHandler(enabled = thread != null && inviteFor == null && !relaysOpen) { progress ->
        try {
            progress.collect { }
            if (infoOpen) infoOpen = false else thread = null
        } catch (cancelled: CancellationException) { /* the gesture was abandoned: stay put */ }
    }
    val inbox = state.nostrPeople
    LaunchedEffect(state.account?.pubkey) { actions.loadNostrRelays() }

    fun openThread(key: String, showInfo: Boolean) {
        thread = key
        infoOpen = showInfo
        notice = ""
        if (canSearchNostr && key == pastedKey && submitted == null && publicResults.none { it.pubkey == key }) submitted = key
    }

    val listPane: @Composable (Modifier) -> Unit = { paneModifier ->
        PeopleList(state, actions, sorted, discovered, query, { query = it }, searchOpen, { searchOpen = it },
            canSearchNostr, searchNote, { searchNote = it }, { submitted = it }, submitted, lastSearch, { lastSearch = it },
            thread, notice, insets, accountButton, now, online, onOpen = { key -> openThread(key, false) },
            onInfo = { key -> openThread(key, true) },
            onBlock = { key, name -> actions.block(key); notice = PeopleWords.blockedHere(name) },
            onSetUp = { relaysOpen = true }, onAdd = { addOpen = true }, onLink = { linkOpen = true }, modifier = paneModifier)
    }
    val detail: @Composable (Modifier) -> Unit = { paneModifier ->
        val peer = thread
        if (peer == null) Box(paneModifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.Center) {
            Text(PeopleWords.PICK_SOMEONE, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            val selected = everyone[peer] ?: discovered.find { it.pubkey == peer } ?: Person(peer, null)
            val result = publicResults.find { it.pubkey == peer }?.takeUnless { selected.request }
            val person = selected.copy(searchName = result?.profile?.name, about = result?.about, address = result?.profile?.nip05)
            val profiles = if (state.publicProfiles && !person.request) state.privateChatProfiles + state.followProfiles else emptyMap()
            val label = personLabel(person, profiles)
            val profile = result?.profile ?: profiles[peer]
            val threadInsets = if (twoPane) insets else insets
            val pane: @Composable (Modifier) -> Unit = { m ->
                PeopleThreadPane(state, person, label, profile, actions, onBack = if (twoPane) null else ({ thread = null }),
                    onContactInfo = { infoOpen = true }, onInvite = { inviteFor = peer }, onSetUp = { relaysOpen = true },
                    onOpenSettings = onOpenSettings, insets = threadInsets, now = now, modifier = m)
            }
            val info: @Composable (Modifier) -> Unit = { m ->
                PeopleContactInfo(person, label, profile, actions, onBack = { infoOpen = false }, onInvite = { inviteFor = peer },
                    insets = threadInsets, modifier = m)
            }
            if (twoPane && infoOpen) Row(paneModifier.fillMaxSize()) {
                pane(Modifier.weight(1f).fillMaxHeight())
                androidx.compose.material3.VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                info(Modifier.width(360.dp).fillMaxHeight())
            } else if (infoOpen) info(paneModifier) else pane(paneModifier)
        }
    }
    if (twoPane) Row(modifier.fillMaxSize()) {
        listPane(Modifier.width(listWidth!!).fillMaxHeight())
        androidx.compose.material3.VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        detail(Modifier.weight(1f).fillMaxHeight())
    } else if (thread != null) detail(modifier) else listPane(modifier)

    // A person blocked from their thread: say so in the list.
    val blockedNotice = blockedOpen?.let { key -> personLabel(everyone[key] ?: Person(key, null), emptyMap()) }
    LaunchedEffect(blockedNotice) { if (blockedNotice != null) notice = PeopleWords.blockedHere(blockedNotice) }

    inviteFor?.let { peer ->
        val person = everyone[peer] ?: discovered.find { it.pubkey == peer } ?: Person(peer, null)
        val label = personLabel(person, if (state.publicProfiles && !person.request) state.privateChatProfiles + state.followProfiles else emptyMap())
        InviteMenu(state, person, label, actions, onSetUp = { relaysOpen = true }, onDismiss = { inviteFor = null })
    }
    if (relaysOpen) InboxRelaysSheet(state, actions) { relaysOpen = false }
    if (addOpen) AddContactSheet(
        onDismiss = { addOpen = false },
        onPaste = { addOpen = false; cardsOpen = true },
        onScan = { addOpen = false; scanning = true },
        onLink = { addOpen = false; linkOpen = true },
        onShowMyCard = { addOpen = false; actions.showMyCard(); cardsOpen = true },
        signedIn = state.account != null,
    )
    if (cardsOpen) ModalBottomSheet(
        onDismissRequest = { cardsOpen = false; actions.dismissMyCard() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        dev.forgesworn.kithmoot.ui.room.ContactCardsSheet(
            contacts = state.contactCards, status = state.contactCardStatus, myCard = state.myAccountCard,
            canShowCard = state.account != null, onAdd = actions.addCard, onForget = actions.forgetCard,
            readRelays = state.relays, onCheckBox = actions.checkBox, onShowMyCard = actions.showMyCard,
            onDone = { cardsOpen = false; actions.dismissMyCard() },
            relaysOnCard = "your relays",
        )
    }
    if (linkOpen) dev.forgesworn.kithmoot.ui.settings.SettingsSheet("Link Signet contacts", { linkOpen = false }) {
        SignetLinkSection(state, actions.contacts)
    }
    if (scanning) androidx.compose.ui.window.Dialog(onDismissRequest = { scanning = false }) {
        Surface(shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Scan a QR code", style = MaterialTheme.typography.titleLarge)
                Text("Point the camera at someone's contact card. It is kept on this phone only.")
                dev.forgesworn.kithmoot.ui.qr.QrScanner(
                    accept = { it.trim().length in 1..8192 },
                    onDecoded = { scanning = false; actions.addCard(it.trim()); cardsOpen = true },
                    prompt = "KithMoot needs the camera to scan a contact card.",
                )
                TextButton({ scanning = false }, Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
            }
        }
    }
}

/** How long the list must sit still before its rows' names are looked up. */
private const val PROFILE_SETTLE_MS = 350L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PeopleList(
    state: StartState, actions: PeopleActions, sections: PeopleSections, discovered: List<Person>,
    query: String, onQuery: (String) -> Unit, searchOpen: Boolean, onSearchOpen: (Boolean) -> Unit,
    canSearchNostr: Boolean, searchNote: String, onSearchNote: (String) -> Unit, onSubmit: (String?) -> Unit, submitted: String?,
    lastSearch: Long, onLastSearch: (Long) -> Unit, openThread: String?, notice: String,
    insets: WindowInsets, accountButton: (@Composable () -> Unit)?, now: () -> Long, online: Boolean, onOpen: (String) -> Unit,
    onInfo: (String) -> Unit, onBlock: (String, String) -> Unit,
    onSetUp: () -> Unit, onAdd: () -> Unit, onLink: () -> Unit, modifier: Modifier,
) {
    val listState = rememberLazyListState()
    val self = state.account?.pubkey
    // Names arrive while the list is read; a row under the finger keeps its place until
    // scrolling stops, then the list settles A to Z. Messages are never held: what was read shows.
    var heldFollowing by remember { mutableStateOf<List<String>?>(null) }
    val followingOrder = holdOrder(heldFollowing, sections.following.map { it.pubkey }, listState.isScrollInProgress)
    androidx.compose.runtime.SideEffect { heldFollowing = followingOrder }
    val followingByKey = sections.following.associateBy { it.pubkey }
    val following = followingOrder.mapNotNull(followingByKey::get)

    val followingShown = state.publicProfiles && !(state.followsLoading && state.follows == null) &&
        !(state.followsError != null && state.follows == null)
    val term = peopleSearchQuery(query)
    val nobody = sections.messages.isEmpty() && sections.contacts.isEmpty() && following.isEmpty()
    val lines = ArrayList<ListLine>()
    lines += ListLine.Item("inbox-line")
    lines += ListLine.Item("notes")
    if (nobody && query.isBlank()) lines += ListLine.Item("empty")
    if (sections.messages.isNotEmpty()) { lines += ListLine.Heading(PeopleWords.MESSAGES); sections.messages.forEach { lines += ListLine.Row(it, "message") } }
    if (sections.contacts.isNotEmpty()) { lines += ListLine.Heading(PeopleWords.CONTACTS); sections.contacts.forEach { lines += ListLine.Row(it, "contact") } }
    if (!state.publicProfiles) { lines += ListLine.Heading(PeopleWords.FOLLOWING); lines += ListLine.Item("following-off") }
    else if (state.followsLoading && state.follows == null) { lines += ListLine.Heading(PeopleWords.FOLLOWING); lines += ListLine.Item("following-loading") }
    else if (state.followsError != null && state.follows == null) { lines += ListLine.Heading(PeopleWords.FOLLOWING); lines += ListLine.Item("following-error") }
    else if (following.isNotEmpty()) { lines += ListLine.Heading(PeopleWords.FOLLOWING); following.forEach { lines += ListLine.Row(it, "follow") } }
    if (discovered.isNotEmpty()) { lines += ListLine.Heading(PeopleWords.ON_NOSTR); discovered.forEach { lines += ListLine.Row(it, "nostr") } }
    if (canSearchNostr && term != null && (peopleSearchKey(term) == null || discovered.isEmpty())) lines += ListLine.Item("search-row")
    if (searchNote.isNotEmpty() || notice.isNotEmpty() || query.isNotBlank() && nobody && discovered.isEmpty()) lines += ListLine.Item("search-status")

    // The A to Z strip: where each character's first row sits in the list.
    val indexProfiles = if (state.publicProfiles) state.privateChatProfiles + state.followProfiles else emptyMap()
    val indexLabels = ArrayList<String>()
    val indexPositions = ArrayList<Int>()
    lines.forEachIndexed { at, line ->
        if (line is ListLine.Row && (line.section == "contact" || line.section == "follow")) {
            indexLabels += personLabel(line.person.copy(searchName = null), indexProfiles); indexPositions += at
        }
    }
    val indexTargets = peopleIndexTargets(indexLabels, indexPositions)
    val showIndex = query.isEmpty() && indexLabels.size >= PEOPLE_INDEX_MIN_PEOPLE
    val indexScope = androidx.compose.runtime.rememberCoroutineScope()

    // The follow list once per account, and the cards on this phone, when People opens.
    LaunchedEffect(state.account?.pubkey, state.publicProfiles) { actions.lookUpFollows(false) }
    LaunchedEffect(Unit) { actions.refreshCards() }
    // Names and pictures for the rows on screen only, once the list settles. A message request's
    // sender is never asked about, until the account has written to them (P6).
    val requests = (sections.messages).filter { it.request }.mapTo(HashSet()) { it.pubkey }
    LaunchedEffect(listState, state.account?.pubkey, state.publicProfiles) {
        if (!state.publicProfiles) return@LaunchedEffect
        snapshotFlow {
            listState.layoutInfo.visibleItemsInfo.mapNotNull {
                (it.key as? String)?.takeUnless { key -> key.startsWith("nostr-person-") }
                    ?.substringAfter("-person-", "")?.takeIf { key -> key.isNotEmpty() }
            }
        }
            .collectLatest { keys -> delay(PROFILE_SETTLE_MS); keys.filter { it !in requests }.takeIf { it.isNotEmpty() }?.let(actions.lookUpProfiles) }
    }

    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("People", style = dev.forgesworn.kithmoot.ui.theme.cappedTitleStyle(), maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() }) },
            actions = {
                IconButton({ if (searchOpen) { onQuery(""); onSubmit(null) }; onSearchOpen(!searchOpen) }, Modifier.size(48.dp)) {
                    Icon(if (searchOpen) Icons.Filled.Close else Icons.Filled.Search, if (searchOpen) "Close search" else "Search people")
                }
                IconButton(onAdd, Modifier.size(48.dp)) { Icon(Icons.Outlined.PersonAdd, "Add a contact") }
                accountButton?.invoke()
            },
            windowInsets = insets,
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        )
        if (searchOpen || query.isNotEmpty()) Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                OutlinedTextField(query, { onQuery(it); onSubmit(null) }, Modifier.fillMaxWidth().padding(bottom = 8.dp), singleLine = true,
                    label = { Text("Find a person") },
                    placeholder = { Text("Name, Nostr address or npub") },
                    trailingIcon = { if (query.isNotEmpty()) IconButton({ onQuery(""); onSubmit(null) }) { Icon(Icons.Filled.Close, "Clear search") } })
            }
        }
        Box(Modifier.fillMaxSize().imePadding()) {
        LazyColumn(Modifier.fillMaxSize(), state = listState,
            contentPadding = PaddingValues(start = 8.dp, end = if (showIndex) 32.dp else 8.dp, top = 4.dp, bottom = 32.dp)) {
            items(lines, key = { it.key }) { line ->
                when (line) {
                    is ListLine.Heading -> PeopleHeading(line.text)
                    is ListLine.Row -> MessageOrPersonRow(state, line.person, line.section == "message", self, now, open = openThread == line.person.pubkey,
                        onClick = { onOpen(line.person.pubkey) }, onInfo = { onInfo(line.person.pubkey) },
                        onBlock = { name -> onBlock(line.person.pubkey, name) })
                    is ListLine.Item -> when (line.key) {
                        "inbox-line" -> inboxLine(state, online)?.let { (words, action) ->
                            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(words, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                when (action) {
                                    BarAction.TURN_ON_INBOX -> TextButton({ actions.enableNostrInbox(true) }, Modifier.heightIn(min = 48.dp)) { Text("Turn on") }
                                    BarAction.SET_UP -> TextButton(onSetUp, Modifier.heightIn(min = 48.dp)) { Text(PeopleWords.SET_UP) }
                                    else -> if (words == PeopleWords.INBOX_ALLOW_DECRYPT)
                                        TextButton(actions.refreshNostrInbox, Modifier.heightIn(min = 48.dp)) { Text(PeopleWords.TRY_AGAIN) }
                                }
                            }
                        }
                        "notes" -> Column(Modifier.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            state.contactsError?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                            state.signetContacts.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                            if (state.signetContacts.status == "stale") Text("Showing saved contact names. Link Signet again to update them.",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (state.contactInbox.pending > 0) Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(if (state.contactInbox.pending == 1) "1 invitation waiting to send." else "${state.contactInbox.pending} invitations waiting to send.",
                                    Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                TextButton(actions.contacts.retry, Modifier.heightIn(min = 48.dp), enabled = state.contactInbox.ready) { Text("Try again") }
                            }
                        }
                        "empty" -> Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("No contacts yet.", style = MaterialTheme.typography.titleMedium)
                            Button(onAdd, Modifier.heightIn(min = 48.dp)) { Text("Add a contact") }
                            OutlinedButton(onLink, Modifier.heightIn(min = 48.dp), enabled = state.account != null) { Text("Link Signet contacts") }
                        }
                        "following-off" -> Column(Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
                            if (state.accountNetworkMode == AccountNetworkMode.NOSTR) {
                                Text(PeopleWords.FOLLOWING_OFF, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                TextButton({ actions.setPublicProfiles(true) }, Modifier.heightIn(min = 48.dp)) { Text(PeopleWords.TURN_ON_PROFILES) }
                            } else Text("Public profiles are paused while Nostr networking is off.", style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        "following-loading" -> Column(Modifier.padding(horizontal = 8.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Looking for the people you follow…", style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                        "following-error" -> Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(state.followsError.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            TextButton({ actions.lookUpFollows(true) }, Modifier.heightIn(min = 48.dp)) { Text("Try again") }
                        }
                        "search-row" -> Column(Modifier.fillMaxWidth().heightIn(min = 56.dp)
                            .clickable(role = Role.Button, enabled = submitted == null) {
                                val at = android.os.SystemClock.elapsedRealtime()
                                if (at - lastSearch >= 1_500) { onLastSearch(at); onSubmit(term) } else onSearchNote("Wait a moment and try again.")
                            }.padding(horizontal = 8.dp, vertical = 8.dp), verticalArrangement = Arrangement.Center) {
                            val address = term?.let(::peopleSearchAddress)
                            Text(if (address == null) PeopleWords.searchRow(query.trim()) else "Look up ${address.value}",
                                style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(if (address == null) PeopleWords.SEARCH_SUB else "Asks ${address.domain}",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        "search-status" -> Text(searchNote.ifEmpty { notice.ifEmpty { "No matching contacts or conversations." } },
                            Modifier.padding(horizontal = 8.dp, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite })
                    }
                }
            }
        }
        if (showIndex) PeopleIndexStrip(indexTargets, { index -> indexScope.launch { listState.scrollToItem(index) } },
            Modifier.align(Alignment.CenterEnd))
        }
    }
}

@Composable
private fun PeopleHeading(text: String) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(start = 8.dp, top = 12.dp, bottom = 4.dp).semantics { heading() })
}

/** A person's row. Under Messages it carries the newest words, the time and an unread count. */
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun MessageOrPersonRow(state: StartState, person: Person, message: Boolean, self: String?, now: () -> Long, open: Boolean, onClick: () -> Unit,
    onInfo: () -> Unit, onBlock: (String) -> Unit) {
    val profiles = if (state.publicProfiles && !person.publicResult && !person.request) state.privateChatProfiles + state.followProfiles else emptyMap()
    val label = personLabel(person, profiles)
    val profile = profiles[person.pubkey]
    val subline = if (message) {
        if (person.request) PeopleWords.REQUEST else person.last?.let { previewOf(it, self.orEmpty()) }
    } else personSubline(person)
    // The row menu: a long press, and for TalkBack the same two choices as custom actions (a tap is Open).
    var menuOpen by remember { mutableStateOf(false) }
    Box {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
        .then(if (open) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier)
        .heightIn(min = 64.dp).combinedClickable(role = Role.Button, onLongClick = { menuOpen = true }, onClick = onClick)
        .semantics(mergeDescendants = true) {
            if (person.unread > 0) stateDescription = "${person.unread} unread"
            customActions = listOf(
                CustomAccessibilityAction(PeopleWords.CONTACT_INFO) { onInfo(); true },
                CustomAccessibilityAction(PeopleWords.block(label)) { onBlock(label); true },
            )
        }
        .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        PersonAvatar(person.pubkey, label, profile)
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            subline?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        if (message) Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            person.last?.let { Text(rowTime(it.sentAt, now()), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (person.unread > 0) Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) {
                Text("${person.unread}", Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
    DropdownMenu(menuOpen, { menuOpen = false }) {
        DropdownMenuItem({ Text(PeopleWords.OPEN) }, { menuOpen = false; onClick() })
        DropdownMenuItem({ Text(PeopleWords.CONTACT_INFO) }, { menuOpen = false; onInfo() })
        DropdownMenuItem({ Text(PeopleWords.block(label), color = MaterialTheme.colorScheme.error) }, { menuOpen = false; onBlock(label) })
    }
    }
}

/** Invite to KithMoot: a private chat or a room. Disabled choices say why, in words. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InviteMenu(state: StartState, person: Person, label: String, actions: PeopleActions, onSetUp: () -> Unit, onDismiss: () -> Unit) {
    val isBlocked = person.pubkey in state.signetContacts.blocked || state.blockedHere.any { it.participant == person.pubkey }
    val reach = canReach(state, person)
    val encrypts = state.account?.method in setOf("local", "nip55", "bunker")
    val chatReason = when {
        isBlocked -> PeopleWords.INVITE_BLOCKED
        !encrypts -> PeopleWords.INVITE_NEEDS_ENCRYPT
        else -> null
    }
    // Without inbox relays of your own the invitation could not be answered: set them up first, before the sender is called.
    val needsRelays = person.chatId == null && state.dmRelays?.isEmpty() == true
    val roomReason = when {
        isBlocked -> PeopleWords.INVITE_BLOCKED
        !reach -> PeopleWords.INVITE_ROOM_KNOWN_ONLY
        else -> null
    }
    val lookalikeCtx = remember(person.pubkey, label, person.address, state.localIdentityChecks, state.signetContacts, state.contactCards) {
        if (person.chatId != null) null
        else actions.lookalikeContext?.invoke(person.pubkey, if (person.request) null else label, person.address)
            ?.takeIf { it.requiresConfirmation }
    }
    var confirmingLookalike by remember(person.pubkey) { mutableStateOf(false) }
    fun startPrivateChat() {
        onDismiss()
        if (needsRelays) { onSetUp(); return }
        // An existing chat is opened, with no note and no new invitation. A new one goes by the
        // private-chat route for contacts and follows, and by the paired node for anyone else.
        when {
            person.chatId != null -> actions.openChat(person.chatId)
            reach -> actions.contacts.message(person.pubkey)
            else -> actions.invitePrivateChat(person.pubkey, label)
        }
    }
    if (confirmingLookalike && lookalikeCtx != null) {
        dev.forgesworn.kithmoot.ui.IdentityInspectDialog(
            context = lookalikeCtx,
            title = "Check identity before starting private chat",
            onDismiss = { confirmingLookalike = false; onDismiss() },
            onMarkChecked = actions.onMarkIdentityChecked,
            onForgetCheck = actions.onForgetIdentityCheck,
            proceedLabel = "Start private chat anyway",
            onProceed = { confirmingLookalike = false; startPrivateChat() },
        )
        return
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(PeopleWords.inviteHeading(label), style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp).semantics { heading() })
            InviteChoice(PeopleWords.INVITE_CHAT, chatReason ?: if (person.chatId != null) PeopleWords.INVITE_CHAT_EXISTS
                else if (needsRelays) PeopleWords.INVITE_SET_UP else PeopleWords.inviteChatStarts(label), chatReason == null) {
                if (person.chatId == null && !needsRelays && lookalikeCtx != null) {
                    confirmingLookalike = true
                } else {
                    startPrivateChat()
                }
            }
            InviteChoice(PeopleWords.INVITE_ROOM, roomReason ?: PeopleWords.INVITE_ROOM_SUB, roomReason == null) { onDismiss(); actions.invite(person.pubkey) }
            Text(PeopleWords.inviteNote(label), Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun InviteChoice(title: String, sub: String, enabled: Boolean, onClick: () -> Unit) {
    val tint = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
    Column(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .semantics(mergeDescendants = true) {}.padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.Center) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = tint)
        Text(sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Where the account's Nostr inbox relays are published; opened over People so a draft survives. */
@Composable
private fun InboxRelaysSheet(state: StartState, actions: PeopleActions, onDone: () -> Unit) {
    LaunchedEffect(Unit) { actions.loadNostrRelays() }
    dev.forgesworn.kithmoot.ui.settings.SettingsSheet("Nostr inbox relays", onDone) {
        Text("Choose one to three public Nostr relays that accept encrypted messages for your account. Publishing lets other Nostr apps find your inbox for messages and invitations. The relay addresses will be public.")
        var relays by remember(state.account?.pubkey, state.dmRelays) { mutableStateOf(dev.forgesworn.kithmoot.account.nostrInboxRelayDraft(state.dmRelays)) }
        OutlinedTextField(relays, { relays = it }, label = { Text("Published inbox relays") }, maxLines = 4,
            modifier = Modifier.fillMaxWidth(), enabled = !state.profileBusy && state.dmRelays != null)
        if (state.dmRelays?.isEmpty() == true) Text("Public defaults are ready. Publish them, or edit the list first.")
        if (!state.profileBusy) dev.forgesworn.kithmoot.account.inboxRelaySwap(relays)?.let { swap ->
            Text("${swap.text} Publish the list after changing it.")
            TextButton({ relays = swap.draft }) { Text(swap.label) }
        }
        if (state.profileBusy) Text("Checking or publishing your inbox relays…")
        state.profileMessage?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        if (!state.profileBusy && state.dmRelays == null) TextButton(actions.loadNostrRelays) { Text("Retry lookup") }
        Button({ actions.saveNostrRelays(relays.split(Regex("[,\\s]+")).filter(String::isNotBlank)) },
            enabled = !state.profileBusy && state.dmRelays != null && relays.isNotBlank()) { Text("Publish relays") }
    }
}

/** Add a contact (design-calm-shell 6.1): paste a card, scan one, link Signet, or show your own. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddContactSheet(onDismiss: () -> Unit, onPaste: () -> Unit, onScan: () -> Unit, onLink: () -> Unit,
    onShowMyCard: () -> Unit, signedIn: Boolean) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            Text("Add a contact", style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp).semantics { heading() })
            AddItem(Icons.Outlined.ContentPaste, "Paste a contact card or its link", onPaste)
            AddItem(Icons.Outlined.QrCodeScanner, "Scan a QR code", onScan)
            if (signedIn) AddItem(Icons.Outlined.Link, "Link Signet contacts", onLink)
            if (signedIn) AddItem(Icons.Outlined.Badge, "Show my card", onShowMyCard)
        }
    }
}

@Composable
private fun AddItem(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
    }
}

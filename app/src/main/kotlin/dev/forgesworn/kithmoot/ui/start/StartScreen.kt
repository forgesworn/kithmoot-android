package dev.forgesworn.kithmoot.ui.start

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.em
import dev.forgesworn.kithmoot.protocol.conferenceEnded
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.forgesworn.kithmoot.account.AccountRoom
import dev.forgesworn.kithmoot.account.ChatGroupEdit
import dev.forgesworn.kithmoot.storage.SavedRoomSummary
import dev.forgesworn.kithmoot.relay.RoomRoute
import dev.forgesworn.kithmoot.ui.StartState
import dev.forgesworn.kithmoot.ui.qr.QrScanner
import dev.forgesworn.kithmoot.session.ConferenceLength
import dev.forgesworn.kithmoot.session.NewRoomCallMode
import dev.forgesworn.kithmoot.ui.theme.LocalTextSizeSetting
import kotlin.math.roundToInt

/**
 * Home: one destination with two states (design-home-rooms.md section 4).
 * Somebody with rooms taps the one that matters; somebody with none starts a
 * room and sends its link.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StartScreen(
    state: StartState,
    onRoomNameChanged: (String) -> Unit,
    onJoinUrlChanged: (String) -> Unit,
    onRelaysChanged: (String) -> Unit,
    onAnonymousModeChanged: (Boolean) -> Unit,
    onPersistentGroupChanged: (Boolean) -> Unit,
    onStartRoom: (NewRoomCallMode) -> Unit,
    onStartNearby: ((RoomRoute) -> Unit)? = null,
    onRecoverNativeCreation: () -> Unit = {},
    onConferenceLengthChanged: (ConferenceLength) -> Unit = {},
    onRoomDestructChanged: (Boolean) -> Unit = {},
    onRoomDurationChanged: (Int) -> Unit = {},
    onJoin: () -> Unit,
    onJoinNearby: ((String, RoomRoute) -> Unit)? = null,
    onReopen: (String) -> Unit,
    onForget: (String) -> Unit,
    onProject: (String, String) -> Unit,
    onPin: (String, Boolean) -> Unit = { _, _ -> },
    onChatGroupEdit: (ChatGroupEdit) -> Unit = {},
    onRoomRoute: (String, dev.forgesworn.kithmoot.relay.RoomRoute) -> Unit = { _, _ -> },
    onPairBothy: (String, String) -> Unit = { _, _ -> },
    onDisconnectBothy: (String) -> Unit = {},
    onRevokeBothyGuests: (String) -> Unit = {},
    onPairStandaloneWok: (String, String) -> Unit = { _, _ -> },
    onDisconnectStandaloneWok: (String) -> Unit = {},
    onRetryStorage: () -> Unit,
    onResetStorage: () -> Unit,
    modifier: Modifier = Modifier,
    /** Kept for callers that still build it; home no longer shows an account
     *  entry point itself (Q6) - the account lives in Settings and the
     *  sign-in sheet, both hosted above this screen. */
    account: AccountActions = AccountActions.None,
    onAddOfferedCard: () -> Unit = {},
    onDismissCardOffer: () -> Unit = {},
    projects: ProjectActions = ProjectActions(),
    accountRooms: AccountRoomActions = AccountRoomActions(),
    /** Offers, when a room is removed from this phone, to delete the files this phone sent there. */
    sentFiles: dev.forgesworn.kithmoot.ui.SentFileActions? = null,
    /** The docked call's room: forgetting it from under the call would strand it. */
    callRoomId: String? = null,
    onStopOpening: () -> Unit = {},
    onRoomDiagnostics: (() -> Unit)? = null,
    onRoomListDiagnostics: (() -> Unit)? = null,
    onOpenProjects: () -> Unit = {},
    onAddRoomToProject: (String) -> Unit = {},
    onShareInvite: (String) -> Unit = {},
    onSignIn: () -> Unit = {},
    /** VMLS rooms (P3-03b-3 decision 21), shown beside saved rooms. */
    vmlsRooms: (@Composable () -> Unit)? = null,
    /** Removes one self-destructed room's row. */
    onDismissTombstone: (String) -> Unit = {},
    /** The room open beside this list on a tablet, shown selected. */
    selectedRoomId: String? = null,
    /** A row's Notifications: which messages tell this person, and a timed mute. */
    roomNotify: dev.forgesworn.kithmoot.ui.room.RoomNotifyActions? = null,
    /** The account button at the end of the Chats bar; null where the rail carries it. */
    accountButton: (@Composable () -> Unit)? = null,
    /** The Chats bar's insets: none under a dock or banner that already cleared the status bar. */
    topBarInsets: WindowInsets = TopAppBarDefaults.windowInsets,
    /** Goes to People to pick someone, for the New sheet's "Message a contact…"; null when People is not offered. */
    onMessageContact: (() -> Unit)? = null,
    /** A private-chat invitation's Accept (opens it) and Decline (forgets it on this device). */
    onAcceptInvitation: (String) -> Unit = {},
    onDeclineInvitation: (String) -> Unit = {},
    onDeclineAndBlockInvitation: (String) -> Unit = {},
    onInvitationContext: ((dev.forgesworn.kithmoot.account.ContactInvitation) -> dev.forgesworn.kithmoot.ui.PreDecisionContext)? = null,
    onMarkIdentityChecked: ((pubkey: String, name: String) -> Unit)? = null,
    onForgetIdentityCheck: ((pubkey: String) -> Unit)? = null,
) {
    val startView = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(startView, state.joiningNearby) {
        startView.keepScreenOn = state.joiningNearby
        onDispose { startView.keepScreenOn = false }
    }
    val context = LocalContext.current
    val is24Hour = remember { android.text.format.DateFormat.is24HourFormat(context) }
    val zone = remember { java.time.ZoneId.systemDefault() }
    val locale = remember { java.util.Locale.getDefault() }
    val prefs = remember { context.getSharedPreferences("kithmoot.display", android.content.Context.MODE_PRIVATE) }

    // Ended starts folded; the fold's state is this device's, not the room's.
    val foldOpen = remember { mutableStateMapOf(
        HomeSection.ENDED to prefs.getBoolean(foldPreference(HomeSection.ENDED), false),
    ) }
    var query by rememberSaveable { mutableStateOf("") }
    var projectTab by rememberSaveable { mutableStateOf(prefs.getString("projectTab", "") ?: "") }
    var newRoomOpen by rememberSaveable { mutableStateOf(false) }
    var forgetting by remember { mutableStateOf<SavedRoomSummary?>(null) }
    var filing by remember { mutableStateOf<SavedRoomSummary?>(null) }
    var filedAs by remember { mutableStateOf("") }
    var connectionRoom by remember { mutableStateOf<SavedRoomSummary?>(null) }
    var notifyRoom by remember { mutableStateOf<String?>(null) }
    var pairingRoom by remember { mutableStateOf<SavedRoomSummary?>(null) }
    var pairingCode by remember { mutableStateOf("") }
    var scanningPairingCode by remember { mutableStateOf(false) }
    var disconnectingRoom by remember { mutableStateOf<SavedRoomSummary?>(null) }
    var revokingRoom by remember { mutableStateOf<SavedRoomSummary?>(null) }
    var wokRoom by remember { mutableStateOf<SavedRoomSummary?>(null) }
    var wokUrl by remember { mutableStateOf("") }
    var disconnectingWokRoom by remember { mutableStateOf<SavedRoomSummary?>(null) }
    var removingAccountRoom by remember { mutableStateOf<AccountRoom?>(null) }
    var resetting by remember { mutableStateOf(false) }

    val enabled = !state.busy && !state.loadingRooms && !state.storageError
    val signedIn = state.account != null

    val chatLayout = state.chatLayout.takeUnless { state.account == null || state.anonymousMode }
    var managingChatGroups by remember(state.account?.pubkey) { mutableStateOf(false) }
    var movingChat by remember(state.account?.pubkey, state.anonymousMode) { mutableStateOf<String?>(null) }
    var choosingPair by remember(state.account?.pubkey, state.anonymousMode) { mutableStateOf<String?>(null) }
    var groupingPair by remember(state.account?.pubkey, state.anonymousMode) { mutableStateOf<Pair<String, String>?>(null) }
    val homeRooms = remember(state.savedRooms, state.roomBookmarks.rooms, state.account?.pubkey, state.projects, state.anonymousMode, chatLayout?.pins) {
        mergeRooms(listedRooms(state.savedRooms, state.account?.pubkey), state.roomBookmarks.rooms, signedIn, state.account?.pubkey,
            if (state.anonymousMode) dev.forgesworn.kithmoot.account.ProjectAccountSnapshot() else state.projects)
            .map { room -> chatLayout?.pins?.get(room.id)?.let { room.copy(pinned = it) } ?: room }
    }
    val returning = isReturning(homeRooms, signedIn, state.destructTombstones.size) ||
        state.savedSignerUnavailable || state.retainedAccount != null
    fun activity(room: HomeRoom) = state.latestMessageTimes[room.id]?.let { RoomActivity(it, null, false, 0, 0, emptyList()) }
    val sortedIds = remember(homeRooms, state.latestMessageTimes) { sortByActivity(homeRooms, ::activity).map { it.id } }
    var previousOrder by rememberSaveable { mutableStateOf<List<String>?>(null) }
    val listState = rememberLazyListState()
    val chatDrag = remember(state.account?.pubkey, state.anonymousMode) { ChatGroupDrag() }
    // The full hold-order rule (design-home-rooms.md section 6) also freezes
    // while a row's menu is open or the list has focus, and releases on
    // TalkBack's own schedule; this covers the scrolling case, the one a
    // finger notices most, and is simplest to build without wiring a shared
    // "any menu open" signal through every row.
    val held = listState.isScrollInProgress || chatDrag.source != null
    val orderedIds = holdOrder(previousOrder, sortedIds, held)
    SideEffect { previousOrder = orderedIds }
    val now = System.currentTimeMillis() / 1000
    val freshSections = homeRooms.associate { it.id to sectionOf(it, now) }
    var previousSections by remember { mutableStateOf<Map<String, HomeSection>?>(null) }
    val sections = holdSections(previousSections, freshSections, held)
    SideEffect { previousSections = sections }
    val byId = remember(homeRooms) { homeRooms.associateBy { it.id } }
    val orderedRooms = orderedIds.mapNotNull(byId::get)

    val savedById = remember(state.savedRooms) { state.savedRooms.associateBy { it.id } }
    val bookmarksById = remember(state.roomBookmarks.rooms) { state.roomBookmarks.rooms.associateBy { it.roomId } }
    val privateProfiles = state.privateChatProfiles.takeIf { state.publicProfiles }.orEmpty()
    val selfName = state.account?.profile?.name
    val privateNames = remember(homeRooms, privateProfiles, selfName) {
        privateChatRowNames(homeRooms, selfName) { privateProfiles[it]?.name }
    }
    val groupable = if (chatLayout?.ready == true) homeRooms.filter { room ->
        !room.anonymous && (room.account == state.account?.pubkey || room.id in bookmarksById)
    }.associate { room -> room.id to (privateNames[room.id]?.title ?: room.label) } else emptyMap()

    fun beginMove(id: String) {
        if (id !in groupable) return
        if (chatLayout?.groups.isNullOrEmpty()) {
            if (groupable.size > 1) choosingPair = id else managingChatGroups = true
        } else movingChat = id
    }

    fun openRoom(room: HomeRoom) {
        val bookmark = bookmarksById[room.id]
        if (savedById[room.id] == null && room.source == RoomSource.ACCOUNT && bookmark != null) accountRooms.open(bookmark) else onReopen(room.id)
    }

    fun actionsFor(room: HomeRoom): List<ConversationAction> = buildList {
        if (room.canShareInvite) add(ConversationAction("Share invite link") { onShareInvite(room.id) })
        val saved = savedById[room.id]
        val canGroup = room.id in groupable
        if (saved != null || canGroup) add(0, ConversationAction(if (room.pinned) "Unpin" else "Pin") {
            if (canGroup) onChatGroupEdit(ChatGroupEdit.Pin(room.id, !room.pinned)) else onPin(room.id, !room.pinned)
        })
        if (canGroup) add(ConversationAction("Move to group…") { beginMove(room.id) })
        if (saved != null) {
            if (saved.id != callRoomId) add(ConversationAction("Connection: ${saved.route.label}") { connectionRoom = saved })
            if (roomNotify != null) add(1, ConversationAction("Notifications") { notifyRoom = saved.id })
            add(ConversationAction("Add to a project") { onAddRoomToProject(saved.id) })
            add(ConversationAction(if (saved.project != null) "Change local group" else "Group on this phone") { filing = saved; filedAs = saved.project.orEmpty() })
            if (!saved.anonymous && saved.account == state.account?.pubkey) {
                if (saved.id !in state.standaloneWokConnectedRooms) {
                    if (saved.id in state.linkConnectedRooms) add(ConversationAction("Disconnect Bothy") { disconnectingRoom = saved })
                    else add(ConversationAction("Connect Bothy") { pairingRoom = saved; pairingCode = "" })
                }
                if (saved.id !in state.linkConnectedRooms) {
                    if (saved.id in state.standaloneWokConnectedRooms) add(ConversationAction("Disconnect standalone Wok") { disconnectingWokRoom = saved })
                    else add(ConversationAction("Connect standalone Wok") { wokRoom = saved; wokUrl = "" })
                }
            }
            if (!saved.anonymous && saved.id in state.linkGrantOwnerRooms) add(ConversationAction("Revoke guest access", destructive = true) { revokingRoom = saved })
            if (saved.id != callRoomId) add(ConversationAction("Remove from this phone", destructive = true) { forgetting = saved })
        }
        if (room.source == RoomSource.ACCOUNT) bookmarksById[room.id]?.let { bookmark ->
            add(ConversationAction("Remove from account", destructive = true) { removingAccountRoom = bookmark })
        }
    }

    if (chatLayout?.ready == true && managingChatGroups) ChatGroupManager(chatLayout, onChatGroupEdit) { managingChatGroups = false }
    if (chatLayout?.ready == true) {
        movingChat?.let { id -> groupable[id]?.let { label ->
            ChatMoveDialog(label, chatLayout.moves[id], chatLayout.groups, cancel = { movingChat = null },
                createWithChat = if (groupable.size > 1) ({ movingChat = null; choosingPair = id }) else null) { target ->
                onChatGroupEdit(ChatGroupEdit.Move(id, target))
                movingChat = null
            }
        } }
        choosingPair?.takeIf { it in groupable }?.let { id ->
            ChatPairPicker(groupable.filterKeys { it != id }.toList(), cancel = { choosingPair = null }) { other ->
                groupingPair = id to other
                choosingPair = null
            }
        }
        groupingPair?.let { (first, second) ->
            val a = groupable[first]
            val b = groupable[second]
            if (a != null && b != null) ChatGroupEditor(null, cancel = { groupingPair = null },
                pair = listOf(first to a, second to b), canCreate = chatLayout.groups.size < 250) { edit ->
                onChatGroupEdit(edit)
                groupingPair = null
            }
        }
    }

    val loadingFirst = state.loadingRooms && state.savedRooms.isEmpty() && !state.storageError
    var searchOpen by rememberSaveable { mutableStateOf(false) }

    Column(modifier.fillMaxSize()) {
        // "Chats" with Search and the account (design-calm-shell 9.5). The
        // first-run, loading and storage-error pages have no title, only the
        // account, so Settings is never out of reach on a phone.
        val listed = returning && !loadingFirst && !state.storageError
        if (listed || accountButton != null) ChatsTopBar(
            returning = listed, searchOpen = searchOpen,
            onSearch = { if (searchOpen) query = ""; searchOpen = !searchOpen },
            accountButton = accountButton, insets = topBarInsets,
            manageGroups = if (chatLayout?.ready == true) ({ managingChatGroups = true }) else null,
        )
        state.unfinishedNativeRoom?.let { pending ->
            Text("Unfinished room: ${pending.name.ifBlank { "Nearby room" }}", Modifier.padding(horizontal = 16.dp))
            TextButton(onRecoverNativeCreation, enabled = enabled) { Text("Recover room creation") }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
        val layout = homeLayout(maxWidth.value.roundToInt(), maxHeight.value.roundToInt())
        when {
            loadingFirst -> Column(Modifier.fillMaxWidth().align(Alignment.TopCenter)) {
                LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = "Loading rooms" })
                onRoomListDiagnostics?.let { run -> TextButton(run) { Text("Run diagnostics") } }
            }

            state.storageError -> StorageErrorContent(state, onRetryStorage, onResetStorage, onRoomListDiagnostics, resetting = resetting,
                onResettingChanged = { resetting = it })

            !returning -> ColdContent(
                layout = layout, state = state, enabled = enabled,
                onRoomNameChanged = onRoomNameChanged, onAnonymousModeChanged = onAnonymousModeChanged, onStartRoom = onStartRoom, onStartNearby = onStartNearby,
                onConferenceLengthChanged = onConferenceLengthChanged, onRoomDestructChanged = onRoomDestructChanged, onRoomDurationChanged = onRoomDurationChanged,
                onJoinUrlChanged = onJoinUrlChanged, onJoin = onJoin, onJoinNearby = onJoinNearby, onSignIn = onSignIn, onOpenProjects = onOpenProjects, onAddOfferedCard = onAddOfferedCard,
                onDismissCardOffer = onDismissCardOffer, onStopOpening = onStopOpening, onRoomDiagnostics = onRoomDiagnostics, vmlsRooms = vmlsRooms,
            )

            else -> ReturningContent(
                layout = layout, state = state, enabled = enabled, homeRooms = homeRooms, orderedRooms = orderedRooms,
                sections = sections, foldOpen = foldOpen,
                onFoldToggled = { section ->
                    val open = foldOpen[section] != true
                    foldOpen[section] = open
                    prefs.edit().putBoolean(foldPreference(section), open).apply()
                },
                query = query, onQueryChanged = { query = it }, searchOpen = searchOpen, projectTab = projectTab,
                onProjectTabChanged = { projectTab = it; prefs.edit().putString("projectTab", it).apply() },
                openRoom = ::openRoom, onRetrySync = accountRooms.refresh, actionsFor = ::actionsFor, callRoomId = callRoomId,
                groupable = groupable, drag = chatDrag, onMoveToGroup = ::beginMove,
                onGroupDrop = { id, destination ->
                    when (destination) {
                        is ChatDrop.Group -> onChatGroupEdit(ChatGroupEdit.Move(id, destination.id))
                        is ChatDrop.Chat -> groupingPair = id to destination.id
                    }
                },
                now = now, zone = zone, locale = locale, is24Hour = is24Hour,
                listState = listState, newRoomOpen = newRoomOpen, onNewRoomOpenChanged = { newRoomOpen = it },
                onRoomNameChanged = onRoomNameChanged, onAnonymousModeChanged = onAnonymousModeChanged, onStartRoom = onStartRoom, onStartNearby = onStartNearby,
                onConferenceLengthChanged = onConferenceLengthChanged, onRoomDestructChanged = onRoomDestructChanged, onRoomDurationChanged = onRoomDurationChanged,
                onJoinUrlChanged = onJoinUrlChanged, onJoin = onJoin, onJoinNearby = onJoinNearby, onSignIn = onSignIn, onOpenProjects = onOpenProjects,
                onAddOfferedCard = onAddOfferedCard, onDismissCardOffer = onDismissCardOffer, onStopOpening = onStopOpening, onRoomDiagnostics = onRoomDiagnostics,
                onRoomListDiagnostics = onRoomListDiagnostics,
                vmlsRooms = vmlsRooms, onDismissTombstone = onDismissTombstone,
                selectedRoomId = selectedRoomId,
                onMessageContact = onMessageContact, onAcceptInvitation = onAcceptInvitation, onDeclineInvitation = onDeclineInvitation, onDeclineAndBlockInvitation = onDeclineAndBlockInvitation,
                onInvitationContext = onInvitationContext, onMarkIdentityChecked = onMarkIdentityChecked, onForgetIdentityCheck = onForgetIdentityCheck,
            )
        }
    }
    }

    notifyRoom?.let { id ->
        roomNotify?.let { dev.forgesworn.kithmoot.ui.room.RoomNotificationsSheet(id, state.mutedRooms[id], it) { notifyRoom = null } }
    }
    connectionRoom?.let { room ->
        AlertDialog(onDismissRequest = { connectionRoom = null }, title = { Text("Room connection") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Choose how this phone opens ${room.name.ifBlank { "this room" }}. Nearby uses Bluetooth while KithMoot is on screen. Other account activity keeps its own settings.")
                dev.forgesworn.kithmoot.relay.RoomRoute.entries.forEach { route ->
                    TextButton(onClick = { connectionRoom = null; onRoomRoute(room.id, route) }, enabled = enabled) {
                        Text((if (room.route == route) "✓ " else "") + route.label)
                    }
                }
                Text("New nearby invitations need the keeper’s nearby code and use a local identity. Calls still need Internet only. A Bluetooth handoff does not confirm delivery.")
            } }, confirmButton = { TextButton(onClick = { connectionRoom = null }) { Text("Cancel") } })
    }

    pairingRoom?.let { room ->
        AlertDialog(onDismissRequest = { pairingRoom = null }, title = { Text("Connect Bothy") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Paste the Bothy pairing code. Bothy will learn your public identity, ${state.account?.npub ?: "the signed-in account"}, for this room. If this account created the conversation, KithMoot asks your signer for a 30-day, revocable message grant for the other person's current signed device. Otherwise, the creator must already have issued your grant. KithMoot switches only after Bothy confirms access.")
                OutlinedTextField(pairingCode, { pairingCode = it }, Modifier.fillMaxWidth(), label = { Text("Bothy pairing code") }, minLines = 3)
                TextButton(
                    onClick = { clipboardText(context)?.let { pairingCode = it } },
                    modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Paste Bothy pairing code from clipboard" },
                ) { Text("Paste from clipboard") }
                OutlinedButton(
                    onClick = { scanningPairingCode = true },
                    modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Scan Bothy QR" },
                ) { Text("Scan Bothy QR") }
            } },
            confirmButton = { Button({ onPairBothy(room.id, pairingCode); pairingRoom = null }, enabled = enabled && pairingCode.isNotBlank()) { Text("Connect and verify") } },
            dismissButton = { TextButton({ pairingRoom = null }) { Text("Cancel") } })
    }
    if (scanningPairingCode) {
        Dialog(onDismissRequest = { scanningPairingCode = false }) {
            Surface(shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Scan Bothy QR", style = MaterialTheme.typography.titleLarge)
                    Text("Point at the code Bothy is showing. KithMoot will still verify it before changing this room's route.")
                    QrScanner(
                        accept = { it.trim().startsWith("bothy:") },
                        onDecoded = { pairingCode = it; scanningPairingCode = false },
                        prompt = "KithMoot needs the camera to scan Bothy's pairing QR.",
                    )
                    TextButton({ scanningPairingCode = false }, Modifier.heightIn(min = 48.dp)) { Text("Cancel scan") }
                }
            }
        }
    }
    disconnectingRoom?.let { room ->
        AlertDialog(onDismissRequest = { disconnectingRoom = null }, title = { Text("Disconnect Bothy?") },
            text = { Text(if (room.id in state.linkGrantOwnerRooms)
                "KithMoot will ask Bothy to revoke this room's guest-device grants, wait for confirmation, then return ${room.name} to its earlier relays and remove the local Link route."
            else "${room.name} will return to its earlier relays and this device's local Link route will be removed. Any remote grant issued by the conversation creator remains under their control until they revoke it or it expires.") },
            confirmButton = { Button({ onDisconnectBothy(room.id); disconnectingRoom = null }, enabled = enabled) { Text("Disconnect") } },
            dismissButton = { TextButton({ disconnectingRoom = null }) { Text("Cancel") } })
    }
    revokingRoom?.let { room ->
        AlertDialog(onDismissRequest = { revokingRoom = null }, title = { Text("Revoke guest access?") },
            text = { Text("Bothy will close the other person's live subscriptions and refuse their next reads and writes. This device stays connected and keeps the room's acknowledged ciphertext.") },
            confirmButton = { Button({ onRevokeBothyGuests(room.id); revokingRoom = null }, enabled = enabled) { Text("Revoke access") } },
            dismissButton = { TextButton({ revokingRoom = null }) { Text("Cancel") } })
    }
    wokRoom?.let { room ->
        AlertDialog(onDismissRequest = { wokRoom = null }, title = { Text("Connect standalone Wok") },
            text = { Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Paste the canonical Wok event address. Wok will learn your public identity, ${state.account?.npub ?: "the signed-in account"}, for this room. If this account created the conversation, KithMoot asks your signer for 30-day, revocable text and presence grants for the other person's current signed device. Otherwise, the creator must already have issued your grant. KithMoot switches only after Wok confirms access.")
                Text("Only room text and presence use this route. Calls and advanced room controls are off while it is selected.")
                OutlinedTextField(wokUrl, { wokUrl = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Wok event address") }, placeholder = { Text("wss://relay.example.org/events") })
                TextButton(onClick = { clipboardText(context)?.let { wokUrl = it } }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Paste from clipboard") }
            } },
            confirmButton = { Button({ onPairStandaloneWok(room.id, wokUrl); wokRoom = null }, enabled = enabled && wokUrl.isNotBlank()) { Text("Connect and verify") } },
            dismissButton = { TextButton({ wokRoom = null }) { Text("Cancel") } })
    }
    disconnectingWokRoom?.let { room ->
        AlertDialog(onDismissRequest = { disconnectingWokRoom = null }, title = { Text("Disconnect standalone Wok?") },
            text = { Text("KithMoot will withdraw any grants this account issued, then return ${room.name} to its earlier relays. A grant issued by somebody else remains under their control until they revoke it or it expires.") },
            confirmButton = { Button({ onDisconnectStandaloneWok(room.id); disconnectingWokRoom = null }, enabled = enabled) { Text("Disconnect") } },
            dismissButton = { TextButton({ disconnectingWokRoom = null }) { Text("Cancel") } })
    }
    forgetting?.let { room ->
        var deletesFiles by rememberSaveable(room.id) { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { forgetting = null }, title = { Text("Remove ${room.name} from this phone?") },
            text = { dev.forgesworn.kithmoot.ui.WithSentFiles(room.id, sentFiles, deletesFiles, { deletesFiles = it },
                "Remove this room and your identity for it from this device. Creator controls saved here will be lost. " +
                    "Your synced account bookmark and other members are unaffected. Returning needs a working saved invitation or pairing link.") },
            confirmButton = { TextButton({
                forgetting = null
                if (deletesFiles && sentFiles != null) sentFiles.remove(room.id) else onForget(room.id)
            }) { Text("Remove from this phone") } },
            dismissButton = { TextButton({ forgetting = null }) { Text("Keep room") } })
    }
    removingAccountRoom?.let { room ->
        AlertDialog(onDismissRequest = { removingAccountRoom = null }, title = { Text("Remove ${room.label} from your account?") },
            text = { Text("This removes its bookmark from your synced account list on all devices. It does not delete messages, revoke access or erase rooms saved on this phone.") },
            confirmButton = { TextButton({ removingAccountRoom = null; accountRooms.remove(room.roomId) }) { Text("Remove from account") } },
            dismissButton = { TextButton({ removingAccountRoom = null }) { Text("Cancel") } })
    }
    filing?.let { room ->
        val existing = state.savedRooms.mapNotNull { it.project }.distinct().sorted()
        AlertDialog(onDismissRequest = { filing = null }, title = { Text("Local group for ${room.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("A label on this device, so rooms for one piece of work sit together. Leave it empty to take the room out of its local group.")
                    OutlinedTextField(filedAs, { filedAs = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Local group") })
                    if (existing.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (name in existing) OutlinedButton({ filedAs = name }) { Text(name) }
                    }
                }
            },
            confirmButton = { TextButton({ filing = null; onProject(room.id, filedAs) }) { Text("Save") } },
            dismissButton = { TextButton({ filing = null }) { Text("Cancel") } })
    }
}

@Composable
private fun StorageErrorContent(state: StartState, onRetryStorage: () -> Unit, onResetStorage: () -> Unit, onRoomListDiagnostics: (() -> Unit)?,
    resetting: Boolean, onResettingChanged: (Boolean) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Saved rooms are unavailable", style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                Text("Your saved data has been kept. Try again before deleting anything.")
                OutlinedButton(onRetryStorage, enabled = !state.busy && !state.loadingRooms) { Text("Try again") }
                onRoomListDiagnostics?.let { run -> TextButton(run) { Text("Run diagnostics") } }
                TextButton({ onResettingChanged(true) }, enabled = !state.busy && !state.loadingRooms) { Text("Delete saved rooms…") }
            }
        }
        NewRoomForm(state.roomName, {}, state.anonymousMode, {}, enabled = false, busy = false, error = null, onStartRoom = {})
    }
    if (resetting) {
        AlertDialog(onDismissRequest = { onResettingChanged(false) }, title = { Text("Delete all saved rooms?") },
            text = { Text("Permanently remove every saved room and identity from this device. You may lose access to rooms you created. " +
                "Other members and relay messages are unaffected. This cannot be undone.") },
            confirmButton = { TextButton({ onResettingChanged(false); onResetStorage() }) { Text("Delete saved rooms") } },
            dismissButton = { TextButton({ onResettingChanged(false) }) { Text("Keep saved data") } })
    }
}

/** The preamble every state shares: busy and opening progress, errors and
 *  the contact-card offer, above whichever body follows. */
@Composable
private fun ColumnScope.Preamble(state: StartState, onAddOfferedCard: () -> Unit, onDismissCardOffer: () -> Unit, onStopOpening: () -> Unit, onRoomDiagnostics: (() -> Unit)?) {
    if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = state.opening ?: "Opening room" })
    // Named, so a slow relay reads as a room on its way rather than a tap that did nothing.
    if (state.busy) state.opening?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    // A room that will not open must never be a reason to quit the app.
    if (state.canStopOpening) OutlinedButton(onStopOpening, Modifier.heightIn(min = 48.dp)) { Text("Stop and go back to your rooms") }
    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    if (state.error != null || state.canStopOpening) onRoomDiagnostics?.let { run ->
        TextButton(run) { Text("Run diagnostics") }
    }
    state.notice?.let { Text(it, color = MaterialTheme.colorScheme.primary, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    val offer = state.cardOffer
    if (offer != null) {
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("This is a contact card", style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite })
                val who = offer.name?.let { "From $it" } ?: "From a person with no name on their card"
                val boxes = when (offer.boxes) { 0 -> "no box"; 1 -> "one box"; else -> "${offer.boxes} boxes" }
                Text(if (offer.added) "${offer.name ?: "They"} ${if (offer.name != null) "is" else "are"} in your contacts on this phone. Their card is kept on this phone."
                    else "$who, naming $boxes. Add the card to keep their details on this phone.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!offer.added) Button(onAddOfferedCard, Modifier.heightIn(min = 48.dp)) { Text("Add to contacts") }
                    OutlinedButton(onDismissCardOffer, Modifier.heightIn(min = 48.dp)) { Text(if (offer.added) "Done" else "Not now") }
                }
            }
        }
    }
}

@Composable
private fun BoxWithConstraintsScope.ColdContent(
    layout: HomeLayout, state: StartState, enabled: Boolean,
    onRoomNameChanged: (String) -> Unit, onAnonymousModeChanged: (Boolean) -> Unit, onStartRoom: (NewRoomCallMode) -> Unit,
    onStartNearby: ((RoomRoute) -> Unit)?,
    onConferenceLengthChanged: (ConferenceLength) -> Unit,
    onRoomDestructChanged: (Boolean) -> Unit = {},
    onRoomDurationChanged: (Int) -> Unit = {},
    onJoinUrlChanged: (String) -> Unit, onJoin: () -> Unit, onJoinNearby: ((String, RoomRoute) -> Unit)?, onSignIn: () -> Unit, onOpenProjects: () -> Unit,
    onAddOfferedCard: () -> Unit, onDismissCardOffer: () -> Unit, onStopOpening: () -> Unit, onRoomDiagnostics: (() -> Unit)?,
    vmlsRooms: (@Composable () -> Unit)?,
) {
    val twoColumn = layout == HomeLayout.SHORT || layout == HomeLayout.EXPANDED
    val maxContentWidth = if (layout == HomeLayout.MEDIUM) 560.dp else Dp.Unspecified

    @Composable
    fun Intro() {
        Text("Start a room, then send the link.", style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.semantics { heading() })
        Text("A workspace nobody owns: messages, files and calls for your people and your agents. No account needed.",
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    @Composable
    fun Foot() {
        InviteLinkSection(state.joinUrl, onJoinUrlChanged, enabled, onJoin, onJoinNearby = onJoinNearby)
        TextButton(onOpenProjects, Modifier.heightIn(min = 48.dp)) { Text("Projects") }
        if (state.account == null) TextButton(onSignIn, Modifier.heightIn(min = 48.dp)) { Text("Already on Nostr? Sign in") }
    }

    if (twoColumn) {
        Row(Modifier.fillMaxSize().widthIn(max = 960.dp).align(Alignment.TopCenter).padding(24.dp),
            horizontalArrangement = Arrangement.spacedBy(32.dp)) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Preamble(state, onAddOfferedCard, onDismissCardOffer, onStopOpening, onRoomDiagnostics)
                Intro()
                vmlsRooms?.invoke()
            }
            Column(Modifier.weight(1f).imePadding().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                NewRoomForm(state.roomName, onRoomNameChanged, state.anonymousMode, onAnonymousModeChanged,
                    enabled, state.busy, state.error, onStartRoom, onStartNearby = onStartNearby,
                    conferenceLength = state.conferenceLength, onConferenceLengthChanged = onConferenceLengthChanged,
                    roomDestruct = state.roomDestruct, onRoomDestructChanged = onRoomDestructChanged,
                    durationSeconds = state.roomDurationSeconds, onDurationChanged = onRoomDurationChanged)
                Foot()
            }
        }
    } else {
        Column(
            Modifier.fillMaxSize().let { if (maxContentWidth != Dp.Unspecified) it.widthIn(max = maxContentWidth) else it }
                .align(Alignment.TopCenter).navigationBarsPadding().imePadding()
                .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Preamble(state, onAddOfferedCard, onDismissCardOffer, onStopOpening, onRoomDiagnostics)
            Intro()
            vmlsRooms?.invoke()
            NewRoomForm(state.roomName, onRoomNameChanged, state.anonymousMode, onAnonymousModeChanged,
                enabled, state.busy, state.error, onStartRoom, onStartNearby = onStartNearby,
                conferenceLength = state.conferenceLength, onConferenceLengthChanged = onConferenceLengthChanged,
                    roomDestruct = state.roomDestruct, onRoomDestructChanged = onRoomDestructChanged,
                    durationSeconds = state.roomDurationSeconds, onDurationChanged = onRoomDurationChanged)
            Foot()
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun BoxWithConstraintsScope.ReturningContent(
    layout: HomeLayout, state: StartState, enabled: Boolean, homeRooms: List<HomeRoom>, orderedRooms: List<HomeRoom>,
    sections: Map<String, HomeSection>, foldOpen: Map<HomeSection, Boolean>, onFoldToggled: (HomeSection) -> Unit,
    query: String, onQueryChanged: (String) -> Unit, searchOpen: Boolean, projectTab: String, onProjectTabChanged: (String) -> Unit,
    openRoom: (HomeRoom) -> Unit, actionsFor: (HomeRoom) -> List<ConversationAction>, callRoomId: String?,
    groupable: Map<String, String>, drag: ChatGroupDrag,
    onMoveToGroup: (String) -> Unit, onGroupDrop: (String, ChatDrop) -> Unit,
    now: Long, zone: java.time.ZoneId, locale: java.util.Locale, is24Hour: Boolean,
    listState: androidx.compose.foundation.lazy.LazyListState, newRoomOpen: Boolean, onNewRoomOpenChanged: (Boolean) -> Unit,
    onRoomNameChanged: (String) -> Unit, onAnonymousModeChanged: (Boolean) -> Unit, onStartRoom: (NewRoomCallMode) -> Unit,
    onStartNearby: ((RoomRoute) -> Unit)?,
    onConferenceLengthChanged: (ConferenceLength) -> Unit,
    onRoomDestructChanged: (Boolean) -> Unit = {},
    onRoomDurationChanged: (Int) -> Unit = {},
    onJoinUrlChanged: (String) -> Unit, onJoin: () -> Unit, onJoinNearby: ((String, RoomRoute) -> Unit)?, onSignIn: () -> Unit, onOpenProjects: () -> Unit,
    onAddOfferedCard: () -> Unit, onDismissCardOffer: () -> Unit, onRoomListDiagnostics: (() -> Unit)?, onStopOpening: () -> Unit, onRoomDiagnostics: (() -> Unit)?, onRetrySync: () -> Unit,
    vmlsRooms: (@Composable () -> Unit)?,
    onDismissTombstone: (String) -> Unit = {},
    selectedRoomId: String? = null,
    onMessageContact: (() -> Unit)? = null,
    onAcceptInvitation: (String) -> Unit = {},
    onDeclineInvitation: (String) -> Unit = {},
    onDeclineAndBlockInvitation: (String) -> Unit = {},
    onInvitationContext: ((dev.forgesworn.kithmoot.account.ContactInvitation) -> dev.forgesworn.kithmoot.ui.PreDecisionContext)? = null,
    onMarkIdentityChecked: ((pubkey: String, name: String) -> Unit)? = null,
    onForgetIdentityCheck: ((pubkey: String) -> Unit)? = null,
) {
    val projectsAvailable = remember(homeRooms) { homeRooms.mapNotNull { it.project }.distinct().sorted() }
    val filter = chatFilterOf(projectTab, projectsAvailable)
    val shown = orderedRooms.filter { matchesFilter(it, filter, state.unreadCounts, state.mentionedRooms) }
    val privateProfiles = state.privateChatProfiles.takeIf { state.publicProfiles }.orEmpty()
    val selfName = state.account?.profile?.name
    val privateNames = remember(homeRooms, privateProfiles, selfName) {
        privateChatRowNames(homeRooms, selfName) { privateProfiles[it]?.name }
    }
    val chatLayout = state.chatLayout.takeUnless { state.account == null || state.anonymousMode }
    val personalGroups = chatLayout?.groups.orEmpty().takeIf { filter == ChatFilter.All && query.isBlank() }.orEmpty()
    val dragChats = groupable.takeIf { enabled && filter == ChatFilter.All && query.isBlank() }.orEmpty()
    val dragGroups = personalGroups.associate { it.id to it.name }
    val shownByGroup = shown.filterNot { it.pinned }.groupBy { chatLayout?.moves?.get(it.id) }
    var collapsedGroups by remember(state.account?.pubkey) { mutableStateOf(emptySet<String>()) }
    val groups = if (personalGroups.isEmpty()) groupRooms(shown, query, sections, privateNames)
    else {
        val pinned = shown.filter { it.pinned }
        val ungrouped = shownByGroup[null].orEmpty()
        buildList {
            if (pinned.isNotEmpty()) add(RoomSectionGroup(HomeSection.PINNED, pinned))
            for (group in personalGroups) add(RoomSectionGroup(null, shownByGroup[group.id].orEmpty(), group))
            addAll(groupRooms(ungrouped, query, sections, privateNames))
        }
    }
    var inviteOpen by rememberSaveable { mutableStateOf(false) }
    var newSheetOpen by rememberSaveable { mutableStateOf(false) }
    val invitations = waitingInvitations(state)

    val maxListWidth = if (layout == HomeLayout.MEDIUM || layout == HomeLayout.EXPANDED) 640.dp else Dp.Unspecified
    val searchFocus = remember { FocusRequester() }
    LaunchedEffect(searchOpen) { if (searchOpen) runCatching { searchFocus.requestFocus() } }

    Column(Modifier.fillMaxSize()) {
        // The search field and the chips sit on the bar's chrome, under the title.
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (searchOpen || query.isNotEmpty()) OutlinedTextField(query, onQueryChanged,
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp).focusRequester(searchFocus), singleLine = true,
                    label = { Text("Find a chat or room") },
                    trailingIcon = { if (query.isNotEmpty()) IconButton({ onQueryChanged("") }) { Icon(Icons.Filled.Close, "Clear search") } })
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val chips = listOf(ChatFilter.All to "All", ChatFilter.Unread to "Unread", ChatFilter.Mentions to "Mentions") +
                        projectsAvailable.map { ChatFilter.Project(it) to it }
                    for ((value, label) in chips) FilterChip(
                        selected = value == filter, onClick = { onProjectTabChanged(chatFilterKey(value)) },
                        label = { Text(label, maxLines = 1) },
                        border = if (value == filter) null else FilterChipDefaults.filterChipBorder(true, false,
                            borderColor = MaterialTheme.colorScheme.outline),
                    )
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            // Padded for the keyboard: the search field and the sheets' fields
            // would otherwise sit under it.
            LazyColumn(Modifier.fillMaxSize().align(Alignment.TopCenter)
                .let { if (maxListWidth != Dp.Unspecified) it.widthIn(max = maxListWidth) else it }.imePadding()
                .then(chatDragModifier(drag, listState, dragChats, dragGroups) { id, destination ->
                    if (destination is ChatDrop.Group) collapsedGroups = collapsedGroups - destination.id
                    onGroupDrop(id, destination)
                }),
                state = listState, contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 96.dp)) {
                item(key = "preamble") {
                    Column(Modifier.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Preamble(state, onAddOfferedCard, onDismissCardOffer, onStopOpening, onRoomDiagnostics)
                        vmlsRooms?.invoke()
                        if (query.isNotBlank()) {
                            val count = groups.single().rooms.size
                            val label = if (count == 0) "No chats match “${query.trim()}”."
                                else if (count == 1) "1 chat found" else "$count chats found"
                            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        } else if (filter != ChatFilter.All && shown.isEmpty()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("No chats match", Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
                                TextButton({ onProjectTabChanged(chatFilterKey(ChatFilter.All)) }, Modifier.heightIn(min = 48.dp)) { Text("Clear") }
                            }
                        }
                        if (homeRooms.isEmpty() && (state.account != null || state.savedSignerUnavailable || state.retainedAccount != null)) {
                            val syncing = state.roomBookmarks.syncing
                            val error = state.roomSyncError ?: state.roomBookmarks.error
                            when {
                                state.account == null -> Text("Reconnect your account to find its rooms.",
                                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                syncing -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Looking for rooms saved to your account…", modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                                    LinearProgressIndicator(Modifier.fillMaxWidth())
                                }
                                error != null -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(error, color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                                    OutlinedButton(onRetrySync) { Text("Try again") }
                                }
                                invitations.isEmpty() -> Text("No chats yet. Start a room, or open an invite link you were sent.",
                                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            onRoomListDiagnostics?.let { run -> TextButton(run) { Text("Run diagnostics") } }
                        }
                    }
                }
                // Invitations wait above everything (design-calm-shell 6.3).
                if (invitations.isNotEmpty() && query.isBlank()) {
                    item(key = "heading-invitations") { ListHeading("Invitations") }
                    items(invitations, key = { "invitation-" + it.id }) { invitation ->
                        InvitationRow(invitation, invitationSender(state, invitation.sender), now, zone, locale, is24Hour, enabled,
                            onAccept = { onAcceptInvitation(invitation.id) }, onDecline = { onDeclineInvitation(invitation.id) },
                            onDeclineAndBlock = { onDeclineAndBlockInvitation(invitation.id) },
                            profile = state.followProfiles[invitation.sender].takeIf { state.publicProfiles },
                            context = onInvitationContext?.invoke(invitation),
                            onMarkChecked = onMarkIdentityChecked,
                            onForgetCheck = onForgetIdentityCheck)
                    }
                }
                for (group in groups) {
                    val section = group.section
                    val personal = group.personal
                    val open = if (personal != null) personal.id !in collapsedGroups
                        else section == null || !section.foldable || foldOpen[section] == true
                    if (personal != null) item(key = chatGroupItemKey(personal.id)) {
                        val highlighted = drag.target == ChatDrop.Group(personal.id)
                        ChatGroupBar(personal, Modifier.fillMaxWidth().padding(vertical = 4.dp)
                            .then(chatDropOutline(highlighted)), group.rooms.size, open) {
                            collapsedGroups = if (open) collapsedGroups - personal.id else collapsedGroups + personal.id
                        }
                    } else if (personalGroups.isNotEmpty() && group.rooms.isNotEmpty() &&
                        (section == null || section == HomeSection.CHATS)) item(key = "heading-ungrouped") {
                        ListHeading("Ungrouped")
                    } else if (section != null) item(key = "heading-${section.name}") {
                        SectionHeading(section, group.rooms.size, folded = !open, onToggle = { onFoldToggled(section) })
                    }
                    if (open) items(group.rooms, key = { it.id }) { room ->
                        val rowState = roomRowState(room, null, callRoomId, state.account?.pubkey, now, zone, locale, is24Hour,
                            latestMessageAt = state.latestMessageTimes[room.id])
                        val privateName = privateNames[room.id]
                        val canDrag = room.id in dragChats
                        if (canDrag) DisposableEffect(drag, room.id) {
                            onDispose { drag.handles.remove(room.id) }
                        }
                        RoomRow(room.id, privateName?.title ?: room.label, rowState.status, rowState.time, rowState.timeSpoken, enabled, { openRoom(room) }, actionsFor(room),
                            pinned = room.pinned, ended = room.ended || conferenceEnded(room.endsAt, now),
                            unread = state.unreadCounts[room.id] ?: 0,
                            logo = room.logo,
                            privatePeer = room.privatePeer.takeIf { state.publicProfiles },
                            profile = room.privatePeer?.let(privateProfiles::get),
                            countdown = if (showsCountdown(room, now)) ({
                                dev.forgesworn.kithmoot.ui.room.CountdownPill(room.endsAt!!, room.startsAt, room.destruct,
                                    dev.forgesworn.kithmoot.ui.room.rememberNow())
                            }) else null,
                            selected = room.id == selectedRoomId,
                            mentioned = room.id in state.mentionedRooms,
                            muted = room.id in state.mutedRooms,
                            peerNpub = privateName?.shortNpub,
                            dropTarget = drag.target == ChatDrop.Chat(room.id),
                            dragging = drag.source == room.id,
                            groupGrip = Modifier.onGloballyPositioned { drag.handles[room.id] = it },
                            onMoveToGroup = if (canDrag) ({ onMoveToGroup(room.id) }) else null)
                    }
                }
                // Rooms that self-destructed here: greyed, naming none (D2), until dismissed or seven days pass.
                if (query.isBlank()) items(state.destructTombstones, key = { "tombstone-" + it.id }) { tombstone ->
                    TombstoneRow(tombstone.at, zone, locale) { onDismissTombstone(tombstone.id) }
                }
            }
            // The text/icon overload clears its label's semantics, so TalkBack
            // and UI Automator saw an unlabelled button; this overload keeps it.
            ExtendedFloatingActionButton(
                onClick = { newSheetOpen = true },
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp).navigationBarsPadding(),
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Icon(Icons.Filled.Edit, null)
                Spacer(Modifier.width(12.dp))
                Text("New room")
            }
            ChatDragLabel(drag, dragChats, dragGroups, Modifier.align(AbsoluteAlignment.TopLeft))
        }
    }

    if (newSheetOpen) NewSheet(
        onDismiss = { newSheetOpen = false },
        onNewRoom = { newSheetOpen = false; onNewRoomOpenChanged(true) },
        onMessageContact = onMessageContact?.let { go -> { newSheetOpen = false; go() } },
        onOpenInviteLink = { newSheetOpen = false; inviteOpen = true },
        onNewProject = { newSheetOpen = false; onOpenProjects() },
    )

    if (inviteOpen) {
        ModalBottomSheet(onDismissRequest = { inviteOpen = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Open an invite link", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                InviteLinkSection(state.joinUrl, onJoinUrlChanged, enabled, { inviteOpen = false; onJoin() }, collapsible = false,
                    onJoinNearby = onJoinNearby?.let { callback -> { code, route -> inviteOpen = false; callback(code, route) } })
            }
        }
    }

    if (newRoomOpen) {
        ModalBottomSheet(onDismissRequest = { onNewRoomOpenChanged(false) }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("New room", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                NewRoomForm(state.roomName, onRoomNameChanged, state.anonymousMode, onAnonymousModeChanged,
                    enabled, state.busy, state.error, onStartRoom, onStartNearby = onStartNearby, onCancel = { onNewRoomOpenChanged(false) },
                    conferenceLength = state.conferenceLength, onConferenceLengthChanged = onConferenceLengthChanged,
                    roomDestruct = state.roomDestruct, onRoomDestructChanged = onRoomDestructChanged,
                    durationSeconds = state.roomDurationSeconds, onDurationChanged = onRoomDurationChanged)
            }
        }
    }
}

/**
 * The New sheet behind the "New room" button (design-calm-shell 9.5): New
 * room, Message a contact (signed in), Open an invite link, New project.
 * "Join with a code" is the web's meeting code, which this app cannot open
 * yet, so it is not offered here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NewSheet(onDismiss: () -> Unit, onNewRoom: () -> Unit, onMessageContact: (() -> Unit)?,
    onOpenInviteLink: () -> Unit, onNewProject: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        NewSheetItems(onNewRoom, onMessageContact, onOpenInviteLink, onNewProject)
    }
}

/** The New sheet's rows, apart from the sheet itself so a capture can draw them. */
@Composable
internal fun NewSheetItems(onNewRoom: () -> Unit, onMessageContact: (() -> Unit)?,
    onOpenInviteLink: () -> Unit, onNewProject: () -> Unit) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
        NewSheetItem(Icons.Filled.Add, "New room", onNewRoom)
        if (onMessageContact != null) NewSheetItem(Icons.Outlined.ChatBubbleOutline, "Message a contact…", onMessageContact)
        NewSheetItem(Icons.Filled.Link, "Open an invite link…", onOpenInviteLink)
        NewSheetItem(Icons.Outlined.Folder, "New project…", onNewProject)
    }
}

@Composable
private fun NewSheetItem(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
    }
}

/** Private-chat invitations from other people still waiting: not ones this
 *  account sent, and never one for a room already saved here (6.3). */
internal fun waitingInvitations(state: StartState): List<dev.forgesworn.kithmoot.account.ContactInvitation> {
    val self = state.account?.pubkey ?: return emptyList()
    val saved = state.savedRooms.map { it.id }.toSet()
    return state.contactInbox.invitations.filter { it.sender != self && it.room !in saved }
        .sortedWith(compareByDescending<dev.forgesworn.kithmoot.account.ContactInvitation> { it.sentAt }.thenBy { it.id })
}

/** Somebody's name as this account knows it: their Signet name, else their contact card's, else the
 *  name on their public profile (looked up only for somebody known or followed). Null when none. */
internal fun knownPersonName(state: StartState, person: String): String? =
    givenPersonName(person, state.signetContacts.contacts.firstOrNull { it.pubkey == person }?.name)
        ?: givenPersonName(person, state.contactCards.firstOrNull { it.p == person }?.name)
        ?: state.followProfiles[person]?.name?.takeIf { it.isNotBlank() }

/** Who sent an invitation: their [knownPersonName], else Somebody, never a piece of their key
 *  (design-calm-shell C7). */
internal fun invitationSender(state: StartState, sender: String): String =
    knownPersonName(state, sender) ?: dev.forgesworn.kithmoot.ui.room.NAMELESS

/** One waiting invitation: who, what, when, then Decline and Accept. The row itself is not a link. */
@Composable
private fun InvitationRow(invitation: dev.forgesworn.kithmoot.account.ContactInvitation, sender: String,
    now: Long, zone: java.time.ZoneId, locale: java.util.Locale, is24Hour: Boolean, enabled: Boolean,
    onAccept: () -> Unit, onDecline: () -> Unit, onDeclineAndBlock: () -> Unit = {},
    profile: dev.forgesworn.kithmoot.ui.room.PublicProfile? = null,
    context: dev.forgesworn.kithmoot.ui.PreDecisionContext? = null,
    onMarkChecked: ((pubkey: String, name: String) -> Unit)? = null,
    onForgetCheck: ((pubkey: String) -> Unit)? = null) {
    // "2 minutes ago" stops being true, so the row keeps its own clock, once a minute as on the web.
    val ticking by produceState(now) {
        while (true) {
            kotlinx.coroutines.delay(60_000)
            value = System.currentTimeMillis() / 1000
        }
    }
    var inspecting by remember { mutableStateOf<Boolean?>(null) }
    val time = invitationWhen(invitation.sentAt, maxOf(now, ticking), zone, locale, is24Hour)
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PersonAvatar(invitation.sender, sender, profile)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.semantics(mergeDescendants = true) {}) {
                Text("$sender invited you to a private chat", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(listOf("Sealed for you", time).filter { it.isNotEmpty() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (context != null) {
                dev.forgesworn.kithmoot.ui.PreDecisionSummaryLines(context)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton(onDecline, Modifier.heightIn(min = 48.dp)) { Text("Decline") }
                Button(onClick = {
                    if (context?.requiresConfirmation == true) inspecting = true else onAccept()
                }, Modifier.heightIn(min = 48.dp), enabled = enabled) { Text("Accept") }
                if (context != null) {
                    TextButton(onClick = { inspecting = false }, Modifier.heightIn(min = 48.dp)) { Text("Check identity") }
                }
                // The row's ⋮ (design-calm-shell 6.3): Decline and block. Two
                // deliberate presses, so no confirmation; Settings › Privacy undoes it.
                var more by remember { mutableStateOf(false) }
                Box {
                    androidx.compose.material3.IconButton({ more = true }, Modifier.size(48.dp)) {
                        androidx.compose.material3.Icon(Icons.Filled.MoreVert, "More for the invitation from $sender")
                    }
                    androidx.compose.material3.DropdownMenu(more, { more = false }) {
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text("Decline and block $sender", color = MaterialTheme.colorScheme.error) },
                            onClick = { more = false; onDeclineAndBlock() })
                    }
                }
            }
        }
    }
    inspecting?.let { confirming ->
        if (context != null) {
            dev.forgesworn.kithmoot.ui.IdentityInspectDialog(
                context = context,
                title = "Check identity before accepting",
                onDismiss = { inspecting = null },
                onMarkChecked = onMarkChecked,
                onForgetCheck = onForgetCheck,
                proceedLabel = if (confirming) "Accept anyway" else null,
                onProceed = if (confirming) onAccept else null,
            )
        } else inspecting = null
    }
}

@Composable
private fun ListHeading(text: String) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(start = 8.dp, top = 12.dp, bottom = 4.dp).semantics { heading() })
}

private fun foldPreference(section: HomeSection) = "homeFoldOpen.${section.name.lowercase()}"

/** A small heading row. Older and Ended are fold buttons; the rest are plain headings. */
@Composable
private fun SectionHeading(section: HomeSection, count: Int, folded: Boolean, onToggle: () -> Unit) {
    val text = sectionHeading(section, count, folded)
    val style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.04.em)
    val colour = MaterialTheme.colorScheme.onSurfaceVariant
    if (section.foldable) {
        Text(text, style = style, color = colour,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
                .clickable(role = Role.Button, onClick = onToggle)
                .semantics { heading(); stateDescription = if (folded) "Collapsed" else "Expanded" }
                .wrapContentHeight(Alignment.CenterVertically))
    } else {
        Text(text, style = style, color = colour, modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp).semantics { heading() })
    }
}

/** The Chats bar: the title, Search and the account, on the chrome surface (design-calm-shell 4.2). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatsTopBar(returning: Boolean, searchOpen: Boolean, onSearch: () -> Unit,
    accountButton: (@Composable () -> Unit)?, insets: WindowInsets, manageGroups: (() -> Unit)? = null) {
    TopAppBar(
        title = { if (returning) Text("Chats", style = dev.forgesworn.kithmoot.ui.theme.cappedTitleStyle(), maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() }) },
        actions = {
            if (returning) IconButton(onSearch, Modifier.size(48.dp)) {
                Icon(if (searchOpen) Icons.Filled.Close else Icons.Filled.Search, if (searchOpen) "Close search" else "Search chats")
            }
            if (returning && manageGroups != null) IconButton(manageGroups, Modifier.size(48.dp)) {
                Icon(Icons.Outlined.Folder, "Manage chat groups")
            }
            accountButton?.invoke()
        },
        windowInsets = insets,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    )
}

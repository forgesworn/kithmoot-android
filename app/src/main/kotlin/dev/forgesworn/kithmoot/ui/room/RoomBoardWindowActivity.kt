package dev.forgesworn.kithmoot.ui.room

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.board.RoomBoard
import dev.forgesworn.kithmoot.ui.RoomViewModel
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import dev.forgesworn.kithmoot.ui.theme.Appearance
import dev.forgesworn.kithmoot.ui.theme.Palette
import dev.forgesworn.kithmoot.ui.theme.TextSize
import java.lang.ref.WeakReference
import java.util.UUID

/** Hosts the active room's existing page in an adjacent task. The OS receives only a local launch token. */
class RoomBoardWindowActivity : ComponentActivity() {
    private var request: Request? = null
    private var model: RoomViewModel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val selected = pending?.takeIf { it.token == intent.getStringExtra(TOKEN) }
        val owner = selected?.owner?.get()
        if (selected == null || owner == null || owner.roomBoard.value !== selected.board) {
            if (selected != null) release(selected)
            finishAndRemoveTask()
            return
        }
        request = selected
        model = owner
        setRecentsScreenshotEnabled(false)
        enableEdgeToEdge()
        setContent {
            KithMootTheme(textScale = TextSize.load(this).scale, appearance = Appearance.load(this), palette = Palette.load(this)) {
                BoardWindow(owner, selected.board)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        request?.let { model?.setBoardWindowVisible(it.board, true) }
    }

    override fun onStop() {
        request?.let { model?.setBoardWindowVisible(it.board, false) }
        super.onStop()
    }

    override fun onDestroy() {
        if (!isChangingConfigurations) request?.let(::release)
        super.onDestroy()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun BoardWindow(owner: RoomViewModel, board: RoomBoard) {
        val current by owner.roomBoard.collectAsState()
        val room by owner.room.collectAsState()
        if (current !== board || room.roomId != board.roomId || room.selfParticipant != board.participant) {
            LaunchedEffect(Unit) { finishAndRemoveTask() }
            return
        }
        val start by owner.start.collectAsState()
        val fileActions = remember(owner) {
            FileChoiceActions(owner::choosePublicFileServer, owner::chooseOwnFileServer, owner::chooseNoFileUploads, owner::forgetOwnFileCheck)
        }
        var inviteOpen by rememberSaveable { mutableStateOf(false) }
        fun canInvite() = owner.canShareRoomInvitation(room.nativeHosting)
        RoomBoardSaveLauncher(owner)
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(room.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = ::finishAndRemoveTask) { Text("Close board") }
                }
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    RoomBoardEditor(board, owner, room, start.files, fileActions, ::finishAndRemoveTask) {
                        if (canInvite()) inviteOpen = true
                    }
                }
            }
        }
        if (inviteOpen && canInvite()) {
            ModalBottomSheet(
                onDismissRequest = { inviteOpen = false },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            ) {
                InviteSheet(room.joinUrl, remember(room.joinUrl, room.roomId, room.route, room.nativeHosting, room.canShareInvitation) { nearbyCodeFor(room) }, room.endsAt, room.canRotateInvitation, owner::rotateInvitation,
                    onDone = { inviteOpen = false }, canShare = ::canInvite, note = inviteSheetNote(room),
                    onMintOwnLink = (owner::mintOwnInvitation).takeIf { room.canMintOwnLink },
                    onRecoverExposedLink = (owner::recoverExposedRoomLink).takeIf { room.canRecoverExposedLink })
            }
        }
    }

    private class Request(val token: String, val owner: WeakReference<RoomViewModel>, val board: RoomBoard)

    internal companion object {
        private const val TOKEN = "board-window-token"
        private var pending: Request? = null

        fun open(activity: Activity, owner: RoomViewModel, board: RoomBoard): Boolean {
            if (owner.roomBoard.value !== board || board.separateWindow.value) return false
            val request = Request(UUID.randomUUID().toString(), WeakReference(owner), board)
            val intent = Intent(activity, RoomBoardWindowActivity::class.java).putExtra(TOKEN, request.token)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
            pending = request
            board.setSeparateWindow(true)
            return runCatching {
                activity.startActivity(intent)
                true
            }.getOrElse {
                release(request)
                false
            }
        }

        private fun release(request: Request) {
            if (pending === request) pending = null
            request.board.setSeparateWindow(false)
        }
    }
}

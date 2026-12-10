package dev.forgesworn.kithmoot.ui.room

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import dev.forgesworn.kithmoot.board.RoomBoard
import dev.forgesworn.kithmoot.board.RoomBoardBridge
import dev.forgesworn.kithmoot.board.RoomBoardCard
import dev.forgesworn.kithmoot.ui.FileChoice
import dev.forgesworn.kithmoot.ui.RoomState
import dev.forgesworn.kithmoot.ui.RoomViewModel

@Composable
internal fun RoomBoardEditor(
    board: RoomBoard, model: RoomViewModel, room: RoomState, files: FileChoice, fileActions: FileChoiceActions,
    onBack: () -> Unit, onInvite: () -> Unit,
) {
    var card by remember(board) { mutableStateOf<RoomBoardCard?>(null) }
    LaunchedEffect(board) { model.boardAssignment.collect { card = it } }
    RoomBoardPane(board, {
        model.dismissBoardFiles()
        onBack()
    }, onInvite, model.boardInvite, discussed = model.boardDiscuss)
    RoomBoardFileDialogs(model, files, fileActions)
    card?.let { selected ->
        RoomBoardAssignmentDialog(room, selected,
            onSubmit = { operation ->
                if (model.roomBoard.value === board) model.submitWork(null, operation, null)
                else card = null
            },
            onDismiss = { card = null },
        )
    }
}

/** The visible board window owns the system document picker for an export. */
@Composable
internal fun RoomBoardSaveLauncher(model: RoomViewModel, active: Boolean = true) {
    val pending by model.boardSave.collectAsState()
    var asked by rememberSaveable { mutableStateOf<String?>(null) }
    val saveExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(RoomBoardBridge.SAVE_TYPE)) { uri ->
        model.boardSaveChosen(uri)
    }
    LaunchedEffect(active, pending?.id) {
        val export = pending ?: return@LaunchedEffect
        if (!active || asked == export.id) return@LaunchedEffect
        asked = export.id
        try { saveExport.launch(export.name) } catch (_: ActivityNotFoundException) { model.boardSaveUnavailable() }
    }
}

package dev.forgesworn.kithmoot.ui.room

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.forgesworn.kithmoot.ui.FileChoice
import dev.forgesworn.kithmoot.ui.FileNotice
import dev.forgesworn.kithmoot.ui.RoomViewModel

@Composable
internal fun RoomBoardFileDialogs(model: RoomViewModel, choice: FileChoice, actions: FileChoiceActions) {
    DisposableEffect(model) { onDispose { model.dismissBoardFiles() } }
    val file by model.boardFile.collectAsState()
    val consent by model.boardFileConsent.collectAsState()
    consent?.let { request ->
        var choosing by remember(request) { mutableStateOf(false) }
        val cancel = { model.answerBoardFileConsent(request, false) }
        if (choosing) {
            WhereFilesGoDialog(choice, actions, onDone = {
                model.answerBoardFileConsent(request, choice.destination is dev.forgesworn.kithmoot.session.FileDestination.Server)
            })
        } else {
            FileNoticeDialog(FileNotice(request.origin, null), choice.retired, "Store files there",
                onAccept = { model.answerBoardFileConsent(request, true) },
                onChooseAnother = { choosing = true }, onDismiss = cancel)
        }
    }
    file?.let { selected ->
        FileAttachmentDialog(selected.attachment, model::closeBoardFile, groupSource = selected.source)
    }
}

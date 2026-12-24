package dev.forgesworn.kithmoot.ui

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.session.ChatAttachment
import dev.forgesworn.kithmoot.session.ChatMessage
import dev.forgesworn.kithmoot.ui.room.ChatPane
import dev.forgesworn.kithmoot.ui.theme.Appearance
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * The label that opens a file can be read on the bubble it sits in, in every theme, whoever sent it.
 * Measured on the pixels drawn: accessibility reads a label out whatever colour it is.
 */
class AttachmentLabelInkUiTest {
    @get:Rule val ui = createEmptyComposeRule()

    private val me = "03".repeat(32)
    private val rowan = "02".repeat(32)
    private val hash = "0a".repeat(32)
    private fun file(name: String, type: String) = ChatAttachment("https://files.example/$hash", hash, "0b".repeat(32), name, type, 512)
    private val labels = mapOf(
        "Open document: notes.txt" to file("notes.txt", "text/plain"),
        "Open attachment: photo.png" to file("photo.png", "image/png"),
        "Show recording: talk.webm" to file("talk.webm", "video/webm"),
        "Play voice note · files.example" to file("Voice note.webm", "audio/webm"),
    )
    private fun message(who: String) = ChatMessage("files-${who.take(2)}", who, who.take(2).repeat(32), "Some files", 1_800_000_000,
        if (who == me) "You" else "Rowan", attachments = labels.values.toList())

    @Test fun every_file_label_reads_on_its_bubble() {
        val out = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "labels").apply { mkdirs() }
        val faint = mutableListOf<String>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            for (look in Appearance.entries.filter { it != Appearance.SYSTEM }) for (who in listOf(me, rowan)) for (online in listOf(true, false)) {
                scenario.onActivity { it.setContent { KithMootTheme(appearance = look) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    key(look, who, online) { ChatPane(listOf(message(who)), me, { _, _ -> }, Modifier.fillMaxSize(), internetAllowed = online) }
                } } } }
                ui.waitForIdle()
                val sender = if (who == me) "own" else "received"
                val state = if (online) "enabled" else "disabled"
                File(out, "$look-$sender-$state.png").outputStream().use {
                    ui.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
                // A received label that cannot be pressed keeps the platform's faded ink, which has no contrast to meet.
                if (who == rowan && !online) continue
                for (label in labels.keys) {
                    val bitmap = ui.onNodeWithText(label, useUnmergedTree = true).captureToImage().asAndroidBitmap()
                    val pixels = IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
                    val ground = pixels.toList().groupingBy { it }.eachCount().maxBy { it.value }.key or (0xFF shl 24)
                    val contrast = pixels.maxOf { ColorUtils.calculateContrast(it or (0xFF shl 24), ground) }
                    if (contrast < 4.5) faint += "$look $sender $state \"$label\" %.1f".format(contrast)
                }
            }
        }
        assertEquals(emptyList<String>(), faint)
    }
}

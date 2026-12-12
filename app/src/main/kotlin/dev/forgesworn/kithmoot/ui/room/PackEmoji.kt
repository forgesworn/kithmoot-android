package dev.forgesworn.kithmoot.ui.room

import android.animation.ValueAnimator
import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import dev.forgesworn.kithmoot.R
import dev.forgesworn.kithmoot.session.*

@Composable
fun PackEmoji(emoji: String, modifier: Modifier = Modifier, standardStyle: TextStyle = MaterialTheme.typography.bodyLarge) {
    familiarArtworkDrawable(emoji)?.let { drawable ->
        val name = familiarEmojiTitle(emoji) ?: emoji
        Image(painterResource(drawable), emojiMeaning(emoji)?.let { "$name. $it" } ?: name, modifier)
        return
    }
    if (isOriginalEmoji(emoji)) {
        Image(painterResource(originalArtworkDrawable(emoji.removePrefix(":km_").removeSuffix(":"))), ORIGINAL_EMOJIS.first { it.first == emoji }.second, modifier)
        return
    }
    if (!isCultEmoji(emoji)) { Text(emoji, modifier, style = standardStyle); return }
    val id = when (emoji) { ":600_facepalm:" -> R.drawable.cult_600_facepalm; ":600_moon:" -> R.drawable.cult_600_moon; ":600_laser:" -> R.drawable.cult_600_laser; else -> R.drawable.cult_600 }
    val moving = emoji in setOf(":600_spin:", ":600_rainbow:") && ValueAnimator.areAnimatorsEnabled()
    val turn = if (moving) {
        val animation = rememberInfiniteTransition(label = "600 emoji")
        animation.animateFloat(0f, 360f, infiniteRepeatable(tween(4000, easing = LinearEasing)), label = "600 turn").value
    } else 0f
    Box(modifier, contentAlignment = Alignment.Center) {
        Image(painterResource(id), CULT_EMOJIS.first { it.first == emoji }.second,
            Modifier.fillMaxSize().graphicsLayer { rotationZ = if (emoji == ":600_spin:") turn else 0f },
            colorFilter = if (emoji == ":600_rainbow:") ColorFilter.colorMatrix(ColorMatrix(android.graphics.ColorMatrix().apply { setRotate(0, turn) }.array)) else null)
        val accent = when (emoji) { ":600_fire:" -> "🔥"; ":600_handshake:" -> "🤝"; else -> null }
        accent?.let { Text(it, Modifier.align(Alignment.BottomEnd)) }
    }
}

@Composable
fun PackMessageText(body: String, modifier: Modifier = Modifier, style: TextStyle = MaterialTheme.typography.bodyLarge, color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface,
    linkColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.primary, allowStandaloneEmoji: Boolean = true) {
    val trimmed = body.trim()
    val sticker = isCultEmoji(trimmed) || isOriginalEmoji(trimmed)
    val artwork = familiarArtworkDrawable(trimmed) != null
    val unicode = EmojiCatalog.name(trimmed)
    if (allowStandaloneEmoji && (sticker || artwork || unicode != null)) {
        Column(modifier) {
            PackEmoji(trimmed, Modifier.size(if (sticker) 144.dp else 80.dp), standardStyle = TextStyle(fontSize = 60.sp))
            emojiDisplayName(trimmed)?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = color) }
        }
        return
    }
    val blocks = remember(body) { messageBlocks(body) }
    if (blocks == null) InlineMessageText(body, modifier, style, color, linkColor)
    else MessageBlocks(blocks, modifier, style, color, linkColor)
}

@Composable
internal fun InlineMessageText(body: String, modifier: Modifier, style: TextStyle, color: Color, linkColor: Color) {
    // Links are split before artwork so emoji inside a URL stays copyable and tappable.
    val text = AnnotatedString.Builder()
    val codes = mutableSetOf<String>()
    for (token in splitLinks(body)) when (token) {
        is MessageToken.Link -> text.append(linkedMessage(token.url, linkColor))
        is MessageToken.Text -> {
            var offset = 0
            for (match in artworkMatches(token.value)) {
                text.append(token.value.substring(offset, match.start))
                text.appendInlineContent(match.value, match.value)
                codes += match.value
                offset = match.end
            }
            text.append(token.value.substring(offset))
        }
    }
    val inline = codes.associateWith { code -> InlineTextContent(Placeholder(28.sp, 28.sp, PlaceholderVerticalAlign.Center)) { PackEmoji(code, Modifier.fillMaxSize()) } }
    Text(text.toAnnotatedString(), modifier, style = style, color = color, inlineContent = inline)
}

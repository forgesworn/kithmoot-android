package dev.forgesworn.kithmoot.ui.room

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

@Composable
internal fun ChatShortcutRow(
    completion: ChatCompletion, tone: Int, selected: Int,
    choose: (ChatShortcut) -> Unit, dismiss: () -> Unit,
) {
    val list = rememberLazyListState()
    LaunchedEffect(selected, completion) { list.scrollToItem(selected) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        LazyRow(Modifier.weight(1f), state = list, contentPadding = PaddingValues(horizontal = 8.dp)) {
            items(completion.options, key = { it.code }) { row ->
                val current = row == completion.options[selected] && !completion.passive
                FilterChip(selected = current, onClick = { choose(row) }, modifier = Modifier.padding(end = 6.dp),
                    leadingIcon = {
                        if (row.media == null) PackEmoji(emojiForSkinTone(row.value, tone), Modifier.size(28.dp))
                        else Image(painterResource(originalArtworkDrawable(row.value)), null, Modifier.size(28.dp))
                    },
                    label = {
                        Column {
                            Text(row.label, maxLines = 1)
                            Text(":${row.code}", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                    })
            }
        }
        TextButton(onClick = dismiss) { Text("Hide") }
    }
}

package dev.forgesworn.kithmoot.ui.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.ui.theme.Appearance
import dev.forgesworn.kithmoot.ui.theme.LocalAppearanceSetting
import dev.forgesworn.kithmoot.ui.theme.LocalTextSizeSetting
import dev.forgesworn.kithmoot.ui.theme.Palette
import dev.forgesworn.kithmoot.ui.theme.TextSize

/** Display: how big the words are in KithMoot, on top of the phone's own size, and which look it wears. */
@Composable
internal fun DisplayPage() {
    SettingsSection("Text size") {
        val textSetting = LocalTextSizeSetting.current
        SettingsRadioGroup(TextSize.entries, textSetting.size, { it.label }, textSetting.set)
        Text("Messages, names and menus will look like this.", style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
        SettingsNote("Changes the words in KithMoot only, not the rest of your phone.")
        if (LocalContext.current.resources.configuration.fontScale > 1f) {
            SettingsNote("This adds to your phone's own text size, up to twice the standard size.")
        }
    }
    SettingsSection("Appearance") {
        val look = LocalAppearanceSetting.current
        SettingsRadioGroup(Appearance.entries, look.appearance, { it.label }, look.setAppearance)
        SettingsNote("System follows your phone's light, dark and contrast settings.")
        SettingsSwitchRow(
            "Colour vision palette",
            "Shows meanings in blue, yellow and pink instead of red and green. Designed for red-green colour vision differences and checked with simulations.",
            look.palette == Palette.BLUE_YELLOW,
        ) { look.setPalette(if (it) Palette.BLUE_YELLOW else Palette.STANDARD) }
        SettingsNote("Text size and Appearance are saved on this phone only.")
    }
}

private val Appearance.label: String
    get() = when (this) {
        Appearance.SYSTEM -> "System"
        Appearance.LIGHT -> "Light"
        Appearance.DARK -> "Dark"
        Appearance.CONTRAST_LIGHT -> "High contrast light"
        Appearance.CONTRAST_DARK -> "High contrast dark"
    }

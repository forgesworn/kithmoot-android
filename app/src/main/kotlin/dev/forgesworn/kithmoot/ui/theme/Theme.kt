package dev.forgesworn.kithmoot.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import android.provider.Settings
import androidx.core.view.WindowCompat

/**
 * What the Material colour scheme has no slot for. Read it with
 * `MaterialTheme.kithMoot`.
 *
 * @property mine my bubbles, and [onMine] the text on them.
 * @property bubble others' bubbles: `--bubble`, which is not any one of
 * Material's surface containers in both themes (in light it is a grey, while
 * the raised surface is white).
 * @property agent the ink of the "Agent" label, always inside an outlined pill.
 * @property ok call on, checked, and [onLive] the ink on a fill of it.
 * @property warn the amber stage of a self-destruct countdown, with [onWarn]
 * on it; the stage is told by its colour as well as its words, and the colour
 * vision palette turns the amber to yellow.
 * @property dangerFill a destructive fill (hang up, record) with [onDangerFill]
 * on it.
 * @property speakInk the ink of the speaking trace; [tileBg] the ground of a
 * call tile and the trace panel.
 * @property highContrast a higher-contrast look is in force (Android's "high
 * contrast text", or one of the two high contrast themes): the muted and
 * boundary colours are already stronger in the scheme, and bubbles gain a
 * one-dp boundary.
 */
@Immutable
data class KithMootTokens(
    val mine: Color,
    val onMine: Color,
    val bubble: Color,
    val agent: Color,
    val ok: Color,
    val warn: Color,
    val onWarn: Color,
    val dangerFill: Color,
    val onDangerFill: Color,
    val onLive: Color,
    val speakInk: Color,
    val tileBg: Color,
    val highContrast: Boolean,
)

/**
 * The tokens Material has no slot for. [warn] and [onWarn] are the amber
 * stage of a countdown: the `fuse-amber` pair, which every theme checks at
 * 4.5:1 and the colour vision palette turns yellow.
 */
private fun tokensOf(t: ThemeValues, highContrast: Boolean) = KithMootTokens(
    mine = t.mine, onMine = t.onMine, bubble = t.bubble, agent = t.agent, ok = t.ok,
    warn = t.fuseAmber, onWarn = t.onFuseAmber,
    dangerFill = t.dangerFill, onDangerFill = t.onDangerFill, onLive = t.onLive,
    speakInk = t.speakInk, tileBg = t.tileBg,
    highContrast = highContrast,
)

val LocalKithMootTokens = staticCompositionLocalOf { tokensOf(Dark, false) }

/** The tokens of the current theme. */
val MaterialTheme.kithMoot: KithMootTokens
    @Composable @ReadOnlyComposable get() = LocalKithMootTokens.current

/**
 * The palette: the calm shell's token set (design-calm-shell section 4.2) and
 * the theme layer's four themes and colour vision palette, one value set for
 * web, desktop and here (generated into Palette.kt from the shared token file).
 *
 * Every pair is chosen for contrast rather than for fashion, and the rule is
 * absolute: no grey text on a grey ground, anywhere. A room is read across a
 * desk, at a glance, often by someone who has taken their glasses off, so body
 * text is 7:1 or better on every surface it sits on and the dimmest text,
 * `onSurfaceVariant`, stays above 6:1 (7:1 in the high contrast themes).
 *
 * Material slots map to the design tokens as follows: `primary` is the accent,
 * `surface` the conversation canvas (`--bg`), `surfaceContainer` the chrome
 * (`--surface`), `surfaceContainerHigh` menus and sheets (`--raised`),
 * `secondaryContainer` the selected row (`--selected`), `outline` the control
 * boundary, `outlineVariant` the hairline, `onSurfaceVariant` the muted text
 * and `error` the destructive text. What Material has no slot for is in
 * [KithMootTokens].
 */
private fun schemeOf(t: ThemeValues, dark: Boolean): ColorScheme =
    (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = t.accent,
        onPrimary = t.onAccent,
        primaryContainer = t.mine,
        onPrimaryContainer = t.onMine,
        secondary = t.accent,
        onSecondary = t.onAccent,
        secondaryContainer = t.selected,
        onSecondaryContainer = t.text,
        tertiary = t.link,
        onTertiary = t.onAccent,
        error = t.danger,
        onError = t.onDanger,
        errorContainer = t.fuseRed,
        onErrorContainer = t.onFuseRed,
        background = t.bg,
        onBackground = t.text,
        surface = t.bg,
        onSurface = t.text,
        surfaceVariant = t.selected,
        onSurfaceVariant = t.muted,
        surfaceContainerLowest = t.bg,
        surfaceContainerLow = t.bg,
        surfaceContainer = t.surface,
        surfaceContainerHigh = t.raised,
        surfaceContainerHighest = t.selected,
        outline = t.controlLine,
        outlineVariant = t.line,
    )

/** The look in force: its colours and whether it is a dark one (status bar icons, scheme). */
internal class ResolvedTheme(val values: ThemeValues, val dark: Boolean, val highContrast: Boolean)

/**
 * Picks the colours for the choice. System follows the phone's dark setting
 * and its "high contrast text" setting; Light and Dark still take the
 * system's more-contrast bump (it is the person's own setting); the two high
 * contrast themes are already past it and ignore it.
 */
internal fun resolveTheme(appearance: Appearance, palette: Palette, systemDark: Boolean, highContrastText: Boolean): ResolvedTheme {
    val blue = palette == Palette.BLUE_YELLOW
    return when (appearance) {
        Appearance.CONTRAST_DARK -> ResolvedTheme(if (blue) ContrastDarkBlueYellow else ContrastDark, dark = true, highContrast = true)
        Appearance.CONTRAST_LIGHT -> ResolvedTheme(if (blue) ContrastLightBlueYellow else ContrastLight, dark = false, highContrast = true)
        else -> {
            val dark = when (appearance) { Appearance.DARK -> true; Appearance.LIGHT -> false; else -> systemDark }
            val values = when {
                dark && highContrastText -> if (blue) DarkMoreContrastBlueYellow else DarkMoreContrast
                dark -> if (blue) DarkBlueYellow else Dark
                highContrastText -> if (blue) LightMoreContrastBlueYellow else LightMoreContrast
                else -> if (blue) LightBlueYellow else Light
            }
            ResolvedTheme(values, dark, highContrastText)
        }
    }
}

/** Whether the system's "high contrast text" setting is on (read where Android keeps it; off if unreadable). */
@Composable
private fun rememberHighContrastText(): Boolean {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(configuration) {
        runCatching { Settings.Secure.getInt(context.contentResolver, "high_text_contrast_enabled", 0) == 1 }.getOrDefault(false)
    }
}

/**
 * [darkTheme] is what System means; tests and previews may pin it. Every real
 * entry point passes the person's [appearance] and [palette] (the default is
 * the never-chosen state), and the status bar icons follow the resolved theme.
 */
@Composable
fun KithMootTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    textScale: Float = 1f,
    appearance: Appearance = Appearance.SYSTEM,
    palette: Palette = Palette.STANDARD,
    content: @Composable () -> Unit,
) {
    val highContrastText = rememberHighContrastText()
    val resolved = resolveTheme(appearance, palette, darkTheme, highContrastText)
    val dark = resolved.dark
    val scheme = remember(resolved.values, dark) { schemeOf(resolved.values, dark) }
    val tokens = remember(resolved.values, resolved.highContrast) { tokensOf(resolved.values, resolved.highContrast) }
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            // Only the icon polarity is set. The bars themselves are transparent
            // under edge-to-edge and the screens draw their own ground behind
            // them, which is what keeps the header one continuous colour.
            val window = (view.context as Activity).window
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    // The text size choice rides on the font scale, so every sp in the app
    // grows with it and nothing laid out in dp moves. The product is capped at
    // Android's own ceiling (see effectiveFontScale).
    val density = LocalDensity.current
    MaterialTheme(
        colorScheme = scheme,
        typography = KithMootTypography,
    ) {
        CompositionLocalProvider(
            LocalDensity provides Density(density.density, effectiveFontScale(density.fontScale, textScale)),
            LocalKithMootTokens provides tokens,
            content = content,
        )
    }
}

/**
 * The title style for a top bar, held to 1.5 times the standard size however
 * large the text is set, so the title never clips inside the bar (F2, F13).
 * Body text keeps scaling; only bar titles are capped.
 */
@Composable
fun cappedTitleStyle(): TextStyle {
    val base = MaterialTheme.typography.titleLarge
    val fontScale = LocalDensity.current.fontScale
    return base.copy(fontSize = base.fontSize * (minOf(fontScale, TITLE_SCALE_CAP) / fontScale))
}

private const val TITLE_SCALE_CAP = 1.5f

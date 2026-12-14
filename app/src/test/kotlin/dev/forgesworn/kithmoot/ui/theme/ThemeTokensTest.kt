package dev.forgesworn.kithmoot.ui.theme

import androidx.compose.ui.graphics.Color
import kotlin.math.floor
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The vendored copy of the web app's token file against the generated
 * Palette.kt, and the file's own contrast promises recomputed for every
 * combination that can be on screen. A stale copy of either fails the build.
 */
class ThemeTokensTest {
    private val tokens: JsonObject = Json.parseToJsonElement(
        checkNotNull(javaClass.classLoader!!.getResourceAsStream("theme/tokens.json")) { "theme/tokens.json is not vendored" }
            .readBytes().decodeToString(),
    ).jsonObject

    private class Combination(val theme: String, val more: Boolean, val palette: String, val values: Map<String, String>) {
        val key get() = theme + (if (more) "+more" else "") + (if (palette == "standard") "" else "+$palette")
        override fun toString() = key
    }

    private fun strings(o: JsonObject) = o.mapValues { it.value.jsonPrimitive.content }

    /** The web's resolution: the theme, then the more-contrast bump (dark and light only), then the palette. */
    private fun resolve(theme: String, more: Boolean, palette: String): Map<String, String> {
        val out = strings(tokens["themes"]!!.jsonObject[theme]!!.jsonObject["values"]!!.jsonObject).toMutableMap()
        if (more) tokens["moreContrast"]!!.jsonObject[theme]?.let { out.putAll(strings(it.jsonObject)) }
        if (palette != "standard") out.putAll(strings(tokens["palettes"]!!.jsonObject[palette]!!.jsonObject[theme]!!.jsonObject))
        return out
    }

    private val combinations: List<Combination> = buildList {
        for (palette in listOf("standard", "blue-yellow")) {
            for (theme in listOf("dark", "light", "contrast-dark", "contrast-light")) add(Combination(theme, false, palette, resolve(theme, false, palette)))
            for (theme in listOf("dark", "light")) add(Combination(theme, true, palette, resolve(theme, true, palette)))
        }
    }

    private fun hex(value: String): Pair<List<Double>, Double> {
        val rgb = Regex("^rgb\\((\\d+) (\\d+) (\\d+) / (\\d+)%\\)$").matchEntire(value)
        if (rgb != null) {
            val (r, g, b, a) = rgb.destructured
            return listOf(r.toDouble() / 255, g.toDouble() / 255, b.toDouble() / 255) to a.toDouble() / 100
        }
        require(Regex("^#[0-9a-fA-F]{6}$").matches(value)) { "not a colour: $value" }
        return listOf(0, 2, 4).map { value.substring(1 + it, 3 + it).toInt(16) / 255.0 } to 1.0
    }

    private fun colour(value: String): Color {
        val (rgb, alpha) = hex(value)
        val byte = { c: Double -> (c * 255).let { floor(it + 0.5).toLong() } }
        val a = floor(alpha * 255 + 0.5).toLong()
        return Color(((a shl 24) or (byte(rgb[0]) shl 16) or (byte(rgb[1]) shl 8) or byte(rgb[2])).toInt())
    }

    private fun luminance(rgb: List<Double>): Double {
        val l = rgb.map { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * l[0] + 0.7152 * l[1] + 0.0722 * l[2]
    }

    private fun ratio(a: List<Double>, b: List<Double>): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun over(value: String, ground: List<Double>): List<Double> {
        val (rgb, alpha) = hex(value)
        return rgb.mapIndexed { i, c -> c * alpha + ground[i] * (1 - alpha) }
    }

    @Test fun `there are twelve combinations and Palette kt has each of them`() {
        assertEquals(12, combinations.size)
        assertEquals(combinations.map { it.key }.toSet(), ResolvedThemes.keys)
    }

    @Test fun `every generated value matches the vendored token file`() {
        for (c in combinations) {
            val generated = ResolvedThemes.getValue(c.key).byToken()
            val expected = c.values.filterKeys { it != "shadow" }
            assertEquals(expected.keys, generated.keys, "token names for $c")
            for ((token, value) in expected) assertEquals(colour(value), generated.getValue(token), "$token in $c")
        }
    }

    @Test fun `every contrast check in the token file passes for every combination`() {
        val failures = mutableListOf<String>()
        for (c in combinations) {
            val high = c.theme.startsWith("contrast")
            for (check in tokens["checks"]!!.jsonArray.map { it.jsonObject }) {
                val min = check[if (high) "contrastMin" else "min"]!!.jsonPrimitive.double
                val pairs: List<Pair<String, String>> = check["pairs"]?.jsonArray?.map { it.jsonArray[0].jsonPrimitive.content to it.jsonArray[1].jsonPrimitive.content }
                    ?: check["fg"]!!.jsonArray.flatMap { fg -> check["bg"]!!.jsonArray.map { bg -> fg.jsonPrimitive.content to bg.jsonPrimitive.content } }
                val overGround = check["over"]?.jsonPrimitive?.contentOrNull?.let { hex(it).first }
                for ((fg, bg) in pairs) {
                    fun value(ref: String) = if (ref.startsWith("#")) ref else checkNotNull(c.values[ref]) { "no token $ref" }
                    val back = over(value(bg), overGround ?: listOf(0.0, 0.0, 0.0))
                    val front = if (overGround != null) over(value(fg), overGround) else over(value(fg), back)
                    val result = ratio(front, back)
                    if (result < min) failures += "$c: $fg on $bg is ${"%.2f".format(result)}, needs $min"
                }
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test fun `the speaking and live inks are not the standard green in the colour vision palette`() {
        for (c in combinations.filter { it.palette == "blue-yellow" }) {
            for (token in listOf("ok", "speak-ring", "danger", "warn")) {
                val standard = resolve(c.theme, c.more, "standard")[token]
                assertTrue(c.values[token] != standard, "$token must change in $c")
            }
        }
    }
}

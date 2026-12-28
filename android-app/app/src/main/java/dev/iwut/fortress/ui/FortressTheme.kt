package dev.iwut.fortress.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.iwut.fortress.ui.components.SquircleShape
import org.json.JSONArray
import org.json.JSONObject

private val FortressLightColors = lightColorScheme(
    primary = Color(0xFF007AFF),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE5F1FF),
    onPrimaryContainer = Color(0xFF003D80),
    secondary = Color(0xFF34C759),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE1F7E7),
    onSecondaryContainer = Color(0xFF0D4D20),
    tertiary = Color(0xFFAF52DE),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFF2F2F7),
    onBackground = Color(0xFF1C1C1E),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1C1C1E),
    surfaceVariant = Color(0xFFE5E5EA),
    onSurfaceVariant = Color(0xFF6C6C70),
    outline = Color(0xFFC6C6C8),
    outlineVariant = Color(0xFFD8D8DF),
    error = Color(0xFFFF3B30),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFE5E3),
    onErrorContainer = Color(0xFF8C1D18),
)

private val FortressDarkColors = darkColorScheme(
    primary = Color(0xFF0A84FF),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF153152),
    onPrimaryContainer = Color(0xFFC9E3FF),
    secondary = Color(0xFF30D158),
    onSecondary = Color(0xFF003914),
    secondaryContainer = Color(0xFF12361E),
    onSecondaryContainer = Color(0xFFC6F6D5),
    tertiary = Color(0xFFBF5AF2),
    onTertiary = Color(0xFF3B0757),
    background = Color(0xFF0E0F11),
    onBackground = Color(0xFFF2F2F7),
    surface = Color(0xFF1C1E21),
    onSurface = Color(0xFFF2F2F7),
    surfaceVariant = Color(0xFF2C2C2E),
    onSurfaceVariant = Color(0xFF8E8E93),
    outline = Color(0xFF48484A),
    outlineVariant = Color(0xFF38383A),
    error = Color(0xFFFF453A),
    onError = Color(0xFF5A0B0B),
    errorContainer = Color(0xFF4A1B19),
    onErrorContainer = Color(0xFFFFCFCB),
)

private val FortressShapes = Shapes(
    extraSmall = SquircleShape(8.dp),
    small = SquircleShape(10.dp),
    medium = SquircleShape(16.dp),
    large = SquircleShape(22.dp),
    extraLarge = SquircleShape(28.dp),
)

@Composable
fun FortressTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> FortressDarkColors
        else -> FortressLightColors
    }
    MaterialTheme(
        colorScheme = colorScheme,
        shapes = FortressShapes,
        content = content,
    )
}

/**
 * Composites [background] at its own alpha (or [opacity] override) over [backdrop]
 * and returns a crisp readable text color (dark ink on bright blended cards, white otherwise).
 */
fun resolveBlendedTextColor(
    background: Color,
    backdrop: Color,
    opacity: Float? = null,
): Color {
    val effectiveBg = if (opacity != null) {
        background.copy(alpha = opacity.coerceIn(0f, 1f))
    } else {
        background
    }
    val blended = effectiveBg.compositeOver(backdrop)
    return if (blended.luminance() > 0.30f) {
        Color(0xFF1C1C1E)
    } else {
        Color.White
    }
}

private val RGBA_REGEX = Regex(
    """rgba?\(\s*(\d{1,3})\s*,\s*(\d{1,3})\s*,\s*(\d{1,3})(?:\s*,\s*([0-9]*\.?[0-9]+))?\s*\)""",
    RegexOption.IGNORE_CASE,
)

/**
 * Parses palette colors from CSS `rgba(r,g,b,a)` / `rgb(r,g,b)` or `#RGB` / `#RRGGBB` / `#AARRGGBB`.
 */
fun parsePaletteColor(raw: String, opacityOverride: Float? = null): Color? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    RGBA_REGEX.matchEntire(text)?.let { match ->
        val r = match.groupValues[1].toIntOrNull()?.coerceIn(0, 255) ?: return null
        val g = match.groupValues[2].toIntOrNull()?.coerceIn(0, 255) ?: return null
        val b = match.groupValues[3].toIntOrNull()?.coerceIn(0, 255) ?: return null
        val alphaRaw = match.groupValues[4].takeIf { it.isNotEmpty() }?.toFloatOrNull() ?: 1f
        val alpha = (opacityOverride ?: alphaRaw).coerceIn(0f, 1f)
        return Color(red = r / 255f, green = g / 255f, blue = b / 255f, alpha = alpha)
    }
    if (!text.startsWith("#")) return null
    val hex = text.removePrefix("#")
    val parsedArgb = when (hex.length) {
        3 -> {
            val r = hex[0].digitToIntOrNull(16) ?: return null
            val g = hex[1].digitToIntOrNull(16) ?: return null
            val b = hex[2].digitToIntOrNull(16) ?: return null
            (0xFF shl 24) or ((r * 17) shl 16) or ((g * 17) shl 8) or (b * 17)
        }
        6 -> {
            val rgb = hex.toLongOrNull(16) ?: return null
            (0xFF000000L or rgb).toInt()
        }
        8 -> {
            hex.toLongOrNull(16)?.toInt() ?: return null
        }
        else -> return null
    }
    val base = Color(parsedArgb)
    return if (opacityOverride != null) {
        base.copy(alpha = opacityOverride.coerceIn(0f, 1f))
    } else {
        base
    }
}

fun parsePaletteColorsJson(colorsJson: String): List<String> = runCatching {
    val array = JSONArray(colorsJson)
    buildList(array.length()) {
        for (i in 0 until array.length()) {
            val item = array.optString(i).trim()
            if (item.isNotEmpty()) add(item)
        }
    }
}.getOrDefault(emptyList())

fun parsePaletteOverridesJson(overridesJson: String): Map<String, String> = runCatching {
    val obj = JSONObject(overridesJson)
    buildMap {
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = obj.optString(key).trim()
            if (value.isNotEmpty()) put(key, value)
        }
    }
}.getOrDefault(emptyMap())

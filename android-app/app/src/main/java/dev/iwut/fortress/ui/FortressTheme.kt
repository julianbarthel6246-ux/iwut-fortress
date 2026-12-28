package dev.iwut.fortress.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONArray
import org.json.JSONObject

private val FortressLightColors = lightColorScheme(
    primary = Color(0xFF1D4E89),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD6E4F7),
    onPrimaryContainer = Color(0xFF0A2444),
    secondary = Color(0xFF2B6F68),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCDEBE6),
    onSecondaryContainer = Color(0xFF0C3430),
    tertiary = Color(0xFF6B4E8A),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFF6F8FB),
    onBackground = Color(0xFF141B24),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF141B24),
    surfaceVariant = Color(0xFFE7ECF3),
    onSurfaceVariant = Color(0xFF475467),
    outline = Color(0xFFB5C0CE),
    outlineVariant = Color(0xFFD8E0EA),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
)

private val FortressDarkColors = darkColorScheme(
    primary = Color(0xFF9AC5F8),
    onPrimary = Color(0xFF0B2A4F),
    primaryContainer = Color(0xFF163E6C),
    onPrimaryContainer = Color(0xFFD6E4F7),
    secondary = Color(0xFF83D5CB),
    onSecondary = Color(0xFF003732),
    secondaryContainer = Color(0xFF13524C),
    onSecondaryContainer = Color(0xFFCDEBE6),
    tertiary = Color(0xFFD2B4F5),
    onTertiary = Color(0xFF391D56),
    background = Color(0xFF0F141B),
    onBackground = Color(0xFFE3E8F0),
    surface = Color(0xFF161C24),
    onSurface = Color(0xFFE3E8F0),
    surfaceVariant = Color(0xFF232C38),
    onSurfaceVariant = Color(0xFF98A6B8),
    outline = Color(0xFF4A586B),
    outlineVariant = Color(0xFF2E3947),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
)

private val FortressShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
)

@Composable
fun FortressTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            WindowInsetsControllerCompat(window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }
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

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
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

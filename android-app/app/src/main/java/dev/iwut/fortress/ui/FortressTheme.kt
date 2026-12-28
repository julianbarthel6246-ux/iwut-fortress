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
    primary = Color(0xFF007AFF),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF0A2E5C),
    secondary = Color(0xFF34C759),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD8F8E1),
    onSecondaryContainer = Color(0xFF0A3D1B),
    tertiary = Color(0xFFAF52DE),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFF5F6F8),
    onBackground = Color(0xFF11181C),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF11181C),
    surfaceVariant = Color(0xFFEEF0F4),
    onSurfaceVariant = Color(0xFF687076),
    outline = Color(0xFFD1D5DB),
    outlineVariant = Color(0xFFE5E7EB),
    error = Color(0xFFEF4444),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
)

private val FortressDarkColors = darkColorScheme(
    primary = Color(0xFF4DA3FF),
    onPrimary = Color(0xFF00244D),
    primaryContainer = Color(0xFF1E3A5F),
    onPrimaryContainer = Color(0xFFD8EBFF),
    secondary = Color(0xFF30D158),
    onSecondary = Color(0xFF003914),
    secondaryContainer = Color(0xFF163B24),
    onSecondaryContainer = Color(0xFFC8F7D4),
    tertiary = Color(0xFFBF5AF2),
    onTertiary = Color(0xFF3B0757),
    background = Color(0xFF121315),
    onBackground = Color(0xFFECEDEE),
    surface = Color(0xFF1C1E21),
    onSurface = Color(0xFFECEDEE),
    surfaceVariant = Color(0xFF26292E),
    onSurfaceVariant = Color(0xFF9BA1A6),
    outline = Color(0xFF3E4249),
    outlineVariant = Color(0xFF2C2F33),
    error = Color(0xFFF87171),
    onError = Color(0xFF5A0B0B),
    errorContainer = Color(0xFF4C1D1D),
    onErrorContainer = Color(0xFFFECACA),
)

private val FortressShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
)

@Composable
fun FortressTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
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

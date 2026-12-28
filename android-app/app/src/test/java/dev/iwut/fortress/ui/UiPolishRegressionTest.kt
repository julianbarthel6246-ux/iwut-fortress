package dev.iwut.fortress.ui

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.iwut.fortress.data.BuiltinPalettes
import dev.iwut.fortress.data.CourseEntity
import dev.iwut.fortress.data.CourseSource
import dev.iwut.fortress.ui.components.SquircleShape
import dev.iwut.fortress.ui.components.computeLiquidPillDeformation
import dev.iwut.fortress.ui.tools.CURATED_PALETTE_SWATCHES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import uniffi.iwut_core.IwutException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UiPolishRegressionTest {

    private val lightBackdrop = Color.White
    private val darkBackdrop = Color(0xFF151718)
    private val darkInk = Color(0xFF1C1C1E)
    private val hex6Regex = Regex("^#[0-9A-Fa-f]{6}$")

    @Test
    fun resolveBlendedTextColor_adaptsToOpacityAndBackdrop() {
        val deepBlue = Color(0xFF003D80)
        val pastelYellow = Color(0xFFFDE68A)
        val pureWhite = Color.White
        val slateBlue = Color(0xFF1E3A8A)

        // Opaque dark card -> white text in both light & dark modes.
        assertEquals(Color.White, resolveBlendedTextColor(deepBlue, lightBackdrop, opacity = 1.0f))
        assertEquals(Color.White, resolveBlendedTextColor(deepBlue, darkBackdrop, opacity = 1.0f))

        // Low-opacity dark card blended over white backdrop becomes light -> dark ink!
        assertEquals(darkInk, resolveBlendedTextColor(deepBlue, lightBackdrop, opacity = 0.30f))
        // Same low-opacity dark card over dark backdrop stays dark -> white ink!
        assertEquals(Color.White, resolveBlendedTextColor(deepBlue, darkBackdrop, opacity = 0.30f))

        // 50% opacity slate blue: light over white, dark over dark backdrop.
        assertEquals(darkInk, resolveBlendedTextColor(slateBlue, lightBackdrop, opacity = 0.50f))
        assertEquals(Color.White, resolveBlendedTextColor(slateBlue, darkBackdrop, opacity = 0.50f))

        // Pastel yellow stays bright at 100% and 50% on light backdrop -> dark ink.
        assertEquals(darkInk, resolveBlendedTextColor(pastelYellow, lightBackdrop, opacity = 1.0f))
        assertEquals(darkInk, resolveBlendedTextColor(pastelYellow, lightBackdrop, opacity = 0.50f))
        assertEquals(darkInk, resolveBlendedTextColor(pastelYellow, lightBackdrop, opacity = 0.30f))

        // Low-opacity pastel yellow over dark backdrop becomes dark -> white ink.
        assertEquals(Color.White, resolveBlendedTextColor(pastelYellow, darkBackdrop, opacity = 0.30f))
        assertEquals(Color.White, resolveBlendedTextColor(pastelYellow, darkBackdrop, opacity = 0.50f))
        assertEquals(darkInk, resolveBlendedTextColor(pastelYellow, darkBackdrop, opacity = 1.0f))

        // Bright white card: dark ink on light backdrop across all opacities,
        // dark ink on dark backdrop at 100%, white ink at 30% on dark backdrop.
        assertEquals(darkInk, resolveBlendedTextColor(pureWhite, lightBackdrop, opacity = 0.30f))
        assertEquals(darkInk, resolveBlendedTextColor(pureWhite, lightBackdrop, opacity = 1.0f))
        assertEquals(Color.White, resolveBlendedTextColor(pureWhite, darkBackdrop, opacity = 0.30f))
        assertEquals(darkInk, resolveBlendedTextColor(pureWhite, darkBackdrop, opacity = 1.0f))
    }

    @Test
    fun curatedPaletteSwatches_areValidSixDigitHexAndParseable() {
        assertTrue("CURATED_PALETTE_SWATCHES must not be empty", CURATED_PALETTE_SWATCHES.isNotEmpty())
        assertEquals(
            "CURATED_PALETTE_SWATCHES should not contain duplicate colors",
            CURATED_PALETTE_SWATCHES.size,
            CURATED_PALETTE_SWATCHES.toSet().size,
        )
        CURATED_PALETTE_SWATCHES.forEach { token ->
            assertTrue("Expected #RRGGBB hex token, got: $token", hex6Regex.matches(token))
            assertNotNull("parsePaletteColor failed for token: $token", parsePaletteColor(token))
        }
    }

    @Test
    fun defaultPalette_isTenHarmonizedHexColorsWithDarkInkAtDefaultOpacity() {
        val defaultPalette = BuiltinPalettes.ALL.first { it.name == BuiltinPalettes.DEFAULT_NAME }
        val tokens = parsePaletteColorsJson(defaultPalette.colorsJson)
        assertEquals("Default palette should contain 10 harmonized hues", 10, tokens.size)
        assertEquals("Default palette colors must be unique", tokens.size, tokens.toSet().size)

        tokens.forEach { token ->
            assertTrue("Expected #RRGGBB hex token in default palette, got: $token", hex6Regex.matches(token))
            val color = parsePaletteColor(token)
            assertNotNull("Failed to parse default palette color: $token", color)
            assertEquals(
                "Expected crisp dark ink on bright pastel $token (0.85f) in light mode",
                darkInk,
                resolveBlendedTextColor(color!!, lightBackdrop, opacity = 0.85f),
            )
            assertEquals(
                "Expected crisp dark ink on bright pastel $token (0.85f) in dark mode",
                darkInk,
                resolveBlendedTextColor(color, darkBackdrop, opacity = 0.85f),
            )
        }
    }

    @Test
    fun computeLiquidPillDeformation_stretchesHorizontallyAndSquashesVerticallyWithinBounds() {
        val rest = computeLiquidPillDeformation(0f)
        assertEquals(1.0f, rest.scaleX, 0.0001f)
        assertEquals(1.0f, rest.scaleY, 0.0001f)

        val rightSwipe = computeLiquidPillDeformation(0.8f)
        val leftSwipe = computeLiquidPillDeformation(-0.8f)
        assertEquals(rightSwipe, leftSwipe)
        assertTrue("Expected horizontal stretch > 1", rightSwipe.scaleX > 1.0f)
        assertTrue("Expected vertical squash < 1", rightSwipe.scaleY < 1.0f)

        val extreme = computeLiquidPillDeformation(12.0f)
        assertEquals(1.24f, extreme.scaleX, 0.0001f)
        assertEquals(0.86f, extreme.scaleY, 0.0001f)
    }

    @Test
    fun squircleShape_generatesValidOutlinesAcrossRadiiAndDirections() {
        val density = Density(density = 3f)
        val shapes = listOf(
            SquircleShape(0.dp) to Size(120f, 80f),
            SquircleShape(10.dp) to Size(120f, 80f),
            SquircleShape(16.dp) to Size(300f, 200f),
            SquircleShape(topStart = 28.dp, topEnd = 28.dp, bottomEnd = 0.dp, bottomStart = 0.dp) to Size(1080f, 600f),
            SquircleShape(24.dp) to Size(28f, 160f),
        )
        for ((shape, size) in shapes) {
            for (dir in listOf(LayoutDirection.Ltr, LayoutDirection.Rtl)) {
                val outline = shape.createOutline(size, dir, density)
                val bounds = outline.bounds
                assertTrue("Expected positive width for $shape $dir", bounds.width > 0f)
                assertTrue("Expected positive height for $shape $dir", bounds.height > 0f)
                if (shape.topStart == SquircleShape(0.dp).topStart &&
                    shape.topEnd == SquircleShape(0.dp).topEnd &&
                    shape.bottomEnd == SquircleShape(0.dp).bottomEnd &&
                    shape.bottomStart == SquircleShape(0.dp).bottomStart
                ) {
                    assertTrue(outline is Outline.Rectangle)
                }
            }
        }
    }

    @Test
    fun computeDayColumnWeights_compressesEmptyWeekendsAndExpandsOccupiedOnes() {
        fun courseOn(day: Int) = CourseEntity(
            name = "测试课程",
            room = "鉴一101",
            teacher = "张老师",
            dayOfWeek = day,
            sectionStart = 1,
            sectionEnd = 2,
            weekStart = 1,
            weekEnd = 16,
            source = CourseSource.IMPORTED,
        )

        val weekdayOnly = computeDayColumnWeights(listOf(courseOn(1), courseOn(5)))
        assertEquals(7, weekdayOnly.size)
        for (i in 0..4) assertEquals(1.0f, weekdayOnly[i], 0.0001f)
        assertEquals(0.68f, weekdayOnly[5], 0.0001f)
        assertEquals(0.68f, weekdayOnly[6], 0.0001f)

        val withSat = computeDayColumnWeights(listOf(courseOn(3), courseOn(6)))
        assertEquals(1.0f, withSat[5], 0.0001f)
        assertEquals(0.68f, withSat[6], 0.0001f)

        val withBoth = computeDayColumnWeights(listOf(courseOn(6), courseOn(7)))
        assertEquals(1.0f, withBoth[5], 0.0001f)
        assertEquals(1.0f, withBoth[6], 0.0001f)
    }

    @Test
    fun formatFriendlyError_translatesRawEnglishMessages() {
        val rawExamErr = formatFriendlyError(IwutException.Parse("missing arranged array in exam response"))
        assertTrue("Expected Chinese exam format error, got: $rawExamErr", rawExamErr.contains("教务系统"))
        assertFalse("Should not leak raw English: $rawExamErr", rawExamErr.contains("missing arranged"))

        val rawTimeout = formatFriendlyError(IwutException.Network("request timed out"))
        assertTrue(rawTimeout.contains("超时"))

        val rawMismatch = formatFriendlyError(IwutException.Parse("session student_id mismatch"))
        assertTrue(rawMismatch.contains("不一致"))

        val chineseErr = formatFriendlyError(IwutException.Parse("会话已过期，请重新登录"))
        assertEquals("会话已过期，请重新登录", chineseErr)
    }

    @Test
    fun compactDayNumber_extractsDayOnly() {
        assertEquals("28", compactDayNumber("12/28"))
        assertEquals("3", compactDayNumber("5/3"))
        assertEquals("14", compactDayNumber("14"))
        assertEquals("", compactDayNumber(""))
    }

    @Test
    fun weekHeaderMonthLabel_formatsMonthOrFallbackWeek() {
        assertEquals("9月", weekHeaderMonthLabel("2026-09-07", 1))
        assertEquals("10月", weekHeaderMonthLabel("2026-09-07", 5))
        assertEquals("3周", weekHeaderMonthLabel("", 3))
        assertEquals("2周", weekHeaderMonthLabel("invalid-date", 2))
    }
}

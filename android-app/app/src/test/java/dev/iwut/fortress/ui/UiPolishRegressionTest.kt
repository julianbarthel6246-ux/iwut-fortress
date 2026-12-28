package dev.iwut.fortress.ui

import androidx.compose.ui.graphics.Color
import dev.iwut.fortress.ui.tools.CURATED_PALETTE_SWATCHES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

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

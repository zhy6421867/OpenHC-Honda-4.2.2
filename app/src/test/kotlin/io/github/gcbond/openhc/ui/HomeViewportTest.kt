package io.github.gcbond.openhc.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HomeViewportTest {
    @Test
    fun shortLandscapeUsesAppHeightAndKeepsScanBesideInstructions() {
        for (height in listOf(390f, 420f)) {
            val viewport = HomeViewport(800f, height, 1f)
            assertEquals(HomeViewport.Density.COMPACT, viewport.density)
            assertTrue(viewport.twoColumns)
            assertTrue(viewport.qrBesideInstructions)
            assertTrue(viewport.qrSize in 110f..260f)
            assertTrue(viewport.qrSize <= viewport.qrColumnWidth)
            assertEquals(viewport.rowWidth, viewport.tileWidth * 2 + viewport.gap)
            assertTrue(viewport.rowWidth + 2 * (viewport.side + viewport.cardPad) <= viewport.width)
        }
    }

    @Test
    fun narrowViewportStacksWithoutOverflowingItsContentWidth() {
        val viewport = HomeViewport(360f, 280f, 1.2f)
        assertEquals(HomeViewport.Density.TIGHT, viewport.density)
        assertFalse(viewport.twoColumns)
        assertFalse(viewport.parallelActions)
        assertFalse(viewport.qrBesideInstructions)
        assertEquals(viewport.rowWidth, viewport.tileWidth)
        assertTrue(viewport.qrSize in 110f..viewport.rowWidth)
    }

    @Test
    fun largerFontUsesDenserSpacingAndAllowsTextToStack() {
        val default = HomeViewport(650f, 420f, 1f)
        val large = HomeViewport(650f, 420f, 1.5f)
        assertTrue(default.twoColumns)
        assertEquals(HomeViewport.Density.TIGHT, large.density)
        assertFalse(large.twoColumns)
    }

    @Test
    fun wideWindowCapsCardsAndRetriesDenserLayoutsAtMostTwice() {
        val viewport = HomeViewport(1280f, 720f, 1f)
        val compact = checkNotNull(viewport.denser())
        val tight = checkNotNull(compact.denser())
        assertEquals(HomeViewport.Density.REGULAR, viewport.density)
        assertEquals(HomeViewport.Density.COMPACT, compact.density)
        assertEquals(HomeViewport.Density.TIGHT, tight.density)
        assertTrue(viewport.rowWidth < viewport.cardWidth)
        assertTrue(viewport.gap > compact.gap && compact.gap > tight.gap)
        assertNull(tight.denser())
    }
}

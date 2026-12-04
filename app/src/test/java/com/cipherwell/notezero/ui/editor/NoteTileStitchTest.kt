package com.cipherwell.notezero.ui.editor

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * JVM/Robolectric tests for the pure whole-note stitch helper.
 *
 * The helper is the only geometry in the scroll-stitched capture: it must drop the overlapping
 * part of each later tile (no duplicated rows), copy only up to the computed content height
 * (bottom crop), fail closed on a gap / a missing bottom / inconsistent tiles, and refuse results
 * over the long-edge or pixel budget. Small tinted bitmaps make every row assertable.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NoteTileStitchTest {

    /** 1×n or 2×n bitmap whose row `y` is [rows][y]. */
    private fun tintedTile(rows: IntArray, width: Int = 2): Bitmap {
        val bitmap = Bitmap.createBitmap(width, rows.size, Bitmap.Config.ARGB_8888)
        for (y in rows.indices) {
            for (x in 0 until width) {
                bitmap.setPixel(x, y, rows[y])
            }
        }
        return bitmap
    }

    private fun assertRows(stitched: Bitmap, expected: IntArray) {
        assertEquals("width", 2, stitched.width)
        assertEquals("height", expected.size, stitched.height)
        for (y in expected.indices) {
            assertEquals("row $y", expected[y], stitched.getPixel(0, y))
            assertEquals("row $y right column", expected[y], stitched.getPixel(1, y))
        }
    }

    @Test
    fun `overlapping tiles are stitched once per row without duplicates`() {
        val first = tintedTile(intArrayOf(COLOR_1, COLOR_2, COLOR_3, COLOR_4))
        val second = tintedTile(intArrayOf(COLOR_5, COLOR_6, COLOR_7, COLOR_8))

        val stitched = stitchNoteTiles(
            tiles = listOf(NoteTile(first, offsetPx = 0), NoteTile(second, offsetPx = 2)),
            contentHeightPx = 6,
            widthPx = 2,
            overlapPx = 2,
        )

        assertNotNull(stitched)
        // Rows 2..3 are the overlap; rows 4..5 come from the second tile's rows 2..3.
        assertRows(stitched!!, intArrayOf(COLOR_1, COLOR_2, COLOR_3, COLOR_4, COLOR_7, COLOR_8))
    }

    @Test
    fun `adjacent tiles with no overlap cover the full height`() {
        val first = tintedTile(intArrayOf(COLOR_1, COLOR_2))
        val second = tintedTile(intArrayOf(COLOR_3, COLOR_4))

        val stitched = stitchNoteTiles(
            tiles = listOf(NoteTile(first, offsetPx = 0), NoteTile(second, offsetPx = 2)),
            contentHeightPx = 4,
            widthPx = 2,
            overlapPx = 0,
        )

        assertNotNull(stitched)
        assertRows(stitched!!, intArrayOf(COLOR_1, COLOR_2, COLOR_3, COLOR_4))
    }

    @Test
    fun `rows below the content height are cropped`() {
        val first = tintedTile(intArrayOf(COLOR_1, COLOR_2, COLOR_3, COLOR_4))

        val stitched = stitchNoteTiles(
            tiles = listOf(NoteTile(first, offsetPx = 0)),
            contentHeightPx = 2,
            widthPx = 2,
            overlapPx = 0,
        )

        assertNotNull(stitched)
        assertRows(stitched!!, intArrayOf(COLOR_1, COLOR_2))
    }

    @Test
    fun `a gap between tiles fails closed`() {
        val first = tintedTile(intArrayOf(COLOR_1, COLOR_2, COLOR_3, COLOR_4))
        val second = tintedTile(intArrayOf(COLOR_5, COLOR_6, COLOR_7, COLOR_8))

        val stitched = stitchNoteTiles(
            // Row 4 is covered by neither tile: a gap must not be papered over.
            tiles = listOf(NoteTile(first, offsetPx = 0), NoteTile(second, offsetPx = 5)),
            contentHeightPx = 9,
            widthPx = 2,
            overlapPx = 1,
        )

        assertNull(stitched)
    }

    @Test
    fun `a first tile that does not start at the top fails closed`() {
        val first = tintedTile(intArrayOf(COLOR_1, COLOR_2))

        val stitched = stitchNoteTiles(
            tiles = listOf(NoteTile(first, offsetPx = 1)),
            contentHeightPx = 3,
            widthPx = 2,
            overlapPx = 0,
        )

        assertNull(stitched)
    }

    @Test
    fun `tiles that do not reach the bottom fail closed`() {
        val first = tintedTile(intArrayOf(COLOR_1, COLOR_2))

        val stitched = stitchNoteTiles(
            tiles = listOf(NoteTile(first, offsetPx = 0)),
            contentHeightPx = 4,
            widthPx = 2,
            overlapPx = 0,
        )

        assertNull(stitched)
    }

    @Test
    fun `a result over the long edge cap is refused`() {
        val first = tintedTile(intArrayOf(COLOR_1, COLOR_2))

        val stitched = stitchNoteTiles(
            tiles = listOf(NoteTile(first, offsetPx = 0)),
            contentHeightPx = 100,
            widthPx = 2,
            overlapPx = 0,
            maxLongEdgePx = 50,
        )

        assertNull(stitched)
    }

    @Test
    fun `a result over the pixel budget is refused`() {
        val first = tintedTile(intArrayOf(COLOR_1, COLOR_2))

        val stitched = stitchNoteTiles(
            tiles = listOf(NoteTile(first, offsetPx = 0)),
            contentHeightPx = 10,
            widthPx = 2,
            overlapPx = 0,
            maxPixels = 20,
        )

        assertNull(stitched)
    }

    @Test
    fun `a tile with a different width fails closed`() {
        val wide = tintedTile(intArrayOf(COLOR_1, COLOR_2), width = 3)

        val stitched = stitchNoteTiles(
            tiles = listOf(NoteTile(wide, offsetPx = 0)),
            contentHeightPx = 2,
            widthPx = 2,
            overlapPx = 0,
        )

        assertNull(stitched)
    }

    @Test
    fun `a recycled tile fails closed`() {
        val first = tintedTile(intArrayOf(COLOR_1, COLOR_2))
        first.recycle()

        val stitched = stitchNoteTiles(
            tiles = listOf(NoteTile(first, offsetPx = 0)),
            contentHeightPx = 2,
            widthPx = 2,
            overlapPx = 0,
        )

        assertNull(stitched)
    }

    private companion object {
        val COLOR_1: Int = 0xFF112233.toInt()
        val COLOR_2: Int = 0xFF445566.toInt()
        val COLOR_3: Int = 0xFF778899.toInt()
        val COLOR_4: Int = 0xFFAABBCC.toInt()
        val COLOR_5: Int = 0xFFDDEEFF.toInt()
        val COLOR_6: Int = 0xFF010203.toInt()
        val COLOR_7: Int = 0xFF040506.toInt()
        val COLOR_8: Int = 0xFF070809.toInt()
    }
}

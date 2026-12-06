package com.hamkar.v2plus.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** JVM tests for the QR gallery pixel-array rotation helper. */
class QrPixelRotationTest {

    @Test
    fun rotate90ClockwiseNonSquare() {
        // 3 wide x 2 tall:
        //   1 2 3
        //   4 5 6
        // rotated clockwise -> 2 wide x 3 tall:
        //   4 1
        //   5 2
        //   6 3
        val src = intArrayOf(1, 2, 3, 4, 5, 6)
        val out = QrPixelRotation.rotate90Clockwise(src, width = 3, height = 2)
        assertArrayEquals(intArrayOf(4, 1, 5, 2, 6, 3), out)
    }

    @Test
    fun rotate90ClockwiseSquare() {
        //   1 2
        //   3 4   ->   3 1
        //              4 2
        val src = intArrayOf(1, 2, 3, 4)
        val out = QrPixelRotation.rotate90Clockwise(src, width = 2, height = 2)
        assertArrayEquals(intArrayOf(3, 1, 4, 2), out)
    }

    @Test
    fun fourRotationsRestoreOriginal() {
        val src = IntArray(5 * 3) { it * 7 + 1 }
        var pixels = src
        var width = 5
        var height = 3
        repeat(4) {
            pixels = QrPixelRotation.rotate90Clockwise(pixels, width, height)
            val swap = width
            width = height
            height = swap
        }
        assertEquals(5, width)
        assertEquals(3, height)
        assertArrayEquals(src, pixels)
    }

    @Test
    fun twoRotationsEqual180() {
        // 180 degrees == full reversal for a packed row-major array.
        val src = intArrayOf(1, 2, 3, 4, 5, 6)
        val once = QrPixelRotation.rotate90Clockwise(src, width = 3, height = 2)
        val twice = QrPixelRotation.rotate90Clockwise(once, width = 2, height = 3)
        assertArrayEquals(intArrayOf(6, 5, 4, 3, 2, 1), twice)
    }
}

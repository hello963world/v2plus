package com.hamkar.v2plus.ui

/**
 * Pure pixel-array rotation for the QR gallery decode pass.
 *
 * The gallery decoder tries the four quarter turns of a picked
 * image. Rotating the extracted [IntArray] instead of creating
 * rotated [android.graphics.Bitmap]s avoids up to three extra
 * full-size bitmap allocations (the old code also never recycled
 * the intermediates) — on a large image that was enough to OOM the
 * process. Kept free of Android APIs so it is unit-tested on the
 * JVM.
 */
internal object QrPixelRotation {

    /**
     * Returns [pixels] (row-major, [width] × [height]) rotated
     * 90° clockwise. The result is row-major with dimensions
     * [height] × [width] (width and height swap).
     */
    fun rotate90Clockwise(pixels: IntArray, width: Int, height: Int): IntArray {
        require(pixels.size == width * height) {
            "pixel array size ${pixels.size} != $width x $height"
        }
        val out = IntArray(pixels.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                // Clockwise: source (x, y) -> dest (height - 1 - y, x)
                // in an output whose row length is height.
                out[x * height + (height - 1 - y)] = pixels[y * width + x]
            }
        }
        return out
    }
}

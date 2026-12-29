package org.paperkit.core.imaging

import android.graphics.Bitmap
import android.os.Build

/**
 * Returns a software-backed [Bitmap.Config.ARGB_8888] bitmap suitable for software `Canvas`
 * drawing, `getPixels`, and OpenCV `Utils.bitmapToMat`.
 *
 * Returns [bitmap] unchanged when it is already software `ARGB_8888`. Otherwise allocates a
 * software copy (converting API 26+ `HARDWARE` bitmaps safely).
 *
 * Callers must recycle the returned bitmap only when `result !== bitmap`.
 */
fun ensureSoftwareArgb8888(bitmap: Bitmap): Bitmap {
    require(!bitmap.isRecycled) { "Bitmap is recycled" }
    val isHardware = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
        bitmap.config == Bitmap.Config.HARDWARE
    if (!isHardware && bitmap.config == Bitmap.Config.ARGB_8888) {
        return bitmap
    }
    return checkNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, false)) {
        "Failed to copy bitmap (config=${bitmap.config}) to software ARGB_8888"
    }
}

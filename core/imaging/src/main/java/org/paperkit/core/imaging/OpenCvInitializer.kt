package org.paperkit.core.imaging

import java.util.concurrent.atomic.AtomicBoolean
import org.opencv.android.OpenCVLoader

/**
 * Thread-safe bootstrap for the bundled OpenCV Android native library (Apache 2.0).
 * Uses [OpenCVLoader.initLocal] so no OpenCV Manager app or network call is ever needed.
 */
object OpenCvInitializer {

    private val initialized = AtomicBoolean(false)

    @Volatile
    private var available: Boolean = false

    /**
     * `true` once the native OpenCV library has loaded successfully.
     */
    val isAvailable: Boolean
        get() = available

    /**
     * Attempts to load OpenCV once in a thread-safe manner. Safe to call repeatedly
     * from any thread. Returns `true` if OpenCV is ready for use.
     */
    fun ensureInitialized(): Boolean {
        if (available) return true
        if (initialized.get()) return available

        synchronized(this) {
            if (initialized.get()) return available
            available = try {
                OpenCVLoader.initLocal()
            } catch (_: Throwable) {
                false
            } finally {
                initialized.set(true)
            }
            return available
        }
    }

    /**
     * Allows retrying initialization (e.g., after test setup) if it previously failed.
     */
    internal fun resetForTesting() {
        synchronized(this) {
            initialized.set(false)
            available = false
        }
    }
}

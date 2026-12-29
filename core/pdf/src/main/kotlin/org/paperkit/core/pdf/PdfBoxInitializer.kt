package org.paperkit.core.pdf

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thread-safe one-time initializer for PdfBox-Android resources.
 */
object PdfBoxInitializer {
    private val initialized = AtomicBoolean(false)

    val isInitialized: Boolean get() = initialized.get()

    fun ensureInitialized(context: Context) {
        if (initialized.get()) return
        synchronized(this) {
            if (!initialized.get()) {
                PDFBoxResourceLoader.init(context.applicationContext)
                initialized.set(true)
            }
        }
    }
}

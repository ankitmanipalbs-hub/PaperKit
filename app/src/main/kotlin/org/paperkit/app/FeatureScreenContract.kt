package org.paperkit.app

import android.net.Uri
import androidx.compose.runtime.Composable
import org.paperkit.core.common.RecentFileRepository
import org.paperkit.core.common.StorageManager

/**
 * Navigation route constants shared across :app and cross-tool handoffs.
 */
object PaperKitRoutes {
    const val HOME = "home"
    const val SETTINGS = "settings"
    const val LICENSES = "licenses"

    const val SCANNER = "scanner"
    const val PASSPORT = "passport"
    const val PDF_COMPRESS = "pdfcompress"
    const val PDF_EDITOR = "pdfeditor"
    const val PHOTO_TOOLS = "phototools"
}

/**
 * Shared contract matching the 5 feature module entry composables verbatim:
 * - org.paperkit.feature.scanner.ScannerRoute
 * - org.paperkit.feature.passport.PassportRoute
 * - org.paperkit.feature.pdfcompress.PdfCompressRoute
 * - org.paperkit.feature.pdfeditor.PdfEditorRoute
 * - org.paperkit.feature.phototools.PhotoToolsRoute
 */
interface FeatureScreenProvider {
    @Composable
    fun Scanner(
        storageManager: StorageManager,
        recentFileRepository: RecentFileRepository,
        defaultDpi: Int,
        initialUri: Uri?,
        onBack: () -> Unit,
        onShareUri: (Uri, String) -> Unit,
        onOpenInTool: (String, Uri) -> Unit,
    )

    @Composable
    fun Passport(
        storageManager: StorageManager,
        recentFileRepository: RecentFileRepository,
        defaultDpi: Int,
        initialUri: Uri?,
        onBack: () -> Unit,
        onShareUri: (Uri, String) -> Unit,
    )

    @Composable
    fun PdfCompress(
        storageManager: StorageManager,
        recentFileRepository: RecentFileRepository,
        defaultDpi: Int,
        initialUri: Uri?,
        onBack: () -> Unit,
        onShareUri: (Uri, String) -> Unit,
        onOpenInTool: (String, Uri) -> Unit,
    )

    @Composable
    fun PdfEditor(
        storageManager: StorageManager,
        recentFileRepository: RecentFileRepository,
        defaultDpi: Int,
        initialUri: Uri?,
        onBack: () -> Unit,
        onShareUri: (Uri, String) -> Unit,
        onOpenInTool: (String, Uri) -> Unit,
    )

    @Composable
    fun PhotoTools(
        storageManager: StorageManager,
        recentFileRepository: RecentFileRepository,
        defaultDpi: Int,
        initialUri: Uri?,
        onBack: () -> Unit,
        onShareUri: (Uri, String) -> Unit,
    )
}

package org.paperkit.app

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Composable
import org.paperkit.core.common.AppDispatchers
import org.paperkit.core.common.DefaultAppDispatchers
import org.paperkit.core.common.RecentFileRepository
import org.paperkit.core.common.SettingsRepository
import org.paperkit.core.common.SqliteRecentFileRepository
import org.paperkit.core.common.StorageManager
import org.paperkit.core.ocr.OcrPackManager
import org.paperkit.feature.passport.PassportRoute
import org.paperkit.feature.pdfcompress.PdfCompressRoute
import org.paperkit.feature.pdfeditor.PdfEditorRoute
import org.paperkit.feature.phototools.PhotoToolsRoute
import org.paperkit.feature.scanner.ScannerRoute

/**
 * Manual dependency container wiring singletons across all PaperKit modules.
 */
class AppContainer(
    context: Context,
    val featureScreens: FeatureScreenProvider = RealFeatureScreenProvider,
) {
    val dispatchers: AppDispatchers = DefaultAppDispatchers()
    val storageManager: StorageManager = StorageManager(context.applicationContext, dispatchers)
    val ocrPackManager: OcrPackManager by lazy { OcrPackManager(context.applicationContext) }
    val recentFileRepository: RecentFileRepository =
        SqliteRecentFileRepository(context.applicationContext, dispatchers)
    val settingsRepository: SettingsRepository = SettingsRepository(context.applicationContext)

    fun shareUri(context: Context, uri: Uri, mimeType: String) {
        if (!uri.scheme.equals("content", ignoreCase = true)) {
            Toast.makeText(context, "Unable to share this file securely.", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType.ifBlank { "application/octet-stream" }
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "Share via").apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        runCatching {
            context.startActivity(chooser)
        }.onFailure {
            Toast.makeText(context, "No compatible app found to share this file.", Toast.LENGTH_SHORT).show()
        }
    }
}

/**
 * Production provider wiring all 5 feature module entry composables.
 */
object RealFeatureScreenProvider : FeatureScreenProvider {
    @Composable
    override fun Scanner(
        storageManager: StorageManager,
        recentFileRepository: RecentFileRepository,
        defaultDpi: Int,
        initialUri: Uri?,
        onBack: () -> Unit,
        onShareUri: (Uri, String) -> Unit,
        onOpenInTool: (String, Uri) -> Unit,
    ) {
        ScannerRoute(
            storageManager = storageManager,
            recentFileRepository = recentFileRepository,
            defaultDpi = defaultDpi,
            initialUri = initialUri,
            onBack = onBack,
            onShareUri = onShareUri,
            onOpenInTool = onOpenInTool,
        )
    }

    @Composable
    override fun Passport(
        storageManager: StorageManager,
        recentFileRepository: RecentFileRepository,
        defaultDpi: Int,
        initialUri: Uri?,
        onBack: () -> Unit,
        onShareUri: (Uri, String) -> Unit,
    ) {
        PassportRoute(
            storageManager = storageManager,
            recentFileRepository = recentFileRepository,
            defaultDpi = defaultDpi,
            initialUri = initialUri,
            onBack = onBack,
            onShareUri = onShareUri,
        )
    }

    @Composable
    override fun PdfCompress(
        storageManager: StorageManager,
        recentFileRepository: RecentFileRepository,
        defaultDpi: Int,
        initialUri: Uri?,
        onBack: () -> Unit,
        onShareUri: (Uri, String) -> Unit,
        onOpenInTool: (String, Uri) -> Unit,
    ) {
        PdfCompressRoute(
            storageManager = storageManager,
            recentFileRepository = recentFileRepository,
            defaultDpi = defaultDpi,
            initialUri = initialUri,
            onBack = onBack,
            onShareUri = onShareUri,
            onOpenInTool = onOpenInTool,
        )
    }

    @Composable
    override fun PdfEditor(
        storageManager: StorageManager,
        recentFileRepository: RecentFileRepository,
        defaultDpi: Int,
        initialUri: Uri?,
        onBack: () -> Unit,
        onShareUri: (Uri, String) -> Unit,
        onOpenInTool: (String, Uri) -> Unit,
    ) {
        PdfEditorRoute(
            storageManager = storageManager,
            recentFileRepository = recentFileRepository,
            defaultDpi = defaultDpi,
            initialUri = initialUri,
            onBack = onBack,
            onShareUri = onShareUri,
            onOpenInTool = onOpenInTool,
        )
    }

    @Composable
    override fun PhotoTools(
        storageManager: StorageManager,
        recentFileRepository: RecentFileRepository,
        defaultDpi: Int,
        initialUri: Uri?,
        onBack: () -> Unit,
        onShareUri: (Uri, String) -> Unit,
    ) {
        PhotoToolsRoute(
            storageManager = storageManager,
            recentFileRepository = recentFileRepository,
            defaultDpi = defaultDpi,
            initialUri = initialUri,
            onBack = onBack,
            onShareUri = onShareUri,
        )
    }
}

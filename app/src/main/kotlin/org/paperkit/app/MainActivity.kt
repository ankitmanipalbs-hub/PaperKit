package org.paperkit.app

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.paperkit.core.common.ThemeMode
import org.paperkit.core.designsystem.theme.PaperKitTheme
import java.io.File
import java.util.Locale
import java.util.UUID

data class IncomingIntentPayload(
    val uri: Uri,
    val mimeType: String,
    val targetRoute: String,
    val token: String = UUID.randomUUID().toString(),
)

class MainActivity : ComponentActivity() {
    private var pendingPayload by mutableStateOf<IncomingIntentPayload?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            pendingPayload = extractPayload(intent)
            clearHandledIntent(intent)
        }

        val container = (application as PaperKitApp).container
        setContent {
            val settings by container.settingsRepository.settings.collectAsState()
            val darkTheme = when (settings.themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            DisposableEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = if (darkTheme) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    },
                    navigationBarStyle = if (darkTheme) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    },
                )
                onDispose {}
            }
            PaperKitTheme(darkTheme = darkTheme) {
                PaperKitNavHost(
                    container = container,
                    incomingPayload = pendingPayload,
                    onConsumeIncomingPayload = { pendingPayload = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractPayload(intent)?.let { pendingPayload = it }
        clearHandledIntent(intent)
    }

    private fun clearHandledIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == Intent.ACTION_VIEW || intent.action == Intent.ACTION_SEND) {
            intent.action = Intent.ACTION_MAIN
            intent.data = null
            intent.removeExtra(Intent.EXTRA_STREAM)
            intent.type = null
        }
    }

    private fun extractPayload(intent: Intent?): IncomingIntentPayload? {
        if (intent == null) return null
        val uri: Uri = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            else -> null
        } ?: return null

        if (!isAllowedIncomingUri(uri)) return null

        val mime = resolveMimeType(uri, intent.type)
        val route = when {
            mime.equals("application/pdf", ignoreCase = true) -> PaperKitRoutes.PDF_EDITOR
            mime.startsWith("image/", ignoreCase = true) -> PaperKitRoutes.PHOTO_TOOLS
            else -> return null
        }
        return IncomingIntentPayload(uri = uri, mimeType = mime, targetRoute = route)
    }

    private fun isAllowedIncomingUri(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme == "content") return true
        if (scheme != "file") return false
        val path = uri.path ?: return false
        val canonicalTarget = runCatching { File(path).canonicalPath }.getOrNull() ?: return false
        val privateRoots = listOfNotNull(
            applicationInfo.dataDir,
            filesDir.absolutePath,
            cacheDir.absolutePath,
            codeCacheDir.absolutePath,
            noBackupFilesDir.absolutePath,
        ).mapNotNull { runCatching { File(it).canonicalPath }.getOrNull() }
        return privateRoots.none { root ->
            canonicalTarget == root || canonicalTarget.startsWith(root + File.separator)
        }
    }

    private fun resolveMimeType(uri: Uri, intentType: String?): String {
        val resolverType = runCatching { contentResolver.getType(uri) }.getOrNull()
        if (!resolverType.isNullOrBlank() && resolverType != "*/*") {
            return resolverType
        }
        if (!intentType.isNullOrBlank() && intentType != "*/*") {
            return intentType
        }
        val ext = uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase(Locale.ROOT).orEmpty()
        if (ext == "pdf") return "application/pdf"
        if (ext.isNotEmpty()) {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
        }
        return "application/octet-stream"
    }
}

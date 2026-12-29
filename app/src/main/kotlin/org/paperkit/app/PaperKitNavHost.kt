package org.paperkit.app

import android.net.Uri
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.launch
import org.paperkit.app.ui.HomeScreen
import org.paperkit.app.ui.LicensesAndPrivacyScreen
import org.paperkit.app.ui.SettingsScreen
import org.paperkit.core.common.ToolOrigin
import java.io.File

@Composable
fun PaperKitNavHost(
    container: AppContainer,
    incomingPayload: IncomingIntentPayload?,
    onConsumeIncomingPayload: () -> Unit,
) {
    val navController = rememberNavController()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by container.settingsRepository.settings.collectAsState()
    val toolInitialUris = remember { mutableStateMapOf<String, Uri>() }
    val homeSnackbarHostState = remember { SnackbarHostState() }

    fun navigateToTool(route: String, uri: Uri? = null, fromToolHandoff: Boolean = false) {
        if (uri != null) {
            toolInitialUris[route] = uri
        } else {
            toolInitialUris.remove(route)
        }
        navController.navigate(route) {
            launchSingleTop = true
            if (fromToolHandoff) {
                popUpTo(route) { inclusive = true }
            }
        }
    }

    fun popTool(route: String) {
        toolInitialUris.remove(route)
        navController.popBackStack()
    }

    LaunchedEffect(incomingPayload) {
        if (incomingPayload != null) {
            navigateToTool(incomingPayload.targetRoute, incomingPayload.uri)
            onConsumeIncomingPayload()
        }
    }

    NavHost(
        navController = navController,
        startDestination = PaperKitRoutes.HOME,
    ) {
        composable(PaperKitRoutes.HOME) {
            val recentFiles by container.recentFileRepository.recentFiles.collectAsState(initial = emptyList())
            HomeScreen(
                recentFiles = recentFiles,
                snackbarHostState = homeSnackbarHostState,
                onOpenTool = { route -> navigateToTool(route, null) },
                onOpenRecent = { file ->
                    val f = File(file.path)
                    if (!f.exists()) {
                        scope.launch {
                            homeSnackbarHostState.showSnackbar("File no longer exists on device.")
                            container.recentFileRepository.remove(file.id)
                        }
                        return@HomeScreen
                    }
                    val uri = runCatching {
                        container.storageManager.getUriForFile(f)
                    }.getOrNull()
                    if (uri == null) {
                        scope.launch {
                            homeSnackbarHostState.showSnackbar("Unable to open this file.")
                        }
                        return@HomeScreen
                    }
                    val isPdf = file.mimeType.equals("application/pdf", ignoreCase = true) ||
                        f.extension.equals("pdf", ignoreCase = true)
                    val targetRoute = if (isPdf) {
                        if (file.toolOrigin == ToolOrigin.PDF_COMPRESS) {
                            PaperKitRoutes.PDF_COMPRESS
                        } else {
                            PaperKitRoutes.PDF_EDITOR
                        }
                    } else {
                        file.toolOrigin.route
                    }
                    navigateToTool(targetRoute, uri)
                },
                onShareRecent = { file ->
                    val f = File(file.path)
                    if (!f.exists()) {
                        scope.launch {
                            homeSnackbarHostState.showSnackbar("File no longer exists on device.")
                            container.recentFileRepository.remove(file.id)
                        }
                        return@HomeScreen
                    }
                    val uri = runCatching {
                        container.storageManager.getUriForFile(f)
                    }.getOrNull()
                    if (uri == null) {
                        scope.launch {
                            homeSnackbarHostState.showSnackbar("Unable to share this file.")
                        }
                        return@HomeScreen
                    }
                    container.shareUri(context, uri, file.mimeType)
                },
                onDeleteRecent = { id ->
                    scope.launch { container.recentFileRepository.remove(id) }
                },
                onOpenSettings = { navController.navigate(PaperKitRoutes.SETTINGS) },
            )
        }

        composable(PaperKitRoutes.SETTINGS) {
            SettingsScreen(
                settings = settings,
                storageManager = container.storageManager,
                ocrPackManager = container.ocrPackManager,
                onSetThemeMode = container.settingsRepository::setThemeMode,
                onSetDefaultDpi = container.settingsRepository::setDefaultDpi,
                onSetStripExif = container.settingsRepository::setStripExifByDefault,
                onOpenLicenses = { navController.navigate(PaperKitRoutes.LICENSES) },
                onBack = { navController.popBackStack() },
            )
        }

        composable(PaperKitRoutes.LICENSES) {
            LicensesAndPrivacyScreen(
                onBack = { navController.popBackStack() },
            )
        }

        composable(PaperKitRoutes.SCANNER) {
            container.featureScreens.Scanner(
                storageManager = container.storageManager,
                recentFileRepository = container.recentFileRepository,
                defaultDpi = settings.defaultDpi,
                initialUri = toolInitialUris[PaperKitRoutes.SCANNER],
                onBack = { popTool(PaperKitRoutes.SCANNER) },
                onShareUri = { uri, mime -> container.shareUri(context, uri, mime) },
                onOpenInTool = { target, uri -> navigateToTool(target, uri, fromToolHandoff = true) },
            )
        }

        composable(PaperKitRoutes.PASSPORT) {
            container.featureScreens.Passport(
                storageManager = container.storageManager,
                recentFileRepository = container.recentFileRepository,
                defaultDpi = settings.defaultDpi,
                initialUri = toolInitialUris[PaperKitRoutes.PASSPORT],
                onBack = { popTool(PaperKitRoutes.PASSPORT) },
                onShareUri = { uri, mime -> container.shareUri(context, uri, mime) },
            )
        }

        composable(PaperKitRoutes.PDF_COMPRESS) {
            container.featureScreens.PdfCompress(
                storageManager = container.storageManager,
                recentFileRepository = container.recentFileRepository,
                defaultDpi = settings.defaultDpi,
                initialUri = toolInitialUris[PaperKitRoutes.PDF_COMPRESS],
                onBack = { popTool(PaperKitRoutes.PDF_COMPRESS) },
                onShareUri = { uri, mime -> container.shareUri(context, uri, mime) },
                onOpenInTool = { target, uri -> navigateToTool(target, uri, fromToolHandoff = true) },
            )
        }

        composable(PaperKitRoutes.PDF_EDITOR) {
            container.featureScreens.PdfEditor(
                storageManager = container.storageManager,
                recentFileRepository = container.recentFileRepository,
                defaultDpi = settings.defaultDpi,
                initialUri = toolInitialUris[PaperKitRoutes.PDF_EDITOR],
                onBack = { popTool(PaperKitRoutes.PDF_EDITOR) },
                onShareUri = { uri, mime -> container.shareUri(context, uri, mime) },
                onOpenInTool = { target, uri -> navigateToTool(target, uri, fromToolHandoff = true) },
            )
        }

        composable(PaperKitRoutes.PHOTO_TOOLS) {
            container.featureScreens.PhotoTools(
                storageManager = container.storageManager,
                recentFileRepository = container.recentFileRepository,
                defaultDpi = settings.defaultDpi,
                initialUri = toolInitialUris[PaperKitRoutes.PHOTO_TOOLS],
                onBack = { popTool(PaperKitRoutes.PHOTO_TOOLS) },
                onShareUri = { uri, mime -> container.shareUri(context, uri, mime) },
            )
        }
    }
}

package org.paperkit.app

import android.net.Uri
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.launch
import org.paperkit.app.ui.HomeScreen
import org.paperkit.app.ui.LicensesAndPrivacyScreen
import org.paperkit.app.ui.SettingsScreen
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
    var lastConsumedPayloadToken by rememberSaveable { mutableStateOf<String?>(null) }

    fun navigateToTool(route: String, uri: Uri? = null, fromToolHandoff: Boolean = false) {
        if (!PaperKitNavigation.isKnownToolRoute(route)) return
        if (uri != null) {
            toolInitialUris[route] = uri
        } else {
            toolInitialUris.remove(route)
        }
        navController.navigate(route) {
            launchSingleTop = true
            if (fromToolHandoff) {
                popUpTo(PaperKitRoutes.HOME) { inclusive = false }
            }
        }
    }

    fun safeNavigateBack(expectedRoute: String? = null) {
        when (
            PaperKitNavigation.decideBackAction(
                currentRoute = navController.currentDestination?.route,
                expectedRoute = expectedRoute,
            )
        ) {
            BackNavAction.IGNORE_STALE, BackNavAction.AT_HOME -> return
            BackNavAction.POP_OR_HOME -> {
                if (expectedRoute != null) {
                    toolInitialUris.remove(expectedRoute)
                }
                val popped = navController.popBackStack()
                if (
                    PaperKitNavigation.decidePostPopAction(
                        popSucceeded = popped,
                        routeAfterPop = navController.currentDestination?.route,
                    ) == PostPopAction.NAVIGATE_HOME_CLEAR_STACK
                ) {
                    navController.navigate(PaperKitRoutes.HOME) {
                        popUpTo(navController.graph.id) { inclusive = true }
                        launchSingleTop = true
                    }
                }
            }
        }
    }

    fun popTool(route: String) = safeNavigateBack(expectedRoute = route)

    LaunchedEffect(incomingPayload?.token) {
        val payload = incomingPayload ?: return@LaunchedEffect
        if (PaperKitNavigation.shouldConsumePayload(payload.token, lastConsumedPayloadToken)) {
            lastConsumedPayloadToken = payload.token
            navigateToTool(payload.targetRoute, payload.uri, fromToolHandoff = true)
        }
        onConsumeIncomingPayload()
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
                    val targetRoute = PaperKitNavigation.resolveRecentTargetRoute(
                        isPdf = isPdf,
                        toolOrigin = file.toolOrigin,
                    )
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
                onOpenSettings = {
                    navController.navigate(PaperKitRoutes.SETTINGS) {
                        launchSingleTop = true
                    }
                },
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
                onOpenLicenses = {
                    navController.navigate(PaperKitRoutes.LICENSES) {
                        launchSingleTop = true
                    }
                },
                onBack = { safeNavigateBack(PaperKitRoutes.SETTINGS) },
            )
        }

        composable(PaperKitRoutes.LICENSES) {
            LicensesAndPrivacyScreen(
                onBack = { safeNavigateBack(PaperKitRoutes.LICENSES) },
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

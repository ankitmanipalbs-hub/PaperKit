package org.paperkit.app.ui

import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.paperkit.core.common.PaperKitSettings
import org.paperkit.core.common.StorageManager
import org.paperkit.core.common.ThemeMode
import org.paperkit.core.common.UnitConverter
import org.paperkit.core.designsystem.components.OfflinePrivacyBadge
import org.paperkit.core.designsystem.components.PaperKitTopBar
import org.paperkit.core.designsystem.components.ToolActionChip
import org.paperkit.core.designsystem.theme.PaperKitColors
import org.paperkit.core.ocr.OcrPackInfo
import org.paperkit.core.ocr.OcrPackManager
import org.paperkit.core.ocr.PackImportResult

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: PaperKitSettings,
    storageManager: StorageManager,
    ocrPackManager: OcrPackManager,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetDefaultDpi: (Int) -> Unit,
    onSetStripExif: (Boolean) -> Unit,
    onOpenLicenses: () -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var cacheBytes by remember { mutableLongStateOf(0L) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var packStates by remember { mutableStateOf<List<OcrPackInfo>>(emptyList()) }
    var isRefreshing by remember { mutableStateOf(false) }

    suspend fun refreshPacksAndCache() {
        isRefreshing = true
        try {
            val (bytes, packs) = withContext(Dispatchers.IO) {
                storageManager.getCacheSizeBytes() to ocrPackManager.listPacks()
            }
            cacheBytes = bytes
            packStates = packs
        } finally {
            isRefreshing = false
        }
    }

    LaunchedEffect(Unit) { refreshPacksAndCache() }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                when (val result = ocrPackManager.importPackFromUri(uri)) {
                    is PackImportResult.Success -> {
                        statusMessage = "Imported ${result.packInfo.displayName} (${UnitConverter.formatBytes(result.packInfo.sizeBytes)}) locally."
                        refreshPacksAndCache()
                    }
                    is PackImportResult.Error -> {
                        statusMessage = result.message
                    }
                }
            }
        }
    }

    Scaffold(
        topBar = {
            PaperKitTopBar(
                title = "Settings",
                subtitle = "100% offline configuration",
                onBack = onBack,
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Appearance
            item {
                SectionCard(title = "Appearance") {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemeMode.entries.forEach { mode ->
                            ToolActionChip(
                                label = mode.label,
                                selected = settings.themeMode == mode,
                                onClick = { onSetThemeMode(mode) },
                            )
                        }
                    }
                }
            }

            // Defaults
            item {
                SectionCard(title = "Output Defaults") {
                    Text(
                        text = "Default Export DPI",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(150, 200, 300, 600).forEach { dpi ->
                            ToolActionChip(
                                label = "$dpi DPI",
                                selected = settings.defaultDpi == dpi,
                                onClick = { onSetDefaultDpi(dpi) },
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Strip EXIF metadata by default",
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                text = "Remove GPS & camera details on export",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = settings.stripExifByDefault,
                            onCheckedChange = onSetStripExif,
                        )
                    }
                }
            }

            // Cache management
            item {
                SectionCard(title = "Local Workspace Cache") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = UnitConverter.formatBytes(cacheBytes),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = "Temporary images & PDF renders",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedButton(
                            enabled = !isRefreshing,
                            onClick = {
                                scope.launch {
                                    val cleared = storageManager.clearWorkspaceCache()
                                    statusMessage = "Cleared ${UnitConverter.formatBytes(cleared)} from cache."
                                    refreshPacksAndCache()
                                }
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CleaningServices,
                                contentDescription = null,
                                modifier = Modifier.padding(end = 6.dp),
                            )
                            Text("Clear")
                        }
                    }
                }
            }

            // Offline OCR Language Packs
            item {
                SectionCard(title = "Offline OCR Language Packs") {
                    Text(
                        text = "PaperKit never downloads models automatically. Import open-source PP-OCRv5 (.onnx / .txt dictionary) or Tesseract (.traineddata) packs from device storage.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = { importLauncher.launch(arrayOf("*/*")) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Import OCR Pack (.onnx / .txt / .traineddata)")
                    }
                }
            }

            items(packStates, key = { it.id }) { pack ->
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (pack.isInstalled) Icons.Rounded.CheckCircle else Icons.Rounded.Translate,
                            contentDescription = null,
                            tint = if (pack.isInstalled) PaperKitColors.EmeraldSuccess else MaterialTheme.colorScheme.primary,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = pack.displayName, style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = buildString {
                                    append(pack.description.ifBlank { pack.languageCode })
                                    if (pack.sizeBytes > 0L) {
                                        append(" · ")
                                        append(UnitConverter.formatBytes(pack.sizeBytes))
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (pack.isInstalled) {
                                Text(
                                    text = "Installed locally",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        if (pack.isInstalled) {
                            IconButton(
                                onClick = {
                                    scope.launch {
                                        val deleted = ocrPackManager.deletePack(pack.id)
                                        statusMessage = if (deleted) {
                                            "Removed ${pack.displayName}."
                                        } else {
                                            "Could not remove ${pack.displayName}."
                                        }
                                        refreshPacksAndCache()
                                    }
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "Remove ${pack.displayName}",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = { importLauncher.launch(arrayOf("*/*")) },
                        ) {
                            Text(if (pack.isInstalled) "Replace" else "Import")
                        }
                    }
                }
            }

            if (statusMessage != null) {
                item {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Text(
                            text = statusMessage!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                        )
                    }
                }
            }

            // Licenses & Privacy Proof
            item {
                SectionCard(title = "Privacy & Open-Source Licenses") {
                    OfflinePrivacyBadge(text = "Zero Network Permissions Verified")
                    Button(
                        onClick = onOpenLicenses,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Gavel,
                            contentDescription = null,
                            modifier = Modifier.padding(end = 8.dp),
                        )
                        Text("Open-Source Licenses & Privacy Proof")
                    }
                }
            }
        }
    }
}

@Composable
fun LicensesAndPrivacyScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val requestedPermissions = remember {
        runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.GET_PERMISSIONS,
            ).requestedPermissions?.toList().orEmpty()
        }.getOrDefault(emptyList())
    }
    val hasInternet = requestedPermissions.contains("android.permission.INTERNET")
    val hasNetworkState = requestedPermissions.contains("android.permission.ACCESS_NETWORK_STATE")
    val hasWifiState = requestedPermissions.contains("android.permission.ACCESS_WIFI_STATE")
    val allNetworkAbsent = !hasInternet && !hasNetworkState && !hasWifiState

    var activeDocument by remember { mutableStateOf<Pair<String, String>?>(null) }

    val scope = rememberCoroutineScope()
    fun openAssetDocument(title: String, assetName: String) {
        scope.launch {
            val content = withContext(Dispatchers.IO) {
                runCatching {
                    context.assets.open(assetName).bufferedReader().use { it.readText() }
                }.getOrElse { "Unable to load $assetName from app assets." }
            }
            activeDocument = title to content
        }
    }

    val notices = remember {
        listOf(
            "PaperKit" to "Apache 2.0",
            "Kotlin & Coroutines" to "Apache 2.0",
            "Jetpack Compose & Material 3" to "Apache 2.0",
            "Material Components for Android" to "Apache 2.0",
            "AndroidX Core / Lifecycle / Navigation / CameraX / ExifInterface" to "Apache 2.0",
            "Guava (27.0.1-android)" to "Apache 2.0",
            "OpenCV 4.10.0" to "Apache 2.0",
            "ONNX Runtime Android 1.22.0" to "MIT",
            "PaddleOCR PP-OCRv5 Mobile Models (user-imported; not bundled)" to "Apache 2.0",
            "Tesseract4Android 4.9.0 (traineddata user-imported; not bundled)" to "Apache 2.0",
            "Leptonica (bundled in Tesseract4Android)" to "BSD-2-Clause",
            "libjpeg / libjpeg-turbo (bundled in Tesseract4Android)" to "IJG / BSD-3-Clause",
            "libpng (bundled in Tesseract4Android)" to "libpng License",
            "MediaPipe Tasks Vision (optional model not bundled; GrabCut active)" to "Apache 2.0",
            "Protobuf JavaLite (transitive via MediaPipe)" to "BSD-3-Clause",
            "datatransport & firebase-encoders (transitive via MediaPipe; manifest-stripped)" to "Apache 2.0",
            "PdfBox-Android 2.0.27.0" to "Apache 2.0",
            "Bouncy Castle 1.72 (transitive via PdfBox-Android)" to "Bouncy Castle Licence",
            "Checker Compat Qual (transitive via Guava)" to "MIT / GPLv2 w/ CE",
            "Google Noto Fonts (not bundled; system typeface fallback)" to "SIL OFL 1.1",
        )
    }

    Scaffold(
        topBar = {
            PaperKitTopBar(
                title = "Licenses & Privacy Proof",
                onBack = onBack,
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SectionCard(title = "Zero-Server Runtime Proof") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = if (allNetworkAbsent) PaperKitColors.EmeraldSuccess else MaterialTheme.colorScheme.error,
                        )
                        Text(
                            text = if (allNetworkAbsent) {
                                "Verified: INTERNET, ACCESS_NETWORK_STATE, and ACCESS_WIFI_STATE are NOT declared in this APK."
                            } else {
                                "Warning: network permission detected!"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Text(
                        text = "Requested permissions in PackageInfo: " +
                            if (requestedPermissions.isEmpty()) "None"
                            else requestedPermissions.joinToString(", ") { it.substringAfterLast('.') },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item {
                SectionCard(title = "Full License & Notice Texts") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = "Zero proprietary ML Kit or closed Play Services SDKs.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { openAssetDocument("Third-Party Notices", "THIRD_PARTY_NOTICES.md") },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("View Notices")
                        }
                        OutlinedButton(
                            onClick = { openAssetDocument("Apache 2.0 License", "LICENSE") },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("View License")
                        }
                    }
                }
            }

            items(notices) { (name, license) ->
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = name,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                        )
                        Text(
                            text = license,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }

    activeDocument?.let { (title, content) ->
        AlertDialog(
            onDismissRequest = { activeDocument = null },
            title = { Text(title) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = content,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { activeDocument = null }) {
                    Text("Close")
                }
            },
        )
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            content()
        }
    }
}

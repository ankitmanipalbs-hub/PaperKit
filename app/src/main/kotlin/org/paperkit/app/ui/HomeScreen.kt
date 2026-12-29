package org.paperkit.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PhotoSizeSelectLarge
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.paperkit.app.PaperKitRoutes
import org.paperkit.core.common.RecentFile
import org.paperkit.core.common.UnitConverter
import org.paperkit.core.designsystem.components.EmptyStateCard
import org.paperkit.core.designsystem.components.OfflinePrivacyBadge
import org.paperkit.core.designsystem.components.SizeDeltaBadge
import org.paperkit.core.designsystem.theme.PaperKitColors

private data class ToolCardSpec(
    val route: String,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val accent: Color,
)

@Composable
private fun rememberPaperKitTools(): List<ToolCardSpec> {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val amberAccent = if (isDark) PaperKitColors.WarmAmber else PaperKitColors.WarmAmberTextLight
    val indigoAccent = if (isDark) Color(0xFF818CF8) else Color(0xFF4F46E5)
    val tealAccent = if (isDark) Color(0xFF2DD4BF) else Color(0xFF0F766E)
    return listOf(
        ToolCardSpec(
            route = PaperKitRoutes.SCANNER,
            title = "Doc Scanner",
            subtitle = "Auto-edge, enhance, PDF & OCR",
            icon = Icons.Rounded.DocumentScanner,
            accent = primary,
        ),
        ToolCardSpec(
            route = PaperKitRoutes.PASSPORT,
            title = "Passport Studio",
            subtitle = "Cutout, fill & print sheets",
            icon = Icons.Rounded.Badge,
            accent = secondary,
        ),
        ToolCardSpec(
            route = PaperKitRoutes.PDF_COMPRESS,
            title = "PDF Compressor",
            subtitle = "Shrink PDFs, keep crisp text",
            icon = Icons.Rounded.Compress,
            accent = amberAccent,
        ),
        ToolCardSpec(
            route = PaperKitRoutes.PDF_EDITOR,
            title = "PDF Editor",
            subtitle = "Merge, split, edit & annotate",
            icon = Icons.Rounded.EditNote,
            accent = indigoAccent,
        ),
        ToolCardSpec(
            route = PaperKitRoutes.PHOTO_TOOLS,
            title = "Photo Tools",
            subtitle = "Target KB, resize & convert",
            icon = Icons.Rounded.PhotoSizeSelectLarge,
            accent = tealAccent,
        ),
    )
}

@Composable
fun HomeScreen(
    recentFiles: List<RecentFile>,
    snackbarHostState: SnackbarHostState,
    onOpenTool: (String) -> Unit,
    onOpenRecent: (RecentFile) -> Unit,
    onShareRecent: (RecentFile) -> Unit,
    onDeleteRecent: (Long) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val paperKitTools = rememberPaperKitTools()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                HeroHeader(onOpenSettings = onOpenSettings)
            }

            item {
                Text(
                    text = "Tools",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }

            // 2-column tool grid + full-width 5th tool card
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ToolGridCard(
                            spec = paperKitTools[0],
                            modifier = Modifier.weight(1f),
                            onClick = { onOpenTool(paperKitTools[0].route) },
                        )
                        ToolGridCard(
                            spec = paperKitTools[1],
                            modifier = Modifier.weight(1f),
                            onClick = { onOpenTool(paperKitTools[1].route) },
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ToolGridCard(
                            spec = paperKitTools[2],
                            modifier = Modifier.weight(1f),
                            onClick = { onOpenTool(paperKitTools[2].route) },
                        )
                        ToolGridCard(
                            spec = paperKitTools[3],
                            modifier = Modifier.weight(1f),
                            onClick = { onOpenTool(paperKitTools[3].route) },
                        )
                    }
                    ToolWideCard(
                        spec = paperKitTools[4],
                        onClick = { onOpenTool(paperKitTools[4].route) },
                    )
                }
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Recent Files",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    if (recentFiles.isNotEmpty()) {
                        Text(
                            text = "${recentFiles.size} local",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (recentFiles.isEmpty()) {
                item {
                    EmptyStateCard(
                        icon = Icons.Rounded.Description,
                        title = "No local outputs yet",
                        description = "Scan a document, compress a PDF, or prepare a passport sheet. Everything stays privately on your device.",
                    )
                }
            } else {
                items(recentFiles, key = { it.id }) { file ->
                    RecentFileRow(
                        file = file,
                        onOpen = { onOpenRecent(file) },
                        onShare = { onShareRecent(file) },
                        onDelete = { onDeleteRecent(file.id) },
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun HeroHeader(onOpenSettings: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        Color(0xFF0E7490),
                        PaperKitColors.DeepOceanIndigo,
                        Color(0xFF1E2A78),
                    ),
                ),
            )
            .padding(18.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "PaperKit",
                        style = MaterialTheme.typography.displaySmall,
                        color = Color.White,
                    )
                    Text(
                        text = "Document, PDF & Photo Studio",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.8f),
                    )
                }
                IconButton(onClick = onOpenSettings) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = "Settings",
                        tint = Color.White,
                    )
                }
            }
            OfflinePrivacyBadge(text = "100% Offline · Zero Server")
        }
    }
}

@Composable
private fun ToolGridCard(
    spec: ToolCardSpec,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .background(spec.accent.copy(alpha = 0.14f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = spec.icon,
                    contentDescription = null,
                    tint = spec.accent,
                    modifier = Modifier.size(24.dp),
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = spec.title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = spec.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ToolWideCard(
    spec: ToolCardSpec,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .background(spec.accent.copy(alpha = 0.14f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = spec.icon,
                    contentDescription = null,
                    tint = spec.accent,
                    modifier = Modifier.size(24.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = spec.title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                )
                Text(
                    text = spec.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun RecentFileRow(
    file: RecentFile,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    val isPdf = file.mimeType.equals("application/pdf", ignoreCase = true)
    Surface(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(
                        if (isPdf) MaterialTheme.colorScheme.error.copy(alpha = 0.12f)
                        else MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                        RoundedCornerShape(10.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isPdf) Icons.Rounded.Description else Icons.Rounded.Image,
                    contentDescription = null,
                    tint = if (isPdf) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = file.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = buildString {
                        append(file.toolOrigin.label)
                        append(" · ")
                        append(UnitConverter.formatBytes(file.sizeBytes))
                        if (isPdf && file.pageCount > 0) {
                            append(" · ")
                            append(if (file.pageCount == 1) "1 page" else "${file.pageCount} pages")
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (file.originalSizeBytes != null && file.originalSizeBytes!! > 0L) {
                    SizeDeltaBadge(
                        originalBytes = file.originalSizeBytes!!,
                        newBytes = file.sizeBytes,
                    )
                }
            }

            IconButton(onClick = onShare) {
                Icon(
                    imageVector = Icons.Rounded.Share,
                    contentDescription = "Share",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Remove",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

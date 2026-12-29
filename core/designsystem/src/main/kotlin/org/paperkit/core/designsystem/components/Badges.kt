package org.paperkit.core.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import org.paperkit.core.common.UnitConverter
import org.paperkit.core.designsystem.theme.PaperKitColors

@Composable
fun SizeDeltaBadge(
    originalBytes: Long,
    newBytes: Long,
    modifier: Modifier = Modifier,
) {
    val pct = UnitConverter.savingsPercent(originalBytes, newBytes)
    val isSmaller = newBytes <= originalBytes
    val isDarkSurface = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val bgColor = if (isSmaller) {
        PaperKitColors.EmeraldSuccess.copy(alpha = 0.14f)
    } else {
        PaperKitColors.WarmAmber.copy(alpha = 0.16f)
    }
    val fgColor = if (isSmaller) {
        MaterialTheme.colorScheme.primary
    } else if (isDarkSurface) {
        PaperKitColors.WarmAmber
    } else {
        PaperKitColors.WarmAmberDarkText
    }
    val deltaText = when {
        pct > 0 -> "-$pct%"
        pct < 0 -> "+${-(pct.toLong())}%"
        else -> "0%"
    }

    Row(
        modifier = modifier
            .background(bgColor, RoundedCornerShape(999.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "${UnitConverter.formatBytes(originalBytes)} → ${UnitConverter.formatBytes(newBytes)}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = deltaText,
            style = MaterialTheme.typography.labelMedium,
            color = fgColor,
        )
    }
}

@Composable
fun OfflinePrivacyBadge(
    text: String = "100% Offline · Zero Server",
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Shield,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(end = 1.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

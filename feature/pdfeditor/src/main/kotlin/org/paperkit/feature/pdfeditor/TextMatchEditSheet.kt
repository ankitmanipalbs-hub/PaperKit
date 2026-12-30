package org.paperkit.feature.pdfeditor

import android.graphics.Typeface
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatAlignLeft
import androidx.compose.material.icons.automirrored.rounded.FormatAlignRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Colorize
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FormatAlignCenter
import androidx.compose.material.icons.rounded.FormatBold
import androidx.compose.material.icons.rounded.FormatItalic
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.paperkit.core.designsystem.theme.PaperKitColors
import org.paperkit.core.pdf.FontMatcherEngine
import org.paperkit.core.pdf.NotoFontDescriptor
import org.paperkit.core.pdf.PdfScript
import java.util.Locale

private val InkColorSwatches = listOf(
    0xFF000000.toInt() to "Black",
    0xFF0F172A.toInt() to "Navy",
    0xFF1E3A8A.toInt() to "Blue",
    0xFF0F766E.toInt() to "Teal",
    0xFF475569.toInt() to "Slate",
    0xFF991B1B.toInt() to "Red",
    0xFF92400E.toInt() to "Brown",
    0xFF6B21A8.toInt() to "Purple",
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TextMatchEditSheet(
    state: TextMatchEditorState,
    fontsByScript: Map<PdfScript, List<NotoFontDescriptor>>,
    onUpdate: ((TextMatchEditorState) -> TextMatchEditorState) -> Unit,
    onMatchAnotherLine: () -> Unit,
    onApply: () -> Unit,
    onDismiss: () -> Unit,
    embeddedTypeface: Typeface? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var fineTuneExpanded by remember { mutableStateOf(false) }

    val selectedDescriptor = remember(state.selectedFontId) {
        FontMatcherEngine.findById(state.selectedFontId) ?: state.fontMatch.matchedFont
    }
    val replacementScript = remember(state.replacementText) {
        if (state.replacementText.isNotBlank()) FontMatcherEngine.detectScript(state.replacementText) else state.fontMatch.script
    }
    val preservingOriginalFont =
        !state.isAddNewMode &&
            !state.isOcrBlock &&
            state.hasEmbeddedOriginalFont &&
            !state.isFontFamilyManuallyChanged &&
            !state.embeddedFontDisplayName.isNullOrBlank()
    val previewFontFamily = remember(embeddedTypeface, preservingOriginalFont) {
        if (preservingOriginalFont && embeddedTypeface != null) {
            FontFamily(embeddedTypeface)
        } else {
            null
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .heightIn(max = 680.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = when {
                        state.isAddNewMode -> "Add Multilingual Text"
                        state.isOcrBlock -> "Edit OCR Text Block"
                        else -> "Edit Matched PDF Text"
                    },
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                if (!state.isAddNewMode) {
                    TextButton(onClick = onMatchAnotherLine) {
                        Icon(Icons.Rounded.Colorize, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Match Line")
                    }
                }
            }

            if (!state.isAddNewMode && state.originalText.isNotBlank()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text(
                            text = if (state.isOcrBlock) "Detected OCR Text" else "Original PDF Text",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = state.originalText,
                            style = if (previewFontFamily != null) {
                                MaterialTheme.typography.bodyMedium.copy(fontFamily = previewFontFamily)
                            } else {
                                MaterialTheme.typography.bodyMedium
                            },
                        )
                    }
                }
            }

            // Full IME multilingual editable field (English, Hindi, Tamil, Telugu, Bengali)
            // Keep a local TextFieldValue so IME composing spans, Indic matras, ₹, and cursor
            // are preserved synchronously across async StateFlow updates.
            val sheetFieldKey = remember(state.pageIndex, state.bounds, state.originalText, state.isAddNewMode) {
                "${state.pageIndex}_${state.bounds.left}_${state.bounds.bottom}_${state.originalText}_${state.isAddNewMode}"
            }
            var replacementFieldValue by remember(sheetFieldKey) {
                mutableStateOf(
                    TextFieldValue(
                        text = state.replacementText,
                        selection = TextRange(state.replacementText.length),
                    ),
                )
            }
            LaunchedEffect(state.replacementText) {
                if (state.replacementText != replacementFieldValue.text) {
                    val clampedSel = replacementFieldValue.selection.end.coerceIn(0, state.replacementText.length)
                    replacementFieldValue = TextFieldValue(
                        text = state.replacementText,
                        selection = TextRange(clampedSel),
                    )
                }
            }
            OutlinedTextField(
                value = replacementFieldValue,
                onValueChange = { updated ->
                    replacementFieldValue = updated
                    onUpdate { it.copy(replacementText = updated.text) }
                },
                label = { Text(if (state.isAddNewMode) "Text to insert" else "Replacement text") },
                placeholder = { Text("Type English, हिन्दी, தமிழ், తెలుగు, বাংলা…") },
                textStyle = if (previewFontFamily != null) {
                    LocalTextStyle.current.copy(fontFamily = previewFontFamily)
                } else {
                    LocalTextStyle.current
                },
                minLines = 2,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth(),
            )

            // Style Match Card (reflects preserved embedded PDF font, sampledStyle, and manual overrides)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                Icons.Rounded.AutoFixHigh,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = when {
                                    preservingOriginalFont && state.isManuallyAdjusted -> "Original PDF Font · Adjusted"
                                    preservingOriginalFont -> "Original PDF Font"
                                    state.isManuallyAdjusted -> "Custom Typography"
                                    state.styleSourceLabel != null -> "Sampled Line Style"
                                    else -> "Auto-Matched Style"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = PaperKitColors.EmeraldSuccess.copy(alpha = 0.16f),
                        ) {
                            Text(
                                text = when {
                                    preservingOriginalFont -> "Exact match"
                                    state.isManuallyAdjusted -> "Fine-tuned"
                                    state.styleSourceLabel != null -> "Sampled"
                                    else -> "${(state.fontMatch.confidence * 100).toInt()}% match"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .background(Color(state.textColorArgb), CircleShape),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (preservingOriginalFont) {
                                    "Original PDF Font: ${state.embeddedFontDisplayName} · ${String.format(Locale.US, "%.1f pt", state.fontSizePt)}"
                                } else {
                                    "${selectedDescriptor.displayName} · ${String.format(Locale.US, "%.1f pt", state.fontSizePt)}"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = buildString {
                                    append(replacementScript.displayName)
                                    if (state.isBold) append(" · Bold")
                                    if (state.isItalic) append(" · Italic")
                                    if (!state.isAddNewMode) append(" · ${state.backgroundMode.label}")
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    val explanationText = when {
                        preservingOriginalFont && state.isManuallyAdjusted ->
                            "Preserving '${state.embeddedFontDisplayName}' with your typography adjustments."
                        preservingOriginalFont ->
                            "Original PDF Font: ${state.embeddedFontDisplayName} (exact match). Missing symbols (such as ₹) use fallback rendering."
                        state.isManuallyAdjusted -> "Manual overrides applied in Fine-Tune Typography."
                        state.styleSourceLabel != null -> "Copied style from: ${state.styleSourceLabel}."
                        else -> state.fontMatch.reason
                    }
                    Text(
                        text = explanationText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (!state.isAddNewMode) {
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            BackgroundRemovalMode.entries.forEachIndexed { idx, mode ->
                                SegmentedButton(
                                    selected = state.backgroundMode == mode,
                                    onClick = { onUpdate { it.copy(backgroundMode = mode) } },
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = idx,
                                        count = BackgroundRemovalMode.entries.size,
                                    ),
                                ) {
                                    Text(mode.label, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }

            // Expandable Fine-Tune panel
            Surface(
                onClick = { fineTuneExpanded = !fineTuneExpanded },
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Fine-Tune Typography",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Icon(
                        imageVector = if (fineTuneExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                    )
                }
            }

            AnimatedVisibility(visible = fineTuneExpanded) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // Font picker grouped by script
                    Text("Font Family (Grouped by Script)", style = MaterialTheme.typography.labelLarge)
                    if (!state.isAddNewMode && !state.isOcrBlock && state.hasEmbeddedOriginalFont && !state.embeddedFontDisplayName.isNullOrBlank()) {
                        FilterChip(
                            selected = preservingOriginalFont,
                            onClick = {
                                onUpdate {
                                    it.copy(
                                        selectedFontId = it.originalSelectedFontId,
                                        isBold = it.originalIsBold,
                                        isItalic = it.originalIsItalic,
                                        isFontFamilyManuallyChanged = false,
                                    )
                                }
                            },
                            label = { Text("Original PDF Font: ${state.embeddedFontDisplayName}") },
                        )
                    }
                    fontsByScript.forEach { (script, fonts) ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = script.displayName,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                fonts.forEach { font ->
                                    FilterChip(
                                        selected = !preservingOriginalFont && state.selectedFontId == font.id,
                                        onClick = {
                                            onUpdate {
                                                it.copy(
                                                    selectedFontId = font.id,
                                                    isBold = font.isBold,
                                                    isItalic = font.isItalic,
                                                    isManuallyAdjusted = true,
                                                    isFontFamilyManuallyChanged = true,
                                                )
                                            }
                                        },
                                        label = { Text(font.displayName.removePrefix("Noto ")) },
                                    )
                                }
                            }
                        }
                    }

                    // Size stepper (0.5 pt) + Bold / Italic toggles
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text("Size", style = MaterialTheme.typography.labelLarge)
                            IconButton(
                                onClick = {
                                    onUpdate {
                                        it.copy(
                                            fontSizePt = (it.fontSizePt - 0.5f).coerceIn(5f, 96f),
                                            isManuallyAdjusted = true,
                                        )
                                    }
                                },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(Icons.Rounded.Remove, contentDescription = "Decrease font size")
                            }
                            Text(
                                text = String.format(Locale.US, "%.1f pt", state.fontSizePt),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            IconButton(
                                onClick = {
                                    onUpdate {
                                        it.copy(
                                            fontSizePt = (it.fontSizePt + 0.5f).coerceIn(5f, 96f),
                                            isManuallyAdjusted = true,
                                        )
                                    }
                                },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = "Increase font size")
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            FilledIconToggleButton(
                                checked = state.isBold,
                                onCheckedChange = { bold ->
                                    onUpdate { it.copy(isBold = bold, isManuallyAdjusted = true) }
                                },
                            ) {
                                Icon(Icons.Rounded.FormatBold, contentDescription = "Bold")
                            }
                            FilledIconToggleButton(
                                checked = state.isItalic,
                                onCheckedChange = { italic ->
                                    onUpdate { it.copy(isItalic = italic, isManuallyAdjusted = true) }
                                },
                            ) {
                                Icon(Icons.Rounded.FormatItalic, contentDescription = "Italic")
                            }
                        }
                    }

                    // Color swatches (48dp touch targets & full TalkBack labels)
                    Text("Ink Color", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        InkColorSwatches.forEach { (argb, label) ->
                            val isSelected = state.textColorArgb == argb
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .semantics {
                                        contentDescription = if (isSelected) "$label text color (selected)" else "$label text color"
                                        role = Role.RadioButton
                                        selected = isSelected
                                    }
                                    .clickable {
                                        onUpdate { it.copy(textColorArgb = argb, isManuallyAdjusted = true) }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Surface(
                                    modifier = Modifier.size(32.dp),
                                    shape = CircleShape,
                                    color = Color(argb),
                                    border = if (isSelected) {
                                        BorderStroke(2.5.dp, MaterialTheme.colorScheme.primary)
                                    } else {
                                        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                    },
                                ) {
                                    if (isSelected) {
                                        Icon(
                                            Icons.Rounded.Check,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.padding(6.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Horizontal scale slider
                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Horizontal Scale", style = MaterialTheme.typography.labelLarge)
                            Text(
                                "${(state.horizontalScale * 100).toInt()}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Slider(
                            value = state.horizontalScale,
                            onValueChange = { scale ->
                                onUpdate { it.copy(horizontalScale = scale, isManuallyAdjusted = true) }
                            },
                            valueRange = 0.65f..1.45f,
                        )
                    }

                    // Letter spacing slider
                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Letter Spacing", style = MaterialTheme.typography.labelLarge)
                            Text(
                                String.format(Locale.US, "%.1f pt", state.letterSpacingPt),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Slider(
                            value = state.letterSpacingPt,
                            onValueChange = { sp ->
                                onUpdate { it.copy(letterSpacingPt = sp, isManuallyAdjusted = true) }
                            },
                            valueRange = -1.5f..4.0f,
                        )
                    }

                    // Alignment (AutoMirrored icons)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Alignment", style = MaterialTheme.typography.labelLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                EditorTextAlignment.LEFT to Icons.AutoMirrored.Rounded.FormatAlignLeft,
                                EditorTextAlignment.CENTER to Icons.Rounded.FormatAlignCenter,
                                EditorTextAlignment.RIGHT to Icons.AutoMirrored.Rounded.FormatAlignRight,
                            ).forEach { (align, icon) ->
                                FilledIconToggleButton(
                                    checked = state.alignment == align,
                                    onCheckedChange = {
                                        onUpdate { it.copy(alignment = align, isManuallyAdjusted = true) }
                                    },
                                ) {
                                    Icon(icon, contentDescription = align.label)
                                }
                            }
                        }
                    }

                    // Vector outline toggle (API 31+ HarfBuzz TextRunShaper support)
                    val supportsApi31 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "HarfBuzz Vector Outline Shaping (API 31+)",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = if (supportsApi31) {
                                    "Shapes complex Indic runs with TextRunShaper & invisible Unicode layer"
                                } else {
                                    "Requires Android 12+ (uses high-DPI shaped patch fallback on this device)"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = state.useVectorOutlineApi31 && supportsApi31,
                            enabled = supportsApi31,
                            onCheckedChange = { checked ->
                                onUpdate { it.copy(useVectorOutlineApi31 = checked, isManuallyAdjusted = true) }
                            },
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                    Text("Cancel")
                }
                Button(
                    onClick = onApply,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (state.isAddNewMode) "Add Text" else "Apply Edit")
                }
            }
        }
    }
}

package org.paperkit.core.pdf

import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/**
 * Axis-aligned rectangle in PDF page user-space points (origin at bottom-left, 1 pt = 1/72 in).
 */
data class PdfRect(
    val left: Float,
    val bottom: Float,
    val right: Float,
    val top: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (top - bottom).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (bottom + top) * 0.5f

    /** True when all coordinates are finite and ordered (`left <= right`, `bottom <= top`). */
    val isValid: Boolean
        get() = left.isFinite() &&
            bottom.isFinite() &&
            right.isFinite() &&
            top.isFinite() &&
            right >= left &&
            top >= bottom

    /** Returns a copy with `left <= right` and `bottom <= top`. */
    fun normalized(): PdfRect = PdfRect(
        left = min(left, right),
        bottom = min(bottom, top),
        right = max(left, right),
        top = max(bottom, top),
    )
}

/**
 * Normalized stroke point in PDF page user-space points.
 */
data class PdfPoint(
    val x: Float,
    val y: Float,
)

/**
 * Horizontal text alignment for PDF text replacement and added text edits.
 */
enum class TextEditAlignment {
    LEFT,
    CENTER,
    RIGHT,
}

/**
 * Immutable edit commands applied non-destructively inside a [PdfEditSession]
 * and rendered cleanly during Save-As export by [PdfEditApplier].
 */
sealed interface PdfEdit {
    val id: String
    val pageIndex: Int
}

data class ReplaceTextEdit(
    override val id: String = UUID.randomUUID().toString(),
    override val pageIndex: Int,
    val bounds: PdfRect,
    val originalText: String,
    val newText: String,
    val fontMatchId: String,
    val fontSizePt: Float,
    val textColorArgb: Int,
    val backgroundColorArgb: Int,
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val widthScale: Float = 1f,
    val rotationDegrees: Float = 0f,
    /**
     * When true (default for Indic/complex scripts), uses HarfBuzz-shaped rendering
     * paired with an invisible searchable Unicode text layer.
     */
    val useComplexShaping: Boolean = false,
    val letterSpacingPt: Float = 0f,
    val alignment: TextEditAlignment = TextEditAlignment.LEFT,
    /**
     * Optional path to an OpenCV-inpainted background patch PNG so background
     * restoration and replacement text remain a single atomic undoable edit.
     */
    val inpaintedPatchPath: String? = null,
    /**
     * Raw font name from the source PDF run (e.g. `Tondo-Bold` or `ABCDEF+Tondo-Bold`)
     * so [PdfEditApplier] can reuse the exact embedded font and legacy Rupee font.
     */
    val originalFontName: String? = null,
    /**
     * When true (default), [PdfEditApplier] prefers the original embedded PDF font
     * (plus embedded legacy Rupee font for `₹`) before falling back to substitute fonts.
     */
    val useOriginalPdfFont: Boolean = true,
) : PdfEdit

data class AddTextEdit(
    override val id: String = UUID.randomUUID().toString(),
    override val pageIndex: Int,
    val position: PdfPoint,
    val text: String,
    val fontMatchId: String = "NotoSans-Regular",
    val fontSizePt: Float = 12f,
    val textColorArgb: Int = 0xFF000000.toInt(),
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val maxWidthPt: Float? = null,
    val rotationDegrees: Float = 0f,
    val letterSpacingPt: Float = 0f,
    val alignment: TextEditAlignment = TextEditAlignment.LEFT,
    val widthScale: Float = 1f,
) : PdfEdit

data class AddImageEdit(
    override val id: String = UUID.randomUUID().toString(),
    override val pageIndex: Int,
    val bounds: PdfRect,
    val imagePath: String,
    val opacity: Float = 1f,
    val rotationDegrees: Float = 0f,
) : PdfEdit

data class InkAnnotationEdit(
    override val id: String = UUID.randomUUID().toString(),
    override val pageIndex: Int,
    val points: List<PdfPoint>,
    val strokeColorArgb: Int = 0xFF0F766E.toInt(),
    val strokeWidthPt: Float = 2f,
    val opacity: Float = 1f,
) : PdfEdit

data class HighlightEdit(
    override val id: String = UUID.randomUUID().toString(),
    override val pageIndex: Int,
    val bounds: PdfRect,
    val colorArgb: Int = 0x66F59E0B,
) : PdfEdit

/**
 * **Visual-only blackout overlay**: draws an opaque filled rectangle (and optional label)
 * in `AppendMode.APPEND`. Does NOT remove underlying PDF content-stream text, images,
 * annotations, or metadata; do not rely on this for irreversible/security redaction.
 */
data class RedactEdit(
    override val id: String = UUID.randomUUID().toString(),
    override val pageIndex: Int,
    val bounds: PdfRect,
    val fillColorArgb: Int = 0xFF000000.toInt(),
    /**
     * Optional label printed over the redaction block (e.g., "REDACTED").
     */
    val label: String? = null,
) : PdfEdit

/**
 * Immutable snapshot of the editor's command history.
 */
data class PdfEditSessionState(
    val sourcePdfPath: String,
    val edits: List<PdfEdit> = emptyList(),
    val redoStack: List<PdfEdit> = emptyList(),
    val isDirty: Boolean = false,
) {
    val canUndo: Boolean get() = edits.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun editsForPage(pageIndex: Int): List<PdfEdit> =
        edits.filter { it.pageIndex == pageIndex }
}

/**
 * Pure-Kotlin command-history manager for non-destructive PDF editing with full Undo/Redo
 * and accurate [isDirty] tracking via `savedRevision` and saved-snapshot comparison.
 */
class PdfEditSession(
    sourcePdfPath: String,
    initialEdits: List<PdfEdit> = emptyList(),
) {
    private var revision: Int = initialEdits.size
    private var savedRevision: Int = 0
    private var savedEdits: List<PdfEdit> = emptyList()

    private var _state = PdfEditSessionState(
        sourcePdfPath = sourcePdfPath,
        edits = initialEdits.toList(),
        isDirty = initialEdits.isNotEmpty(),
    )

    val state: PdfEditSessionState get() = _state

    val edits: List<PdfEdit> get() = _state.edits
    val canUndo: Boolean get() = _state.canUndo
    val canRedo: Boolean get() = _state.canRedo
    val isDirty: Boolean get() = _state.isDirty

    fun addEdit(edit: PdfEdit): PdfEditSessionState {
        if (revision < savedRevision) {
            savedRevision = -1
        }
        revision++
        val newEdits = _state.edits + edit
        _state = _state.copy(
            edits = newEdits,
            redoStack = emptyList(),
            isDirty = computeDirty(newEdits),
        )
        return _state
    }

    /**
     * Replaces an existing edit with matching [PdfEdit.id] (e.g., dragging an annotation
     * or tweaking font size on an already-placed edit). Preserves undo behavior cleanly.
     */
    fun updateEdit(updated: PdfEdit): PdfEditSessionState {
        val index = _state.edits.indexOfFirst { it.id == updated.id }
        if (index == -1) return addEdit(updated)
        val mutable = _state.edits.toMutableList()
        mutable[index] = updated
        val newEdits = mutable.toList()
        savedRevision = -1
        _state = _state.copy(
            edits = newEdits,
            redoStack = emptyList(),
            isDirty = computeDirty(newEdits),
        )
        return _state
    }

    fun removeEditById(editId: String): PdfEditSessionState {
        val target = _state.edits.firstOrNull { it.id == editId } ?: return _state
        val newEdits = _state.edits.filterNot { it.id == target.id }
        savedRevision = -1
        _state = _state.copy(
            edits = newEdits,
            redoStack = emptyList(),
            isDirty = computeDirty(newEdits),
        )
        return _state
    }

    fun undo(): PdfEdit? {
        if (_state.edits.isEmpty()) return null
        val popped = _state.edits.last()
        revision = (revision - 1).coerceAtLeast(0)
        val newEdits = _state.edits.dropLast(1)
        _state = _state.copy(
            edits = newEdits,
            redoStack = _state.redoStack + popped,
            isDirty = computeDirty(newEdits),
        )
        return popped
    }

    fun redo(): PdfEdit? {
        if (_state.redoStack.isEmpty()) return null
        val restored = _state.redoStack.last()
        revision++
        val newEdits = _state.edits + restored
        _state = _state.copy(
            edits = newEdits,
            redoStack = _state.redoStack.dropLast(1),
            isDirty = computeDirty(newEdits),
        )
        return restored
    }

    fun clearAll(): PdfEditSessionState {
        revision = 0
        savedRevision = if (savedEdits.isEmpty()) 0 else -1
        val newEdits = emptyList<PdfEdit>()
        _state = _state.copy(
            edits = newEdits,
            redoStack = emptyList(),
            isDirty = computeDirty(newEdits),
        )
        return _state
    }

    fun markSaved(newPath: String = _state.sourcePdfPath): PdfEditSessionState {
        savedEdits = _state.edits.toList()
        savedRevision = revision
        _state = _state.copy(
            sourcePdfPath = newPath,
            isDirty = false,
        )
        return _state
    }

    fun editsForPage(pageIndex: Int): List<PdfEdit> = _state.editsForPage(pageIndex)

    private fun computeDirty(currentEdits: List<PdfEdit>): Boolean =
        if (savedRevision >= 0) {
            revision != savedRevision
        } else {
            currentEdits != savedEdits
        }
}

package org.paperkit.core.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfEditSessionTest {

    @Test
    fun `supports full undo and redo lifecycle across edit types`() {
        val session = PdfEditSession("/tmp/sample.pdf")
        assertFalse(session.isDirty)
        assertFalse(session.canUndo)
        assertFalse(session.canRedo)

        val addText = AddTextEdit(
            id = "e1",
            pageIndex = 0,
            position = PdfPoint(72f, 700f),
            text = "Approved",
        )
        val highlight = HighlightEdit(
            id = "e2",
            pageIndex = 0,
            bounds = PdfRect(50f, 600f, 200f, 620f),
        )
        val redact = RedactEdit(
            id = "e3",
            pageIndex = 1,
            bounds = PdfRect(10f, 10f, 100f, 30f),
        )

        session.addEdit(addText)
        session.addEdit(highlight)
        session.addEdit(redact)

        assertEquals(3, session.edits.size)
        assertEquals(2, session.editsForPage(0).size)
        assertEquals(1, session.editsForPage(1).size)
        assertTrue(session.isDirty)

        assertEquals("e3", session.undo()?.id)
        assertTrue(session.canRedo)
        assertEquals(2, session.edits.size)

        assertEquals("e3", session.redo()?.id)
        assertFalse(session.canRedo)
        assertEquals(3, session.edits.size)

        // Adding a new edit after undo clears the redo stack
        session.undo()
        session.addEdit(
            InkAnnotationEdit(
                id = "e4",
                pageIndex = 0,
                points = listOf(PdfPoint(0f, 0f), PdfPoint(10f, 10f)),
            ),
        )
        assertFalse(session.canRedo)
        assertNull(session.redo())
    }

    @Test
    fun `updateEdit replaces existing command by id and markSaved clears dirty flag`() {
        val session = PdfEditSession("/tmp/doc.pdf")
        val initial = ReplaceTextEdit(
            id = "r1",
            pageIndex = 0,
            bounds = PdfRect(10f, 10f, 100f, 24f),
            originalText = "Old",
            newText = "New",
            fontMatchId = "NotoSans-Regular",
            fontSizePt = 12f,
            textColorArgb = 0xFF000000.toInt(),
            backgroundColorArgb = 0xFFFFFFFF.toInt(),
        )
        session.addEdit(initial)
        session.updateEdit(initial.copy(newText = "Updated"))
        assertEquals(1, session.edits.size)
        assertEquals("Updated", (session.edits.first() as ReplaceTextEdit).newText)

        session.markSaved("/tmp/doc_edited.pdf")
        assertFalse(session.isDirty)
        assertEquals("/tmp/doc_edited.pdf", session.state.sourcePdfPath)
    }

    @Test
    fun `tracks isDirty accurately across save undo redo branch and clearAll`() {
        val session = PdfEditSession("/tmp/doc.pdf")
        val e1 = AddTextEdit(id = "e1", pageIndex = 0, position = PdfPoint(10f, 20f), text = "One")
        val e2 = AddTextEdit(id = "e2", pageIndex = 0, position = PdfPoint(10f, 40f), text = "Two")

        // Save with 1 edit -> undo to 0 MUST be dirty -> redo back to 1 MUST be clean
        session.addEdit(e1)
        assertTrue(session.isDirty)
        session.markSaved()
        assertFalse(session.isDirty)

        session.undo()
        assertTrue(session.isDirty)
        session.redo()
        assertFalse(session.isDirty)

        // Undo past saved revision, branch with a different edit, then undo -> MUST stay dirty
        session.undo()
        session.addEdit(e2)
        assertTrue(session.isDirty)
        session.undo()
        assertTrue(session.isDirty)

        // clearAll when saved had 1 edit MUST be dirty
        session.clearAll()
        assertTrue(session.isDirty)

        // Save empty -> add -> clearAll back to empty MUST be clean
        session.markSaved()
        assertFalse(session.isDirty)
        session.addEdit(e1)
        assertTrue(session.isDirty)
        session.clearAll()
        assertFalse(session.isDirty)
    }

    @Test
    fun `validates and normalizes PdfRect and defaults new edit fields`() {
        val inverted = PdfRect(left = 100f, bottom = 50f, right = 20f, top = 10f)
        assertFalse(inverted.isValid)
        val norm = inverted.normalized()
        assertTrue(norm.isValid)
        assertEquals(20f, norm.left, 0.001f)
        assertEquals(10f, norm.bottom, 0.001f)
        assertEquals(100f, norm.right, 0.001f)
        assertEquals(50f, norm.top, 0.001f)

        assertFalse(PdfRect(Float.NaN, 0f, 10f, 10f).isValid)

        val replace = ReplaceTextEdit(
            pageIndex = 0,
            bounds = norm,
            originalText = "a",
            newText = "b",
            fontMatchId = "NotoSans-Regular",
            fontSizePt = 12f,
            textColorArgb = 0xFF000000.toInt(),
            backgroundColorArgb = 0xFFFFFFFF.toInt(),
        )
        assertEquals(0f, replace.letterSpacingPt, 0.001f)
        assertEquals(TextEditAlignment.LEFT, replace.alignment)
        assertEquals(1f, replace.widthScale, 0.001f)
        assertNull(replace.inpaintedPatchPath)

        val add = AddTextEdit(pageIndex = 0, position = PdfPoint(0f, 0f), text = "hi")
        assertEquals(0f, add.letterSpacingPt, 0.001f)
        assertEquals(TextEditAlignment.LEFT, add.alignment)
        assertEquals(1f, add.widthScale, 0.001f)
    }
}

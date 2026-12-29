package org.paperkit.feature.scanner

import org.junit.Assert.assertEquals
import org.junit.Test
import org.paperkit.core.imaging.DocumentQuad
import org.paperkit.core.imaging.Point2D
import org.paperkit.core.ocr.OcrScript

class ScannerModelsTest {

    @Test
    fun rotate90CwNormalized_fourTimesReturnsIdentity() {
        val initial = DocumentQuad(
            topLeft = Point2D(0.1f, 0.2f),
            topRight = Point2D(0.8f, 0.15f),
            bottomRight = Point2D(0.85f, 0.9f),
            bottomLeft = Point2D(0.12f, 0.85f),
        )
        val rotated = initial
            .rotate90CwNormalized()
            .rotate90CwNormalized()
            .rotate90CwNormalized()
            .rotate90CwNormalized()

        assertEquals(initial.topLeft.x, rotated.topLeft.x, 1e-4f)
        assertEquals(initial.topLeft.y, rotated.topLeft.y, 1e-4f)
        assertEquals(initial.topRight.x, rotated.topRight.x, 1e-4f)
        assertEquals(initial.topRight.y, rotated.topRight.y, 1e-4f)
        assertEquals(initial.bottomRight.x, rotated.bottomRight.x, 1e-4f)
        assertEquals(initial.bottomRight.y, rotated.bottomRight.y, 1e-4f)
        assertEquals(initial.bottomLeft.x, rotated.bottomLeft.x, 1e-4f)
        assertEquals(initial.bottomLeft.y, rotated.bottomLeft.y, 1e-4f)
    }

    @Test
    fun flashMode_cyclesOffAutoOnOff() {
        assertEquals(ScannerFlashMode.AUTO, ScannerFlashMode.OFF.next())
        assertEquals(ScannerFlashMode.ON, ScannerFlashMode.AUTO.next())
        assertEquals(ScannerFlashMode.OFF, ScannerFlashMode.ON.next())
    }

    @Test
    fun ocrScriptOptions_coverRequiredLanguages() {
        val options = OcrScriptOption.entries.toList()
        assertEquals(6, options.size)
        assertEquals(setOf(OcrScript.LATIN), OcrScriptOption.ENGLISH.scripts)
        assertEquals(setOf(OcrScript.DEVANAGARI), OcrScriptOption.HINDI.scripts)
        assertEquals(setOf(OcrScript.LATIN, OcrScript.DEVANAGARI), OcrScriptOption.ENGLISH_HINDI.scripts)
        assertEquals(setOf(OcrScript.TAMIL), OcrScriptOption.TAMIL.scripts)
        assertEquals(setOf(OcrScript.TELUGU), OcrScriptOption.TELUGU.scripts)
        assertEquals(setOf(OcrScript.BENGALI), OcrScriptOption.BENGALI.scripts)
    }

    @Test
    fun rotate90CwNormalized_singleStepMapsCornersClockwise() {
        val initial = DocumentQuad(
            topLeft = Point2D(0.10f, 0.20f),
            topRight = Point2D(0.80f, 0.15f),
            bottomRight = Point2D(0.85f, 0.90f),
            bottomLeft = Point2D(0.12f, 0.85f),
        )
        val rotated = initial.rotate90CwNormalized()

        // CW mapping (x, y) -> (1 - y, x) with TL<-BL, TR<-TL, BR<-TR, BL<-BR
        assertEquals(1f - initial.bottomLeft.y, rotated.topLeft.x, 1e-4f)
        assertEquals(initial.bottomLeft.x, rotated.topLeft.y, 1e-4f)

        assertEquals(1f - initial.topLeft.y, rotated.topRight.x, 1e-4f)
        assertEquals(initial.topLeft.x, rotated.topRight.y, 1e-4f)

        assertEquals(1f - initial.topRight.y, rotated.bottomRight.x, 1e-4f)
        assertEquals(initial.topRight.x, rotated.bottomRight.y, 1e-4f)

        assertEquals(1f - initial.bottomRight.y, rotated.bottomLeft.x, 1e-4f)
        assertEquals(initial.bottomRight.x, rotated.bottomLeft.y, 1e-4f)
    }

    @Test
    fun isSelectedOcrAvailable_requiresAllScriptsForBilingualOption() {
        val onlyLatin = ScannerUiState(
            selectedOcrScript = OcrScriptOption.ENGLISH_HINDI,
            ocrPackAvailability = mapOf(
                OcrScript.LATIN to true,
                OcrScript.DEVANAGARI to false,
            ),
        )
        assertEquals(false, onlyLatin.isSelectedOcrAvailable)

        val bothInstalled = onlyLatin.copy(
            ocrPackAvailability = mapOf(
                OcrScript.LATIN to true,
                OcrScript.DEVANAGARI to true,
            ),
        )
        assertEquals(true, bothInstalled.isSelectedOcrAvailable)
    }
}

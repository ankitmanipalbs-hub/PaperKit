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

    private fun fakePage(id: String) = ScannedPage(
        id = id,
        originalPath = "/tmp/$id.jpg",
    )

    @Test
    fun navigateBackState_reviewAlwaysExitsEvenWithPages() {
        val singlePageReview = ScannerUiState(
            step = ScannerStep.REVIEW,
            pages = listOf(fakePage("p1")),
        )
        assertEquals(null, singlePageReview.navigateBackState())

        val multiPageReview = singlePageReview.copy(
            pages = listOf(fakePage("p1"), fakePage("p2")),
            returnToReviewOnCameraBack = true,
            returnToReviewAfterEdit = true,
            replacingPageIndex = 0,
        )
        assertEquals(null, multiPageReview.navigateBackState())
    }

    @Test
    fun navigateBackState_cameraExitsUnlessExplicitlyOpenedFromReview() {
        val freshEmptyCamera = ScannerUiState(step = ScannerStep.CAMERA)
        assertEquals(null, freshEmptyCamera.navigateBackState())

        // Regression test for REVIEW <-> CAMERA infinite loop:
        // having pages alone must NOT trap the user in CAMERA.
        val cameraWithPagesNoFlag = ScannerUiState(
            step = ScannerStep.CAMERA,
            pages = listOf(fakePage("p1")),
            returnToReviewOnCameraBack = false,
            replacingPageIndex = null,
        )
        assertEquals(null, cameraWithPagesNoFlag.navigateBackState())

        // Opened via "Add Page" -> returns to REVIEW once, clears flags, next Back exits.
        val cameraFromAddPage = ScannerUiState(
            step = ScannerStep.CAMERA,
            pages = listOf(fakePage("p1")),
            returnToReviewOnCameraBack = true,
        )
        val afterFirstBack = cameraFromAddPage.navigateBackState()
        assertEquals(ScannerStep.REVIEW, afterFirstBack?.step)
        assertEquals(false, afterFirstBack?.returnToReviewOnCameraBack)
        assertEquals(false, afterFirstBack?.returnToReviewAfterEdit)
        assertEquals(null, afterFirstBack?.replacingPageIndex)
        assertEquals(null, afterFirstBack?.navigateBackState())

        // Opened via "Retake Page" -> returns to REVIEW once, clears replacingPageIndex, next Back exits.
        val cameraFromRetake = ScannerUiState(
            step = ScannerStep.CAMERA,
            pages = listOf(fakePage("p1")),
            replacingPageIndex = 0,
        )
        val afterRetakeBack = cameraFromRetake.navigateBackState()
        assertEquals(ScannerStep.REVIEW, afterRetakeBack?.step)
        assertEquals(null, afterRetakeBack?.replacingPageIndex)
        assertEquals(false, afterRetakeBack?.returnToReviewOnCameraBack)
        assertEquals(null, afterRetakeBack?.navigateBackState())

        // Guard against returning to empty REVIEW if pages somehow cleared.
        val cameraWithFlagButEmpty = ScannerUiState(
            step = ScannerStep.CAMERA,
            pages = emptyList(),
            returnToReviewOnCameraBack = true,
            replacingPageIndex = 0,
        )
        assertEquals(null, cameraWithFlagButEmpty.navigateBackState())
    }

    @Test
    fun navigateBackState_cornerAdjustAndEnhanceNeverLoop() {
        // Single fresh capture: ENHANCE_FILTER -> CORNER_ADJUST -> CAMERA -> exit (null)
        val freshEnhance = ScannerUiState(
            step = ScannerStep.ENHANCE_FILTER,
            pages = listOf(fakePage("p1")),
            returnToReviewAfterEdit = false,
        )
        val toCorner = freshEnhance.navigateBackState()
        assertEquals(ScannerStep.CORNER_ADJUST, toCorner?.step)
        val toCamera = toCorner?.navigateBackState()
        assertEquals(ScannerStep.CAMERA, toCamera?.step)
        assertEquals(false, toCamera?.returnToReviewOnCameraBack)
        assertEquals(null, toCamera?.navigateBackState())

        // Editing filter from REVIEW: ENHANCE_FILTER -> REVIEW -> exit (null)
        val editFilterFromReview = ScannerUiState(
            step = ScannerStep.ENHANCE_FILTER,
            pages = listOf(fakePage("p1")),
            returnToReviewAfterEdit = true,
        )
        val backToReviewFromFilter = editFilterFromReview.navigateBackState()
        assertEquals(ScannerStep.REVIEW, backToReviewFromFilter?.step)
        assertEquals(false, backToReviewFromFilter?.returnToReviewAfterEdit)
        assertEquals(null, backToReviewFromFilter?.navigateBackState())

        // Editing corners from REVIEW or with multiple pages: CORNER_ADJUST -> REVIEW -> exit (null)
        val editCornersFromReview = ScannerUiState(
            step = ScannerStep.CORNER_ADJUST,
            pages = listOf(fakePage("p1")),
            returnToReviewAfterEdit = true,
            returnToReviewOnCameraBack = true,
        )
        val backToReviewFromCorners = editCornersFromReview.navigateBackState()
        assertEquals(ScannerStep.REVIEW, backToReviewFromCorners?.step)
        assertEquals(false, backToReviewFromCorners?.returnToReviewAfterEdit)
        assertEquals(false, backToReviewFromCorners?.returnToReviewOnCameraBack)
        assertEquals(null, backToReviewFromCorners?.navigateBackState())

        val multiPageCorners = ScannerUiState(
            step = ScannerStep.CORNER_ADJUST,
            pages = listOf(fakePage("p1"), fakePage("p2")),
            returnToReviewAfterEdit = false,
            returnToReviewOnCameraBack = true,
        )
        val multiBack = multiPageCorners.navigateBackState()
        assertEquals(ScannerStep.REVIEW, multiBack?.step)
        assertEquals(false, multiBack?.returnToReviewOnCameraBack)
        assertEquals(null, multiBack?.navigateBackState())
    }

    @Test
    fun navigateBackState_alwaysTerminatesWithinThreePressesAcrossAllCombinations() {
        val pageSets = listOf(
            emptyList(),
            listOf(fakePage("p1")),
            listOf(fakePage("p1"), fakePage("p2")),
        )
        for (step in ScannerStep.entries) {
            for (pages in pageSets) {
                for (afterEdit in listOf(false, true)) {
                    for (onCameraBack in listOf(false, true)) {
                        for (replacing in listOf(null, 0)) {
                            var state: ScannerUiState? = ScannerUiState(
                                step = step,
                                pages = pages,
                                returnToReviewAfterEdit = afterEdit,
                                returnToReviewOnCameraBack = onCameraBack,
                                replacingPageIndex = replacing,
                            )
                            var presses = 0
                            while (state != null && presses < 3) {
                                state = state.navigateBackState()
                                presses++
                            }
                            assertEquals(
                                "Back did not exit within 3 presses for step=$step pages=${pages.size} afterEdit=$afterEdit onCameraBack=$onCameraBack replacing=$replacing",
                                null,
                                state,
                            )
                        }
                    }
                }
            }
        }
    }
}

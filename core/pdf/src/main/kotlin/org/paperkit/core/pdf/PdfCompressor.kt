package org.paperkit.core.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import com.tom_roush.pdfbox.contentstream.PDFStreamEngine
import com.tom_roush.pdfbox.contentstream.operator.DrawObject
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.contentstream.operator.state.Concatenate
import com.tom_roush.pdfbox.contentstream.operator.state.Restore
import com.tom_roush.pdfbox.contentstream.operator.state.Save
import com.tom_roush.pdfbox.contentstream.operator.state.SetGraphicsStateParameters
import com.tom_roush.pdfbox.contentstream.operator.state.SetMatrix
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSObjectKey
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.IdentityHashMap
import kotlin.coroutines.CoroutineContext
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * High-quality, offline PDF compressor powered by PdfBox-Android.
 *
 * Strategy:
 * 1. **Object-level compression (default)**: walks page `PDResources` and nested
 *    `PDFormXObject` resources, deduplicates shared `PDImageXObject` streams by
 *    [COSObjectKey] (with [IdentityHashMap] fallback), skips small icons (< 64×64),
 *    preserves `SMask`/`/Mask`/stencil transparency safely, downsamples images
 *    with subsampling relative to their rendered size on page, and re-encodes to
 *    JPEG or grayscale JPEG. All vector text, fonts, paths, and selectability remain intact.
 * 2. **Target-size search**: steps down a progressive DPI/quality ladder and uses
 *    binary search over JPEG quality when [PdfCompressionConfig.targetSizeBytes] is set.
 *    Never silently bloats output beyond the input file size.
 * 3. **Optional raster-flatten fallback**: only runs when explicitly enabled via
 *    [PdfCompressionConfig.allowRasterFlatten] and object-level compression could not
 *    meet the target size. Steps down DPI/quality rather than single-shotting and always
 *    flags [PdfCompressionResult.usedRasterFlatten].
 */
class PdfCompressor(
    private val rendererPool: PdfRendererPool? = null,
    private val tempDir: File? = null,
) {

    suspend fun compress(
        inputFile: File,
        outputFile: File,
        config: PdfCompressionConfig,
        onProgress: ((Float, String) -> Unit)? = null,
    ): PdfCompressionResult = withContext(Dispatchers.IO) {
        require(inputFile.exists()) { "Input PDF does not exist: ${inputFile.absolutePath}" }
        require(inputFile.length() > 0L) { "Input PDF is empty: ${inputFile.absolutePath}" }
        outputFile.parentFile?.mkdirs()

        val ctx = currentCoroutineContext()
        val startedMs = System.nanoTime() / 1_000_000L
        val originalBytes = inputFile.length()
        val targetBytes = config.targetSizeBytes

        if (targetBytes == null) {
            val candidateFile = PdfIoUtils.createTempPdfFile(".pk_cmp_", tempDir, outputFile.parentFile)
            return@withContext try {
                val stats = compressObjectLevel(
                    ctx = ctx,
                    inputFile = inputFile,
                    outputFile = candidateFile,
                    dpi = config.targetDpi,
                    quality = config.jpegQuality,
                    grayscale = config.grayscale,
                    stripMetadata = config.stripMetadata,
                    minImageDimensionPx = config.minImageDimensionPx,
                    onProgress = onProgress,
                )
                ctx.ensureActive()
                val candidateSize = candidateFile.length()
                val shrunk = candidateSize in 1 until originalBytes
                if (shrunk) {
                    PdfIoUtils.moveAtomically(candidateFile, outputFile)
                } else {
                    copyOriginalAtomically(inputFile, outputFile)
                }
                val finalSize = outputFile.length()
                PdfCompressionResult(
                    outputPath = outputFile.absolutePath,
                    originalSizeBytes = originalBytes,
                    compressedSizeBytes = finalSize,
                    imagesProcessed = stats.processed,
                    imagesSkipped = stats.skipped,
                    duplicatesReused = stats.duplicatesReused,
                    usedRasterFlatten = false,
                    reachedTargetSize = true,
                    finalDpi = config.targetDpi,
                    finalQuality = config.jpegQuality,
                    metadataStripped = config.stripMetadata,
                    elapsedMs = elapsedSince(startedMs),
                    wasShrunk = shrunk,
                    usedGrayscaleFallback = false,
                    warningMessage = if (shrunk) {
                        null
                    } else {
                        "File is already compact; kept original copy (no size reduction achieved)."
                    },
                )
            } finally {
                if (candidateFile.exists()) candidateFile.delete()
            }
        }

        // If original already satisfies target size, keep original without re-encoding or bloating.
        if (originalBytes <= targetBytes) {
            copyOriginalAtomically(inputFile, outputFile)
            onProgress?.invoke(1f, "Already under target size; kept original copy")
            return@withContext PdfCompressionResult(
                outputPath = outputFile.absolutePath,
                originalSizeBytes = originalBytes,
                compressedSizeBytes = outputFile.length(),
                imagesProcessed = 0,
                imagesSkipped = 0,
                duplicatesReused = 0,
                usedRasterFlatten = false,
                reachedTargetSize = true,
                finalDpi = config.targetDpi,
                finalQuality = config.jpegQuality,
                metadataStripped = false,
                elapsedMs = elapsedSince(startedMs),
                wasShrunk = false,
                usedGrayscaleFallback = false,
                warningMessage = "Original is already at or below the target size; kept original copy.",
            )
        }

        // Target-size iterative + binary search. Only accept candidates strictly smaller than originalBytes.
        val effectiveLimit = min(targetBytes, originalBytes)
        val candidateFile = PdfIoUtils.createTempPdfFile(".pk_cand_", tempDir, outputFile.parentFile)
        val bestCandidateFile = PdfIoUtils.createTempPdfFile(".pk_best_", tempDir, outputFile.parentFile)
        var hasBest = false
        var bestSize = originalBytes
        var bestStats = PassStats()
        var bestDpi = config.targetDpi
        var bestQuality = config.jpegQuality
        var bestGrayscaleFallback = false

        try {
            val ladder = PdfCompressionPlanner.buildTargetSizeLadder(config)
            for ((idx, step) in ladder.withIndex()) {
                ctx.ensureActive()
                val baseProgress = (idx.toFloat() / ladder.size) * 0.72f
                val nextProgress = ((idx + 1).toFloat() / ladder.size) * 0.72f
                val stepGrayFallback = step.grayscale && !config.grayscale
                onProgress?.invoke(
                    baseProgress,
                    if (stepGrayFallback) {
                        "Trying ${step.dpi} DPI, Q${step.jpegQuality} (grayscale fallback)..."
                    } else {
                        "Trying ${step.dpi} DPI, quality ${step.jpegQuality}..."
                    },
                )

                val stats = compressObjectLevel(
                    ctx = ctx,
                    inputFile = inputFile,
                    outputFile = candidateFile,
                    dpi = step.dpi,
                    quality = step.jpegQuality,
                    grayscale = step.grayscale,
                    stripMetadata = config.stripMetadata,
                    minImageDimensionPx = config.minImageDimensionPx,
                    onProgress = { p, msg ->
                        onProgress?.invoke(baseProgress + (nextProgress - baseProgress) * p, msg)
                    },
                )
                ctx.ensureActive()
                val size = candidateFile.length()
                if (size in 1 until bestSize) {
                    bestSize = size
                    bestStats = stats
                    bestDpi = step.dpi
                    bestQuality = step.jpegQuality
                    bestGrayscaleFallback = stepGrayFallback
                    candidateFile.copyTo(bestCandidateFile, overwrite = true)
                    hasBest = true
                }
                if (size in 1..effectiveLimit) {
                    // Refine upward with a binary search inside this DPI tier to maximize quality
                    val maxRefineQ = minOf(90, step.jpegQuality + 22)
                    var refineStep = 0
                    val expectedRefineSteps = 5
                    val (refinedQ, _) = PdfCompressionPlanner.binarySearchQuality(
                        targetBytes = effectiveLimit,
                        minQuality = (step.jpegQuality + 1).coerceAtMost(maxRefineQ),
                        maxQuality = maxRefineQ,
                    ) { q ->
                        if (!ctx.isActive()) {
                            return@binarySearchQuality Long.MAX_VALUE
                        }
                        refineStep++
                        val refineProgress = (0.72f + (refineStep.toFloat() / expectedRefineSteps) * 0.25f)
                            .coerceAtMost(0.97f)
                        onProgress?.invoke(refineProgress, "Refining quality (${q}% @ ${step.dpi} DPI)...")
                        val refineStats = compressObjectLevel(
                            ctx = ctx,
                            inputFile = inputFile,
                            outputFile = candidateFile,
                            dpi = step.dpi,
                            quality = q,
                            grayscale = step.grayscale,
                            stripMetadata = config.stripMetadata,
                            minImageDimensionPx = config.minImageDimensionPx,
                            onProgress = null,
                        )
                        val sz = candidateFile.length()
                        if (sz in 1..effectiveLimit && sz < originalBytes) {
                            candidateFile.copyTo(bestCandidateFile, overwrite = true)
                            bestSize = sz
                            bestStats = refineStats
                            bestQuality = q
                            bestDpi = step.dpi
                            bestGrayscaleFallback = stepGrayFallback
                            hasBest = true
                        }
                        sz
                    }
                    ctx.ensureActive()
                    if (hasBest) {
                        PdfIoUtils.moveAtomically(bestCandidateFile, outputFile)
                    } else {
                        copyOriginalAtomically(inputFile, outputFile)
                    }
                    val finalSize = outputFile.length()
                    onProgress?.invoke(1f, "Target size reached (${bestQuality}% quality @ ${bestDpi} DPI)")
                    return@withContext PdfCompressionResult(
                        outputPath = outputFile.absolutePath,
                        originalSizeBytes = originalBytes,
                        compressedSizeBytes = finalSize,
                        imagesProcessed = bestStats.processed,
                        imagesSkipped = bestStats.skipped,
                        duplicatesReused = bestStats.duplicatesReused,
                        usedRasterFlatten = false,
                        reachedTargetSize = finalSize <= targetBytes,
                        finalDpi = bestDpi,
                        finalQuality = bestQuality.coerceAtLeast(if (refinedQ > bestQuality) bestQuality else refinedQ),
                        metadataStripped = config.stripMetadata,
                        elapsedMs = elapsedSince(startedMs),
                        wasShrunk = finalSize < originalBytes,
                        usedGrayscaleFallback = bestGrayscaleFallback,
                        warningMessage = if (bestGrayscaleFallback) {
                            "Converted images to grayscale to reach target size."
                        } else {
                            null
                        },
                    )
                }
            }

            // Optional raster-flatten fallback ONLY when explicitly requested
            if (config.allowRasterFlatten && bestSize > effectiveLimit && rendererPool != null) {
                val flatSteps = buildRasterFlattenSteps(config)
                var bestFlatPages = 0
                var usedFlat = false
                var flatGrayFallback = false

                for ((flatIdx, flatStep) in flatSteps.withIndex()) {
                    ctx.ensureActive()
                    val flatProgress = 0.78f + (flatIdx.toFloat() / flatSteps.size) * 0.20f
                    onProgress?.invoke(
                        flatProgress,
                        "Applying raster flatten (${flatStep.dpi} DPI, Q${flatStep.jpegQuality})...",
                    )
                    val pageCount = rasterFlatten(
                        ctx = ctx,
                        inputFile = inputFile,
                        outputFile = candidateFile,
                        dpi = flatStep.dpi,
                        quality = flatStep.jpegQuality,
                        grayscale = flatStep.grayscale,
                        stripMetadata = config.stripMetadata,
                    )
                    ctx.ensureActive()
                    val flatSize = candidateFile.length()
                    if (flatSize in 1 until bestSize) {
                        candidateFile.copyTo(bestCandidateFile, overwrite = true)
                        bestSize = flatSize
                        bestDpi = flatStep.dpi
                        bestQuality = flatStep.jpegQuality
                        bestFlatPages = pageCount
                        flatGrayFallback = flatStep.grayscale && !config.grayscale
                        hasBest = true
                        usedFlat = true
                    }
                    if (flatSize in 1..effectiveLimit) {
                        break
                    }
                }

                if (usedFlat && hasBest) {
                    PdfIoUtils.moveAtomically(bestCandidateFile, outputFile)
                    val finalSize = outputFile.length()
                    val reached = finalSize <= targetBytes
                    onProgress?.invoke(1f, "Raster flatten complete")
                    return@withContext PdfCompressionResult(
                        outputPath = outputFile.absolutePath,
                        originalSizeBytes = originalBytes,
                        compressedSizeBytes = finalSize,
                        imagesProcessed = bestFlatPages,
                        imagesSkipped = 0,
                        duplicatesReused = 0,
                        usedRasterFlatten = true,
                        reachedTargetSize = reached,
                        finalDpi = bestDpi,
                        finalQuality = bestQuality,
                        metadataStripped = config.stripMetadata,
                        elapsedMs = elapsedSince(startedMs),
                        wasShrunk = finalSize < originalBytes,
                        usedGrayscaleFallback = flatGrayFallback,
                        warningMessage = when {
                            !reached -> "Raster flatten reduced size, but could not reach target size."
                            flatGrayFallback -> "Flattened pages to grayscale images to reach target size."
                            else -> "Flattened pages to images to reach target size (text is no longer selectable)."
                        },
                    )
                }
            }

            if (hasBest) {
                PdfIoUtils.moveAtomically(bestCandidateFile, outputFile)
            } else {
                copyOriginalAtomically(inputFile, outputFile)
            }
            val finalSize = outputFile.length()
            val shrunk = finalSize < originalBytes
            val reached = finalSize <= targetBytes
            onProgress?.invoke(
                1f,
                if (shrunk) {
                    "Done (smallest lossless-text result saved)"
                } else {
                    "Could not shrink PDF; kept original copy"
                },
            )
            PdfCompressionResult(
                outputPath = outputFile.absolutePath,
                originalSizeBytes = originalBytes,
                compressedSizeBytes = finalSize,
                imagesProcessed = bestStats.processed,
                imagesSkipped = bestStats.skipped,
                duplicatesReused = bestStats.duplicatesReused,
                usedRasterFlatten = false,
                reachedTargetSize = reached,
                finalDpi = bestDpi,
                finalQuality = bestQuality,
                metadataStripped = config.stripMetadata,
                elapsedMs = elapsedSince(startedMs),
                wasShrunk = shrunk,
                usedGrayscaleFallback = bestGrayscaleFallback,
                warningMessage = when {
                    !shrunk -> "Could not shrink PDF below original size; kept original copy."
                    !reached && bestGrayscaleFallback -> "Could not reach target size even with grayscale fallback; saved smallest result."
                    !reached -> "Could not reach target size while preserving vector text; saved smallest result."
                    bestGrayscaleFallback -> "Converted images to grayscale to reach target size."
                    else -> null
                },
            )
        } finally {
            if (candidateFile.exists()) candidateFile.delete()
            if (bestCandidateFile.exists()) bestCandidateFile.delete()
        }
    }

    private fun buildRasterFlattenSteps(config: PdfCompressionConfig): List<PdfCompressionPlanner.SearchStep> {
        val startDpi = config.targetDpi.coerceIn(72, 140)
        val startQ = config.jpegQuality.coerceIn(22, 65)
        return listOf(
            PdfCompressionPlanner.SearchStep(startDpi, startQ, config.grayscale),
            PdfCompressionPlanner.SearchStep(min(startDpi, 100), min(startQ, 42), config.grayscale),
            PdfCompressionPlanner.SearchStep(min(startDpi, 80), min(startQ, 28), config.grayscale),
            PdfCompressionPlanner.SearchStep(72, 20, true),
        ).distinct()
    }

    private fun CoroutineContext.isActive(): Boolean = try {
        ensureActive()
        true
    } catch (_: Throwable) {
        false
    }

    private fun copyOriginalAtomically(inputFile: File, outputFile: File) {
        val sameFile = try {
            inputFile.canonicalFile == outputFile.canonicalFile
        } catch (_: Throwable) {
            inputFile.absolutePath == outputFile.absolutePath
        }
        if (sameFile) return
        PdfIoUtils.saveAtomically(outputFile) { tmp ->
            inputFile.copyTo(tmp, overwrite = true)
        }
    }

    private fun elapsedSince(startedMs: Long): Long =
        ((System.nanoTime() / 1_000_000L) - startedMs).coerceAtLeast(0L)

    private data class PassStats(
        val processed: Int = 0,
        val skipped: Int = 0,
        val duplicatesReused: Int = 0,
    )

    private fun compressObjectLevel(
        ctx: CoroutineContext,
        inputFile: File,
        outputFile: File,
        dpi: Int,
        quality: Int,
        grayscale: Boolean,
        stripMetadata: Boolean,
        minImageDimensionPx: Int,
        onProgress: ((Float, String) -> Unit)?,
    ): PassStats {
        var processed = 0
        var skipped = 0
        var duplicates = 0

        PDDocument.load(inputFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            val replacedByKey = HashMap<COSObjectKey, PDImageXObject>()
            val replacedByStream = IdentityHashMap<COSBase, PDImageXObject>()
            val visitedForms = IdentityHashMap<COSBase, Boolean>()

            val totalPages = doc.numberOfPages.coerceAtLeast(1)
            for (pIdx in 0 until doc.numberOfPages) {
                ctx.ensureActive()
                val page = doc.getPage(pIdx)
                onProgress?.invoke(pIdx.toFloat() / totalPages, "Compressing page ${pIdx + 1}/$totalPages")

                val renderedByStream = measureImageRenderedSizes(page)
                if (stripMetadata) {
                    page.cosObject.removeItem(COSName.THUMB)
                }

                val resources = page.resources ?: continue
                processResources(
                    ctx = ctx,
                    doc = doc,
                    resources = resources,
                    pageRect = page.mediaBox,
                    renderedByStream = renderedByStream,
                    dpi = dpi,
                    quality = quality,
                    grayscale = grayscale,
                    minImageDimensionPx = minImageDimensionPx,
                    replacedByKey = replacedByKey,
                    replacedByStream = replacedByStream,
                    visitedForms = visitedForms,
                    onProcessed = { processed++ },
                    onSkipped = { skipped++ },
                    onDuplicate = { duplicates++ },
                )
            }

            if (stripMetadata) {
                stripDocumentMetadata(doc)
            }

            ctx.ensureActive()
            doc.save(outputFile)
        }
        return PassStats(processed = processed, skipped = skipped, duplicatesReused = duplicates)
    }

    private fun processResources(
        ctx: CoroutineContext,
        doc: PDDocument,
        resources: PDResources,
        pageRect: PDRectangle,
        renderedByStream: IdentityHashMap<COSBase, Pair<Float, Float>>,
        dpi: Int,
        quality: Int,
        grayscale: Boolean,
        minImageDimensionPx: Int,
        replacedByKey: HashMap<COSObjectKey, PDImageXObject>,
        replacedByStream: IdentityHashMap<COSBase, PDImageXObject>,
        visitedForms: IdentityHashMap<COSBase, Boolean>,
        onProcessed: () -> Unit,
        onSkipped: () -> Unit,
        onDuplicate: () -> Unit,
    ) {
        val names = resources.xObjectNames?.toList().orEmpty()
        val xObjectDict = resources.cosObject.getDictionaryObject(COSName.XOBJECT) as? COSDictionary

        for (name in names) {
            ctx.ensureActive()
            val xObject = try {
                resources.getXObject(name)
            } catch (_: Throwable) {
                onSkipped()
                continue
            } ?: continue

            when (xObject) {
                is PDFormXObject -> {
                    if (visitedForms.put(xObject.cosObject, true) == null) {
                        val nested = xObject.resources
                        if (nested != null) {
                            val formRect = xObject.bBox ?: pageRect
                            processResources(
                                ctx = ctx,
                                doc = doc,
                                resources = nested,
                                pageRect = formRect,
                                renderedByStream = renderedByStream,
                                dpi = dpi,
                                quality = quality,
                                grayscale = grayscale,
                                minImageDimensionPx = minImageDimensionPx,
                                replacedByKey = replacedByKey,
                                replacedByStream = replacedByStream,
                                visitedForms = visitedForms,
                                onProcessed = onProcessed,
                                onSkipped = onSkipped,
                                onDuplicate = onDuplicate,
                            )
                        }
                    }
                }
                is PDImageXObject -> {
                    // Deduplicate by indirect COSObjectKey with IdentityHashMap<COSBase, ...> fallback.
                    val rawItem = xObjectDict?.getItem(name) as? COSObject
                    val objectKey = rawItem?.let {
                        try {
                            COSObjectKey(it)
                        } catch (_: Throwable) {
                            null
                        }
                    }
                    val cached = (objectKey?.let { replacedByKey[it] })
                        ?: replacedByStream[xObject.cosObject]
                    if (cached != null) {
                        resources.put(name, cached)
                        onDuplicate()
                        continue
                    }

                    // Skip small icons/bullets and stencils
                    if (xObject.isStencil ||
                        xObject.width < minImageDimensionPx ||
                        xObject.height < minImageDimensionPx
                    ) {
                        onSkipped()
                        continue
                    }

                    // Skip SMask and explicit /Mask (or color-key mask) safely to avoid opaque black backgrounds
                    val hasMask = try {
                        xObject.softMask != null ||
                            xObject.cosObject.containsKey(COSName.SMASK) ||
                            xObject.cosObject.containsKey(COSName.MASK) ||
                            xObject.colorKeyMask != null
                    } catch (_: Throwable) {
                        true
                    }
                    if (hasMask) {
                        onSkipped()
                        continue
                    }

                    val renderedSize = renderedByStream[xObject.cosObject]
                        ?: (pageRect.width to pageRect.height)
                    val compressed = reencodeImage(
                        doc = doc,
                        image = xObject,
                        renderedWidthPt = renderedSize.first,
                        renderedHeightPt = renderedSize.second,
                        dpi = dpi,
                        quality = quality,
                        grayscale = grayscale,
                    )
                    if (compressed != null) {
                        resources.put(name, compressed)
                        if (objectKey != null) {
                            replacedByKey[objectKey] = compressed
                        }
                        replacedByStream[xObject.cosObject] = compressed
                        onProcessed()
                    } else {
                        onSkipped()
                    }
                }
            }
        }
    }

    private fun reencodeImage(
        doc: PDDocument,
        image: PDImageXObject,
        renderedWidthPt: Float,
        renderedHeightPt: Float,
        dpi: Int,
        quality: Int,
        grayscale: Boolean,
    ): PDImageXObject? {
        val originalStreamLength = try {
            image.cosObject.length
        } catch (_: Throwable) {
            Long.MAX_VALUE
        }

        val rawW = image.width
        val rawH = image.height
        val (preTargetW, preTargetH) = PdfCompressionPlanner.computeTargetDimensions(
            imageWidthPx = rawW,
            imageHeightPx = rawH,
            renderedWidthPt = renderedWidthPt,
            renderedHeightPt = renderedHeightPt,
            targetDpi = dpi,
        )
        // Use PDFBox native subsampling to avoid decoding huge raw photos completely into RAM.
        val subsampling = if (preTargetW > 0 && preTargetH > 0) {
            max(1, min(rawW / preTargetW, rawH / preTargetH)).coerceAtMost(8)
        } else {
            1
        }

        val sourceBitmap = try {
            if (subsampling > 1) image.getImage(null, subsampling) else image.image
        } catch (_: Throwable) {
            try {
                image.image
            } catch (_: Throwable) {
                return null
            }
        } ?: return null

        var working: Bitmap = sourceBitmap
        var createdScaled: Bitmap? = null
        var createdGray: Bitmap? = null

        return try {
            val (targetW, targetH) = PdfCompressionPlanner.computeTargetDimensions(
                imageWidthPx = sourceBitmap.width,
                imageHeightPx = sourceBitmap.height,
                renderedWidthPt = renderedWidthPt,
                renderedHeightPt = renderedHeightPt,
                targetDpi = dpi,
            )

            if (targetW < sourceBitmap.width || targetH < sourceBitmap.height) {
                createdScaled = Bitmap.createScaledBitmap(sourceBitmap, targetW, targetH, true)
                working = createdScaled
            }

            if (grayscale) {
                createdGray = toGrayscaleBitmap(working)
                working = createdGray
            }

            val candidate = JPEGFactory.createFromImage(
                doc,
                working,
                (quality / 100f).coerceIn(0.10f, 0.98f),
                dpi,
            )

            val newLength = try {
                candidate.cosObject.length
            } catch (_: Throwable) {
                Long.MAX_VALUE
            }
            if (newLength < originalStreamLength) candidate else null
        } catch (_: Throwable) {
            null
        } finally {
            createdGray?.recycle()
            if (createdScaled != null && createdScaled !== sourceBitmap) {
                createdScaled.recycle()
            }
            sourceBitmap.recycle()
        }
    }

    private fun toGrayscaleBitmap(src: Bitmap): Bitmap {
        // RGB_565 cuts RAM in half vs ARGB_8888 for opaque grayscale JPEG re-encoding.
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.RGB_565)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        val paint = Paint().apply {
            colorFilter = ColorMatrixColorFilter(
                ColorMatrix().apply { setSaturation(0f) },
            )
        }
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }

    private fun stripDocumentMetadata(doc: PDDocument) {
        try {
            doc.documentCatalog.metadata = null
            val info = doc.documentInformation
            info.title = null
            info.author = null
            info.subject = null
            info.keywords = null
            info.creator = null
            info.producer = null
            info.creationDate = null
            info.modificationDate = null
        } catch (_: Throwable) {
            // Best-effort stripping
        }
    }

    private suspend fun rasterFlatten(
        ctx: CoroutineContext,
        inputFile: File,
        outputFile: File,
        dpi: Int,
        quality: Int,
        grayscale: Boolean,
        stripMetadata: Boolean,
    ): Int {
        val pool = rendererPool ?: return 0
        val pageCount = pool.getPageCount(inputFile)
        PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { target ->
            for (i in 0 until pageCount) {
                ctx.ensureActive()
                val (pageW, pageH) = pool.getPageSizePt(inputFile, i)
                val rendered = pool.renderPage(
                    pdfFile = inputFile,
                    pageIndex = i,
                    dpi = dpi,
                    backgroundColor = Color.WHITE,
                    useCache = false,
                    forPrint = true,
                )
                val bitmap = if (grayscale) toGrayscaleBitmap(rendered) else rendered
                try {
                    val page = PDPage(PDRectangle(pageW, pageH))
                    target.addPage(page)
                    val pdImage = JPEGFactory.createFromImage(
                        target,
                        bitmap,
                        (quality / 100f).coerceIn(0.15f, 0.90f),
                        dpi,
                    )
                    PDPageContentStream(target, page).use { stream ->
                        stream.drawImage(pdImage, 0f, 0f, pageW, pageH)
                    }
                } finally {
                    if (bitmap !== rendered) bitmap.recycle()
                    rendered.recycle()
                }
            }
            if (stripMetadata) stripDocumentMetadata(target)
            ctx.ensureActive()
            target.save(outputFile)
        }
        return pageCount
    }

    /**
     * Walks the page content stream (and nested `PDFormXObject` streams with cycle protection)
     * to record the maximum rendered width/height (in pt) keyed by image [COSBase] stream so
     * shared names like `Im0` across nested forms never collide.
     */
    private fun measureImageRenderedSizes(page: PDPage): IdentityHashMap<COSBase, Pair<Float, Float>> {
        val sizes = IdentityHashMap<COSBase, Pair<Float, Float>>()
        val activeForms = IdentityHashMap<COSBase, Boolean>()

        val engine = object : PDFStreamEngine() {
            init {
                addOperator(Concatenate())
                addOperator(DrawObject())
                addOperator(SetGraphicsStateParameters())
                addOperator(Save())
                addOperator(Restore())
                addOperator(SetMatrix())
            }

            override fun processOperator(operator: Operator, operands: MutableList<COSBase>) {
                if (operator.name == "Do" && operands.isNotEmpty()) {
                    val cosName = operands[0] as? COSName
                    if (cosName != null) {
                        val xObject = try {
                            resources?.getXObject(cosName)
                        } catch (_: Throwable) {
                            null
                        }
                        when (xObject) {
                            is PDImageXObject -> {
                                val ctm = graphicsState.currentTransformationMatrix
                                val w = hypot(ctm.scaleX.toDouble(), ctm.shearY.toDouble()).toFloat()
                                val h = hypot(ctm.shearX.toDouble(), ctm.scaleY.toDouble()).toFloat()
                                val prev = sizes[xObject.cosObject]
                                if (prev == null || (w * h > prev.first * prev.second)) {
                                    sizes[xObject.cosObject] = max(w, 1f) to max(h, 1f)
                                }
                            }
                            is PDFormXObject -> {
                                if (activeForms.put(xObject.cosObject, true) == null) {
                                    try {
                                        showForm(xObject)
                                    } finally {
                                        activeForms.remove(xObject.cosObject)
                                    }
                                }
                            }
                        }
                    }
                    return
                }
                super.processOperator(operator, operands)
            }
        }
        try {
            engine.processPage(page)
        } catch (_: Throwable) {
            // Fall back gracefully to page mediaBox dimensions
        }
        return sizes
    }
}

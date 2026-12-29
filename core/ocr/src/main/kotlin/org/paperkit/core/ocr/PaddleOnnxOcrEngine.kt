package org.paperkit.core.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Primary offline OCR engine powered by PaddleOCR `PP-OCRv5` Mobile (Apache 2.0)
 * running on ONNX Runtime Android (MIT).
 *
 * Three-stage pipeline:
 * 1. DBNet detection (`PP-OCRv5_mobile_det.onnx`) + [DbNetPostProcessor].
 * 2. OpenCV `warpPerspective` upright crop normalized to height `48px` (right-padding narrow crops).
 * 3. SVTR/CTC recognition (`en_`/`devanagari_`/`ta_`/`te_PP-OCRv5_mobile_rec.onnx`)
 *    + [CtcDecoder] with Indic combining-mark safety.
 *
 * If required model files are not yet bundled or imported, throws
 * [MissingModelPackException] with an actionable message.
 */
class PaddleOnnxOcrEngine(
    private val packManager: OcrPackManager,
    private val maxDetSide: Int = 960,
    private val recHeight: Int = 48,
    private val minLineConfidence: Float = 0.25f,
    private val numThreads: Int = 2,
) : OcrEngine, Closeable {

    init {
        require(maxDetSide >= 32) { "maxDetSide must be >= 32, got $maxDetSide" }
        require(recHeight > 0) { "recHeight must be > 0, got $recHeight" }
        require(numThreads >= 1) { "numThreads must be >= 1, got $numThreads" }
        require(minLineConfidence.isFinite() && minLineConfidence in 0f..1f) {
            "minLineConfidence must be finite in 0..1, got $minLineConfidence"
        }
    }

    override val name: String = "PaddleOCR PP-OCRv5 (ONNX)"
    override val engineType: OcrEngineType = OcrEngineType.PADDLE_ONNX

    // Guards all native OrtSession access/lifecycle so close() & invalidateSessions()
    // cannot free native handles while recognize() is inside session.run().
    private val sessionLock = ReentrantReadWriteLock()
    private val recSessions = HashMap<OcrScript, OrtSession>()
    private val rawDictionaries = HashMap<OcrScript, List<String>>()

    @Volatile
    private var closed: Boolean = false

    @Volatile
    private var ortEnv: OrtEnvironment? = null

    @Volatile
    private var detSession: OrtSession? = null

    @Volatile
    private var openCvInitialized: Boolean = false

    override fun isScriptAvailable(script: OcrScript): Boolean =
        packManager.isPaddleScriptInstalled(script)

    override suspend fun recognize(bitmap: Bitmap, scripts: Set<OcrScript>): OcrPage =
        withContext(Dispatchers.Default) {
            val started = SystemClock.elapsedRealtime()
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
                throw OcrException("Invalid bitmap for PP-OCRv5 (${bitmap.width}x${bitmap.height}, recycled=${bitmap.isRecycled}).")
            }

            val requested = scripts.ifEmpty { setOf(OcrScript.LATIN) }
            val availableScripts = requested.filter { isScriptAvailable(it) }
            val unavailableScripts = requested.filterNot { isScriptAvailable(it) }

            if (availableScripts.isEmpty()) {
                ensureRequiredModelsPresent(requested.first())
            }

            ensureOpenCvLoaded()
            ensureSessionsLoaded(availableScripts)

            var srcMat: Mat? = null
            var rgbMat: Mat? = null
            try {
                val sMat = Mat().also { srcMat = it }
                Utils.bitmapToMat(bitmap, sMat)
                val rMat = Mat().also { rgbMat = it }
                Imgproc.cvtColor(sMat, rMat, Imgproc.COLOR_RGBA2RGB)

                val warnings = mutableListOf<String>()
                if (unavailableScripts.isNotEmpty()) {
                    warnings.add(
                        "PP-OCRv5 skipped unavailable script(s): " +
                            unavailableScripts.joinToString { it.displayName } + ".",
                    )
                }

                // Stage 1: DBNet text box detection (run once across all requested scripts)
                val boxes = sessionLock.read {
                    checkNotClosed()
                    val env = ortEnv ?: throw OcrException("ONNX Runtime environment is not initialized.")
                    val det = detSession ?: throw OcrException("PP-OCRv5 detector session is not initialized.")
                    detectTextBoxes(env, det, rMat, bitmap.width, bitmap.height)
                }

                if (boxes.isEmpty()) {
                    return@withContext OcrPage(
                        width = bitmap.width,
                        height = bitmap.height,
                        lines = emptyList(),
                        engineName = name,
                        scriptsUsed = availableScripts.toSet(),
                        elapsedMs = SystemClock.elapsedRealtime() - started,
                        warnings = warnings,
                    )
                }

                // Stage 2 & 3: Warp each detected box once and run ALL available requested scripts
                val collectedLines = mutableListOf<OcrLine>()
                for (box in boxes) {
                    currentCoroutineContext().ensureActive()
                    val cropMat = warpUprightCrop(rMat, box.quad) ?: continue
                    try {
                        for (script in availableScripts) {
                            currentCoroutineContext().ensureActive()
                            val decoded = sessionLock.read {
                                checkNotClosed()
                                val env = ortEnv ?: throw OcrException("ONNX Runtime environment is not initialized.")
                                val rec = recSessions[script]
                                    ?: throw OcrException("PP-OCRv5 recognizer session missing for ${script.displayName}.")
                                val rawDict = rawDictionaries[script]
                                    ?: throw OcrException("PP-OCRv5 dictionary missing for ${script.displayName}.")
                                recognizeCrop(env, rec, rawDict, cropMat)
                            }
                            if (decoded.text.isNotBlank() &&
                                decoded.confidence.isFinite() &&
                                decoded.confidence >= minLineConfidence
                            ) {
                                val rect = box.boundingBox
                                val words = buildProportionalWords(decoded, rect, script)
                                collectedLines.add(
                                    OcrLine(
                                        text = decoded.text,
                                        boundingBox = rect,
                                        polygon = box.quad,
                                        confidence = decoded.confidence,
                                        words = words,
                                        script = script,
                                    ),
                                )
                            }
                        }
                    } finally {
                        cropMat.release()
                    }
                }

                val deduped = if (availableScripts.size > 1) {
                    deduplicateOcrLines(collectedLines)
                } else {
                    collectedLines
                }
                val sorted = ReadingOrderSorter.sort(deduped, pageWidth = bitmap.width)
                OcrPage(
                    width = bitmap.width,
                    height = bitmap.height,
                    lines = sorted,
                    engineName = name,
                    scriptsUsed = availableScripts.toSet(),
                    elapsedMs = SystemClock.elapsedRealtime() - started,
                    warnings = warnings,
                )
            } finally {
                rgbMat?.release()
                srcMat?.release()
            }
        }

    private fun checkNotClosed() {
        if (closed) {
            throw CancellationException("PaddleOnnxOcrEngine has been closed.")
        }
    }

    private fun ensureSessionsLoaded(scripts: List<OcrScript>) {
        val needsInit = sessionLock.read {
            checkNotClosed()
            ortEnv == null || detSession == null ||
                scripts.any { it !in recSessions || it !in rawDictionaries }
        }
        if (!needsInit) return

        sessionLock.write {
            checkNotClosed()
            val env = ortEnv ?: OrtEnvironment.getEnvironment().also { ortEnv = it }
            if (detSession == null) {
                detSession = createSession(env, packManager.getPaddleDetModelFile())
            }
            for (script in scripts) {
                if (script !in recSessions) {
                    recSessions[script] = createSession(env, packManager.getPaddleRecModelFile(script))
                }
                if (script !in rawDictionaries) {
                    val lines = packManager.getPaddleDictFile(script).readLines(Charsets.UTF_8)
                    rawDictionaries[script] = CtcDecoder.parseDictionary(lines, appendSpaceToken = false)
                }
            }
        }
    }

    private fun ensureRequiredModelsPresent(script: OcrScript) {
        val (recName, dictName) = OcrRouter.paddleRecModelFiles(script)
        val missing = mutableListOf<String>()
        if (!packManager.isPaddleDetInstalled()) {
            missing.add(OcrRouter.PADDLE_DET_MODEL_FILE)
        }
        val recFile = packManager.getPaddleRecModelFile(script)
        val dictFile = packManager.getPaddleDictFile(script)
        if (!recFile.isFile || recFile.length() < OcrPackManager.MIN_ONNX_BYTES) missing.add(recName)
        if (!dictFile.isFile || dictFile.length() < OcrPackManager.MIN_DICT_BYTES) missing.add(dictName)
        if (missing.isNotEmpty()) {
            throw MissingModelPackException(
                script = script,
                engineType = OcrEngineType.PADDLE_ONNX,
                expectedFiles = missing,
            )
        }
    }

    private fun ensureOpenCvLoaded() {
        if (openCvInitialized) return
        synchronized(this) {
            if (!openCvInitialized) {
                openCvInitialized = OpenCVLoader.initLocal()
                if (!openCvInitialized) {
                    throw OcrException("OpenCV native library failed to initialize for PP-OCRv5.")
                }
            }
        }
    }

    private fun createSession(env: OrtEnvironment, modelFile: File): OrtSession {
        return OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(numThreads)
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            env.createSession(modelFile.absolutePath, options)
        }
    }

    private fun detectTextBoxes(
        env: OrtEnvironment,
        session: OrtSession,
        rgbMat: Mat,
        originalWidth: Int,
        originalHeight: Int,
    ): List<DetectedTextBox> {
        val inputNames = session.inputNames
        if (inputNames.isEmpty()) {
            throw OcrException("PP-OCRv5 detector ONNX model has no input tensors.")
        }
        val (detW, detH) = computeDetInputSize(originalWidth, originalHeight, maxDetSide)
        var resized: Mat? = null
        try {
            val rMat = Mat().also { resized = it }
            Imgproc.resize(rgbMat, rMat, Size(detW.toDouble(), detH.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)
            val chw = matToChwFloatBuffer(
                mat = rMat,
                mean = IMAGENET_MEAN,
                std = IMAGENET_STD,
            )
            val inputName = inputNames.first()
            val shape = longArrayOf(1L, 3L, detH.toLong(), detW.toLong())
            OnnxTensor.createTensor(env, chw, shape).use { tensor ->
                session.run(mapOf(inputName to tensor)).use { result ->
                    val outputTensor = result[0] as OnnxTensor
                    val outShape = outputTensor.info.shape
                    val outH = outShape.getOrNull(outShape.size - 2)?.toInt() ?: detH
                    val outW = outShape.getOrNull(outShape.size - 1)?.toInt() ?: detW
                    val buffer = outputTensor.floatBuffer
                    val probMap = FloatArray(buffer.remaining())
                    buffer.get(probMap)
                    return DbNetPostProcessor.extractBoxes(
                        probMap = probMap,
                        mapWidth = outW,
                        mapHeight = outH,
                        originalWidth = originalWidth,
                        originalHeight = originalHeight,
                    )
                }
            }
        } finally {
            resized?.release()
        }
    }

    /**
     * Stage 2: Warps a detected quadrilateral into an upright horizontal strip,
     * scales proportionally to height [recHeight] (`48px`), and right-pads narrow crops
     * instead of stretching them horizontally.
     */
    private fun warpUprightCrop(rgbMat: Mat, quad: List<OcrPoint>): Mat? {
        if (quad.size != 4 || quad.any { !it.x.isFinite() || !it.y.isFinite() }) return null
        val ordered = DbNetPostProcessor.orderQuad(quad)
        val widthTop = hypot(ordered[1].x - ordered[0].x, ordered[1].y - ordered[0].y)
        val widthBottom = hypot(ordered[2].x - ordered[3].x, ordered[2].y - ordered[3].y)
        val heightLeft = hypot(ordered[3].x - ordered[0].x, ordered[3].y - ordered[0].y)
        val heightRight = hypot(ordered[2].x - ordered[1].x, ordered[2].y - ordered[1].y)

        val cropW = max(widthTop, widthBottom).roundToInt().coerceAtLeast(1)
        val cropH = max(heightLeft, heightRight).roundToInt().coerceAtLeast(1)
        if (cropW < 2 || cropH < 2) return null

        var srcPoints: MatOfPoint2f? = null
        var dstPoints: MatOfPoint2f? = null
        var transform: Mat? = null
        var warped: Mat? = null
        var rotated: Mat? = null
        var resized: Mat? = null
        var padded: Mat? = null
        var returnMat: Mat? = null
        try {
            val sp = MatOfPoint2f(
                Point(ordered[0].x.toDouble(), ordered[0].y.toDouble()),
                Point(ordered[1].x.toDouble(), ordered[1].y.toDouble()),
                Point(ordered[2].x.toDouble(), ordered[2].y.toDouble()),
                Point(ordered[3].x.toDouble(), ordered[3].y.toDouble()),
            ).also { srcPoints = it }
            val dp = MatOfPoint2f(
                Point(0.0, 0.0),
                Point(cropW.toDouble(), 0.0),
                Point(cropW.toDouble(), cropH.toDouble()),
                Point(0.0, cropH.toDouble()),
            ).also { dstPoints = it }
            val xform = Imgproc.getPerspectiveTransform(sp, dp).also { transform = it }
            val wMat = Mat().also { warped = it }

            Imgproc.warpPerspective(
                rgbMat,
                wMat,
                xform,
                Size(cropW.toDouble(), cropH.toDouble()),
                Imgproc.INTER_CUBIC,
                Core.BORDER_REPLICATE,
            )

            // Rotate vertical strips upright
            val upright = if (wMat.rows().toFloat() / wMat.cols().coerceAtLeast(1) >= 1.5f) {
                val rMat = Mat().also { rotated = it }
                Core.rotate(wMat, rMat, Core.ROTATE_90_COUNTERCLOCKWISE)
                rMat
            } else {
                wMat
            }

            val aspect = upright.cols().toFloat() / upright.rows().coerceAtLeast(1)
            val scaledW = (recHeight * aspect).roundToInt().coerceIn(8, 1280)
            val rsMat = Mat().also { resized = it }
            Imgproc.resize(
                upright,
                rsMat,
                Size(scaledW.toDouble(), recHeight.toDouble()),
                0.0,
                0.0,
                Imgproc.INTER_CUBIC,
            )

            if (scaledW < recHeight) {
                // Right-pad narrow crops with mid-gray (normalizes to ~0.0 with mean=0.5, std=0.5)
                val padRight = recHeight - scaledW
                val pMat = Mat().also { padded = it }
                Core.copyMakeBorder(
                    rsMat,
                    pMat,
                    0,
                    0,
                    0,
                    padRight,
                    Core.BORDER_CONSTANT,
                    Scalar(127.5, 127.5, 127.5),
                )
                returnMat = pMat
                return pMat
            }

            returnMat = rsMat
            return rsMat
        } finally {
            if (padded !== returnMat) padded?.release()
            if (resized !== returnMat) resized?.release()
            rotated?.release()
            warped?.release()
            transform?.release()
            dstPoints?.release()
            srcPoints?.release()
        }
    }

    /**
     * Stage 3: Runs SVTR/CTC recognition model and decodes text with [CtcDecoder].
     */
    private fun recognizeCrop(
        env: OrtEnvironment,
        session: OrtSession,
        rawDictionary: List<String>,
        cropRgb: Mat,
    ): CtcDecodeResult {
        val inputNames = session.inputNames
        if (inputNames.isEmpty()) {
            throw OcrException("PP-OCRv5 recognizer ONNX model has no input tensors.")
        }
        val h = cropRgb.rows()
        val w = cropRgb.cols()
        val chw = matToChwFloatBuffer(
            mat = cropRgb,
            mean = REC_MEAN,
            std = REC_STD,
        )
        val inputName = inputNames.first()
        val shape = longArrayOf(1L, 3L, h.toLong(), w.toLong())
        OnnxTensor.createTensor(env, chw, shape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { result ->
                val outputTensor = result[0] as OnnxTensor
                val outShape = outputTensor.info.shape
                val timeSteps = outShape.getOrNull(outShape.size - 2)?.toInt() ?: return CtcDecodeResult("", 0f)
                val numClasses = outShape.getOrNull(outShape.size - 1)?.toInt() ?: return CtcDecodeResult("", 0f)
                if (timeSteps <= 0 || numClasses <= 0) return CtcDecodeResult("", 0f)

                val buffer = outputTensor.floatBuffer
                val data = FloatArray(buffer.remaining())
                buffer.get(data)

                // Derive appendSpaceToken from actual model numClasses vs raw dictionary size:
                // blank (1) + raw dict + space (1) == numClasses => append trailing space token.
                val needsSpaceToken = (rawDictionary.size + 2 == numClasses) &&
                    (rawDictionary.isEmpty() || rawDictionary.last() != " ")
                val dictionary = if (needsSpaceToken) rawDictionary + " " else rawDictionary

                val alreadyProbabilities = looksLikeProbabilities(data, timeSteps, numClasses)
                return CtcDecoder.decode(
                    output = data,
                    timeSteps = timeSteps,
                    numClasses = numClasses,
                    dictionary = dictionary,
                    blankIndex = 0,
                    isProbabilities = alreadyProbabilities,
                )
            }
        }
    }

    private fun matToChwFloatBuffer(
        mat: Mat,
        mean: FloatArray,
        std: FloatArray,
    ): FloatBuffer {
        val h = mat.rows()
        val w = mat.cols()
        if (h <= 0 || w <= 0) {
            throw OcrException("Cannot build tensor from empty Mat (${w}x${h}).")
        }
        val channels = mat.channels().coerceAtLeast(3)
        val planeSizeLong = h.toLong() * w.toLong()
        if (planeSizeLong * channels.toLong() > Int.MAX_VALUE.toLong()) {
            throw OcrException("Mat dimensions too large for tensor buffer (${w}x${h}x${channels}).")
        }
        val planeSize = planeSizeLong.toInt()
        val bytes = ByteArray(planeSize * channels)
        mat.get(0, 0, bytes)

        val buffer = FloatBuffer.allocate(3 * planeSize)
        val arr = buffer.array()
        var idx = 0
        for (y in 0 until h) {
            val rowOffset = y * w
            for (x in 0 until w) {
                val p = rowOffset + x
                val r = (bytes[idx].toInt() and 0xFF) / 255f
                val g = (bytes[idx + 1].toInt() and 0xFF) / 255f
                val b = (bytes[idx + 2].toInt() and 0xFF) / 255f
                arr[p] = (r - mean[0]) / std[0]
                arr[planeSize + p] = (g - mean[1]) / std[1]
                arr[2 * planeSize + p] = (b - mean[2]) / std[2]
                idx += channels
            }
        }
        buffer.rewind()
        return buffer
    }

    private fun looksLikeProbabilities(data: FloatArray, timeSteps: Int, numClasses: Int): Boolean {
        if (timeSteps <= 0 || numClasses <= 0) return false
        val totalLong = timeSteps.toLong() * numClasses.toLong()
        if (data.size.toLong() < totalLong) return false

        val sampleSteps = linkedSetOf(
            0,
            timeSteps / 4,
            timeSteps / 2,
            (timeSteps * 3) / 4,
            timeSteps - 1,
        )
        for (t in sampleSteps) {
            val offset = t * numClasses
            var sum = 0.0
            for (c in 0 until numClasses) {
                val v = data[offset + c]
                if (!v.isFinite() || v < -1e-4f || v > 1.001f) return false
                sum += v.toDouble()
            }
            if (sum !in 0.98..1.02) return false
        }
        return true
    }

    private fun computeDetInputSize(width: Int, height: Int, maxSide: Int): Pair<Int, Int> {
        val maxDim = max(width, height).coerceAtLeast(1)
        val ratio = if (maxDim > maxSide) maxSide.toFloat() / maxDim.toFloat() else 1f
        val newW = max(32, ((width * ratio) / 32f).roundToInt() * 32)
        val newH = max(32, ((height * ratio) / 32f).roundToInt() * 32)
        return newW to newH
    }

    private fun buildProportionalWords(
        decoded: CtcDecodeResult,
        lineRect: OcrRect,
        script: OcrScript,
    ): List<OcrWord> {
        val text = decoded.text
        if (text.isBlank()) return emptyList()
        val parts = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (parts.isEmpty()) return emptyList()

        val totalCodePoints = text.codePointCount(0, text.length).coerceAtLeast(1).toFloat()
        val words = mutableListOf<OcrWord>()
        var cursor = 0
        for (part in parts) {
            val start = text.indexOf(part, startIndex = cursor).coerceAtLeast(cursor)
            val end = (start + part.length).coerceAtMost(text.length)
            val startCp = text.codePointCount(0, start)
            val endCp = text.codePointCount(0, end)
            val left = lineRect.left + lineRect.width * (startCp / totalCodePoints)
            val right = lineRect.left + lineRect.width * (endCp / totalCodePoints)
            words.add(
                OcrWord(
                    text = part,
                    boundingBox = OcrRect(left, lineRect.top, right, lineRect.bottom),
                    confidence = decoded.confidence,
                    script = script,
                ),
            )
            cursor = end
        }
        return words
    }

    /**
     * Releases cached recognition session(s) after a pack is deleted or updated.
     */
    suspend fun invalidateSessions() = withContext(Dispatchers.Default) {
        sessionLock.write {
            releaseSessionsLocked()
        }
    }

    override fun close() {
        sessionLock.write {
            closed = true
            releaseSessionsLocked()
        }
    }

    private fun releaseSessionsLocked() {
        try {
            detSession?.close()
        } catch (_: Throwable) {
            // Best-effort cleanup
        } finally {
            detSession = null
        }
        recSessions.values.forEach { session ->
            try {
                session.close()
            } catch (_: Throwable) {
                // Best-effort cleanup
            }
        }
        recSessions.clear()
        rawDictionaries.clear()
    }

    companion object {
        private val IMAGENET_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val IMAGENET_STD = floatArrayOf(0.229f, 0.224f, 0.225f)
        private val REC_MEAN = floatArrayOf(0.5f, 0.5f, 0.5f)
        private val REC_STD = floatArrayOf(0.5f, 0.5f, 0.5f)
    }
}

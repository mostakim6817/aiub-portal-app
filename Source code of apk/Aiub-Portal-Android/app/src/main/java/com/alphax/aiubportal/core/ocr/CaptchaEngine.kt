package com.alphax.aiubportal.core.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer

/**
 * On-device AIUB math captcha OCR engine powered by our fine-tuned 1.5 MB
 * Tesseract LSTM model and a 3-pass checkerboard/morphological pipeline.
 */
object CaptchaEngine {

    private const val MODEL_STAMP = "aiub-tuned-1.5m-v1"
    private const val CHAR_WHITELIST = "0123456789+-=?"

    private var engine: TessBaseAPI? = null
    private var initialized = false
    private var lastMeanConfidence = 0

    @Synchronized
    private fun acquireEngine(context: Context): TessBaseAPI? {
        if (initialized) return engine
        return try {
            val tessDir = File(context.filesDir, "tessdata")
            val modelFile = File(tessDir, "eng.traineddata")
            val stampFile = File(tessDir, ".model_stamp")
            val stampOk = stampFile.exists() && runCatching { stampFile.readText() == MODEL_STAMP }.getOrDefault(false)

            if (!modelFile.exists() || !stampOk || modelFile.length() < 100_000L) {
                tessDir.mkdirs()
                context.assets.open("tessdata/eng.traineddata").use { input ->
                    FileOutputStream(modelFile).use { output -> input.copyTo(output) }
                }
                runCatching { stampFile.writeText(MODEL_STAMP) }
            }

            val api = TessBaseAPI()
            if (!api.init(context.filesDir.absolutePath, "eng")) {
                api.recycle()
                return null
            }
            api.setVariable("tessedit_char_whitelist", CHAR_WHITELIST)
            api.pageSegMode = TessBaseAPI.PageSegMode.PSM_SINGLE_LINE
            engine = api
            initialized = true
            api
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Decodes GIF89a captcha bytes onto an opaque white canvas so transparent
     * background cells never become black interference.
     */
    fun decodeCaptchaBitmap(bytes: ByteArray): Bitmap? {
        val raw = try {
            val src = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
            ImageDecoder.decodeBitmap(src) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } catch (_: Throwable) {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } ?: return null

        val canvasBitmap = Bitmap.createBitmap(raw.width, raw.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(canvasBitmap)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(raw, 0f, 0f, null)
        if (canvasBitmap !== raw) raw.recycle()
        return canvasBitmap
    }

    /** Evaluates strictly formatted `<1-2 digits><+|-> <1-2 digits>` strings; returns null otherwise. */
    fun evaluateExpression(ocrText: String): Int? {
        val cleaned = ocrText.substringBefore('=').replace(Regex("[^0-9+\\-]"), "")
        val match = Regex("^(\\d{1,2})([+\\-])(\\d{1,2})$").find(cleaned) ?: return null
        val left = match.groupValues[1].toInt()
        val right = match.groupValues[3].toInt()
        val answer = if (match.groupValues[2] == "+") left + right else left - right
        return if (answer in 0..100) answer else null
    }

    /**
     * Runs up to three independent preprocessing pipelines (checkerboard hole-fill,
     * directional gap bridging, and cross morphological closing) and returns an answer
     * only when confidence is high or at least two passes agree.
     */
    fun solve(context: Context, sourceBitmap: Bitmap): Int? {
        val passCb = renderCheckerboardPass(sourceBitmap)
        val txtCb = readLine(context, passCb)
        val confCb = lastMeanConfidence
        passCb.recycle()
        val ansCb = txtCb?.let(::evaluateExpression)
        if (ansCb != null && confCb >= 88) return ansCb

        val passDir = renderDirectionalPass(sourceBitmap)
        val txtDir = readLine(context, passDir)
        val confDir = lastMeanConfidence
        passDir.recycle()
        val ansDir = txtDir?.let(::evaluateExpression)
        if (ansCb != null && ansCb == ansDir) return ansCb
        if (ansCb == null && ansDir != null && confDir >= 90) return ansDir

        val passMorph = renderMorphClosePass(sourceBitmap)
        val txtMorph = readLine(context, passMorph)
        passMorph.recycle()
        val ansMorph = txtMorph?.let(::evaluateExpression)
        if (ansMorph != null && (ansMorph == ansCb || ansMorph == ansDir)) return ansMorph
        if (ansCb != null && confCb >= 80 && ansDir == null && ansMorph == null) return ansCb

        return null
    }

    private fun readLine(context: Context, bitmap: Bitmap): String? {
        val api = acquireEngine(context) ?: return null
        return try {
            synchronized(api) {
                api.pageSegMode = TessBaseAPI.PageSegMode.PSM_SINGLE_LINE
                api.setImage(bitmap)
                val out = api.getUTF8Text()?.trim().orEmpty()
                lastMeanConfidence = runCatching { api.meanConfidence() }.getOrDefault(0)
                out
            }
        } catch (_: Throwable) {
            lastMeanConfidence = 0
            null
        }
    }

    /**
     * Pass 1 (highest accuracy on AIUB's 1x1 blue/gray checkerboard font):
     * pure-blue isolation -> despeckle -> orthogonal hole-fill -> 4-neighbor bridge ->
     * 3x bilinear scale + sharpen + 20px white border.
     */
    private fun renderCheckerboardPass(src: Bitmap): Bitmap {
        val w0 = src.width
        val h0 = src.height
        val ink = isolateBlueInk(src, w0, h0) ?: return renderLuminanceFallback(src)
        removeSpeckles(ink, w0, h0, minArea = 5)

        val filled = ink.copyOf()
        for (y in 1 until h0 - 1) {
            val row = y * w0
            for (x in 1 until w0 - 1) {
                val idx = row + x
                if (ink[idx]) continue
                var neighbors = 0
                if (ink[idx - 1]) neighbors++
                if (ink[idx + 1]) neighbors++
                if (ink[idx - w0]) neighbors++
                if (ink[idx + w0]) neighbors++
                if (neighbors >= 2) filled[idx] = true
            }
        }

        val bridged = plusDilate(filled, w0, h0)
        val nativeBw = Bitmap.createBitmap(w0, h0, Bitmap.Config.ARGB_8888)
        val basePx = IntArray(w0 * h0) { i -> if (bridged[i]) Color.BLACK else Color.WHITE }
        nativeBw.setPixels(basePx, 0, w0, 0, 0, w0, h0)

        val sw = w0 * 3
        val sh = h0 * 3
        val scaled = Bitmap.createScaledBitmap(nativeBw, sw, sh, true)
        nativeBw.recycle()

        val sPx = IntArray(sw * sh)
        scaled.getPixels(sPx, 0, sw, 0, 0, sw, sh)
        val sharpPx = IntArray(sw * sh) { i -> sPx[i] }
        for (y in 1 until sh - 1) {
            val row = y * sw
            for (x in 1 until sw - 1) {
                val idx = row + x
                val c = Color.red(sPx[idx])
                val top = Color.red(sPx[idx - sw])
                val bot = Color.red(sPx[idx + sw])
                val lft = Color.red(sPx[idx - 1])
                val rgt = Color.red(sPx[idx + 1])
                val v = (5 * c - top - bot - lft - rgt).coerceIn(0, 255)
                sharpPx[idx] = Color.rgb(v, v, v)
            }
        }
        scaled.setPixels(sharpPx, 0, sw, 0, 0, sw, sh)

        val pad = 20
        val padded = Bitmap.createBitmap(sw + pad * 2, sh + pad * 2, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(padded)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(scaled, pad.toFloat(), pad.toFloat(), null)
        scaled.recycle()
        return padded
    }

    /** Pass 2: pure-blue isolation -> despeckle -> 8-direction dilation (arm 2) -> 4x nearest upscale. */
    private fun renderDirectionalPass(src: Bitmap): Bitmap {
        val w0 = src.width
        val h0 = src.height
        val ink = isolateBlueInk(src, w0, h0) ?: return renderLuminanceFallback(src)
        removeSpeckles(ink, w0, h0, minArea = 5)
        val bridged = starDilate(ink, w0, h0, arm = 2)
        return upscaleNearest(bridged, w0, h0, scale = 4)
    }

    /** Pass 3: pure-blue isolation -> despeckle -> cross closing -> dilation (arm 1) -> 4x nearest upscale. */
    private fun renderMorphClosePass(src: Bitmap): Bitmap {
        val w0 = src.width
        val h0 = src.height
        val ink = isolateBlueInk(src, w0, h0) ?: return renderLuminanceFallback(src)
        removeSpeckles(ink, w0, h0, minArea = 5)
        val closed = crossClose(ink, w0, h0)
        val bridged = starDilate(closed, w0, h0, arm = 1)
        return upscaleNearest(bridged, w0, h0, scale = 4)
    }

    private fun isolateBlueInk(src: Bitmap, w: Int, h: Int): BooleanArray? {
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val mask = BooleanArray(w * h)
        var count = 0
        for (i in px.indices) {
            val c = px[i]
            if (Color.blue(c) > 200 && Color.red(c) < 60 && Color.green(c) < 60) {
                mask[i] = true
                count++
            }
        }
        return if (count >= 100) mask else null
    }

    private fun upscaleNearest(mask: BooleanArray, w0: Int, h0: Int, scale: Int): Bitmap {
        val w = w0 * scale
        val h = h0 * scale
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val outPx = IntArray(w * h)
        for (y in 0 until h) {
            val sRow = (y / scale) * w0
            val dRow = y * w
            for (x in 0 until w) {
                outPx[dRow + x] = if (mask[sRow + x / scale]) Color.BLACK else Color.WHITE
            }
        }
        out.setPixels(outPx, 0, w, 0, 0, w, h)
        return out
    }

    private fun plusDilate(mask: BooleanArray, w: Int, h: Int): BooleanArray {
        val out = mask.copyOf()
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val idx = row + x
                if (!mask[idx]) continue
                if (x > 0) out[idx - 1] = true
                if (x + 1 < w) out[idx + 1] = true
                if (y > 0) out[idx - w] = true
                if (y + 1 < h) out[idx + w] = true
            }
        }
        return out
    }

    private fun crossClose(mask: BooleanArray, w: Int, h: Int): BooleanArray {
        val dilated = starDilate(mask, w, h, arm = 1)
        val out = BooleanArray(mask.size)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                if (!dilated[i]) continue
                val l = x > 0 && dilated[i - 1]
                val r = x + 1 < w && dilated[i + 1]
                val u = y > 0 && dilated[i - w]
                val d = y + 1 < h && dilated[i + w]
                out[i] = l && r && u && d
            }
        }
        return out
    }

    private fun starDilate(mask: BooleanArray, w: Int, h: Int, arm: Int): BooleanArray {
        val out = BooleanArray(mask.size)
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (!mask[y * w + x]) continue
                for (d in -arm..arm) {
                    if (x + d in 0 until w) out[y * w + x + d] = true
                    if (y + d in 0 until h) out[(y + d) * w + x] = true
                    if (x + d in 0 until w && y + d in 0 until h) out[(y + d) * w + x + d] = true
                    if (x + d in 0 until w && y - d in 0 until h) out[(y - d) * w + x + d] = true
                }
            }
        }
        return out
    }

    private fun removeSpeckles(mask: BooleanArray, w: Int, h: Int, minArea: Int) {
        val seen = BooleanArray(mask.size)
        val bfsQueue = IntArray(mask.size)
        val cluster = IntArray(mask.size)
        for (seed in mask.indices) {
            if (!mask[seed] || seen[seed]) continue
            var head = 0
            var tail = 0
            var area = 0
            bfsQueue[tail++] = seed
            seen[seed] = true
            while (head < tail) {
                val pos = bfsQueue[head++]
                cluster[area++] = pos
                val cx = pos % w
                val cy = pos / w
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val nx = cx + dx
                        val ny = cy + dy
                        if (nx in 0 until w && ny in 0 until h) {
                            val nIdx = ny * w + nx
                            if (mask[nIdx] && !seen[nIdx]) {
                                seen[nIdx] = true
                                bfsQueue[tail++] = nIdx
                            }
                        }
                    }
                }
            }
            if (area < minArea) {
                for (k in 0 until area) mask[cluster[k]] = false
            }
        }
    }

    private fun renderLuminanceFallback(src: Bitmap): Bitmap {
        val w = src.width * 4
        val h = src.height * 4
        val up = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(up)
        val paint = Paint().apply { isFilterBitmap = false }
        canvas.drawBitmap(src, null, Rect(0, 0, w, h), paint)
        val px = IntArray(w * h)
        up.getPixels(px, 0, w, 0, 0, w, h)
        val mask = BooleanArray(w * h) { i ->
            val col = px[i]
            val luma = Color.red(col) * 0.299 + Color.green(col) * 0.587 + Color.blue(col) * 0.114
            luma <= 150.0
        }
        removeSpeckles(mask, w, h, minArea = 50)
        val bridged = starDilate(mask, w, h, arm = 8)
        for (i in px.indices) px[i] = if (bridged[i]) Color.BLACK else Color.WHITE
        up.setPixels(px, 0, w, 0, 0, w, h)
        return up
    }

    fun release() {
        engine?.recycle()
        engine = null
        initialized = false
        lastMeanConfidence = 0
    }
}

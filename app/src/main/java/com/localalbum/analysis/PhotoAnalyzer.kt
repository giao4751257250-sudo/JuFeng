package com.localalbum.analysis

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Rect
import androidx.core.graphics.scale
import androidx.core.net.toUri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.localalbum.data.Photo
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import java.io.Closeable
import java.security.MessageDigest
import kotlin.math.sqrt

/** 一套模型。两个互斥锁分别保护标签与 OCR，读下一张时可以同时分析当前图。 */
class PhotoAnalyzer(private val context: Context) : Closeable {
    private val labelClient = lazy {
        ImageLabeling.getClient(ImageLabelerOptions.Builder().setConfidenceThreshold(0.60f).build())
    }
    private val textClient = lazy { TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()) }
    private val buffer = ByteArray(128 * 1024)
    private val digest = MessageDigest.getInstance("SHA-256")
    private val hex = "0123456789abcdef"
    private val labelLock = Mutex()
    private val textLock = Mutex()

    fun clearBuffer() { buffer.fill(0); digest.reset() }

    // 仅供一个顺序生产者调用。顺序读取，不把原文件整体载入内存。
    suspend fun fingerprint(photo: Photo): String = fingerprint(photo.uri)

    suspend fun fingerprint(uri: String): String = read(uri, null).digest

    // 仅在扫描器的内存预算内暂存压缩文件。校验和解码共享同一次读取，写操作仍重新打开原 URI。
    data class Source(val digest: String, val encoded: ByteArray?)
    suspend fun readForScan(photo: Photo, budget: Int): Source =
        read(photo.uri, if (photo.size in 1L..budget.toLong()) ByteArray(photo.size.toInt()) else null)

    private suspend fun read(uri: String, slot: ByteArray?): Source {
        val job = currentCoroutineContext()
        digest.reset()
        var bytes = 0L
        context.contentResolver.openInputStream(uri.toUri())?.use { stream ->
            while (true) {
                job.ensureActive()
                val target = if (slot != null && bytes < slot.size) slot else buffer
                val offset = if (target === buffer) 0 else bytes.toInt()
                val count = stream.read(target, offset, minOf(buffer.size, target.size - offset))
                if (count < 0) break
                digest.update(target, offset, count)
                bytes += count
            }
        } ?: error("图片已不存在或无法读取")
        check(bytes > 0) { "空文件无法识别" }
        val sha = buildString(64) {
            for (byte in digest.digest()) {
                append(hex[(byte.toInt() ushr 4) and 15])
                append(hex[byte.toInt() and 15])
            }
        }
        // 某些媒体提供程序返回的字节数与元数据不同，绝不能解码截断或补零后的数据。
        val encoded = slot?.takeIf { bytes == it.size.toLong() }
        if (encoded == null) slot?.fill(0)
        return Source(sha, encoded)
    }

    suspend fun analyze(photo: Photo): Photo = recognize(photo, fingerprint(photo))

    /** 只复用逐字节相同照片的模型输出。来源和手动选择均属于各自文件。 */
    fun reuse(photo: Photo, digest: String, existing: Photo): Photo? {
        if (!existing.analyzed || digest.isEmpty() || digest != existing.sha256 ||
            existing.rulesVersion != TagRules.VERSION) return null
        if (existing.textHints and SKIPPED_LABEL != 0 && !TagRules.isScreenshotFile(photo)) return null
        val labels = TagRules.parseLabels(existing.labels)
        if (minOf(photo.width, photo.height) !in 1 until TextRegion.MIN_MODEL_EDGE &&
            existing.textHints and TagRules.OCR_DONE == 0 && TagRules.needsOcr(photo, labels, false)) return null
        val tags = TagRules.classify(photo.name, photo.path, labels, existing.textHints)
        return photo.copy(
            sha256 = digest, dHash = existing.dHash, color = existing.color, contrast = existing.contrast,
            tags = tags.joinToString("|"), labels = existing.labels, textHints = existing.textHints,
            rulesVersion = TagRules.VERSION, analyzed = true, error = "", attempts = 0
        )
    }

    private fun decode(source: ImageDecoder.Source, limit: Int): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            // ImageDecoder 处理 EXIF 旋转。禁用硬件 Bitmap，内存上界和像素读取均可控。
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val factor = (limit.toDouble() / maxOf(info.size.width, info.size.height)).coerceAtMost(1.0)
            if (factor < 1.0) decoder.setTargetSize(
                (info.size.width * factor).toInt().coerceAtLeast(1), (info.size.height * factor).toInt().coerceAtLeast(1)
            )
        }

    // 常规截图直接复用已有位图。长截图的字被整图缩得太小时，先在小图上选择一个候选区。
    private fun textBitmap(source: ImageDecoder.Source, photo: Photo, preview: Bitmap, limit: Int): Bitmap {
        if (TextRegion.isLong(photo.width, photo.height) && preview.height > preview.width) {
            val colors = IntArray(preview.width * preview.height)
            preview.getPixels(colors, 0, preview.width, 0, 0, preview.width, preview.height)
            val crop = TextRegion.bestCrop(photo.width, photo.height, preview.width, preview.height, colors)
            if (crop != null) try {
                return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    // 设备媒体库可能仍在刷新。尺寸不符时禁止用猜测出来的位置裁切。
                    require(info.size.width == photo.width && info.size.height == photo.height)
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetSize(crop.width, crop.height)
                    decoder.setCrop(Rect(0, crop.top, crop.width, crop.bottom))
                }
            } catch (e: SecurityException) { throw e }
            catch (_: IllegalArgumentException) { /* 解码器不支持裁切或尺寸不同，使用常规预览。 */ }
            catch (_: java.io.IOException) { /* 某些格式不能解码局部区域。 */ }
        }
        return if (limit < OCR_EDGE && maxOf(photo.width, photo.height) > limit) decode(source, OCR_EDGE) else preview
    }

    private fun Bitmap.fitsModel() = minOf(width, height) >= TextRegion.MIN_MODEL_EDGE

    suspend fun recognize(photo: Photo, sha: String, encoded: ByteArray? = null): Photo {
        val source = if (encoded != null) ImageDecoder.createSource(encoded)
            else ImageDecoder.createSource(context.contentResolver, photo.uri.toUri())
        val screenshot = TagRules.isScreenshotFile(photo)
        // 常规图片先用小图跑标签。截图和扫描件一次性按文字识别的清晰度解码。
        val textFile = TagRules.likelyTextFile(photo) || TextRegion.isLong(photo.width, photo.height)
        val limit = if (textFile) OCR_EDGE else LABEL_EDGE
        var bitmap = decode(source, limit)
        try {
            val features = features(bitmap)
            currentCoroutineContext().ensureActive()
            // 有效小图仍记录完整文件摘要。模型不支持的像素尺寸不能反复进入失败队列。
            // 来源明确的截图靠 OCR 区分聊天、票据和文档，避免重复推理场景。
            val labels = if (screenshot || !bitmap.fitsModel()) emptyList() else labelLock.withLock {
                // ML Kit 的 Task 不能保证随协程取消，完成前必须持有原 Bitmap。
                withContext(NonCancellable) { labelClient.value.process(InputImage.fromBitmap(bitmap, 0)).await() }
            }
            val rawLabels = labels.joinToString("|") { "${it.text}:${(it.confidence * 100).toInt()}" }
            val scores = TagRules.parseLabels(rawLabels)
            currentCoroutineContext().ensureActive()
            var hints = 0
            if (TagRules.needsOcr(photo, scores, features.paperLike)) {
                val text = textBitmap(source, photo, bitmap, limit)
                if (text !== bitmap) bitmap.recycle()
                bitmap = text
                if (bitmap.fitsModel()) hints = textLock.withLock {
                    withContext(NonCancellable) {
                        // OCR 结果立刻转为布尔信号，正文不进数据库、不进日志。
                        val result = textClient.value.process(InputImage.fromBitmap(bitmap, 0)).await()
                        val conversation = bitmap.height > bitmap.width && ChatLayout.matches(bitmap.width, bitmap.height,
                            result.textBlocks.flatMap { block ->
                                block.lines.mapNotNull { line ->
                                    line.boundingBox?.let { ChatLayout.Line(it.left, it.top, it.right, it.bottom) }
                                }
                            })
                        TagRules.textHints(result.text, conversation)
                    }
                }
            }
            if (screenshot) hints = hints or SKIPPED_LABEL
            val tags = TagRules.classify(photo.name, photo.path, scores, hints)
            return photo.copy(
                sha256 = sha, dHash = features.hash, color = features.color, contrast = features.contrast,
                tags = tags.joinToString("|"), labels = rawLabels, textHints = hints, rulesVersion = TagRules.VERSION,
                analyzed = true, error = "", attempts = 0
            )
        } finally { if (!bitmap.isRecycled) bitmap.recycle() }
    }

    private data class Features(val hash: Long, val color: Int, val contrast: Double, val paperLike: Boolean)

    private fun features(bitmap: Bitmap): Features {
        val tiny = bitmap.scale(9, 8, true)
        try {
            val pixels = IntArray(72)
            tiny.getPixels(pixels, 0, 9, 0, 0, 9, 8)
            var red = 0
            var green = 0
            var blue = 0
            var light = 0
            var dark = 0
            val gray = IntArray(72) { i ->
                val r = Color.red(pixels[i])
                val g = Color.green(pixels[i])
                val b = Color.blue(pixels[i])
                red += r
                green += g
                blue += b
                val luma = (r * 299 + g * 587 + b * 114) / 1000
                if (maxOf(r, g, b) - minOf(r, g, b) < 38) {
                    if (luma >= 167) light++
                    if (luma <= 64) dark++
                }
                luma
            }
            val mean = gray.average()
            val contrast = sqrt(gray.sumOf { (it - mean) * (it - mean) } / gray.size)
            val color = Color.rgb(red / 72, green / 72, blue / 72)
            // 纸面和深色聊天界面都可能没有文件名提示，保守地让它们进入文字识别。
            return Features(PerceptualHash.dHash(gray), color, contrast, light >= 29 || dark >= 42)
        } finally { if (tiny !== bitmap) tiny.recycle() }
    }

    override fun close() {
        if (labelClient.isInitialized()) labelClient.value.close()
        if (textClient.isInitialized()) textClient.value.close()
    }

    private companion object {
        const val SKIPPED_LABEL = 16
        const val LABEL_EDGE = 512
        const val OCR_EDGE = 1080
    }
}

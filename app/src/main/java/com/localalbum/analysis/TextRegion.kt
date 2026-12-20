package com.localalbum.analysis

/**
 * 长截图只提取一个文字较密集的窗口供 OCR，dHash 和图像标签始终用全图。
 * 所有坐标按缩放后的图片计算。极长图片限制解码尺寸，避免为了识别一行字载入整张原图。
 */
internal object TextRegion {
    const val MIN_MODEL_EDGE = 32
    private const val WIDTH = 672
    private const val HEIGHT = 1344
    private const val MAX_HEIGHT = 16_384

    fun isLong(width: Int, height: Int) =
        width >= 192 && height > HEIGHT && height.toLong() >= width * 3L

    data class Crop(val width: Int, val height: Int, val top: Int) {
        val bottom get() = minOf(top + HEIGHT, height)
    }

    /** 沿水平方向统计明暗交替，滑窗只扫描一次。多个等价区域优先靠前的标题区。 */
    fun bestCrop(width: Int, height: Int, previewWidth: Int, previewHeight: Int, argb: IntArray): Crop? {
        if (!isLong(width, height) || previewWidth < 2 || previewHeight < 2) return null
        require(previewWidth.toLong() * previewHeight == argb.size.toLong())
        val targetWidth = minOf(WIDTH, width, (width * MAX_HEIGHT.toLong() / height).toInt())
        if (targetWidth < MIN_MODEL_EDGE) return null
        val targetHeight = (height.toLong() * targetWidth / width).toInt()
        val window = (HEIGHT * previewHeight.toLong() / targetHeight).toInt().coerceIn(1, previewHeight)
        val rows = IntArray(previewHeight)
        var sum = 0
        var max = -1
        var start = 0
        for (y in 0 until previewHeight) {
            var last = -1
            var changes = 0
            for (x in 0 until previewWidth) {
                val color = argb[y * previewWidth + x]
                val level = ((color shr 16 and 255) + 2 * (color shr 8 and 255) + (color and 255)) / 4
                if (last >= 0 && kotlin.math.abs(level - last) > 20) changes++
                last = level
            }
            // 单根分隔线和复杂图案不应压过整段文字。
            rows[y] = if (changes < 3) 0 else changes.coerceAtMost(24)
            sum += rows[y]
            if (y >= window) sum -= rows[y - window]
            if (y + 1 >= window && sum > max) {
                max = sum
                start = y + 1 - window
            }
        }
        val top = (start * targetHeight.toLong() / previewHeight).toInt()
        return Crop(targetWidth, targetHeight, top.coerceIn(0, targetHeight - HEIGHT))
    }
}

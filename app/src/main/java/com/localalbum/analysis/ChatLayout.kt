package com.localalbum.analysis

/**
 * 只使用 OCR 行框的位置。常见左右交替的聊天即使不含应用名或“发送”等文字也可识别。
 * 单侧通知、两列账单、密集正文和孤立按钮不算对话。识别结束后不保留任何行框。
 */
internal object ChatLayout {
    data class Line(val left: Int, val top: Int, val right: Int, val bottom: Int)

    fun matches(width: Int, height: Int, lines: List<Line>): Boolean {
        if (width < 128 || height < width || lines.size !in 4..160) return false
        var left = 0
        var right = 0
        var changes = 0
        var previous = 0
        var pairedRows = 0
        val candidates = lines.filter {
            it.top >= 0 && it.bottom <= height && it.bottom - it.top in 7..(width / 8) &&
                it.right - it.left in (width / 17)..(width * 61 / 100)
        }.sortedBy { it.top }
        var i = 0
        while (i < candidates.size) {
            val line = candidates[i++]
            // 价目与金额常因字号不同而上下错开。跳过全部重叠行，避免只统计每行较高的一侧。
            if (i < candidates.size && candidates[i].top < line.bottom) {
                var bottom = line.bottom
                while (i < candidates.size && candidates[i].top < bottom) {
                    bottom = maxOf(bottom, candidates[i++].bottom)
                }
                pairedRows++
                continue
            }
            val side = when {
                line.left <= width * 31 / 100 && line.right <= width * 69 / 100 -> -1
                line.right >= width * 69 / 100 && line.left >= width * 31 / 100 -> 1
                else -> continue
            }
            if (side < 0) left++ else right++
            if (previous != 0 && previous != side) changes++
            previous = side
        }
        return left >= 2 && right >= 2 && changes >= 2 && pairedRows * 2 < left + right
    }
}

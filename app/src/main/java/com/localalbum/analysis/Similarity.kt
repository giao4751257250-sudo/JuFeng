package com.localalbum.analysis

import com.localalbum.data.Photo
import kotlin.math.abs
import kotlin.math.max
import java.time.ZonedDateTime

object PerceptualHash {
    // 输入 9×8 灰度值；Long 的符号位同样参与 64 位汉明距离。
    fun dHash(gray: IntArray): Long {
        require(gray.size == 72)
        var value = 0L
        for (y in 0..7) for (x in 0..7) {
            if (gray[y * 9 + x] > gray[y * 9 + x + 1]) value = value or (1L shl (y * 8 + x))
        }
        return value
    }
    fun distance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)
}

data class DuplicateGroup(val keeper: Photo, val members: List<Photo>) {
    val key get() = keeper.uri
    val exact = members.all { it.sha256 == keeper.sha256 }
    val worstDistance = members.maxOf { PerceptualHash.distance(keeper.dHash, it.dHash) }
    val recoverableBytes = members.sumOf { if (it.uri == keeper.uri) 0L else it.size }
    fun oldAndHigh(cutoff: Long) = members.all { it.takenAt in 1..cutoff } && (exact || worstDistance <= 4)
    companion object {
        // 以手机本地日历计算整月，跨二月、大小月、夏令时都与筛选文字一致。
        fun cutoff(months: Int, now: ZonedDateTime = ZonedDateTime.now()): Long =
            now.minusMonths(months.toLong()).toInstant().toEpochMilli() - 1L
    }
}

// 将 64 位 dHash 交错拆成 4 组 16 位，避免连续的纯色行全部落在同一个桶。
// 总距离 ≤ 6 时，至少一组距离 ≤ 1。文字图距离 ≤ 3 时，至少一组完全相同。
// 因此查询 4 × 17 个桶（文字图仅 4 个），不会漏掉阈值内的代表图。
// 只有超过一定数量才启用分桶。小相册直接遍历，避免为几张图分配 1 MiB。
private class HammingIndex(private val capacity: Int) {
    private val offsets = if (capacity > 640) IntArray(4 * 65536) { -1 } else null
    private val next = if (offsets != null) IntArray(4 * capacity) else null
    private val visited = if (offsets != null) IntArray(capacity) else null
    private val hashes = LongArray(capacity)
    private val indexes = IntArray(capacity)
    private var size = 0
    private var round = 0

    // 收集低位起每四位的一个 bit。四次调用恰好覆盖全部 64 位。
    private fun key(value: Long, lane: Int): Int {
        var x = (value ushr lane) and 0x1111111111111111L
        x = (x or (x ushr 3)) and 0x0303030303030303L
        x = (x or (x ushr 6)) and 0x000F000F000F000FL
        x = (x or (x ushr 12)) and 0x000000FF000000FFL
        return (lane shl 16) or ((x or (x ushr 24)).toInt() and 0xffff)
    }

    fun add(hash: Long, index: Int) {
        val slot = size++
        hashes[slot] = hash
        indexes[slot] = index
        if (offsets != null) for (lane in 0..3) {
            val bucket = key(hash, lane)
            next!![slot * 4 + lane] = offsets[bucket]
            offsets[bucket] = slot
        }
    }

    fun nearest(hash: Long, radius: Int, accept: (Int, Int) -> Boolean): Int? {
        var best = -1
        var limit = radius
        if (offsets == null) {
            for (slot in 0 until size) {
                val d = PerceptualHash.distance(hash, hashes[slot])
                if (d <= limit && accept(indexes[slot], d)) {
                    best = indexes[slot]
                    if (d == 0) return best
                    limit = d - 1
                }
            }
        } else {
            val links = next!!
            val seen = visited!!
            round++
            for (lane in 0..3) {
                val base = key(hash, lane)
                // 第一轮先查完全相同的片段。已找到近邻时可进一步缩窄搜索范围。
                for (bit in -1..15) {
                    if (bit >= 0 && limit < 4) break
                    val bucket = if (bit < 0) base else base xor (1 shl bit)
                    var slot = offsets[bucket]
                    while (slot >= 0) {
                        if (seen[slot] != round) {
                            seen[slot] = round
                            val d = PerceptualHash.distance(hash, hashes[slot])
                            val i = indexes[slot]
                            if (d <= limit && (d < limit || best < 0 || i < best) && accept(i, d)) {
                                best = i
                                limit = d
                                if (best == 0 && d == 0) return best
                            }
                        }
                        slot = links[slot * 4 + lane]
                    }
                }
            }
        }
        return best.takeIf { it >= 0 }
    }
}

object Similarity {
    const val MAX_DISTANCE = 6
    fun visuallyClose(a: Photo, b: Photo, distance: Int = PerceptualHash.distance(a.dHash, b.dHash)): Boolean {
        if (!a.analyzed || !b.analyzed || minOf(a.width, a.height) < TextRegion.MIN_MODEL_EDGE ||
            minOf(b.width, b.height) < TextRegion.MIN_MODEL_EDGE) return false
        // 纯色、低对比度图片极易发生 dHash 碰撞，仅允许文件 SHA256 完全重复。
        if (a.contrast < 12 || b.contrast < 12) return false
        val ar = a.width.toDouble() / a.height
        val br = b.width.toDouble() / b.height
        if (abs(ar - br) / max(ar, br) > 0.035) return false
        val colorDelta = (0..2).sumOf { shift ->
            abs(((a.color shr (shift * 8)) and 255) - ((b.color shr (shift * 8)) and 255))
        }
        if (colorDelta > 70) return false
        // 票据/聊天等文字图片采用更严格阈值，全部结果仍需用户预览确认。
        return distance <= if (a.isTextImage || b.isTextImage) 3 else MAX_DISTANCE
    }

    fun groups(photos: List<Photo>, checkActive: () -> Unit = {}): List<DuplicateGroup> {
        val ordered = photos.filter { it.analyzed && it.sha256.isNotEmpty() }
            .sortedWith(compareByDescending<Photo> { it.width.toLong() * it.height }
                .thenByDescending { it.size }.thenByDescending { it.takenAt }.thenBy { it.uri })
        val representatives = ArrayList<Photo>()
        val members = ArrayList<MutableList<Photo>>()
        val exactIndex = HashMap<String, Int>()
        val visual = HammingIndex(ordered.size)
        for ((position, photo) in ordered.withIndex()) {
            if (position % 64 == 0) checkActive()
            val exact = exactIndex[photo.sha256]
            val match = exact ?: if (photo.contrast < 12) null else {
                visual.nearest(photo.dHash, if (photo.isTextImage) 3 else MAX_DISTANCE) { index, distance ->
                    visuallyClose(representatives[index], photo, distance)
                }
            }
            if (match != null) {
                members[match] += photo
                exactIndex[photo.sha256] = match
            } else {
                val index = representatives.size
                representatives += photo
                members.add(mutableListOf(photo))
                exactIndex[photo.sha256] = index
                if (photo.contrast >= 12) visual.add(photo.dHash, index)
            }
        }
        // 不使用传递闭包：每张视觉相似图必须直接满足代表图阈值。
        return members.withIndex().filter { it.value.size > 1 }
            .map { DuplicateGroup(representatives[it.index], it.value) }
            .sortedByDescending { it.recoverableBytes }
    }
}

object SelectionSafety {
    fun validate(selected: Set<String>, groups: List<DuplicateGroup>) {
        require(selected.isNotEmpty()) { "请先勾选照片" }
        val remaining = selected.toMutableSet()
        for (group in groups) {
            for (photo in group.members) remaining.remove(photo.uri)
            if (remaining.isEmpty()) break
        }
        require(remaining.isEmpty()) { "重复组已变化，请重新扫描并预览" }
        require(groups.none { group -> group.members.all { it.uri in selected } }) {
            "每个重复组至少保留一张照片，请取消勾选一张"
        }
    }
}

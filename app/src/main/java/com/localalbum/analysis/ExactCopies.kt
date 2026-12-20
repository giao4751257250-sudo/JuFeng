package com.localalbum.analysis

import com.localalbum.data.Photo

/** 一键清理只处理同一文件摘要的副本。混合组内每种内容各留一张，不向相似图借保留名额。 */
data class CopyPair(val keep: Photo, val remove: Photo)
data class ExactCopies(val pairs: List<CopyPair>, val total: Int) {
    val bytes = pairs.sumOf { it.remove.size }
    companion object {
        const val LIMIT = 100
        // 扫描时仅收集已提交的相同摘要。界面允许预览，暂停或结束后才启用选择和删除。
        fun preview(rows: List<Photo>): List<DuplicateGroup> {
            val first = HashMap<String, Photo>()
            val same = linkedMapOf<String, MutableList<Photo>>()
            for (row in rows) {
                if (!row.analyzed || row.sha256.length != 64) continue
                val other = first.putIfAbsent(row.sha256, row) ?: continue
                same.getOrPut(row.sha256) { mutableListOf(other) }.add(row)
            }
            return same.values.map { DuplicateGroup(it.first(), it) }
        }
        fun plan(groups: List<DuplicateGroup>): ExactCopies {
            val chosen = ArrayList<CopyPair>()
            var count = 0
            for (group in groups) {
                val keep = HashMap<String, Photo>()
                // 优先保留手动整理过的照片，其次按推荐顺序。不会自动删除带手动分类的照片。
                for (row in group.members) {
                    if (!row.analyzed || row.sha256.length != 64 || row.size <= 0L) continue
                    if (row.categoryOverride.isNotBlank()) keep[row.sha256] = row
                    else keep.putIfAbsent(row.sha256, row)
                }
                for (row in group.members) {
                    val retained = keep[row.sha256] ?: continue
                    if (!row.analyzed || row.uri == retained.uri || row.size != retained.size ||
                        row.categoryOverride.isNotBlank()) continue
                    if (count++ < LIMIT) chosen += CopyPair(retained, row)
                }
            }
            return ExactCopies(chosen, count)
        }
    }
}

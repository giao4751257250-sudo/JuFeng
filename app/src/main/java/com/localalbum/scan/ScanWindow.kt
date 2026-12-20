package com.localalbum.scan

import com.localalbum.data.Photo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 大相册仅在本轮识别时保留已提交的行，最多 240 条，不保存像素。
 * 新订阅者可随时从数据库重建。任务结束、失败或暂停即切回 Room 实时查询。
 */
class ScanWindow {
    private val committed = MutableStateFlow<List<Photo>>(emptyList())
    val updates = committed.asStateFlow()

    fun add(rows: List<Photo>) {
        committed.value = committed.value + rows
    }

    /** 识别不改变拍摄时间和 URI。已有用户校正的行以数据库为准。 */
    class Timeline(private val base: List<Photo>) {
        private val pending = buildMap {
            for ((index, row) in base.withIndex()) if (!row.analyzed && row.attempts < 3) put(row.uri, index)
        }
        fun merge(batch: List<Photo>): List<Photo> {
            var updated: MutableList<Photo>? = null
            for (row in batch) {
                val index = pending[row.uri] ?: continue
                if (base[index].generation != row.generation || base[index] == row) continue
                val output = updated ?: base.toMutableList().also { updated = it }
                output[index] = row
            }
            return updated ?: base
        }
    }
}

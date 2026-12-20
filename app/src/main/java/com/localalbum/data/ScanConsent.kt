package com.localalbum.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 系统可能在覆盖安装后沿用 旧版的照片权限和排队任务。首次启用 1.2 需要用户本人确认。
 * 只存访问级别，不存任何文件名。系统实际权限仍是上限，部分授权不能自动扩大到全库。
 */
class ScanConsent(context: Context) {
    private val settings by lazy { context.applicationContext.getSharedPreferences("scan_scope_v2", Context.MODE_PRIVATE) }
    private val lock = Mutex()
    suspend fun approvedLevel(): Int = withContext(Dispatchers.IO) { settings.getInt("level", NONE) }
    suspend fun approve(full: Boolean): Int = withContext(Dispatchers.IO) {
        lock.withLock {
            val value = if (full) FULL else SELECTED
            settings.edit(commit = true) { putInt("level", value) }
            value
        }
    }
    suspend fun limitTo(level: Int) = withContext(Dispatchers.IO) {
        lock.withLock {
            if (settings.getInt("level", NONE) > level) settings.edit(commit = true) { putInt("level", level) }
        }
    }
    companion object {
        const val NONE = 0
        const val SELECTED = 1
        const val FULL = 2
        fun permits(level: Int, full: Boolean) = level == FULL || level == SELECTED && !full
    }
}

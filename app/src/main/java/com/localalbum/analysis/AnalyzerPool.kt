package com.localalbum.analysis

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 连续扫描共用模型。最后一个任务结束后短暂保温，空闲时释放，绝不保留照片或 OCR 文本。 */
class AnalyzerPool(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private var current: PhotoAnalyzer? = null
    private var retire: Job? = null

    suspend fun <T> use(block: suspend (PhotoAnalyzer) -> T): T = mutex.withLock {
        retire?.cancel()
        val analyzer = current ?: PhotoAnalyzer(context).also { current = it }
        try {
            block(analyzer)
        } finally {
            analyzer.clearBuffer()
            retire = scope.launch {
                delay(45_000L)
                mutex.withLock {
                    ensureActive()
                    current?.close()
                    current = null
                }
            }
        }
    }
}

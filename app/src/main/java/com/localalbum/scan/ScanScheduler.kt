package com.localalbum.scan

import android.content.Context
import androidx.core.content.edit
import androidx.work.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class ScanScheduler(context: Context) {
    private val manager = WorkManager.getInstance(context)
    private val preferences by lazy { context.applicationContext.getSharedPreferences("scan", Context.MODE_PRIVATE) }
    @Volatile private var paused = false
    // 用户点下暂停后，退到后台、旋转、重启或充电都不能擅自恢复。磁盘访问仅在 IO 线程。
    suspend fun pausedByUser() = withContext(Dispatchers.IO) { preferences.getBoolean("paused", false) }
    suspend fun pauseByUser() = withContext(Dispatchers.IO) {
        paused = true
        preferences.edit(commit = true) { putBoolean("paused", true) }
        stop()
    }
    suspend fun resumeByUser() = withContext(Dispatchers.IO) {
        preferences.edit(commit = true) { putBoolean("paused", false) }
        start(retryErrors = true)
    }
    // 用户明确要求复查资料，恢复已暂停的扫描但不重试其他失败文件。
    suspend fun resumeRequested() = withContext(Dispatchers.IO) {
        preferences.edit(commit = true) { putBoolean("paused", false) }
        paused = false
        changed()
    }
    fun periodic() {
        val work = PeriodicWorkRequestBuilder<IncrementalTrigger>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiresBatteryNotLow(true).build()).build()
        manager.enqueueUniquePeriodicWork("album-periodic", ExistingPeriodicWorkPolicy.KEEP, work)
    }
    private fun request(retryErrors: Boolean = false, chargingOnly: Boolean = false): OneTimeWorkRequest {
        val builder = OneTimeWorkRequestBuilder<ScanWorker>()
            .addTag(if (chargingOnly) "album-charging" else "album-manual")
            .setInputData(workDataOf("retryErrors" to retryErrors, "chargingOnly" to chargingOnly))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
        if (chargingOnly) builder.setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiresBatteryNotLow(true).build())
        return builder.build()
    }
    fun start(retryErrors: Boolean = false, chargingOnly: Boolean = false) {
        if (retryErrors) paused = false
        if (paused) return
        val work = request(retryErrors, chargingOnly)
        manager.enqueueUniqueWork("album-scan", ExistingWorkPolicy.KEEP, work)
    }
    fun continueScan(chargingOnly: Boolean = false) {
        if (paused) return
        manager.enqueueUniqueWork("album-scan", ExistingWorkPolicy.APPEND_OR_REPLACE,
            request(chargingOnly = chargingOnly))
    }
    suspend fun stop() = withContext(Dispatchers.IO) { manager.cancelUniqueWork("album-scan").result.get(); Unit }
    suspend fun pause() { paused = true; stop() }
    fun changed() {
        if (paused) return
        // 当前任务即将结束时也保留一次目录同步，不能用 KEEP 丢掉新增照片的通知。
        manager.enqueueUniqueWork("album-scan", ExistingWorkPolicy.APPEND_OR_REPLACE, request())
    }
    fun observe() = manager.getWorkInfosForUniqueWorkFlow("album-scan")
    suspend fun foreground() = withContext(Dispatchers.IO) {
        if (pausedByUser()) { paused = true; return@withContext }
        paused = false
        // 打开应用后手动扫描优先，不能被等待充电的后台链挡住。
        val work = manager.getWorkInfosForUniqueWork("album-scan").get()
        if (work.any { !it.state.isFinished && "album-charging" in it.tags }) stop()
        start()
    }
}

class IncrementalTrigger(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as com.localalbum.AlbumApp
        if (app.media.fullAccess() && app.mayIndex() && !app.scheduler.pausedByUser()) {
            app.scheduler.start(chargingOnly = true)
        }
        return Result.success()
    }
}

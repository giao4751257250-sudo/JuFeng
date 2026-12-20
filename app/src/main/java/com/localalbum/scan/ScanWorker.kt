package com.localalbum.scan

import android.content.Context
import android.os.SystemClock
import androidx.room.withTransaction
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.localalbum.AlbumApp
import com.localalbum.analysis.PhotoAnalyzer
import com.localalbum.analysis.TagRules
import com.localalbum.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

class ScanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val app = context.applicationContext as AlbumApp
    private val dao get() = app.database.dao()
    private val chargingOnly get() = inputData.getBoolean("chargingOnly", false)
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (app.scheduler.pausedByUser()) return@withContext Result.success()
        if (!app.mayIndex() || chargingOnly && !app.media.fullAccess()) {
            dao.status(ScanStatus(phase = "需要照片读取权限"))
            return@withContext Result.success()
        }
        try {
            app.operationMutex.withLock {
                if (!app.mayIndex()) return@withLock
                val started = SystemClock.elapsedRealtime()
                app.safeActions.reconcile()
                if (inputData.getBoolean("retryErrors", false)) dao.retryErrors()
                val newPhotos = syncDirectory()
                val totals = dao.totals()
                if (totals.remaining > 0) {
                    val rows = if (newPhotos.size >= LIMIT) newPhotos.take(LIMIT) else {
                        // 新图优先；已完成的内容不会被重复解码。接续任务从数据库取一小批。
                        val seen = newPhotos.mapTo(HashSet()) { it.uri }
                        newPhotos + dao.pending(LIMIT).filter { it.uri !in seen }.take(LIMIT - newPhotos.size)
                    }
                    if (totals.total >= 192 && rows.size > BATCH) app.scanWindow.value = ScanWindow()
                    try { analyze(rows, totals, started) }
                    finally { app.scanWindow.value = null }
                }
                val final = if (totals.remaining > 0) dao.totals() else totals
                val more = final.remaining > 0
                dao.status(ScanStatus(phase = when {
                    more -> "正在继续识别"
                    final.errors > 0 -> "扫描完成，部分图片失败"
                    else -> "扫描完成"
                }, processed = final.total - final.remaining, total = final.total, errors = final.errors, running = more))
                ensureActive()
                if (more) app.scheduler.continueScan(chargingOnly)
            }
            Result.success()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: SecurityException) {
            dao.status(ScanStatus(phase = "照片权限已变更，请重新授权"))
            Result.success()
        } catch (_: Exception) {
            dao.status(ScanStatus(phase = "扫描暂时失败，请重试"))
            if (runAttemptCount < 2) Result.retry() else Result.failure()
        }
    }

    private suspend fun revise(rows: List<Photo>): List<Photo> {
        val result = ArrayList<Photo>(rows.size)
        for (part in rows.chunked(250)) {
            val previous = dao.corrected(part.map { it.uri }).associateBy { it.uri }
            val changes = if (previous.isEmpty()) part else part.map { it.pendingRevision(previous[it.uri]) }
            dao.putPhotos(changes)
            result += changes
        }
        return result
    }

    private suspend fun syncDirectory(): List<Photo> {
        val before = app.media.checkpoint()
        val previous = dao.checkpoint()
        if (before?.full == true && before == previous) return emptyList()
        dao.status(ScanStatus(phase = "正在读取相册", running = true))
        if (before != null && before.canCompare(previous) && dao.size() >= 192) {
            val delta = app.media.delta(dao.generations(), before.volumes.split('|').toSet())
            if (delta != null && before == app.media.checkpoint()) {
                val revised = app.database.withTransaction {
                    val updates = revise(delta.changed)
                    delta.removed.chunked(250).forEach { dao.removePhotos(it) }
                    dao.saveCheckpoint(before)
                    updates
                }
                return revised.sortedByDescending { it.takenAt }
            }
        }
        val current = app.media.snapshot()
        val after = app.media.checkpoint()
        val old = dao.stamps().associateByTo(HashMap()) { it.uri }
        val inserted = ArrayList<Photo>()
        val revisions = ArrayList<Photo>()
        val refresh = ArrayList<Photo>()
        val reset = before != null && previous != null && (before.volumes != previous.volumes ||
            before.versions != previous.versions || before.full && previous.full && before.rules == previous.rules &&
            !before.canCompare(previous))
        for (row in current) {
            val saved = old.remove(row.uri)
            when {
                saved == null || reset -> inserted.add(row)
                !saved.sameFile(row) -> revisions.add(row)
                saved.takenAt != row.takenAt || saved.analyzed && saved.rulesVersion != TagRules.VERSION -> refresh.add(row)
            }
        }
        // 存储卷版本或授权变化时不复用检查点。目录收敛前，下轮仍然会核对外部变更。
        app.database.withTransaction {
            if (inserted.isNotEmpty()) inserted.chunked(250).forEach { dao.putPhotos(it) }
            if (revisions.isNotEmpty()) inserted += revise(revisions)
            refresh.chunked(250).forEach { rows ->
                val fresh = rows.associateBy { it.uri }
                val changed = dao.byUris(fresh.keys.toList()).map {
                    val photo = it.copy(takenAt = fresh.getValue(it.uri).takenAt)
                    if (photo.rulesVersion != TagRules.VERSION) TagRules.refresh(photo) else photo
                }
                dao.putPhotos(changed)
            }
            old.keys.chunked(250).forEach { dao.removePhotos(it) }
            if (after != null && before == after) dao.saveCheckpoint(after) else dao.clearCheckpoint()
        }
        // 首次导入数万张照片只需取本轮的前 240 张，无需再对整库排序。
        return if (inserted.size > LIMIT) dao.pending(LIMIT) else inserted.sortedByDescending { it.takenAt }
    }
    private data class Input(val photo: Photo, val source: PhotoAnalyzer.Source?) {
        val digest get() = source?.digest
    }

    private suspend fun analyze(rows: List<Photo>, totals: ScanTotals, started: Long) {
        val power = app.getSystemService(android.os.PowerManager::class.java)
        val memory = app.getSystemService(android.app.ActivityManager::class.java)
        val recent = HashMap<String, Photo>()
        val rechecked = HashMap<String, Photo>()
        var done = totals.total - totals.remaining
        var failed = totals.errors
        fun status() = ScanStatus(phase = "正在离线识别", processed = done, total = totals.total,
            errors = failed, running = true)
        dao.status(status())

        app.analyzers.use { analyzer ->
            // 同时至多有一批在处理、一批在预读。按原图压缩大小限制内存，不在硬盘另存副本。
            val budget = if (memory.isLowRamDevice) 0 else minOf(6 * 1024 * 1024,
                (Runtime.getRuntime().maxMemory() / 48).toInt())
            flow {
                var next = 0
                while (next < rows.size && SystemClock.elapsedRealtime() - started < 240_000L) {
                    val limit = minOf(rows.size, next + if (next == 0) 2 else BATCH)
                    val batch = ArrayList<Input>(limit - next)
                    var available = budget
                    while (next < limit) {
                        currentCoroutineContext().ensureActive()
                        val row = rows[next++]
                        val source = try { analyzer.readForScan(row, available) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { null }
                        available -= source?.encoded?.size ?: 0
                        batch.add(Input(row, source))
                    }
                    emit(batch)
                }
            }.flowOn(Dispatchers.IO).buffer(0).collect { inputs ->
                currentCoroutineContext().ensureActive()
                val missing = inputs.mapNotNull { it.digest }.distinct().filterNot { it in recent }
                if (missing.isNotEmpty()) {
                    dao.byDigests(missing, TagRules.VERSION).forEach { recent[it.sha256] = it }
                }
                val width = if (chargingOnly || memory.isLowRamDevice || power.isPowerSaveMode ||
                    power.currentThermalStatus >= android.os.PowerManager.THERMAL_STATUS_MODERATE) 1 else 2
                // 同一摘要共用一条串行任务。另一槽完成就接下一张，避免一张慢 OCR 拦住整批。
                // 任务只读 recent，每个任务写入不同的结果位置，整批汇合后才更新缓存。
                val output = arrayOfNulls<Photo>(inputs.size)
                val permits = Semaphore(width)
                val work = inputs.indices.groupBy { inputs[it].digest }
                try {
                    coroutineScope {
                        for ((sha, indexes) in work) launch {
                            permits.withPermit {
                                var cached = recent[sha]
                                for (i in indexes) {
                                    val input = inputs[i]
                                    val forced = input.photo.rulesVersion == -1
                                    val row = process(analyzer, input, if (forced) rechecked[sha] else cached)
                                    if (row.analyzed) cached = row
                                    output[i] = row
                                }
                            }
                        }
                    }
                } finally {
                    inputs.forEach { it.source?.encoded?.fill(0) }
                }
                val finished = output.map { checkNotNull(it) }
                for ((i, row) in finished.withIndex()) if (row.analyzed) {
                    recent[row.sha256] = row
                    if (inputs[i].photo.rulesVersion == -1) rechecked[row.sha256] = row
                }
                val valid = app.media.unchangedUris(finished)
                val changed = finished.mapIndexed { index, row ->
                    if (row.uri in valid) row else {
                        recent.remove(row.sha256)
                        rechecked.remove(row.sha256)
                        val original = inputs[index].photo
                        original.copy(attempts = original.attempts + 1, error = "图片在扫描中发生变化")
                    }
                }
                failed += changed.count { !it.analyzed && it.attempts >= 3 }
                done += changed.count { it.analyzed || it.attempts >= 3 }
                app.database.withTransaction {
                    if (valid.size != finished.size) dao.clearCheckpoint()
                    dao.putPhotos(changed)
                    dao.status(status())
                }
                app.scanWindow.value?.add(changed)
            }
        }
    }

    private suspend fun process(analyzer: PhotoAnalyzer, input: Input, cached: Photo?): Photo {
        val (photo, source) = input
        return try {
            val sha = checkNotNull(source).digest
            val verified = photo.verifiedRevision(sha)
            cached?.let { analyzer.reuse(verified, sha, it) } ?: analyzer.recognize(verified, sha, source.encoded)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { photo.copy(attempts = photo.attempts + 1, error = "图片无法读取或识别") }
    }

    private companion object {
        const val LIMIT = 240
        const val BATCH = 12
    }
}

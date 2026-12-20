package com.localalbum.safety

import android.app.PendingIntent
import android.content.ContentValues
import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore
import androidx.room.withTransaction
import androidx.core.net.toUri
import com.localalbum.AlbumApp
import com.localalbum.analysis.PhotoAnalyzer
import com.localalbum.analysis.SelectionSafety
import com.localalbum.analysis.ExactCopies
import com.localalbum.data.Photo
import com.localalbum.analysis.Similarity
import com.localalbum.data.Quarantined
import com.localalbum.data.QUARANTINE_PATH
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

enum class ActionKind { QUARANTINE, RESTORE, DELETE }
/** 记住用户实际勾选的版本。URI 不变但内容已更换时，不能沿用先前的勾选。 */
data class ActionRequest(val kind: ActionKind, val uris: List<String>, val versions: List<String>,
    val keepers: List<String> = emptyList()) {
    init {
        require(uris.size in 1..100 && uris.size == versions.size && uris.distinct().size == uris.size)
        require(versions.all { it.isNotBlank() })
        if (keepers.isNotEmpty()) {
            require(kind == ActionKind.DELETE && keepers.size == uris.size)
            require(keepers.none { it.isBlank() || it in uris })
            require(versions.all { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } })
        }
    }
    // 将每个副本绑定到确认页展示的同一张保留图。旧索引中任意一条缺失时整批中止。
    fun verifyCopies(lookup: Map<String, Photo>) {
        require(exactOnly)
        for (i in uris.indices) {
            val target = lookup[uris[i]]
            val keeper = lookup[keepers[i]]
            require(target != null && keeper != null && target.analyzed && keeper.analyzed &&
                target.uri == uris[i] && keeper.uri == keepers[i] && target.categoryOverride.isBlank() &&
                keeper.sha256 == versions[i] && target.sha256 == versions[i] &&
                target.size > 0L && keeper.size == target.size) { "重复照片或保留图已变化，请重新核对" }
        }
    }
    companion object {
        fun forCopies(plan: ExactCopies) = ActionRequest(ActionKind.DELETE, plan.pairs.map { it.remove.uri },
            plan.pairs.map { it.remove.sha256 }, plan.pairs.map { it.keep.uri })
    }
    val exactOnly get() = keepers.isNotEmpty()
    val isolated get() = versions.all { it.startsWith("isolated:") }
}
data class ActionResult(val succeeded: Int, val failed: Int, val reason: String = "")

class SafeActions(private val app: AlbumApp) {
    private val resolver get() = app.contentResolver
    private val dao get() = app.database.dao()

    private suspend fun checkGroup(request: ActionRequest, analyzer: PhotoAnalyzer) {
        if (request.exactOnly) {
            val ids = (request.uris + request.keepers).distinct()
            val rows = dao.byUris(ids)
            request.verifyCopies(rows.associateBy { it.uri })
            require(dao.isolatedRows(ids).isEmpty() && app.media.unchangedUris(rows) == ids.toSet()) {
                "保留图或副本位置已变化，请重新扫描"
            }
            for (row in rows) require(analyzer.fingerprint(row) == row.sha256) {
                "保留图或副本内容已改变，已取消本批删除"
            }
            // 大批次读原图用时较长，交给系统前再核对整批的媒体修订号与权限。
            require(app.mayIndex() && app.media.unchangedUris(rows) == ids.toSet()) {
                "照片或权限在核对期间发生变化"
            }
            return
        }
        val photos = dao.allPhotos()
        val selected = request.uris.toSet()
        val groups = Similarity.groups(photos)
        SelectionSafety.validate(selected, groups)
        val targets = photos.filter { it.uri in selected }
        val versions = request.uris.zip(request.versions).toMap()
        require(targets.all { it.sha256 == versions[it.uri] } && app.media.unchangedUris(targets) == selected) {
            "所选照片已变化，请重新扫描并预览"
        }
        // 操作前复核文件内容，即使系统还没刷新大小或修改日期也不能只相信旧索引。
        for (item in targets) require(analyzer.fingerprint(item) == item.sha256) { "照片内容已改变，请重新扫描" }
        for (group in groups) {
            if (group.members.none { it.uri in selected }) continue
            require(group.members.any {
                it.uri !in selected && app.media.unchanged(it) && analyzer.fingerprint(it) == it.sha256
            }) { "组内保留图已变化，请重新扫描" }
        }
    }

    private suspend fun checkIsolation(row: Quarantined, version: String, analyzer: PhotoAnalyzer, deleting: Boolean) {
        val current = app.media.location(row.uri)
        require(version == row.selectionKey && row.state == "MOVED" && row.destinationPath.startsWith(QUARANTINE_PATH) &&
            current?.path == row.destinationPath && current.name == row.name) { "隔离照片位置或名称已变更，请重新核对" }
        require(!deleting || row.sha256.isNotEmpty()) { "旧版隔离记录缺少文件摘要，请先恢复并重新扫描" }
        if (row.sha256.isNotEmpty()) require(analyzer.fingerprint(row.uri) == row.sha256) {
            "隔离照片内容已改变，本次操作已停止"
        }
    }

    suspend fun prepare(request: ActionRequest): PendingIntent = withContext(Dispatchers.IO) {
        app.scheduler.stop()
        app.operationMutex.withLock {
            require(app.mayIndex()) { "照片访问范围已变化，请重新核对" }
            val quarantine = dao.isolatedRows(request.uris).associateBy { it.uri }
            if (request.kind == ActionKind.RESTORE) requireRestoreAccess()
            app.analyzers.use { analyzer ->
                if (request.isolated) {
                    require(request.kind != ActionKind.QUARANTINE)
                    for ((i, uri) in request.uris.withIndex()) {
                        val row = requireNotNull(quarantine[uri]) { "隔离记录已变更，请刷新" }
                        checkIsolation(row, request.versions[i], analyzer, request.kind == ActionKind.DELETE)
                    }
                } else {
                    require(request.kind != ActionKind.RESTORE && request.uris.none { it in quarantine }) {
                        "隔离记录已变更，请刷新"
                    }
                    checkGroup(request, analyzer)
                }
            }
            val uris = request.uris.map(Uri::parse)
            if (request.kind == ActionKind.DELETE) MediaStore.createDeleteRequest(resolver, uris)
            else MediaStore.createWriteRequest(resolver, uris)
        }
    }

    // 只能在系统授权回调 RESULT_OK 后调用，禁止在 prepare 中修改图片。
    suspend fun afterConsent(request: ActionRequest): ActionResult = withContext(Dispatchers.IO) {
        app.scheduler.stop()
        app.operationMutex.withLock {
            var success = 0
            var failure = 0
            var reason = ""
            if (request.kind != ActionKind.DELETE && !app.mayIndex()) {
                return@withLock ActionResult(0, request.uris.size, "照片访问范围已变化，请重新核对")
            }
            // 等待系统确认时相册也可能被修改。移动前复核整批的保留图和选中项。
            if (request.kind == ActionKind.QUARANTINE) {
                try { app.analyzers.use { checkGroup(request, it) } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    return@withLock ActionResult(0, request.uris.size, "确认期间照片已变化，请重新扫描并预览")
                }
            }
            for ((i, uri) in request.uris.withIndex()) {
                try {
                    when (request.kind) {
                        ActionKind.QUARANTINE -> moveToQuarantine(uri, request.versions[i])
                        ActionKind.RESTORE -> restore(uri, request.versions[i])
                        ActionKind.DELETE -> {
                            // createDeleteRequest 已由系统删除；逐项检查，不凭回调直接清空索引。
                            require(app.media.hasAccess()) { "照片权限已变化，稍后核对删除结果" }
                            if (app.media.path(uri) != null) error("系统没有删除该图片")
                            dao.removePhotos(listOf(uri)); dao.removeQuarantine(uri)
                        }
                    }
                    success++
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    failure++
                    if (reason.isEmpty()) reason = when (e) {
                        is SecurityException -> "照片修改权限不足，请重新确认系统授权"
                        is IllegalArgumentException, is IllegalStateException -> e.message?.takeIf { it != "Failed requirement." }
                            ?: "操作未完成，请增量扫描后重试"
                        else -> "操作未完成，请增量扫描后重试"
                    }
                }
            }
            ActionResult(success, failure, reason)
        }
    }

    private suspend fun moveToQuarantine(uri: String, version: String) {
        val photo = dao.byUri(uri) ?: error("索引已变化")
        require(photo.sha256 == version && version.isNotEmpty()) { "照片内容已变更" }
        val original = app.media.path(uri) ?: error("图片已不存在")
        require(!original.startsWith(QUARANTINE_PATH))
        require(app.media.unchanged(photo)) { "图片在确认期间发生变化，停止移动" }
        // 独立子目录防止同名覆盖；不重命名文件、不重新编码图片。
        val destination = QUARANTINE_PATH + UUID.randomUUID().toString() + "/"
        val record = Quarantined(uri, photo.name, original, destination, System.currentTimeMillis(), sha256 = version)
        dao.putQuarantine(record)
        val values = ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, destination) }
        try {
            require(resolver.update(uri.toUri(), values, null, null) == 1) { "系统未完成文件移动，请重试" }
            require(app.media.path(uri) == destination) { "移动路径无法确认，已保留恢复记录" }
            dao.putQuarantine(record.copy(state = "MOVED"))
            dao.removePhotos(listOf(uri))
        } catch (e: Exception) {
            // 只在能证明仍在原目录时撤销记录，移动后崩溃也不会丢失恢复路径。
            if (app.media.path(uri) == original) dao.removeQuarantine(uri)
            throw e
        }
    }

    private suspend fun restore(uri: String, version: String) {
        // 部分照片授权可能隐藏原目录的同名文件；无法完整排查时保持隔离原状。
        // 系统确认前后都检查，防止确认期间照片访问范围被更改。
        requireRestoreAccess()
        val row = dao.isolated(uri) ?: error("没有恢复记录")
        require(row.selectionKey == version) { "隔离记录已变化" }
        val currentPath = app.media.path(uri) ?: error("图片已不存在")
        if (currentPath != row.originalPath) {
            app.analyzers.use { checkIsolation(row, version, it, deleting = false) }
            // 原目录已有同名文件时停止该项恢复，避免厂商实现覆盖已有文件。
            val item = uri.toUri()
            val collision = resolver.query(ContentUris.removeId(item), arrayOf("_id"),
                "relative_path = ? COLLATE NOCASE AND _display_name = ? COLLATE NOCASE AND _id != ?",
                arrayOf(row.originalPath, row.name, ContentUris.parseId(item).toString()), null)?.use { it.moveToFirst() }
            require(collision == false) { "原目录存在同名文件，未恢复；请先在系统相册处理同名文件" }
            val values = ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, row.originalPath) }
            require(resolver.update(item, values, null, null) == 1) { "系统未完成恢复，请重试" }
            require(app.media.path(uri) == row.originalPath) { "恢复路径无法确认，已保留隔离记录" }
        }
        dao.removeQuarantine(uri)
        // 已恢复照片的 URI 可能不变，显式要求下次扫描核对目录。
        dao.clearCheckpoint()
    }

    private fun requireRestoreAccess() {
        require(app.media.fullAccess()) { "恢复需完整照片访问权限以检查同名文件，请先调整照片访问范围；图片保持隔离" }
    }

    // 处理移动前/移动后进程退出；查询失败或权限不足时保留记录，绝不删除文件。
    suspend fun reconcile() {
        val records = dao.quarantine()
        if (records.isEmpty()) return
        val locations = try { app.media.locations(records.map { it.uri }) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { return } // 查询中断时保留所有恢复记录。
        val removed = ArrayList<String>()
        app.database.withTransaction {
            for (row in records) {
                val current = locations[row.uri] ?: continue
                if (current.name != row.name) continue
                if (current.path == row.destinationPath) {
                    if (row.state != "MOVED") dao.putQuarantine(row.copy(state = "MOVED"))
                    removed += row.uri
                } else if (current.path == row.originalPath) dao.removeQuarantine(row.uri)
            }
            removed.chunked(250).forEach { dao.removePhotos(it) }
        }
    }
}

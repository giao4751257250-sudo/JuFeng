package com.localalbum.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.net.toUri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.localalbum.analysis.TagRules
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException

const val QUARANTINE_PATH = "Pictures/LocalAlbumQuarantine/"

open class MediaReader(private val context: Context) {
    // 完整访问且所有存储卷均未变化，才可跳过目录读取。部分授权更改不一定改变 generation。
    fun checkpoint(): MediaCheckpoint? = try {
        val volumes = MediaStore.getExternalVolumeNames(context).sorted()
        val versions = volumes.map { MediaStore.getVersion(context, it) }
        val generations = volumes.map { MediaStore.getGeneration(context, it) }
        if (volumes.isEmpty() || versions.any { it.isNullOrBlank() } || generations.any { it <= 0L }) null
        else MediaCheckpoint(volumes = volumes.joinToString("|"), versions = versions.joinToString("|"),
            generations = generations.joinToString("|"), full = fullAccess(), rules = TagRules.VERSION)
    } catch (_: RuntimeException) { null } // 厂商不支持或存储卷正在卸载，退回目录核验。

    fun fullAccess() = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
    open fun hasAccess() = fullAccess() || (Build.VERSION.SDK_INT >= 34 &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED)

    // 仅查询元数据；已索引且未变化的图片不会重新解码、哈希或推理。
    // 使用每个具体 volume 的 URI，避免外置卡和主存储同 ID 冲突。
    open suspend fun snapshot(includeQuarantine: Boolean = false): List<Photo> = readDirectory(includeQuarantine)

    protected suspend fun readDirectory(includeQuarantine: Boolean, extra: String? = null,
        arguments: Array<String>? = null, volumes: Set<String> = MediaStore.getExternalVolumeNames(context)): List<Photo> {
        val result = ArrayList<Photo>()
        val selection = "is_pending = 0 AND is_trashed = 0" + if (extra == null) "" else " AND ($extra)"
        for (volume in volumes) {
            currentCoroutineContext().ensureActive()
            val base = MediaStore.Images.Media.getContentUri(volume)
            val columns = arrayOf("_id", "_display_name", "relative_path", "datetaken", "date_added",
                "date_modified", "generation_modified", "_size", "width", "height")
            context.contentResolver.query(base, columns, selection, arguments, null)?.use { c ->
                while (c.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    val path = c.getString(2).orEmpty()
                    if (!includeQuarantine && path.startsWith(QUARANTINE_PATH, ignoreCase = true)) continue
                    result += Photo(
                        uri = ContentUris.withAppendedId(base, c.getLong(0)).toString(),
                        name = c.getString(1).orEmpty(), path = path,
                        takenAt = c.getLong(3).takeIf { it > 0 } ?: c.getLong(4) * 1000,
                        modified = c.getLong(5), generation = c.getLong(6), size = c.getLong(7),
                        width = c.getInt(8), height = c.getInt(9)
                    )
                }
            } ?: error("无法读取相册元数据，请重新授予照片权限")
        }
        return result
    }

    /**
     * 大相册发生变动时只遍历 ID 与修订号。不能只取新增行，否则会漏掉从系统相册删除、
     * 放进回收站或移动到隔离区的照片。文件名、目录和尺寸仅对发生变化的行重新读取。
     * 仅在完整授权、存储卷及版本稳定时调用。厂商拒绝投影/筛选时退回全目录元数据核验。
     */
    suspend fun delta(previous: List<PhotoRevision>, volumes: Set<String>): DirectoryDelta? {
        if (!fullAccess() || previous.any { it.generation <= 0 }) return null
        val remaining = previous.associateTo(HashMap(previous.size)) { it.uri to it.generation }
        val changed = arrayListOf<Photo>()
        val job = currentCoroutineContext()
        return try {
            for (volume in volumes) {
                job.ensureActive()
                val base = MediaStore.Images.Media.getContentUri(volume)
                val where = "is_pending = 0 AND is_trashed = 0 AND (relative_path IS NULL OR relative_path NOT LIKE ?)"
                val ids = arrayListOf<String>()
                val cursor = context.contentResolver.query(base, arrayOf("_id", "generation_modified"),
                    where, arrayOf("$QUARANTINE_PATH%"), null) ?: return null
                val prefix = "$base/"
                cursor.use { c ->
                    while (c.moveToNext()) {
                        job.ensureActive()
                        val id = c.getLong(0)
                        val generation = c.getLong(1)
                        if (generation <= 0) return null
                        if (remaining.remove(prefix + id) != generation) {
                            ids.add(id.toString())
                            // 首次导入一大批文件时直接读整张目录，避免几百次跨进程查询。
                            if (ids.size > maxOf(256, previous.size / 3)) return null
                        }
                    }
                }
                for (part in ids.chunked(250)) {
                    val selection = "_id IN (" + part.joinToString(",") { "?" } + ")"
                    val rows = readDirectory(false, selection, part.toTypedArray(), setOf(volume))
                    if (rows.size != part.size) return null
                    changed.addAll(rows)
                }
            }
            DirectoryDelta(changed, remaining.keys.toList())
        } catch (e: CancellationException) { throw e }
        catch (e: SecurityException) { throw e }
        catch (_: RuntimeException) { null }
    }

    // 删除后的单条 URI 在部分 MediaProvider 上会抛 SecurityException。
    // 改用集合 + ID 查询：不存在的行返回空结果，同时仍遵守照片访问范围。
    data class Location(val path: String, val name: String)
    /** 同一存储卷批量核对隔离记录。看不到的文件不返回，不据此推断文件已删除。 */
    fun locations(uris: List<String>): Map<String, Location> = buildMap {
        for ((base, group) in uris.groupBy { ContentUris.removeId(it.toUri()) }) {
            for (part in group.chunked(200)) {
                val byId = part.associateBy { ContentUris.parseId(it.toUri()) }
                val args = byId.keys.map { it.toString() }.toTypedArray()
                val where = "is_pending = 0 AND is_trashed = 0 AND _id IN (" + args.joinToString(",") { "?" } + ")"
                val columns = arrayOf("_id", "relative_path", "_display_name")
                context.contentResolver.query(base, columns, where, args, null)?.use { c ->
                    while (c.moveToNext()) {
                        val uri = byId[c.getLong(0)] ?: continue
                        put(uri, Location(c.getString(1).orEmpty(), c.getString(2).orEmpty()))
                    }
                } ?: error("无法核对隔离文件")
            }
        }
    }

    fun location(uri: String): Location? {
        val item = uri.toUri()
        val cursor = context.contentResolver.query(ContentUris.removeId(item), arrayOf("relative_path", "_display_name"),
            "_id = ?", arrayOf(ContentUris.parseId(item).toString()), null) ?: error("无法核对文件位置")
        return cursor.use { if (it.moveToFirst()) Location(it.getString(0).orEmpty(), it.getString(1).orEmpty()) else null }
    }
    fun path(uri: String): String? = location(uri)?.path

    fun unchanged(photo: Photo): Boolean = photo.uri in unchangedUris(listOf(photo))

    /** 一次 IPC 核验同存储卷的一小批图片，逐项比对；无权访问或已被移走的行不算通过。 */
    fun unchangedUris(photos: List<Photo>): Set<String> = buildSet {
        for ((base, items) in photos.groupBy { ContentUris.removeId(it.uri.toUri()) }) {
            val byId = items.associateBy { ContentUris.parseId(it.uri.toUri()) }
            val args = byId.keys.map { it.toString() }.toTypedArray()
            val columns = arrayOf("_id", "date_modified", "generation_modified", "_size", "width", "height",
                "relative_path", "_display_name")
            val where = "is_pending = 0 AND is_trashed = 0 AND _id IN (" + args.joinToString(",") { "?" } + ")"
            context.contentResolver.query(base, columns, where, args, null)?.use { c ->
                while (c.moveToNext()) {
                    val p = byId[c.getLong(0)] ?: continue
                    if (p.modified == c.getLong(1) && p.generation == c.getLong(2) && p.size == c.getLong(3) &&
                        p.width == c.getInt(4) && p.height == c.getInt(5) && p.path == c.getString(6).orEmpty() &&
                        p.name == c.getString(7).orEmpty() && !p.path.startsWith(QUARANTINE_PATH, true)) add(p.uri)
                }
            } ?: error("无法核对相册变化")
        }
    }
}

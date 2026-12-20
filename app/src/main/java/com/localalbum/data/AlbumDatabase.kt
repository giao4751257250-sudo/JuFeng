package com.localalbum.data

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "photos", indices = [Index("sha256")])
data class Photo(
    @PrimaryKey val uri: String,
    val name: String,
    val path: String,
    val takenAt: Long,
    val modified: Long,
    val generation: Long,
    val size: Long,
    val width: Int,
    val height: Int,
    val sha256: String = "",
    val dHash: Long = 0,
    val color: Int = 0,
    val contrast: Double = 0.0,
    val tags: String = "",
    val labels: String = "",
    val analyzed: Boolean = false,
    val attempts: Int = 0,
    val error: String = "",
    // 版本 1 的照片保留哈希和原有识别结果，升级后只用已有标签重算类别。
    @ColumnInfo(defaultValue = "0") val rulesVersion: Int = 0,
    @ColumnInfo(defaultValue = "0") val textHints: Int = 0,
    @ColumnInfo(defaultValue = "''") val categoryOverride: String = ""
) {
    val tagList: List<String> get() = tags.split('|').filter { it.isNotBlank() }
    // 纠正分类不能放宽对截图和文字图片的相似度保护。
    val isTextImage: Boolean get() = tags.contains("截图") || tags.contains("票据") ||
        tags.contains("聊天记录") || tags.contains("文档") || categoryOverride in textCategories
    val recheckable: Boolean get() = analyzed && categoryOverride.isBlank() &&
        (tags.contains("截图") || tags.contains("聊天记录") || tags.contains("票据"))
    companion object {
        private val textCategories = setOf("截图", "票据", "聊天记录", "文档")
    }
    fun sameContent(other: Photo) = modified == other.modified && generation == other.generation &&
        size == other.size && width == other.width && height == other.height

    /**
     * 同一个 URI 的改名、移动、编辑都会改变修订号。在重新读完文件前只暂存旧摘要和
     * 用户选择，仍为待识别状态。未验证的摘要不参与分组，也不会复用给其他文件。
     */
    fun pendingRevision(old: Photo?): Photo {
        if (old == null || old.uri != uri || old.sha256.isEmpty() || old.size != size ||
            old.categoryOverride.isBlank()) return this
        return copy(sha256 = old.sha256, categoryOverride = old.categoryOverride)
    }

    fun verifiedRevision(digest: String): Photo =
        if (sha256.isNotEmpty() && sha256 != digest) copy(sha256 = "", categoryOverride = "") else this
}

// 原始路径先于移动落库，进程被杀后仍可恢复。隔离照片实际留在共享 Pictures 中。
@Entity(tableName = "quarantine")
data class Quarantined(
    @PrimaryKey val uri: String,
    val name: String,
    val originalPath: String,
    val destinationPath: String,
    val movedAt: Long,
    val state: String = "PREPARED",
    @ColumnInfo(defaultValue = "''") val sha256: String = ""
) {
    // 相同 URI 再次隔离也必须重新勾选。旧版记录没有原图摘要，只可核对位置后恢复。
    val selectionKey get() = "isolated:$movedAt:$sha256"
}

@Entity(tableName = "scan_status")
data class ScanStatus(
    @PrimaryKey val id: Int = 1,
    val phase: String = "尚未扫描",
    val processed: Int = 0,
    val total: Int = 0,
    val errors: Int = 0,
    val running: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
)

@Dao
interface AlbumDao {
    @Query("SELECT * FROM photos ORDER BY takenAt DESC, uri") fun observePhotos(): Flow<List<Photo>>
    @Query("SELECT * FROM photos") suspend fun allPhotos(): List<Photo>
    @Query("SELECT * FROM photos ORDER BY takenAt DESC, uri") suspend fun timeline(): List<Photo>
    @Query("SELECT COUNT(*) FROM photos") suspend fun size(): Int
    @Query("SELECT uri, generation FROM photos") suspend fun generations(): List<PhotoRevision>
    @Query("SELECT * FROM photos WHERE uri = :uri LIMIT 1") suspend fun byUri(uri: String): Photo?
    @Query("SELECT * FROM photos WHERE uri IN (:uris)") suspend fun byUris(uris: List<String>): List<Photo>
    @Query("SELECT * FROM photos WHERE categoryOverride != '' AND uri IN (:uris)")
    suspend fun corrected(uris: List<String>): List<Photo>
    @Query("SELECT uri, name, path, takenAt, modified, generation, size, width, height, analyzed, rulesVersion FROM photos")
    suspend fun stamps(): List<PhotoStamp>
    @Query("SELECT * FROM media_checkpoint WHERE id = 1") suspend fun checkpoint(): MediaCheckpoint?
    @Query("DELETE FROM media_checkpoint") suspend fun clearCheckpoint()
    @Upsert suspend fun saveCheckpoint(checkpoint: MediaCheckpoint)
    @Query("""SELECT * FROM photos WHERE rowid IN (
        SELECT MIN(rowid) FROM photos WHERE sha256 IN (:digests) AND analyzed = 1 AND rulesVersion = :version
        GROUP BY sha256)""")
    suspend fun byDigests(digests: List<String>, version: Int): List<Photo>
    @Query("SELECT * FROM photos WHERE analyzed = 0 AND attempts < 3 ORDER BY attempts, (rulesVersion = -1) DESC, takenAt DESC, uri LIMIT :limit")
    suspend fun pending(limit: Int): List<Photo>
    @Query("""SELECT COUNT(*) AS total,
        COUNT(CASE WHEN analyzed = 0 AND attempts < 3 THEN 1 END) AS remaining,
        COUNT(CASE WHEN analyzed = 0 AND attempts >= 3 THEN 1 END) AS errors FROM photos""")
    suspend fun totals(): ScanTotals
    @Query("""UPDATE photos SET categoryOverride = :category
        WHERE uri = :uri AND sha256 = :digest AND analyzed = 1""")
    suspend fun correctCategory(uri: String, digest: String, category: String): Int
    @Upsert suspend fun putPhotos(rows: List<Photo>)
    @Upsert suspend fun putPhoto(row: Photo)
    @Query("DELETE FROM photos WHERE uri IN (:uris)") suspend fun removePhotos(uris: List<String>)
    // 标为待复查，保留已有内容指纹以确认原文件。复查标记阻止旧模型缓存回填。
    @Query("""UPDATE photos SET analyzed = 0, attempts = 0, rulesVersion = -1, error = ''
        WHERE uri IN (:uris) AND analyzed = 1 AND categoryOverride = ''""")
    suspend fun requeueText(uris: List<String>): Int
    @Query("UPDATE photos SET attempts = 0, error = '' WHERE analyzed = 0 AND attempts > 0") suspend fun retryErrors()
    @Query("SELECT * FROM quarantine ORDER BY movedAt DESC") fun observeQuarantine(): Flow<List<Quarantined>>
    @Query("SELECT * FROM quarantine") suspend fun quarantine(): List<Quarantined>
    @Query("SELECT * FROM quarantine WHERE uri = :uri LIMIT 1") suspend fun isolated(uri: String): Quarantined?
    @Query("SELECT * FROM quarantine WHERE uri IN (:uris)") suspend fun isolatedRows(uris: List<String>): List<Quarantined>
    @Upsert suspend fun putQuarantine(row: Quarantined)
    @Query("DELETE FROM quarantine WHERE uri = :uri") suspend fun removeQuarantine(uri: String)
    @Query("SELECT * FROM scan_status WHERE id = 1") fun observeScan(): Flow<ScanStatus?>
    @Upsert suspend fun status(status: ScanStatus)
}

data class ScanTotals(val total: Int, val remaining: Int, val errors: Int)

@Entity(tableName = "media_checkpoint")
data class MediaCheckpoint(@PrimaryKey val id: Int = 1, val volumes: String, val versions: String,
    val generations: String, val full: Boolean, val rules: Int) {
    fun canCompare(previous: MediaCheckpoint?): Boolean {
        if (!full || previous?.full != true || rules != previous.rules || versions != previous.versions ||
            volumes != previous.volumes) return false
        val current = generations.split('|')
        val old = previous.generations.split('|')
        return current.size == old.size && current.size == volumes.split('|').size && current.indices.all {
            val from = old[it].toLongOrNull() ?: return false
            val to = current[it].toLongOrNull() ?: return false
            from > 0 && to >= from
        }
    }
}

data class PhotoRevision(val uri: String, val generation: Long)
data class DirectoryDelta(val changed: List<Photo>, val removed: List<String>)

data class PhotoStamp(val uri: String, val name: String, val path: String, val takenAt: Long,
    val modified: Long, val generation: Long, val size: Long, val width: Int, val height: Int,
    val analyzed: Boolean, val rulesVersion: Int) {
    fun sameFile(row: Photo) = modified == row.modified && generation == row.generation &&
        size == row.size && width == row.width && height == row.height && name == row.name && path == row.path
}

@Database(entities = [Photo::class, Quarantined::class, ScanStatus::class, MediaCheckpoint::class], version = 3, exportSchema = true)
abstract class AlbumDatabase : RoomDatabase() {
    abstract fun dao(): AlbumDao

    companion object {
        // 原地增加列，不复制整张相册表。保留隔离记录及旧版分析结果，禁止破坏性迁移。
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE photos ADD COLUMN rulesVersion INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE photos ADD COLUMN textHints INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE photos ADD COLUMN categoryOverride TEXT NOT NULL DEFAULT ''")
                db.execSQL("CREATE INDEX index_photos_sha256 ON photos(sha256)")
                db.execSQL("""CREATE TABLE media_checkpoint (id INTEGER NOT NULL PRIMARY KEY,
                    volumes TEXT NOT NULL, versions TEXT NOT NULL, generations TEXT NOT NULL,
                    full INTEGER NOT NULL, rules INTEGER NOT NULL)""")
            }
        }
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE quarantine ADD COLUMN sha256 TEXT NOT NULL DEFAULT ''")
            }
        }
    }
}

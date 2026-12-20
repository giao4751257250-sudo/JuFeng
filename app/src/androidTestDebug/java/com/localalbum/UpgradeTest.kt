package com.localalbum

import android.content.Context
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.localalbum.analysis.TagRules
import com.localalbum.data.AlbumDatabase
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** 使用一次性数据库复建 1.0 结构，不接触真实相册及生产数据库。 */
class UpgradeTest {
    @Test fun migrateV1KeepsIndexAndRestorePaths() = runBlocking {
        val test = InstrumentationRegistry.getInstrumentation()
        val context = test.targetContext
        val file = "test-upgrade-${UUID.randomUUID()}.db"
        val json = test.context.assets.open("com.localalbum.data.AlbumDatabase/1.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        try {
            context.openOrCreateDatabase(file, Context.MODE_PRIVATE, null).use { sql ->
                val entities = json.getJSONArray("entities")
                for (i in 0 until entities.length()) {
                    val entity = entities.getJSONObject(i)
                    sql.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", entity.getString("tableName")))
                }
                val setup = json.getJSONArray("setupQueries")
                for (i in 0 until setup.length()) sql.execSQL(setup.getString(i))
                sql.execSQL("""INSERT INTO photos VALUES ('content://unit/1', 'cat.jpg', 'DCIM/', 1, 2,
                    3, 4, 300, 400, 'test-digest', -42, 123, 20.0, '其他', 'Cat:99|Pet:95', 1, 0, '')""")
                sql.execSQL("""INSERT INTO quarantine VALUES ('content://unit/2', 'q.jpg', 'DCIM/',
                    'Pictures/LocalAlbumQuarantine/unit/', 43, 'MOVED')""")
                sql.version = 1
            }
            val db = Room.databaseBuilder(context, AlbumDatabase::class.java, file)
                .addMigrations(AlbumDatabase.MIGRATION_1_2, AlbumDatabase.MIGRATION_2_3).build()
            try {
                val dao = db.dao()
                val photo = dao.allPhotos().single()
                assertNull(dao.checkpoint())
                assertEquals(-42L, photo.dHash)
                assertEquals("test-digest", photo.sha256)
                assertEquals("", photo.categoryOverride)
                assertEquals(0, photo.rulesVersion)
                val refreshed = TagRules.refresh(photo)
                assertEquals("动物", refreshed.tags)
                dao.putPhoto(refreshed)
                assertEquals(refreshed, dao.byDigests(listOf(photo.sha256), TagRules.VERSION).single())
                val record = dao.quarantine().single()
                assertEquals("DCIM/", record.originalPath)
                assertEquals("Pictures/LocalAlbumQuarantine/unit/", record.destinationPath)
                assertEquals("MOVED", record.state)
                assertEquals("", record.sha256)
                assertEquals(0, dao.correctCategory(photo.uri, "expired", "美食"))
                assertEquals(1, dao.correctCategory(photo.uri, photo.sha256, "美食"))
                assertEquals("美食", dao.byUri(photo.uri)?.categoryOverride)
            } finally { db.close() }
        } finally { context.deleteDatabase(file) }
        Unit
    }
}

package com.localalbum

import android.Manifest
import com.localalbum.SyntheticPhotos.sample
import android.content.ContentValues
import android.graphics.*
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.localalbum.data.Photo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.withLock
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import java.io.ByteArrayOutputStream
import java.util.UUID

/** 只在显式启用的专用模拟器执行。无相册活动，无网络，也不输出非样本的任何信息。 */
class AlbumBenchmarkTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as AlbumApp
    private val args get() = InstrumentationRegistry.getArguments()
    private val run = UUID.randomUUID().toString()
    private val owned = linkedMapOf<String, Int>()
    @get:Rule val isolated = TestRule { statement, description ->
        object : Statement() {
            override fun evaluate() {
                assumeTrue(args.getString("benchmark") == "synthetic" && app.packageName == "com.localalbum" &&
                    Build.HARDWARE in setOf("ranchu", "goldfish"))
                GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES)
                    .apply(statement, description).evaluate()
            }
        }
    }
    private fun note(line: String) = instrumentation.sendStatus(0, Bundle().apply {
        putString("stream", "ALBUM_BENCH $line\n")
    })

    private fun publish(bytes: ByteArray, kind: Int, number: Int) {
        val prefix = when (kind) { 10 -> "Screenshot"; 7 -> "Selfie"; else -> "IMG" }
        val base = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = checkNotNull(app.contentResolver.insert(base, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "${prefix}_${run.take(6)}_$number.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AlbumBench_$run/")
            put(MediaStore.Images.Media.DATE_TAKEN, 1_727_625_600_000L + number * 600_000L)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        owned[uri.toString()] = kind
        app.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
        app.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
    }
    private suspend fun scan(stage: String): List<Photo> {
        val dao = app.database.dao()
        app.consent.approve(true)
        val start = SystemClock.elapsedRealtime()
        val wall = System.currentTimeMillis()
        app.scheduler.start(retryErrors = true)
        if (stage == "first" && args.getString("pauseProbe") == "true") {
            val checkpoint = withTimeout(90_000) {
                dao.observeScan().first { it != null && it.updatedAt >= wall && it.running &&
                    it.total >= owned.size && it.processed in (it.total - owned.size + 8) until it.total }!!
            }
            app.scheduler.pause()
            val paused = app.operationMutex.withLock {
                dao.allPhotos().filter { it.uri in owned && it.analyzed }
            }
            check(paused.size in 1 until owned.size) { "已处理样本数量与暂停进度不符，已处理 ${paused.size}" }
            kotlinx.coroutines.delay(750)
            check(dao.allPhotos().filter { it.uri in owned && it.analyzed }.toSet() == paused.toSet())
            val marker = paused.first().copy(categoryOverride = "其他")
            dao.putPhoto(marker)
            note("PROBE progress=${checkpoint.processed}/${checkpoint.total} paused=${paused.size} unchanged=true")
            app.scheduler.start(retryErrors = true)
            withTimeout(180_000) {
                dao.observeScan().first { it != null && it.updatedAt > checkpoint.updatedAt && !it.running &&
                    it.phase.startsWith("扫描完成") }
            }
            check(dao.byUri(marker.uri) == marker)
            note("PROBE resumed=true retained=true")
        }
        val status = withTimeout(240_000) {
            dao.observeScan().first { it != null && it.updatedAt >= wall && !it.running && it.phase.startsWith("扫描完成") }!!
        }
        val elapsed = SystemClock.elapsedRealtime() - start
        // 等待 WorkManager 将本次工作置为终态，避免 KEEP 吃掉下一次手动扫描。
        withTimeout(20_000) { app.scheduler.observe().first { list -> list.all { it.state.isFinished } } }
        val result = dao.allPhotos().filter { it.uri in owned }
        check(result.size == owned.size && result.all { it.analyzed && it.sha256.length == 64 })
        note("$stage ms=$elapsed samples=${result.size} unique=${result.distinctBy { it.sha256 }.size} visible=${status.total} errors=${status.errors}")
        return result
    }

    /** 不使用文件名提示，预期类别在首轮之前固定。只输出这 16 张合成图的结果。 */
    @Test fun independentScenes() = runBlocking {
        val sheet = instrumentation.context.assets.open("scene-check.jpg").use { BitmapFactory.decodeStream(it) }
        val categories = listOf("人像", "风景", "美食", "动物", "花草", "风景", "建筑", "交通",
            "人像", "美食", "动物", "花草", "建筑", "交通", "自拍", "风景")
        app.scheduler.pause()
        try {
            for (n in categories.indices) {
                val image = Bitmap.createBitmap(sheet, n % 4 * sheet.width / 4 + 4, n / 4 * sheet.height / 4 + 4,
                    sheet.width / 4 - 8, sheet.height / 4 - 8)
                val bytes = ByteArrayOutputStream().use {
                    image.compress(Bitmap.CompressFormat.JPEG, 96, it)
                    it.toByteArray()
                }
                image.recycle()
                publish(bytes, n + 100, n)
            }
            kotlinx.coroutines.delay(750)
            val results = scan("scenes").sortedBy { owned.getValue(it.uri) }
            val hits = results.mapIndexed { i, photo ->
                note("scene=$i expect=${categories[i]} tags=${photo.tags} labels=${photo.labels}")
                categories[i] in photo.tagList
            }.count { it }
            val groups = com.localalbum.analysis.Similarity.groups(results)
            val extra = results.mapIndexed { i, photo ->
                photo.tagList.count { it != categories[i] && !(categories[i] == "自拍" && it == "人像") &&
                    !(categories[i] == "建筑" && it == "风景") }
            }.sum()
            note("PROBE scenes=$hits/${categories.size} unrelatedGroups=${groups.size} extraTags=$extra")
            check(groups.isEmpty())
            check(extra <= 2)
            check(hits >= 12)
        } finally {
            app.scheduler.pause()
            sheet.recycle()
            for (uri in owned.keys) app.contentResolver.delete(Uri.parse(uri), null, null)
            app.database.dao().removePhotos(owned.keys.toList())
            app.database.dao().clearCheckpoint()
        }
    }

    @Test fun syntheticAlbum() = runBlocking {
        val sheet = instrumentation.context.assets.open("album-bench.jpg").use { BitmapFactory.decodeStream(it) }
        app.scheduler.pause()
        val rounds = (args.getString("rounds")?.toIntOrNull() ?: 8).coerceIn(1, 24)
        val copyEvery = args.getString("copyEvery")?.toIntOrNull() ?: 4
        val keep = args.getString("preview") == "yes"
        var passed = false
        try {
            val first = Array(12) { sample(sheet, it, 0) }
            repeat(rounds) { pass ->
                repeat(first.size) { k ->
                    val copy = copyEvery > 0 && (pass + 1) % copyEvery == 0
                    val bytes = if (pass == 0 || copy) first[k] else sample(sheet, k, pass)
                    publish(bytes, k, pass * first.size + k)
                }
            }
            // JPEG 入库与解码在计时前完成。只记录合成样本的分类。
            kotlinx.coroutines.delay(950)
            val initial = scan("first")
            note("textHints=${initial.count { it.textHints and com.localalbum.analysis.TagRules.OCR_DONE != 0 }}")
            val reference = listOf("人像", "风景", "美食", "动物", "美食", "建筑", "花草", "自拍", "交通", "票据", "聊天记录", "文档")
            val groups = initial.groupBy { owned.getValue(it.uri) }
            groups.toSortedMap().forEach { (kind, rows) ->
                val hit = rows.count { reference[kind] in it.tagList }
                note("kind=$kind expect=${reference[kind]} match=$hit/${rows.size} tags=${rows.map { it.tags }.distinct().joinToString(",")} labels=${rows.first().labels}")
            }
            val already = initial.associateBy { it.uri }
            check(scan("unchanged").all { it == already[it.uri] })
            publish(sample(sheet, 1, rounds + 1), 1, rounds * 12)
            kotlinx.coroutines.delay(350)
            check(scan("plusOne").filter { it.uri in already }.all { it == already[it.uri] })
            if (args.getString("deltaProbe") == "true") {
                val dao = app.database.dao()
                val before = requireNotNull(dao.checkpoint())
                val stamps = dao.generations()
                check(stamps.size > 192 && before.full)
                val (delete, move, rename) = owned.keys.take(3).map(Uri::parse)
                val toRename = requireNotNull(dao.byUri(rename.toString()))
                check(dao.correctCategory(toRename.uri, toRename.sha256, "美食") == 1)
                check(app.contentResolver.delete(delete, null, null) == 1)
                check(app.contentResolver.update(move, ContentValues().apply {
                    put(MediaStore.Images.Media.RELATIVE_PATH, com.localalbum.data.QUARANTINE_PATH + "test-$run/")
                }, null, null) == 1)
                check(app.contentResolver.update(rename, ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "Screenshot_update_$run.jpg")
                }, null, null) == 1)
                kotlinx.coroutines.delay(800)
                val next = requireNotNull(app.media.checkpoint())
                check(next.canCompare(before) && before != next)
                val delta = requireNotNull(app.media.delta(stamps, next.volumes.split('|').toSet()))
                check(delta.removed.toSet() == setOf(delete.toString(), move.toString()))
                check(delta.changed.single().uri == rename.toString())
                note("DELTA_CHECK rows=${stamps.size} removed=${delta.removed.size} reloaded=${delta.changed.size}")
                check(app.contentResolver.delete(move, null, null) == 1)
                owned.remove(delete.toString())
                owned.remove(move.toString())
                val updated = scan("afterChanges")
                check(updated.single { it.uri == rename.toString() }.tagList.contains("截图"))
                check(updated.single { it.uri == rename.toString() }.categoryOverride == "美食")
                check(dao.byUri(move.toString()) == null && dao.byUri(delete.toString()) == null)
                check(updated.all { it.uri !in already || it.uri == rename.toString() || already[it.uri] == it })
                note("DELTA_CHECK final=${updated.size} rename=true correction=true retained=true")
            }
            if (keep && rounds == 1) {
                // 专用模拟器验收素材。额外加入完全相同的 JPEG 和只改压缩质量的照片。
                publish(first[2], 2, 13)
                val b = BitmapFactory.decodeByteArray(first[3], 0, first[3].size)
                val near = ByteArrayOutputStream().use { stream ->
                    b.compress(Bitmap.CompressFormat.JPEG, 85, stream)
                    stream.toByteArray()
                }
                b.recycle()
                publish(near, 3, 14)
                kotlinx.coroutines.delay(350)
                val demo = scan("preview")
                val twins = demo.filter { owned[it.uri] == 2 }
                val close = demo.filter { owned[it.uri] == 3 }
                check(twins.size == 2 && twins.map { it.sha256 }.distinct().size == 1)
                check(close.size == 2 && close.map { it.sha256 }.distinct().size == 2)
                check(com.localalbum.analysis.Similarity.visuallyClose(close[0], close[1]))
                note("demo=$run")
            }
            passed = true
        } finally {
            app.scheduler.pause()
            sheet.recycle()
            if (!keep || !passed) {
                for (uri in owned.keys) app.contentResolver.delete(Uri.parse(uri), null, null)
                app.database.dao().removePhotos(owned.keys.toList())
            }
        }
    }
}

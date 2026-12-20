package com.localalbum

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.media.ExifInterface
import java.io.File
import java.time.format.DateTimeFormatter
import java.util.Locale
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.localalbum.analysis.Collections
import com.localalbum.analysis.DateRange
import com.localalbum.analysis.Weekdays
import java.time.LocalDate
import java.time.Instant
import java.time.ZoneId
import com.localalbum.analysis.Similarity
import com.localalbum.data.ScanStatus
import com.localalbum.ui.AlbumViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * 真实设备的最小权限验证。仅能在独立验收包执行。启动与清理前都要求没有读取相册权限。
 * 唯一允许清理的对象是本次 insert 返回、路径/名称/创建应用和内容指纹均匹配的样本。
 * 不访问手机原相册，不截屏，不点击任何系统权限或删除确认窗口。
 */
class IsolatedPhoneTest {
    private val test get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = test.targetContext.applicationContext as AlbumApp
    private val compose = createAndroidComposeRule<MainActivity>()
    private val key = UUID.randomUUID().toString()
    private val folder = "Pictures/JuFengProof_$key/"
    private data class Sample(val uri: Uri, val name: String, val sha: ByteArray, val kind: Int)
    private val samples = mutableListOf<Sample>()
    private val testDay = LocalDate.now()
    private val firstMonday = DateRange.weekOf(testDay).start.minusWeeks(2)
    // 跨三周，覆盖两个周末。完整副本保留原始 EXIF，仍须与原样本逐字节一致。
    private val offsets = listOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 12, 13, 2, 14, 6)
    private fun dateFor(index: Int) = firstMonday.plusDays(offsets[index].toLong())

    // 有些媒体库在发布文件后以 EXIF 覆盖 DATE_TAKEN。在测试应用私有缓存里只给合成 JPEG 填日期。
    private fun dated(bytes: ByteArray, index: Int): ByteArray {
        val file = File.createTempFile("weekday", ".jpg", app.cacheDir)
        return try {
            file.writeBytes(bytes)
            val noon = dateFor(index).atTime(12, 0).atZone(ZoneId.systemDefault())
            val date = noon.format(DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.ROOT))
            val offset = noon.format(DateTimeFormatter.ofPattern("xxx", Locale.ROOT))
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, date)
                setAttribute(ExifInterface.TAG_DATETIME, date)
                setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, offset)
                setAttribute(ExifInterface.TAG_OFFSET_TIME, offset)
                saveAttributes()
            }
            file.readBytes()
        } finally { file.delete() }
    }

    private fun checkScope() {
        check(app.packageName == "com.localalbum.phonecheck")
        check(app.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) != PackageManager.PERMISSION_GRANTED)
        check(app.checkSelfPermission("android.permission.READ_MEDIA_VISUAL_USER_SELECTED") != PackageManager.PERMISSION_GRANTED)
        check(!app.media.fullAccess() && app.media.hasAccess())
    }

    @get:Rule val checkPackage = TestRule { statement, description ->
        object : Statement() {
            override fun evaluate() {
                assumeTrue(InstrumentationRegistry.getArguments().getString("ownSamples") == "true" &&
                    app.packageName == "com.localalbum.phonecheck")
                checkScope()
                runBlocking { app.consent.approve(false) }
                val prefs = app.getSharedPreferences("fixture", Context.MODE_PRIVATE)
                check(prefs.edit().putString("path", folder).commit())
                try { compose.apply(statement, description).evaluate() }
                finally {
                    runBlocking { app.scheduler.pause() }
                    checkScope()
                    var removed = 0
                    for (row in samples) {
                        if (verified(row) && app.contentResolver.delete(row.uri, null, null) == 1) removed++
                    }
                    runBlocking {
                        app.database.dao().removePhotos(samples.map { it.uri.toString() })
                        app.database.dao().clearCheckpoint()
                    }
                    report("cleanup=$removed/${samples.size}")
                    check(removed == samples.size) { "样本状态变化，未删除未通过核验的项目" }
                    prefs.edit().remove("path").commit()
                }
            }
        }
    }

    private fun report(data: String) = test.sendStatus(0, Bundle().apply { putString("stream", "JUFENG $data\n") })

    private fun verified(row: Sample): Boolean {
        val meta = app.contentResolver.query(row.uri, arrayOf("owner_package_name", "relative_path", "_display_name"),
            null, null, null)?.use { c -> c.moveToFirst() && c.getString(0) == app.packageName &&
                c.getString(1) == folder && c.getString(2) == row.name } == true
        if (!meta) return false
        val digest = MessageDigest.getInstance("SHA-256")
        val actual = app.contentResolver.openInputStream(row.uri)?.use { input ->
            val buf = ByteArray(65536)
            var bytes = input.read(buf)
            while (bytes > 0) { digest.update(buf, 0, bytes); bytes = input.read(buf) }
            digest.digest()
        }
        return actual != null && actual.contentEquals(row.sha)
    }
    private fun insert(data: ByteArray, kind: Int) {
        checkScope()
        val media = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val prefix = when (kind) { 7 -> "Selfie"; 10 -> "Screenshot"; else -> "IMG" }
        val name = "${prefix}_JuFeng_${key.take(8)}_${samples.size}.jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.RELATIVE_PATH, folder)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            val noon = dateFor(samples.size).atTime(12, 0)
            put(MediaStore.Images.Media.DATE_TAKEN, noon.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = checkNotNull(app.contentResolver.insert(media, values))
        val row = Sample(uri, name, MessageDigest.getInstance("SHA-256").digest(data), kind)
        samples += row
        checkNotNull(app.contentResolver.openOutputStream(uri)).use { it.write(data) }
        check(app.contentResolver.update(uri, ContentValues().apply {
            put(MediaStore.Images.Media.IS_PENDING, 0)
        }, null, null) == 1)
    }
    private suspend fun scan(stage: String): ScanStatus {
        val dao = app.database.dao()
        val started = SystemClock.elapsedRealtime()
        val wall = System.currentTimeMillis()
        app.scheduler.start(retryErrors = true)
        val completed = withTimeout(120_000) {
            dao.observeScan().first { it != null && it.updatedAt >= wall && !it.running &&
                it.phase.startsWith("扫描完成") && it.total == samples.size }!!
        }
        val duration = SystemClock.elapsedRealtime() - started
        withTimeout(30_000) { app.scheduler.observe().first { jobs -> jobs.all { it.state.isFinished } } }
        report("$stage count=${completed.total} ms=$duration errors=${completed.errors}")
        check(completed.errors == 0)
        return completed
    }
    @Test fun offlineOnlyOwnedMedia() = runBlocking {
        app.scheduler.pause()
        val sheet = test.context.assets.open("album-bench.jpg").use { BitmapFactory.decodeStream(it) }
        val originals = Array(12) { dated(SyntheticPhotos.sample(sheet, it, 0), it) }
        sheet.recycle()
        for (i in originals.indices) insert(originals[i], i)
        insert(originals[2], 2)
        val b = BitmapFactory.decodeByteArray(originals[3], 0, originals[3].size)
        val near = ByteArrayOutputStream().use { stream ->
            b.compress(Bitmap.CompressFormat.JPEG, 85, stream)
            stream.toByteArray()
        }
        b.recycle()
        insert(dated(near, 13), 3)
        delay(1300)
        check(samples.all { verified(it) })
        val rows = app.media.snapshot()
        assertEquals(samples.map { it.uri.toString() }.toSet(), rows.map { it.uri }.toSet())
        scan("first")
        val indexed = app.database.dao().timeline()
        assertEquals(samples.size, indexed.size)
        val expected = listOf("人像", "风景", "美食", "动物", "美食", "建筑", "花草", "自拍", "交通", "票据", "聊天记录", "文档")
        val found = indexed.associateBy { it.uri }
        val hits = samples.count { expected[it.kind] in found.getValue(it.uri.toString()).tagList }
        val groups = Similarity.groups(indexed)
        val exact = groups.filter { it.exact }
        val visual = groups.filterNot { it.exact }
        report("topics=${Collections.index(indexed).topics.size} hits=$hits/${samples.size} exact=${exact.size} similar=${visual.size}")
        assertTrue(hits >= 11)
        assertTrue(exact.any { g -> g.members.map { it.uri }.toSet() == setOf(samples[2].uri.toString(), samples[12].uri.toString()) })
        assertTrue(visual.any { g -> g.members.map { it.uri }.containsAll(listOf(samples[3].uri.toString(), samples[13].uri.toString())) })
        scan("unchanged")
        assertEquals(indexed, app.database.dao().timeline())
        app.scheduler.pause()
        insert(originals[6], 6)
        delay(1200)
        scan("plusOne")
        val after = app.database.dao().timeline()
        assertTrue(after.containsAll(indexed))
        val model = ViewModelProvider(compose.activity)[AlbumViewModel::class.java]
        compose.waitUntil(30_000) { model.content.value.index.photos.size == samples.size }
        // 本轮只查一张样本所属日期，再核验切换排序和主分类不会改动索引或选择。
        val localDay = java.time.Instant.ofEpochMilli(after.first().takenAt)
            .atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        compose.onNodeWithTag("date-search").performClick()
        compose.onNodeWithTag("date-start").performScrollTo().performTextReplacement("20260230")
        compose.onNodeWithText("查找").performClick()
        compose.onNodeWithText("请输入有效日期，例如 20260308").assertExists()
        compose.onNodeWithTag("date-start").performTextReplacement(localDay.format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE))
        compose.onNodeWithTag("weekday-7").performScrollTo().performClick()
        compose.onNodeWithTag("apply-dates").performClick()
        compose.onNodeWithText("这天是周一", substring = true).assertExists()
        compose.onNodeWithTag("any-weekday").performScrollTo().performClick()
        compose.onNodeWithText("查找").performClick()
        compose.waitUntil(10_000) { model.content.value.options.range?.start == localDay }
        val expectedDay = after.filter {
            java.time.Instant.ofEpochMilli(it.takenAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate() == localDay
        }
        assertEquals(expectedDay, model.content.value.filtered.photos)
        compose.onNodeWithTag("date-order").performClick()
        compose.waitUntil(10_000) { model.content.value.options.oldest }
        assertEquals(expectedDay.reversed(), model.content.value.filtered.photos)
        compose.onNodeWithText("清除日期").performClick()
        compose.waitUntil(10_000) { model.content.value.options.range == null }
        // 每个样本都应在设定的本地日期。若全被重置为入库日，不能把它当成跨周测试通过。
        fun dateOf(row: com.localalbum.data.Photo) =
            Instant.ofEpochMilli(row.takenAt).atZone(ZoneId.systemDefault()).toLocalDate()
        val distinctDays = after.map { dateOf(it) }.distinct()
        report("calendarDays=${distinctDays.size}")
        val indexedByUri = after.associateBy { it.uri }
        samples.forEachIndexed { i, sample ->
            assertEquals(dateFor(i), dateOf(indexedByUri.getValue(sample.uri.toString())))
        }
        assertEquals(13, distinctDays.size)
        val weekday = localDay.dayOfWeek
        val single = Weekdays.ANY.toggle(weekday)
        val expectedSingle = after.reversed().filter { dateOf(it).dayOfWeek == weekday }
        assertEquals(3, expectedSingle.size)
        compose.onNodeWithTag("date-search").performClick()
        compose.onNodeWithTag("weekday-${weekday.value}").performClick().assertIsOn()
        compose.onNodeWithTag("apply-dates").performClick()
        compose.waitUntil(10_000) { model.content.value.options.weekdays == single }
        assertEquals(expectedSingle, model.content.value.filtered.photos)
        compose.onNodeWithText("AI 内容分类").performClick()
        assertEquals(expectedSingle.size, model.content.value.filtered.topics.values.sumOf { it.photos.size })
        compose.onNodeWithTag("date-search").performClick()
        compose.onNodeWithText("重置").performClick()
        compose.onNodeWithTag("weekend").performClick()
        compose.onNodeWithTag("weekday-6").assertIsOn()
        compose.onNodeWithTag("weekday-7").assertIsOn()
        compose.onNodeWithText("取消").performClick()
        assertEquals(single, model.content.value.options.weekdays)
        compose.onNodeWithTag("date-search").performClick()
        compose.onNodeWithTag("weekday-${weekday.value}").assertIsOn()
        compose.onNodeWithTag("weekend").performClick()
        compose.onNodeWithText("上周").performScrollTo().performClick()
        compose.onNodeWithTag("apply-dates").performClick()
        val last = DateRange.weekOf(LocalDate.now().minusWeeks(1))
        compose.waitUntil(10_000) { model.content.value.options.weekdays == Weekdays.WEEKEND &&
            model.content.value.options.range == last }
        val expectedWeekend = after.reversed().filter { last.contains(dateOf(it)) && dateOf(it).dayOfWeek.value >= 6 }
        assertEquals(expectedWeekend, model.content.value.filtered.photos)
        assertEquals(2, expectedWeekend.size)
        compose.onNodeWithTag("date-search").performClick()
        compose.onNodeWithTag("any-weekday").performClick()
        compose.onNodeWithText("近 7 天").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("本周").assertIsNotSelected().performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("近 7 天").assertIsNotSelected()
        compose.onNodeWithTag("apply-dates").performClick()
        val current = DateRange.weekOf(LocalDate.now())
        compose.waitUntil(10_000) { model.content.value.options.range == current &&
            model.content.value.options.weekdays == Weekdays.ANY }
        assertEquals(after.reversed().filter { current.contains(dateOf(it)) }, model.content.value.filtered.photos)
        assertEquals(1, model.content.value.filtered.photos.size)
        compose.onNodeWithTag("clear-dates").performClick()
        compose.waitUntil(10_000) { !model.content.value.options.filtering }
        assertEquals(after.reversed(), model.content.value.filtered.photos)
        assertEquals(after, app.database.dao().timeline())
        report("weekdays=ok dates=${distinctDays.size} single=${expectedSingle.size} lastWeekend=${expectedWeekend.size} cancel=ok reset=ok")
        assertTrue(model.content.value.options.primaryOnly)
        assertEquals(after.size, model.content.value.filtered.topics.values.sumOf { it.photos.size })
        compose.onNodeWithTag("primary-only").performClick()
        compose.waitUntil(10_000) { !model.content.value.options.primaryOnly }
        compose.onNodeWithTag("primary-only").performClick()
        compose.waitUntil(10_000) { model.content.value.options.primaryOnly }
        compose.onNodeWithText("重新区分").performClick()
        compose.onNodeWithText("重新区分资料？").assertExists()
        compose.onAllNodesWithText("取消", useUnmergedTree = true).filterToOne(hasAnyAncestor(isDialog())).performClick()
        report("date=ok order=ok primary=ok")
        compose.onNodeWithTag("category-list").performScrollToNode(hasTestTag("topic:美食"))
        compose.onNodeWithTag("topic:美食").performClick()
        compose.onNodeWithTag("topic-grid").assertExists()
        compose.onNodeWithText("按时间").performClick()
        compose.onNodeWithTag("timeline").assertExists()
        compose.onNodeWithText("重复组").performClick()
        compose.waitUntil(30_000) { model.content.value.groupsReady }
        compose.onNodeWithTag("delete-exact").performClick()
        // 第 15 张是花草的完整副本，连同橙子共两份。重新压缩的猫不得进入此批次。
        val plan = com.localalbum.analysis.ExactCopies.plan(model.content.value.groups)
        assertEquals(2, plan.total)
        assertEquals(setOf(2, 6, 12, 14).map { samples[it].uri.toString() }.toSet(),
            plan.pairs.flatMap { listOf(it.keep.uri, it.remove.uri) }.toSet())
        compose.onNodeWithText("确认删除 2 张副本？").assertExists()
        compose.onNodeWithTag("copy-preview").assertExists()
        compose.onAllNodesWithText("取消", useUnmergedTree = true).filterToOne(hasAnyAncestor(isDialog())).performClick()
        check(model.pending() == null && model.selected.value.isEmpty() && samples.all { verified(it) })
        report("exactPreviewCancel=ok")
        val key = exact.first { g -> g.members.any { it.uri == samples[2].uri.toString() } }.key
        compose.onNodeWithTag("duplicate-list").performScrollToNode(hasTestTag("duplicate-group:$key"))
        compose.onAllNodesWithText("勾选其他照片，保留推荐图")
            .filterToOne(hasAnyAncestor(hasTestTag("duplicate-group:$key"))).performClick()
        val chosen = model.selected.value.keys.single()
        check(chosen in setOf(samples[2].uri.toString(), samples[12].uri.toString()))
        compose.onNode(isToggleable() and hasAnyAncestor(hasTestTag("photo:$key")))
            .assertIsNotEnabled().assertIsOff()
        compose.onNode(hasContentDescription("本机照片") and hasAnyAncestor(hasTestTag("photo:$chosen"))).performClick()
        compose.onNodeWithTag("zoom-photo").performTouchInput { doubleClick() }
        compose.onNodeWithTag("zoom-photo").assert(hasStateDescription("预览倍率 250%"))
        compose.onNodeWithText("上一张").performClick()
        compose.onNodeWithTag("zoom-photo").assert(hasStateDescription("预览倍率 250%"))
        compose.onNodeWithText("关闭预览").performClick()
        check(model.selected.value.keys.single() == chosen)
        // 只在本应用内打开确认页并取消。任何时候都不提交给手机的系统修改窗口。
        compose.onNodeWithText("一键移入隔离", useUnmergedTree = true).performClick()
        compose.onNodeWithText("移入隔离文件夹？").assertExists()
        compose.onAllNodesWithText("取消", useUnmergedTree = true).filterToOne(hasAnyAncestor(isDialog())).performClick()
        check(model.pending() == null)
        compose.onNodeWithText("删除", useUnmergedTree = true).performClick()
        compose.onNodeWithText("确认删除 1 张？").assertExists()
        compose.onAllNodesWithText("取消", useUnmergedTree = true).filterToOne(hasAnyAncestor(isDialog())).performClick()
        assertTrue(samples.all { verified(it) })
        check(model.pending() == null)
        report("views=timeline,topics,duplicates,zoom guard=ok quarantineCancel=ok cancel=ok intact=${samples.size}")
        Unit
    }
}

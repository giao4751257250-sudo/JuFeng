package com.localalbum

import android.Manifest
import android.os.Build
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.localalbum.analysis.PhotoAnalyzer
import com.localalbum.analysis.Similarity
import com.localalbum.data.QUARANTINE_PATH
import com.localalbum.data.Quarantined
import com.localalbum.safety.ActionKind
import com.localalbum.safety.ActionRequest
import com.localalbum.ui.AlbumViewModel
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import java.io.ByteArrayOutputStream

/** 只对测试创建的 MediaStore 文件执行移动/删除；绝不操作已有真实照片。 */
class AlbumDeviceTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val permission = TestRule { statement, description ->
        if (InstrumentationRegistry.getArguments().getString("partialRestoreSafety") == "true") {
            object : Statement() {
                override fun evaluate() {
                    assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish") && app.packageName == "com.localalbum")
                    val context = InstrumentationRegistry.getInstrumentation().targetContext
                    val full = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
                    val partial = Build.VERSION.SDK_INT >= 34 && ContextCompat.checkSelfPermission(context,
                        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
                    check(!full && partial) { "此专用模拟器用例仅可在部分照片授权下运行" }
                    statement.evaluate()
                }
            }
        } else object : Statement() {
            override fun evaluate() {
                assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish") && app.packageName == "com.localalbum")
                GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES).apply(statement, description).evaluate()
            }
        }
    }
    private val approve = TestRule { statement, _ ->
        object : Statement() {
            override fun evaluate() {
                check(Build.HARDWARE in setOf("ranchu", "goldfish") && app.packageName == "com.localalbum")
                runBlocking { app.consent.approve(app.media.fullAccess()) }
                statement.evaluate()
            }
        }
    }
    @get:Rule val rules: TestRule = RuleChain.outerRule(permission).around(approve).around(compose)
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AlbumApp
    private val createdUris = mutableSetOf<String>()
    private suspend fun testRequest(kind: ActionKind, uris: List<String>): ActionRequest {
        check(uris.isNotEmpty() && uris.all { it in createdUris }) { "拒绝操作非本次生成的测试图片" }
        val dao = app.database.dao()
        val isolated = dao.quarantine().associateBy { it.uri }
        return ActionRequest(kind, uris, uris.map { uri ->
            isolated[uri]?.selectionKey ?: requireNotNull(dao.byUri(uri)).sha256
        })
    }

    private fun fixture(name: String, bytes: ByteArray, mime: String = "image/png"): String {
        val uri = app.contentResolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/LocalAlbumTest/")
                put(MediaStore.Images.Media.DATE_TAKEN, 1_600_000_000_000L)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            })!!
        app.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
        app.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        return uri.toString().also { createdUris += it }
    }

    private fun imageBytes(tweak: Boolean = false, seq: Int = 0): ByteArray {
        val bitmap = Bitmap.createBitmap(720, 960, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 48f }
        canvas.drawText("INVOICE RECEIPT", 30f, 140f, paint)
        canvas.drawText("subtotal 100.00", 30f, 250f, paint)
        canvas.drawText("total 100.00", 30f, 360f, paint)
        if (seq > 0) canvas.drawText("sample $seq", 30f, 890f, paint)
        paint.color = Color.BLUE
        canvas.drawRect(20f, 450f, if (tweak) 405f else 400f, 680f, paint)
        paint.color = Color.RED
        canvas.drawCircle(530f, 740f, 120f, paint)
        val output = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        bitmap.recycle()
        return output.toByteArray()
    }

    @Test fun offlineReadClassifyGroupMoveAndRestore() = runBlocking {
        app.scheduler.pause()
        val first = fixture("Screenshot_test_original.png", imageBytes())
        val second = fixture("Screenshot_test_duplicate.png", imageBytes())
        try {
            app.scheduler.pause()
            val inventory = app.media.snapshot().filter { it.uri == first || it.uri == second }
            assertEquals(2, inventory.size)
            val photos = PhotoAnalyzer(app).use { analyzer -> inventory.map { analyzer.analyze(it) } }
            assertTrue(photos.all { it.analyzed && "截图" in it.tagList && "票据" in it.tagList })
            assertTrue(photos.all { app.media.unchanged(it) })
            val group = Similarity.groups(photos).single()
            assertTrue(group.exact)
            // UI 验收固定为本次测试的 SHA256 组，避免和用户相册中的视觉候选混组。
            app.database.dao().putPhotos(photos.map { it.copy(contrast = 0.0) })
            app.scheduler.pause()
            compose.waitUntil(20_000) { runBlocking { app.database.dao().allPhotos().count { it.uri in setOf(first, second) && it.analyzed } == 2 } }
            compose.onNodeWithText("AI 内容分类").performClick()
            compose.onNodeWithText("按时间").assertExists()
            compose.onNodeWithText("重复组").performClick()
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("duplicate-list").fetchSemanticsNodes().isNotEmpty() }
            compose.waitUntil(20_000) { ViewModelProvider(compose.activity)[AlbumViewModel::class.java].content.value.groups.any { it.key == group.key } }
            compose.onNodeWithTag("duplicate-list").performScrollToNode(hasTestTag("duplicate-group:${group.key}"))
            compose.onAllNodesWithText("勾选其他照片，保留推荐图")
                .filterToOne(hasAnyAncestor(hasTestTag("duplicate-group:${group.key}"))).performClick()
            // 圈定本次生成的组。放大、缩小和切换对照不能改变所勾选的目标。
            val chosen = group.members.single { it.uri != group.keeper.uri }
            compose.onNode(isToggleable() and hasAnyAncestor(hasTestTag("photo:${group.keeper.uri}")))
                .assertIsOff().assertIsNotEnabled()
            compose.onNode(isToggleable() and hasAnyAncestor(hasTestTag("photo:${chosen.uri}")))
                .assertIsOn().assertIsEnabled()
            val photoButton = hasContentDescription("本机照片") and hasAnyAncestor(hasTestTag("photo:${chosen.uri}"))
            compose.onNode(photoButton).performClick()
            compose.onNodeWithText(chosen.name).assertExists()
            compose.onNodeWithText("已勾选").assertExists()
            val zoom = compose.onNodeWithTag("zoom-photo")
            zoom.performTouchInput { doubleClick() }
            zoom.assert(hasStateDescription("预览倍率 250%"))
            zoom.performTouchInput { swipeLeft() }
            compose.onNodeWithText("上一张").performClick()
            compose.onNodeWithText(group.keeper.name).assertExists()
            zoom.assert(hasStateDescription("预览倍率 250%"))
            compose.onNodeWithText("下一张").performClick()
            compose.onNodeWithText(chosen.name).assertExists()
            zoom.performTouchInput { doubleClick() }
            zoom.assert(hasStateDescription("预览倍率 100%"))
            compose.onNodeWithText("关闭预览").performClick()
            assertEquals(setOf(chosen.uri), ViewModelProvider(compose.activity)[AlbumViewModel::class.java].selected.value.keys)
            compose.onNodeWithText("删除", useUnmergedTree = true).performClick()
            compose.onNodeWithText("确认删除 1 张？").assertExists()
            compose.onAllNodesWithText("取消", useUnmergedTree = true).filterToOne(hasAnyAncestor(isDialog())).performClick()
            assertNotNull(app.media.path(first))
            assertNotNull(app.media.path(second))

            // 测试文件归本测试应用所有，不需系统写授权；生产流程仍强制使用系统确认。
            val target = group.members.first { it.uri != group.keeper.uri }.uri
            // ColorOS 会在图片发布后继续补齐媒体元数据，先完成一次最新索引校验。
            val liveRows = app.media.snapshot().filter { it.uri == first || it.uri == second }
            val liveAnalyzed = PhotoAnalyzer(app).use { analyzer -> liveRows.map { analyzer.analyze(it) } }
            app.database.dao().putPhotos(liveAnalyzed)
            val move = app.safeActions.afterConsent(testRequest(ActionKind.QUARANTINE, listOf(target)))
            assertEquals(move.reason, 1, move.succeeded)
            assertTrue(app.media.path(target)!!.startsWith(QUARANTINE_PATH))
            assertTrue(app.media.snapshot().none { it.uri == target })
            assertTrue(app.database.dao().quarantine().any { it.uri == target })

            val restored = app.safeActions.afterConsent(testRequest(ActionKind.RESTORE, listOf(target)))
            assertEquals(restored.reason, 1, restored.succeeded)
            assertEquals("Pictures/LocalAlbumTest/", app.media.path(target))
            assertTrue(app.database.dao().quarantine().none { it.uri == target })

            // 恢复后重新落入索引，验证生产 SafeActions 的系统删除申请。
            val refreshed = app.media.snapshot().filter { it.uri == first || it.uri == second }
            app.database.dao().putPhotos(refreshed.map { row ->
                val old = photos.first { it.uri == row.uri }
                row.copy(sha256 = old.sha256, dHash = old.dHash, color = old.color, contrast = old.contrast,
                    tags = old.tags, labels = old.labels, analyzed = true)
            })
            val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
            val deleteRequest = testRequest(ActionKind.DELETE, listOf(target)).copy(keepers = listOf(group.keeper.uri))
            check(deleteRequest.keepers.single() in createdUris && deleteRequest.uris.all { it in createdUris })
            fun showSystemDialog(intent: android.app.PendingIntent) {
                compose.runOnUiThread {
                    ViewModelProvider(compose.activity)[AlbumViewModel::class.java].rememberRequest(deleteRequest)
                    @Suppress("DEPRECATION")
                    compose.activity.startIntentSenderForResult(intent.intentSender, 99, null, 0, 0, 0)
                }
                assertTrue(device.wait(Until.hasObject(By.res("android", "button1")), 20_000))
            }
            fun chooseSystemButton(cancel: Boolean) {
                check(Build.HARDWARE in setOf("ranchu", "goldfish"))
                check(device.currentPackageName in setOf("com.android.providers.media.module", "com.android.providers.media",
                    "com.google.android.providers.media.module")) { "当前不是系统媒体确认窗口" }
                check(deleteRequest.uris == listOf(target) && target in createdUris)
                device.findObject(By.res("android", if (cancel) "button2" else "button1")).click()
                device.wait(Until.gone(By.res("android", "button1")), 10_000)
            }
            showSystemDialog(app.safeActions.prepare(deleteRequest))
            chooseSystemButton(cancel = true)
            assertNotNull(app.media.path(target))

            showSystemDialog(app.safeActions.prepare(deleteRequest))
            chooseSystemButton(cancel = false)
            compose.waitUntil(10_000) { app.media.path(target) == null }
            val deleted = app.safeActions.afterConsent(deleteRequest)
            assertEquals(1, deleted.succeeded)
            assertFalse(app.database.dao().allPhotos().any { it.uri == target })
            assertNotNull(app.media.path(group.keeper.uri))
        } finally {
            compose.runOnUiThread { ViewModelProvider(compose.activity)[AlbumViewModel::class.java].rememberRequest(null) }
            app.scheduler.pause()
            listOf(first, second).forEach { uri ->
                if (app.media.path(uri) != null) app.contentResolver.delete(Uri.parse(uri), null, null)
                app.database.dao().removeQuarantine(uri)
            }
            app.database.dao().removePhotos(listOf(first, second))
        }
    }

    @Test fun realImagesSimilarAndIncrementalIndexReusesResults() = runBlocking {
        app.scheduler.pause()
        val first = fixture("Screenshot_incremental_a.png", imageBytes())
        var second: String? = null
        try {
            app.scheduler.start(retryErrors = true)
            withTimeout(40_000) { app.database.dao().observePhotos().first { rows -> rows.any { it.uri == first && it.analyzed } } }
            // 只等待本次测试图完成，随即暂停，不等待整个相册。
            app.scheduler.pause()
            val initial = app.database.dao().allPhotos().first { it.uri == first }
            assertTrue(initial.analyzed)
            // 用索引标记证明下一次增量扫描复用结果；重跑分析会覆盖该标签。
            app.database.dao().putPhoto(initial.copy(tags = "增量复用验证"))
            second = fixture("Screenshot_incremental_b.png", imageBytes(tweak = true))
            app.scheduler.start(retryErrors = true)
            withTimeout(40_000) { app.database.dao().observePhotos().first { rows -> rows.any { it.uri == second && it.analyzed } } }
            app.scheduler.pause()
            val indexed = app.database.dao().allPhotos()
            val retained = indexed.first { it.uri == first }
            val added = indexed.first { it.uri == second }
            assertEquals("增量复用验证", retained.tags)
            assertTrue(added.analyzed)
            assertNotEquals(retained.sha256, added.sha256)
            assertTrue(Similarity.visuallyClose(initial, added))
            assertEquals(2, Similarity.groups(listOf(initial, added)).single().members.size)
        } finally {
            app.scheduler.pause()
            listOfNotNull(first, second).forEach { uri ->
                if (app.media.path(uri) != null) app.contentResolver.delete(Uri.parse(uri), null, null)
                app.database.dao().removeQuarantine(uri)
            }
            app.database.dao().removePhotos(listOfNotNull(first, second))
        }
    }

    @Test fun correctOneCategoryAndResetWithoutChangingImageOrTwin() = runBlocking {
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        app.scheduler.pause()
        val first = fixture("Screenshot_category_test.png", imageBytes())
        val twin = fixture("Screenshot_category_test_twin.png", imageBytes())
        val dao = app.database.dao()
        try {
            app.scheduler.start(retryErrors = true)
            withTimeout(60_000) {
                dao.observePhotos().first { rows -> rows.count { it.uri in createdUris && it.analyzed } == 2 }
            }
            val before = checkNotNull(dao.byUri(first))
            val twinBefore = checkNotNull(dao.byUri(twin))
            assertEquals(before.sha256, twinBefore.sha256)
            assertTrue("票据" in before.tagList)
            compose.onNodeWithText("AI 内容分类").performClick()
            fun open(name: String) {
                compose.waitUntil(20_000) {
                    ViewModelProvider(compose.activity)[AlbumViewModel::class.java].content.value.index
                        .topics[name]?.photos?.any { it.uri == first } == true
                }
                compose.onNodeWithTag("category-list").performScrollToNode(hasTestTag("topic:$name"))
                compose.onNodeWithTag("topic:$name").performClick()
                compose.onNodeWithTag("topic-grid").performScrollToNode(hasTestTag("photo:$first"))
                compose.onNode(hasClickAction() and hasAnyAncestor(hasTestTag("photo:$first"))).performClick()
            }
            open("票据")
            compose.onNodeWithText("调整分类").performClick()
            compose.onNodeWithTag("correct:美食").performScrollTo().performClick()
            withTimeout(10_000) { dao.observePhotos().first { rows -> rows.any { it.uri == first && it.categoryOverride == "美食" } } }
            app.scheduler.pause()
            app.scheduler.start(retryErrors = true)
            withTimeout(30_000) { app.scheduler.observe().first { list -> list.isNotEmpty() && list.all { it.state.isFinished } } }
            assertEquals(before.copy(categoryOverride = "美食"), dao.byUri(first))
            assertEquals(twinBefore, dao.byUri(twin))
            assertTrue(app.media.unchanged(before))
            compose.onNodeWithText("AI 内容分类").performClick()
            open("美食")
            compose.onNodeWithText("恢复自动分类").performClick()
            withTimeout(10_000) { dao.observePhotos().first { rows -> rows.any { it == before } } }
            assertEquals(before.sha256, PhotoAnalyzer(app).use { it.fingerprint(before) })
        } finally {
            app.scheduler.pause()
            for (uri in createdUris) app.contentResolver.delete(Uri.parse(uri), null, null)
            dao.removePhotos(createdUris.toList())
        }
    }

    @Test fun cannotDeleteWhenKeeperDisappearsOrIsolationIsStale() = runBlocking {
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        app.scheduler.pause()
        val first = fixture("Screenshot_stale_a.png", imageBytes())
        val other = fixture("Screenshot_stale_b.png", imageBytes())
        val dao = app.database.dao()
        try {
            val rows = app.media.snapshot().filter { it.uri in createdUris }
            val photos = PhotoAnalyzer(app).use { analyzer -> rows.map { analyzer.analyze(it).copy(contrast = 0.0) } }
            dao.putPhotos(photos)
            assertEquals(1, app.contentResolver.delete(Uri.parse(other), null, null))
            val request = testRequest(ActionKind.DELETE, listOf(first))
            try {
                app.safeActions.prepare(request.copy(keepers = listOf(other)))
                fail("指定保留图已消失，拒绝一键删除")
            } catch (e: IllegalArgumentException) { assertTrue(e.message.orEmpty().contains("保留图")) }
            try {
                app.safeActions.prepare(request)
                fail("保留图已消失，不应发起删除")
            } catch (e: IllegalArgumentException) { assertTrue(e.message.orEmpty().contains("保留图")) }
            val photo = photos.single { it.uri == first }
            dao.putQuarantine(Quarantined(first, photo.name, photo.path,
                QUARANTINE_PATH + "missing/", System.currentTimeMillis(), "MOVED"))
            try {
                app.safeActions.prepare(testRequest(ActionKind.DELETE, listOf(first)))
                fail("图片已不在隔离目录，不应发起删除")
            } catch (e: IllegalArgumentException) { assertTrue(e.message.orEmpty().contains("隔离")) }
            assertTrue(app.media.unchanged(photo))
        } finally {
            app.scheduler.pause()
            for (uri in createdUris) {
                if (app.media.path(uri) != null) app.contentResolver.delete(Uri.parse(uri), null, null)
                dao.removeQuarantine(uri)
            }
            dao.removePhotos(createdUris.toList())
        }
    }

    /**
     * 仅在离线专用模拟器创建 1200 万像素 JPEG、长截图、损坏样本和极小缩略图。
     * 损坏文件的内容在第二轮才修好，其他条目的人工分类作为未被重跑的校验标记。
     */
    @Test fun largeImageTallChatAndRecovery() = runBlocking {
        val dao = app.database.dao()
        app.scheduler.pause()
        fun encode(bitmap: Bitmap, format: Bitmap.CompressFormat): ByteArray = try {
            ByteArrayOutputStream().use { out ->
                check(bitmap.compress(format, 92, out))
                out.toByteArray()
            }
        } finally { bitmap.recycle() }

        val test = InstrumentationRegistry.getInstrumentation()
        val sheet = test.context.assets.open("album-bench.jpg").use { android.graphics.BitmapFactory.decodeStream(it) }
        val photo = Bitmap.createBitmap(4000, 3000, Bitmap.Config.RGB_565)
        val source = android.graphics.Rect(sheet.width / 3 + 8, sheet.height / 24, sheet.width / 3 * 2 - 8, sheet.height * 7 / 24)
        Canvas(photo).drawBitmap(sheet, source, android.graphics.Rect(0, 0, 4000, 3000), Paint(Paint.FILTER_BITMAP_FLAG))
        sheet.recycle()
        // 在 EOI 后保留一个测试填充字节，后面可模拟文件等长替换而不损坏图像。
        val jpeg = encode(photo, Bitmap.CompressFormat.JPEG) + byteArrayOf(0)
        val longPage = Bitmap.createBitmap(1080, 12000, Bitmap.Config.RGB_565)
        val canvas = Canvas(longPage)
        canvas.drawColor(0xfff2f2f2.toInt())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 45f }
        // 文字位于中段。只看文件名或顶栏无法判断这是聊天记录。
        listOf("微信聊天", "今天出发吗", "我已到车站", "消息已发送", "语音通话", "对方已撤回一条消息").forEachIndexed { i, text ->
            val y = 5560f + 163f * i
            val left = if (i % 2 == 0) 96f else 408f
            paint.color = if (i % 2 == 0) Color.WHITE else 0xffb3edc2.toInt()
            canvas.drawRoundRect(left, y - 82, left + 560, y + 36, 20f, 20f, paint)
            paint.color = Color.BLACK
            canvas.drawText(text, left + 26, y, paint)
        }
        val screenshot = encode(longPage, Bitmap.CompressFormat.PNG)
        val tiny = encode(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.BLUE) }, Bitmap.CompressFormat.PNG)
        suspend fun scan(stage: String) {
            val start = android.os.SystemClock.elapsedRealtime()
            val wall = System.currentTimeMillis()
            app.scheduler.start(retryErrors = true)
            val status = withTimeout(90_000) {
                dao.observeScan().first { it != null && it.updatedAt >= wall && !it.running &&
                    it.phase.startsWith("扫描完成") }!!
            }
            withTimeout(15_000) { app.scheduler.observe().first { work -> work.all { it.state.isFinished } } }
            val details = dao.allPhotos().filter { it.uri in createdUris }.sortedBy { it.name }
                .joinToString(" ") { "${it.width}x${it.height}=${it.tags.ifBlank { "failed" }}/${it.attempts}" }
            test.sendStatus(0, android.os.Bundle().apply {
                putString("stream", "ALBUM_BENCH PROBE extremes=$stage ms=${android.os.SystemClock.elapsedRealtime()-start} " +
                    "errors=${status.errors} $details\n")
            })
        }
        try {
            val large = fixture("IMG_large.jpg", jpeg, "image/jpeg")
            val twin = fixture("IMG_same.jpg", jpeg, "image/jpeg")
            val tall = fixture("Screenshot_long.png", screenshot)
            val small = fixture("IMG_tiny.png", tiny)
            val broken = fixture("IMG_repair.png", byteArrayOf(0x01, 0x02, 0x03, 0x04))
            kotlinx.coroutines.delay(1400)
            scan("first")
            val initial = dao.allPhotos().filter { it.uri in createdUris }.associateBy { it.uri }
            assertEquals(5, initial.size)
            val target = initial.getValue(broken)
            assertFalse(target.analyzed)
            assertEquals(3, target.attempts)
            assertTrue(target.sha256.isBlank())
            val groups = com.localalbum.analysis.Similarity.groups(initial.values.toList())
            assertTrue(groups.single().members.map { it.uri }.toSet() == setOf(large, twin) && groups.single().exact)
            assertEquals(4000, initial.getValue(large).width)
            assertTrue("风景" in initial.getValue(large).tagList)
            assertTrue(initial.getValue(tall).tagList.containsAll(listOf("截图", "聊天记录")))
            assertTrue(initial.getValue(small).analyzed)
            assertEquals(1, dao.correctCategory(large, initial.getValue(large).sha256, "其他"))
            app.contentResolver.openOutputStream(Uri.parse(broken), "wt")!!.use { it.write(imageBytes(seq = 42)) }
            kotlinx.coroutines.delay(1100)
            scan("repaired")
            assertTrue(dao.byUri(broken)!!.analyzed)
            assertEquals(0, dao.byUri(broken)!!.attempts)
            assertEquals(initial.getValue(large).copy(categoryOverride = "其他"), dao.byUri(large))
            for (uri in listOf(twin, tall, small)) assertEquals(initial.getValue(uri), dao.byUri(uri))
            check(app.contentResolver.update(Uri.parse(large), ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "IMG_renamed.jpg")
            }, null, null) == 1)
            kotlinx.coroutines.delay(900)
            scan("rename")
            val renamed = requireNotNull(dao.byUri(large))
            assertEquals("IMG_renamed.jpg", renamed.name)
            assertEquals("其他", renamed.categoryOverride)
            assertEquals("", dao.byUri(twin)!!.categoryOverride)
            // 分辨率、文件大小、照片像素都没有改变，文件摘要应变化。
            val changed = jpeg.copyOf().apply { this[lastIndex] = 1 }
            app.contentResolver.openOutputStream(Uri.parse(large), "wt")!!.use { it.write(changed) }
            kotlinx.coroutines.delay(1200)
            scan("replace")
            val replacement = requireNotNull(dao.byUri(large))
            assertTrue(replacement.analyzed)
            assertEquals(renamed.size, replacement.size)
            assertNotEquals(renamed.sha256, replacement.sha256)
            assertEquals("", replacement.categoryOverride)
        } finally {
            app.scheduler.pause()
            for (uri in createdUris) app.contentResolver.delete(Uri.parse(uri), null, null)
            dao.removePhotos(createdUris.toList())
            dao.clearCheckpoint()
        }
    }

    /** 仅文件名表明是截图。识别左右交替的日常对话，并排除同色的列表和两列价格表。 */
    @Test fun conversationWithoutKeywordsAndNegativeControls() = runBlocking {
        val dao = app.database.dao()
        app.scheduler.pause()
        val test = InstrumentationRegistry.getInstrumentation()
        val messages = listOf("周六几点出发", "早上八点半", "在哪里集合", "南门入口那边", "我带两瓶水", "那我带点水果")
        fun sample(dark: Boolean, mode: Int): ByteArray {
            val b = Bitmap.createBitmap(1080, 2330, Bitmap.Config.RGB_565)
            val c = Canvas(b)
            c.drawColor(if (dark) 0xff191c1e.toInt() else 0xffeeeeee.toInt())
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 52f }
            val lines = when (mode) {
                3 -> listOf("微信支付", "支付成功", "实付 23 元", "付款金额 23 元", "交易单号 20260308", "消息已发送")
                4 -> listOf("微信", "消息通知", "通知设置", "消息提醒", "群聊通知", "已读消息")
                5 -> listOf("周六几点出发", "上午八点", "发票明天再发", "好收到", "我带两瓶水", "南门见")
                else -> messages
            }
            lines.forEachIndexed { i, msg ->
                val y = 345f + 230f * i
                val right = mode in listOf(0, 5) && i % 2 != 0
                val start = if (right) 935f - p.measureText(msg) else 149f
                p.color = if (dark) 0xff383b3d.toInt() else if (right) 0xffa1ebbb.toInt() else Color.WHITE
                c.drawRoundRect(start - 30, y - 95, start + p.measureText(msg) + 30, y + 40, 16f, 16f, p)
                p.color = if (dark) Color.WHITE else Color.BLACK
                c.drawText(msg, start, y, p)
                if (mode == 2) c.drawText("30.00", 805f, y, p)
            }
            return ByteArrayOutputStream().use { stream ->
                b.compress(Bitmap.CompressFormat.PNG, 100, stream)
                b.recycle()
                stream.toByteArray()
            }
        }
        try {
            val cases = listOf(false to 0, true to 0, false to 1, true to 2, false to 3, false to 4, false to 5)
            val files = cases.mapIndexed { i, (dark, mode) ->
                fixture("Screenshot_layout_$i.png", sample(dark, mode))
            }
            kotlinx.coroutines.delay(900)
            val inventory = app.media.snapshot().filter { it.uri in createdUris }.associateBy { it.uri }
            val rows = PhotoAnalyzer(app).use { analyzer ->
                files.map { analyzer.analyze(inventory.getValue(it)) }
            }
            val tags = rows.map { it.tagList }
            test.sendStatus(0, android.os.Bundle().apply {
                putString("stream", "ALBUM_BENCH PROBE chatLayout=$tags\n")
            })
            assertTrue(tags.all { "截图" in it })
            assertEquals(listOf("聊天记录", "聊天记录", "截图", "截图", "票据", "截图", "聊天记录"),
                tags.map { it.first() })
            val model = ViewModelProvider(compose.activity)[AlbumViewModel::class.java]
            val mistaken = rows[4].copy(tags = "聊天记录|截图", textHints = 9)
            val manual = rows[5].copy(categoryOverride = "票据")
            dao.putPhotos(listOf(mistaken, manual))
            compose.runOnUiThread { model.recheckText(listOf(mistaken, manual), model.scopeId.value) }
            withTimeout(30_000) { dao.observePhotos().first { list -> list.any {
                it.uri == mistaken.uri && it.analyzed && it.tagList.firstOrNull() == "票据"
            } } }
            assertEquals(manual, dao.byUri(manual.uri))
            assertEquals(mistaken.sha256, dao.byUri(mistaken.uri)!!.sha256)
        } finally {
            app.scheduler.pause()
            for (uri in createdUris) app.contentResolver.delete(Uri.parse(uri), null, null)
            dao.removePhotos(createdUris.toList())
            dao.clearCheckpoint()
        }
    }

    @Test fun progressBrowsePauseForegroundAndResume() = runBlocking {
        app.scheduler.pause()
        val dao = app.database.dao()
        val model = ViewModelProvider(compose.activity)[AlbumViewModel::class.java]
        try {
            repeat(204) { i -> fixture("Screenshot_pause_$i.png", imageBytes(seq = i + 1)) }
            kotlinx.coroutines.delay(1100)
            compose.waitUntil(20_000) { !model.scan.value.active }
            compose.onNodeWithText("增量扫描").performClick()
            compose.waitUntil(30_000) {
                val status = model.scan.value.status
                status.running && status.total >= createdUris.size &&
                    status.processed in 1 until status.total &&
                    model.content.value.index.photos.any { it.uri in createdUris && it.analyzed }
            }
            compose.onNodeWithText("离线识别", substring = true).assertExists()
            compose.onNodeWithText("AI 内容分类").performClick()
            compose.onNodeWithTag("category-list").assertExists()
            compose.onNodeWithText("暂停扫描").performClick()
            compose.waitUntil(20_000) { !model.scan.value.active && model.scan.value.status.phase.contains("暂停") }
            val paused = dao.allPhotos().filter { it.uri in createdUris && it.analyzed }
            check(paused.size in 1 until createdUris.size)
            app.scheduler.foreground()
            kotlinx.coroutines.delay(450)
            check(app.scheduler.pausedByUser())
            assertEquals(paused.toSet(), dao.allPhotos().filter { it.uri in createdUris && it.analyzed }.toSet())
            compose.onNodeWithText("按时间").performClick()
            compose.onNodeWithTag("timeline").assertExists()
            compose.onNodeWithText("继续扫描").performClick()
            compose.waitUntil(90_000) {
                !model.scan.value.active && model.scan.value.status.phase == "扫描完成" &&
                    model.content.value.index.photos.count { it.uri in createdUris && it.analyzed } == createdUris.size
            }
            assertFalse(app.scheduler.pausedByUser())
            assertTrue(dao.allPhotos().containsAll(paused))
        } finally {
            if (app.scheduler.pausedByUser()) app.scheduler.resumeByUser()
            app.scheduler.pause()
            for (uri in createdUris) app.contentResolver.delete(Uri.parse(uri), null, null)
            dao.removePhotos(createdUris.toList())
            dao.clearCheckpoint()
        }
    }

    @Test fun changedBytesNeverInheritAnEarlierSelection() = runBlocking {
        app.scheduler.pause()
        val first = fixture("Screenshot_version_a.png", imageBytes())
        val second = fixture("Screenshot_version_b.png", imageBytes())
        val dao = app.database.dao()
        try {
            suspend fun replaceTarget() {
                app.contentResolver.openOutputStream(Uri.parse(second), "wt")!!.use { it.write(imageBytes(tweak = true)) }
                kotlinx.coroutines.delay(500)
            }
            suspend fun index() {
                val rows = app.media.snapshot().filter { it.uri in createdUris }
                val analyzed = PhotoAnalyzer(app).use { analyzer -> rows.map { analyzer.analyze(it) } }
                dao.putPhotos(analyzed)
            }
            suspend fun denied(request: ActionRequest) {
                try {
                    app.safeActions.prepare(request)
                    fail("照片内容已变更，不能按旧勾选发送系统操作")
                } catch (_: IllegalArgumentException) { }
            }
            index()
            val oldRequest = testRequest(ActionKind.DELETE, listOf(second))
            val move = testRequest(ActionKind.QUARANTINE, listOf(second))
            app.safeActions.prepare(move)
            replaceTarget()
            index()
            check(dao.byUri(second)!!.sha256 != oldRequest.versions.single())
            denied(oldRequest)
            val outcome = app.safeActions.afterConsent(move)
            assertEquals(1, outcome.failed)
            assertEquals("Pictures/LocalAlbumTest/", app.media.path(second))
            app.contentResolver.openOutputStream(Uri.parse(second), "wt")!!.use { it.write(imageBytes()) }
            kotlinx.coroutines.delay(500)
            index()
            val fresh = testRequest(ActionKind.QUARANTINE, listOf(second))
            val isolated = app.safeActions.afterConsent(fresh)
            assertEquals(isolated.reason, 1, isolated.succeeded)
            val fromIsolation = testRequest(ActionKind.DELETE, listOf(second))
            app.safeActions.prepare(fromIsolation)
            replaceTarget()
            denied(fromIsolation)
            val restore = app.safeActions.afterConsent(testRequest(ActionKind.RESTORE, listOf(second)))
            assertEquals(1, restore.failed)
            assertTrue(app.media.path(second)!!.startsWith(QUARANTINE_PATH))
            assertEquals("Pictures/LocalAlbumTest/", app.media.path(first))
        } finally {
            app.scheduler.pause()
            for (uri in createdUris) {
                if (app.media.path(uri) != null) app.contentResolver.delete(Uri.parse(uri), null, null)
                dao.removeQuarantine(uri)
            }
            dao.removePhotos(createdUris.toList())
        }
    }

    @Test fun interruptedMoveRecoveredAndRestoreNeverOverwrites() = runBlocking {
        app.scheduler.pause()
        val uri = fixture("recovery_test.png", imageBytes())
        var collision: String? = null
        try {
            val original = "Pictures/LocalAlbumTest/"
            val destination = QUARANTINE_PATH + "recovery-test/"
            val record = Quarantined(uri, "recovery_test.png", original, destination, System.currentTimeMillis())
            app.database.dao().putQuarantine(record)
            app.safeActions.reconcile()
            assertTrue(app.database.dao().quarantine().none { it.uri == uri })
            // 模拟完成文件移动、尚未来得及把 PREPARED 改为 MOVED 就退出进程。
            app.database.dao().putQuarantine(record)
            app.contentResolver.update(Uri.parse(uri), ContentValues().apply {
                put(MediaStore.MediaColumns.RELATIVE_PATH, destination)
            }, null, null)
            app.safeActions.reconcile()
            assertEquals("MOVED", app.database.dao().quarantine().first { it.uri == uri }.state)
            collision = fixture("recovery_test.png", imageBytes(tweak = true))
            val blocked = app.safeActions.afterConsent(testRequest(ActionKind.RESTORE, listOf(uri)))
            assertEquals(1, blocked.failed)
            assertEquals(destination, app.media.path(uri))
            assertNotNull(app.media.path(collision))
            app.contentResolver.delete(Uri.parse(collision), null, null)
            collision = null
            val restored = app.safeActions.afterConsent(testRequest(ActionKind.RESTORE, listOf(uri)))
            assertEquals(1, restored.succeeded)
            assertEquals(original, app.media.path(uri))
        } finally {
            app.scheduler.pause()
            listOfNotNull(uri, collision).forEach { item ->
                if (app.media.path(item) != null) app.contentResolver.delete(Uri.parse(item), null, null)
                app.database.dao().removeQuarantine(item)
            }
            app.database.dao().removePhotos(listOfNotNull(uri, collision))
        }
    }

    /** 在专用 Android 14+ 模拟器仅授予部分照片权限时，验证拒绝恢复且文件不移动。 */
    @Test fun partialRestoreLeavesQuarantinedPhotoUntouched() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("partialRestoreSafety") == "true")
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        check(Build.VERSION.SDK_INT >= 34 && app.media.hasAccess() && !app.media.fullAccess())
        app.scheduler.pause()
        val uri = fixture("partial_restore_test.png", imageBytes())
        val original = app.media.path(uri)!!
        val destination = QUARANTINE_PATH + java.util.UUID.randomUUID() + "/"
        val hidden = "content://media/external_primary/images/media/9223372036854775798"
        try {
            // 构造曾经授权、现已不可见的旧索引。不得出现在分类、时间线或隔离预览。
            val photo = app.media.snapshot().single { it.uri == uri }
            app.database.dao().putPhotos(listOf(photo, photo.copy(uri = hidden, name = "fake-hidden.jpg")))
            app.database.dao().putQuarantine(Quarantined(hidden, "fake-hidden.jpg", original, destination, 1, "MOVED"))
            val viewModel = ViewModelProvider(compose.activity)[AlbumViewModel::class.java]
            compose.runOnUiThread { viewModel.refreshScope(false) }
            compose.waitUntil(20_000) {
                val state = viewModel.content.value
                state.scopeId == viewModel.scopeId.value && state.index.photos.any { it.uri == uri }
            }
            assertFalse(viewModel.content.value.index.photos.any { it.uri == hidden })
            assertFalse(viewModel.content.value.quarantine.any { it.uri == hidden })
            app.contentResolver.update(Uri.parse(uri), ContentValues().apply {
                put(MediaStore.MediaColumns.RELATIVE_PATH, destination)
            }, null, null)
            app.database.dao().putQuarantine(Quarantined(uri, "partial_restore_test.png", original,
                destination, System.currentTimeMillis(), "MOVED"))
            val request = testRequest(ActionKind.RESTORE, listOf(uri))
            var denied = false
            try { app.safeActions.prepare(request) }
            catch (_: IllegalArgumentException) { denied = true }
            assertTrue(denied)
            val result = app.safeActions.afterConsent(request)
            assertEquals(0, result.succeeded)
            assertEquals(1, result.failed)
            assertTrue(result.reason.contains("完整照片访问权限"))
            assertEquals(destination, app.media.path(uri))
            assertTrue(app.database.dao().quarantine().any { it.uri == uri })
        } finally {
            app.scheduler.pause()
            app.database.dao().removeQuarantine(hidden)
            app.database.dao().removePhotos(listOf(hidden))
            if (app.media.path(uri) != null) app.contentResolver.delete(Uri.parse(uri), null, null)
            app.database.dao().removeQuarantine(uri)
            app.database.dao().removePhotos(listOf(uri))
        }
    }

    /** 只在专用模拟器点击媒体系统框，且严格核对本次创建的目标和当前系统应用。 */
    @Test fun buttonsMoveRestoreAndDeleteOnlyGeneratedFixtures() = runBlocking {
        check(Build.HARDWARE in setOf("ranchu", "goldfish") && app.packageName == "com.localalbum")
        val dao = app.database.dao()
        val model = ViewModelProvider(compose.activity)[AlbumViewModel::class.java]
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        app.scheduler.pause()
        val bytes = imageBytes(seq = 57001)
        val first = fixture("Screenshot_ui_a.png", bytes)
        val second = fixture("Screenshot_ui_b.png", bytes)
        val onlyThese = setOf(first, second)
        try {
            kotlinx.coroutines.delay(550)
            // 恢复正常前台调度，校验恢复以后确实由生产扫描器补回索引。
            app.scheduler.foreground()
            withTimeout(30_000) {
                dao.observePhotos().first { rows -> rows.count { it.uri in onlyThese && it.analyzed } == 2 }
            }
            val photos = dao.byUris(onlyThese.toList())
            val target = Similarity.groups(photos).single().members.last().uri
            val keep = onlyThese.single { it != target }
            val expected = photos.first().sha256
            fun select() {
                compose.waitUntil(30_000) {
                    !model.busy.value && !model.scan.value.active && model.content.value.groupsReady &&
                        model.content.value.groups.any { it.members.map { row -> row.uri }.toSet() == onlyThese }
                }
                val group = model.content.value.groups.single { it.members.map { row -> row.uri }.toSet() == onlyThese }
                check(group.exact && group.members.all { it.sha256 == expected && it.uri in createdUris })
                compose.onNodeWithTag("duplicate-list").performScrollToNode(hasTestTag("duplicate-group:${group.key}"))
                val checkbox = isToggleable() and hasAnyAncestor(hasTestTag("photo:$target"))
                compose.onNode(checkbox).assertIsEnabled().assertIsOff().performClick()
                compose.waitForIdle()
                compose.onNode(checkbox).assertIsOn()
                assertEquals(mapOf(target to expected), model.selected.value)
            }
            fun act(label: String, kind: ActionKind, cancel: Boolean = false) {
                check(model.selected.value.keys == setOf(target))
                compose.onNodeWithText(label, useUnmergedTree = true).performClick()
                compose.onNodeWithText("继续").performClick()
                compose.waitUntil(20_000) {
                    model.pending() != null || model.selected.value.isEmpty() && !model.busy.value
                }
                if (model.pending() != null) {
                    compose.waitUntil(20_000) { device.hasObject(By.res("android", "button1")) || model.pending() == null }
                }
                if (model.pending() != null) {
                    check(device.currentPackageName in setOf("com.android.providers.media.module",
                        "com.android.providers.media", "com.google.android.providers.media.module"))
                    val pending = requireNotNull(model.pending())
                    check(pending.kind == kind && pending.uris == listOf(target) && target in createdUris)
                    check(if (kind == ActionKind.RESTORE) pending.isolated else pending.versions.single() == expected)
                    device.findObject(By.res("android", if (cancel) "button2" else "button1")).click()
                }
                compose.waitUntil(30_000) { model.pending() == null && !model.busy.value && !model.scan.value.active }
            }
            compose.onNodeWithText("重复组").performClick()
            select()
            act("一键移入隔离", ActionKind.QUARANTINE)
            assertTrue(app.media.path(target)!!.startsWith(QUARANTINE_PATH))
            compose.waitUntil(15_000) { model.content.value.quarantine.any { it.uri == target } }
            compose.onNodeWithText("隔离 ${model.content.value.quarantine.size}").performClick()
            compose.onNode(isToggleable() and hasAnyAncestor(hasTestTag("photo:$target"))).performClick()
            act("恢复原目录", ActionKind.RESTORE)
            assertEquals("Pictures/LocalAlbumTest/", app.media.path(target))
            compose.onNodeWithText("重复组").performClick()
            select()
            act("删除", ActionKind.DELETE, cancel = true)
            assertNotNull(app.media.path(target))
            act("删除", ActionKind.DELETE)
            assertNull(app.media.path(target))
            assertNotNull(app.media.path(keep))
            assertEquals(expected, PhotoAnalyzer(app).use { it.fingerprint(keep) })
        } finally {
            app.scheduler.pause()
            for (uri in createdUris) {
                if (app.media.path(uri) != null) app.contentResolver.delete(Uri.parse(uri), null, null)
                dao.removeQuarantine(uri)
            }
            dao.removePhotos(createdUris.toList())
        }
    }
}

package com.localalbum

import android.Manifest
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.localalbum.data.ScanConsent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runners.model.Statement

/** 在专用模拟器模拟覆盖升级。旧版已拿到完整权限，1.1 尚未收到用户的扫描选择。 */
class UpgradeConsentTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AlbumApp
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val setup = TestRule { statement, description ->
        object : Statement() {
            override fun evaluate() {
                assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish") && app.packageName == "com.localalbum")
                runBlocking {
                    app.scheduler.pause()
                    app.consent.limitTo(ScanConsent.NONE)
                }
                try {
                    GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES)
                        .apply(compose.apply(statement, description), description).evaluate()
                } finally {
                    runBlocking { app.scheduler.pause(); app.consent.approve(true) }
                }
            }
        }
    }

    @Test fun inheritedPermissionIsNotConsent() = runBlocking {
        assertTrue(app.media.fullAccess())
        assertFalse(app.mayIndex())
        val dao = app.database.dao()
        val before = dao.allPhotos()
        app.scheduler.start(retryErrors = true)
        withTimeout(20_000) {
            dao.observeScan().first { it?.phase == "需要照片读取权限" }
        }
        assertEquals(before, dao.allPhotos())
        compose.onNodeWithTag("timeline").assertDoesNotExist()
        if (Build.VERSION.SDK_INT == 33) {
            compose.onNodeWithText("Android 13 无法只授权部分照片", substring = true).assertExists()
        } else {
            compose.onNodeWithText("可先在系统设置中调整权限", substring = true).assertExists()
        }
        compose.onNodeWithText("开始整理全部照片").performClick()
        compose.waitUntil(15_000) { runBlocking { app.mayIndex() } }
        compose.onNodeWithText("AI 内容分类").assertExists()
        Unit
    }
}

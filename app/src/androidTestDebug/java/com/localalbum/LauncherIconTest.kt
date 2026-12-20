package com.localalbum

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** 检查 Android 实际装载的彩色图标和系统主题图标。只渲染应用资源。 */
class LauncherIconTest {
    @Test fun launcherLoadsBothLayersAndMonochrome() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        assertEquals("聚峰", app.getString(R.string.app_name))
        val icon = app.packageManager.getApplicationIcon(app.packageName) as AdaptiveIconDrawable
        val mono = requireNotNull(icon.monochrome)
        val themed = AdaptiveIconDrawable(android.graphics.drawable.ColorDrawable(Color.rgb(12, 69, 82)), mono)
        for ((name, drawable) in listOf("launcher" to icon, "themed" to themed)) {
            val bitmap = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
            drawable.setBounds(0, 0, 256, 256)
            drawable.draw(Canvas(bitmap))
            assertEquals(255, Color.alpha(bitmap.getPixel(128, 128)))
            assertNotEquals(bitmap.getPixel(128, 20), bitmap.getPixel(128, 115))
            if (Build.HARDWARE in setOf("ranchu", "goldfish") &&
                InstrumentationRegistry.getArguments().getString("render") == "yes") {
                File(app.cacheDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            bitmap.recycle()
        }
    }
}

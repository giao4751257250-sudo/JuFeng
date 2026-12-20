package com.localalbum.analysis

import com.localalbum.data.Photo
import org.junit.Assert.*
import org.junit.Test

class TextRegionTest {
    private fun picture(uri: String, width: Int, height: Int) = Photo(
        uri, "Screenshot_unit.png", "Pictures/", 1, 1, 1, 100, width, height, sha256 = uri,
        contrast = 20.0, analyzed = true, tags = "截图", categoryOverride = "文档", rulesVersion = 3
    )

    @Test fun ordinaryPhotosAndRegularScreenshotsNeverUseTheTallImagePath() {
        for ((w, h) in listOf(4000 to 3000, 1080 to 2460, 1264 to 2780, 8 to 16000, 300 to 1250)) {
            assertFalse(TextRegion.isLong(w, h))
        }
        assertTrue(TextRegion.isLong(1080, 12000))
        assertNull(TextRegion.bestCrop(1080, 12000, 1, 2, intArrayOf(0, 0)))
    }

    @Test fun tracksLightAndDarkWritingNearEitherEndOrTheMiddle() {
        for (center in listOf(18, 237, 535, 1048)) for (paper in listOf(-1, 0)) {
            val pixels = IntArray(96 * 1080) { i ->
                if (i / 96 in center - 10..center + 10 && i % 2 == 0) paper.inv() else paper
            }
            val r = requireNotNull(TextRegion.bestCrop(1080, 12000, 96, 1080, pixels))
            assertEquals(672, r.width)
            assertTrue(r.top >= 0 && r.bottom <= r.height && r.bottom - r.top == 1344)
            assertTrue(center * r.height / 1080 in r.top until r.bottom)
        }
    }

    @Test fun extremeAspectRatiosAreBoundedAndUniformSheetsPreferHeader() {
        val pixels = IntArray(64 * 1024)
        val r = requireNotNull(TextRegion.bestCrop(1080, 70000, 64, 1024, pixels))
        assertEquals(0, r.top)
        assertTrue(r.height <= 16384)
        assertNull(TextRegion.bestCrop(192, Int.MAX_VALUE, 64, 1024, pixels))
        assertNull(TextRegion.bestCrop(Int.MAX_VALUE, Int.MAX_VALUE, 64, 1024, pixels))
        assertEquals(0, requireNotNull(TextRegion.bestCrop(192, 1345, 64, 1024, pixels)).top)
    }

    @Test fun tinyImagesRequireByteForByteEquality() {
        val a = picture("a", 8, 8)
        val b = picture("b", 8, 8)
        assertFalse(Similarity.visuallyClose(a, b))
        assertTrue(Similarity.groups(listOf(a, b)).isEmpty())
        assertTrue(Similarity.groups(listOf(a, b.copy(sha256 = a.sha256))).single().exact)
    }

    @Test fun refreshOnlyRequeuesLongTextAndRetainsManualCorrection() {
        val long = picture("a", 1080, 12000)
        assertFalse(TagRules.refresh(long).analyzed)
        assertEquals("文档", TagRules.refresh(long).categoryOverride)
        assertTrue(TagRules.refresh(long.copy(rulesVersion = TagRules.VERSION)).analyzed)
        assertTrue(TagRules.refresh(long.copy(name = "IMG.jpg", tags = "风景", categoryOverride = "")).analyzed)
        assertTrue(TagRules.refresh(long.copy(height = 2300)).analyzed)
    }
}

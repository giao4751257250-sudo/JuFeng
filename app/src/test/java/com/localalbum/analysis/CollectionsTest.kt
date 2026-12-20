package com.localalbum.analysis

import com.localalbum.data.Photo
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class CollectionsTest {
    private fun item(id: Int, tags: String = "人像", digest: String = "sha$id") =
        Photo("content://test/$id", "IMG_$id.jpg", "DCIM/", 86400000L * id, 42, 2, 123, 200, 300,
            sha256 = digest, tags = tags, analyzed = true, contrast = 22.0)

    @Test fun daysUseLocalMidnightAcrossDstAndKeepOriginalOrder() {
        val zone = java.time.ZoneId.of("America/New_York")
        val moments = listOf("2024-03-11T04:00:00Z", "2024-03-11T03:59:59Z",
            "2024-03-10T06:00:00Z", "2024-03-10T04:59:59Z")
        val photos = moments.mapIndexed { i, instant ->
            item(i).copy(takenAt = java.time.Instant.parse(instant).toEpochMilli())
        }
        val days = Collections.index(photos, zone).days
        assertEquals(listOf(1, 2, 1), days.map { it.photos.size })
        assertEquals(photos, days.flatMap { it.photos })
        assertEquals(2, Collections.index(listOf(item(1).copy(takenAt = Long.MAX_VALUE),
            item(2).copy(takenAt = Long.MIN_VALUE)), ZoneOffset.UTC).days.size)
    }

    @Test fun committedRowsMergeWithoutChangingOrderOrNewerVersions() {
        val base = (1..250).map { item(it).copy(analyzed = it < 20) }
        val timeline = com.localalbum.scan.ScanWindow.Timeline(base)
        val changed = base[75].copy(analyzed = true, tags = "风景")
        val merged = timeline.merge(listOf(base[3].copy(tags = "过时"), changed,
            base[200].copy(analyzed = true, generation = 4), item(400)))
        assertEquals(base.map { it.uri }, merged.map { it.uri })
        assertEquals(changed, merged[75])
        assertEquals(base[3], merged[3])
        assertFalse(merged[200].analyzed)
        assertSame(base, timeline.merge(emptyList()))
        assertFalse(base[75].analyzed)
    }

    @Test fun subjectTagsUseConfidenceAndRealModelVocabulary() {
        val labels = TagRules.parseLabels("Cat:97|Sky:73|Pet:96|Flower:60|malformed")
        assertEquals(setOf("动物"), TagRules.classify("img.jpg", "", labels, 0))
        assertEquals(setOf("花草"), TagRules.classify("img.jpg", "", mapOf("petal" to 98), 0))
        assertEquals(setOf("交通"), TagRules.classify("img.jpg", "", mapOf("vehicle" to 94), 0))
        assertEquals(listOf("建筑", "风景"), TagRules.classify("img.jpg", "",
            mapOf("skyline" to 95, "sky" to 89, "boat" to 77), 0).toList())
    }
    @Test fun receiptAndChatSignalsAreCompactAndIndependent() {
        val hints = TagRules.textHints("微信 语音 已读")
        assertTrue(hints in 1..15)
        assertEquals(listOf("聊天记录", "截图"), TagRules.classify("Screenshot.jpg", "", emptyMap(), hints).toList())
        assertEquals(setOf("其他"), TagRules.classify("img.jpg", "", emptyMap(), hints))
        assertTrue("票据" in TagRules.classify("a.jpg", "", emptyMap(), TagRules.textHints("付款金额  价税合计")))
    }
    @Test fun visualBackgroundDoesNotCreateUnrelatedAlbums() {
        fun classify(labels: String) = TagRules.classify("IMG.jpg", "DCIM/", TagRules.parseLabels(labels), 0)
        assertEquals(setOf("风景"), classify("Waterfall:97|Forest:90|Aircraft:87|Vehicle:75"))
        assertEquals(setOf("花草"), classify("Petal:99|Flower:98|Food:92|Cuisine:90"))
        assertEquals(setOf("自拍", "人像"), classify("Smile:93|Mountain:90|Selfie:86"))
        assertEquals(setOf("截图"), classify("Screenshot:90|Cat:99|Mountain:98|Selfie:89"))
        assertEquals(setOf("文档"), classify("Paper:87|Car:95"))
        assertEquals(setOf("美食"), classify("Food:99|Flower:98|Tree:96"))
    }
    @Test fun skipOcrOnlyForClearVisualSubjects() {
        val photo = item(1)
        val scores = mapOf("mountain" to 87)
        assertFalse(TagRules.needsOcr(photo, scores, false))
        assertTrue(TagRules.needsOcr(photo, scores, true))
        assertTrue(TagRules.needsOcr(photo, scores + ("paper" to 61), false))
        assertTrue(TagRules.needsOcr(photo.copy(path = "Pictures/Screenshots/"), scores, false))
        assertTrue(TagRules.needsOcr(photo, mapOf("mountain" to 69), false))
        assertTrue(TagRules.needsOcr(photo, emptyMap(), false))
    }
    @Test fun preserveLegacySignalsWithoutOcrBody() {
        val old = item(1, "截图|聊天记录").copy(name = "Screenshot_9.jpg")
        val fresh = TagRules.refresh(old)
        assertTrue("聊天记录" in fresh.tagList)
        assertEquals(old.sha256, fresh.sha256)
        assertEquals(TagRules.VERSION, fresh.rulesVersion)
        assertEquals(fresh, TagRules.refresh(fresh))
        assertEquals("动物", TagRules.refresh(item(2, "其他").copy(labels = "Cat:97")).tags)
    }
    @Test fun indexKeepsTimeOrderSeparateFromOverlappingTopics() {
        val selfie = item(2, "自拍|人像")
        val portrait = item(1)
        val index = Collections.index(listOf(selfie, portrait), ZoneOffset.UTC)
        assertEquals(2, index.recognized)
        assertEquals(2, index.days.size)
        assertEquals("1970年1月3日", index.days.first().label)
        assertEquals(2, index.topics.getValue("人像").photos.size)
        assertEquals(selfie, index.topics.getValue("自拍").cover)
        assertEquals(portrait, index.topics.getValue("人像").cover)
    }
    @Test fun skipRepeatedCoversAndDoNotCreateEmptyCategories() {
        val rows = (1..12).map { item(it, "动物", if (it < 10) "same" else "diff$it") }
        val index = Collections.index(rows)
        assertEquals(listOf("动物"), index.topics.keys.toList())
        assertEquals(rows.first(), index.topics.getValue("动物").cover)
        val overlap = Collections.index(listOf(item(10, "自拍|人像", "a"), item(9, "自拍|人像", "a"),
            item(8, "自拍|人像", "b")))
        assertEquals("a", overlap.topics.getValue("自拍").cover.sha256)
        assertEquals("b", overlap.topics.getValue("人像").cover.sha256)
        assertEquals(12, index.photos.size)
    }
    @Test fun failedPendingAndOtherStaySeparate() {
        val rows = listOf(item(1, "其他"), item(2).copy(analyzed = false),
            item(3).copy(analyzed = false, attempts = 3))
        val index = Collections.index(rows)
        assertEquals(1, index.recognized)
        assertEquals(setOf("其他", "待识别", "识别失败"), index.topics.keys)
    }
    @Test fun correctionDoesNotWeakenTextProtectionOrModifyStoredLabels() {
        val row = item(1, "文档|票据").copy(categoryOverride = "美食")
        assertEquals(listOf("美食"), Collections.displayTags(row))
        assertFalse(Similarity.visuallyClose(row, item(2).copy(dHash = 15)))
        assertEquals(listOf("文档", "票据"), Collections.displayTags(row.copy(categoryOverride = "")))
        assertEquals("文档|票据", row.tags)
    }
    @Test(expected = IllegalArgumentException::class)
    fun staleSelectionCannotRemoveANowUniquePhoto() {
        val first = item(1)
        SelectionSafety.validate(setOf(first.uri), Similarity.groups(listOf(first)))
    }
    @Test fun closerVisualMatchWinsRegardlessOfInsertionOrder() {
        val a = item(1).copy(dHash = 0, takenAt = 3)
        val b = item(2).copy(dHash = 255, takenAt = 2)
        val c = item(3).copy(dHash = 63, takenAt = 1)
        assertEquals(listOf(b, c), Similarity.groups(listOf(a, b, c)).single().members)
    }
}

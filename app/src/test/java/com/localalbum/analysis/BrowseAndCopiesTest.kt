package com.localalbum.analysis

import com.localalbum.data.Photo
import com.localalbum.safety.ActionKind
import com.localalbum.safety.ActionRequest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class BrowseAndCopiesTest {
    private fun item(id: Int, digest: String = "a", time: Long = 1000L * id) =
        Photo("content://photo/$id", "$id.jpg", "DCIM/", time, 42, 2, 123, 200, 300,
            sha256 = digest.repeat(64), tags = "自拍|人像", analyzed = true, contrast = 22.0)

    @Test fun strictLocalDayParsing() {
        for (input in listOf("20240229", " 2024-2-29 ", "2024年2月29日", "2024/02/29", "2024.02.29")) {
            assertEquals(LocalDate.of(2024, 2, 29), DateRange.parse(input))
        }
        for (input in listOf("20230229", "20241301", "2024-2/29", "2024-3", "", "00000001", "20240132")) {
            assertNull(DateRange.parse(input))
        }
        assertTrue(runCatching { DateRange(LocalDate.MAX, LocalDate.MIN) }.isFailure)
    }

    @Test fun localDayIsInclusiveAndAscendingReversesWithinTheDay() {
        val instants = listOf("2024-03-01T16:00:00Z", "2024-03-01T15:59:59Z", "2024-02-29T15:59:59Z",
            "2024-02-28T16:00:00Z", "2024-02-28T15:59:59Z")
        val rows = instants.mapIndexed { i, s -> item(i, time = Instant.parse(s).toEpochMilli()) }
        val day = LocalDate.of(2024, 2, 29)
        val index = Collections.index(rows, ZoneId.of("Asia/Shanghai"))
        assertSame(index, index.filtered(null, false))
        val scoped = index.filtered(DateRange(day), true)
        assertEquals(listOf(rows[3], rows[2]), scoped.photos)
        assertEquals(scoped.photos, scoped.topics.getValue("人像").photos)
        assertEquals(listOf(day), scoped.days.map { it.day })
        assertEquals(rows.subList(1, 4), index.filtered(DateRange(day, day.plusDays(1)), false).photos)
        assertTrue(index.filtered(DateRange(day.plusDays(10)), false).photos.isEmpty())
        assertEquals(rows.reversed(), index.filtered(null, true).photos)
    }

    @Test fun primaryCategoryDoesNotChangeStoredTagsOrOverride() {
        val rows = listOf(item(2), item(1).copy(categoryOverride = "建筑"))
        val index = Collections.index(rows)
        val primary = index.filtered(null, false, true)
        assertEquals(setOf("自拍", "建筑"), primary.topics.keys)
        assertEquals(2, primary.topics.values.sumOf { it.photos.size })
        assertEquals(rows.first(), index.topics.getValue("人像").cover)
    }

    @Test fun mixedGroupsNeedAnIndependentKeeperForEachDigest() {
        val rows = listOf(item(1), item(2, "b"), item(3), item(4, "b"), item(5, "c"))
        val plan = ExactCopies.plan(listOf(DuplicateGroup(rows.first(), rows)))
        val request = ActionRequest.forCopies(plan)
        assertEquals(listOf(rows[2].uri, rows[3].uri), request.uris)
        assertEquals(listOf(rows[0].uri, rows[1].uri), request.keepers)
        assertEquals(246L, plan.bytes)
        val inventory = rows.associateBy { it.uri }
        request.verifyCopies(inventory)
        for (stale in listOf(inventory - rows[0].uri, inventory - rows[3].uri,
            inventory + (rows[0].uri to rows[0].copy(sha256 = rows[4].sha256)),
            inventory + (rows[2].uri to rows[2].copy(categoryOverride = "票据")),
            inventory + (rows[3].uri to rows[3].copy(analyzed = false)))) {
            assertTrue(runCatching { request.verifyCopies(stale) }.isFailure)
        }
        assertTrue(runCatching { request.copy(keepers = request.uris) }.isFailure)
        assertTrue(runCatching { request.copy(kind = ActionKind.QUARANTINE) }.isFailure)
    }

    @Test fun paymentChatAndNormalScreensLandInDisjointBuckets() {
        val texts = listOf("微信支付 消息已发送 支付成功 23元", "微信 对方撤回了一条消息 发票周六发送", "消息通知 未读消息")
        val photos = texts.mapIndexed { i, text ->
            item(i).copy(tags = TagRules.tags("Screenshot_$i.png", "", emptySet(), text).joinToString("|"))
        }
        val main = Collections.index(photos, primaryOnly = true)
        assertEquals(3, main.topics.values.sumOf { it.photos.size })
        listOf("票据", "聊天记录", "截图").forEachIndexed { i, name ->
            assertEquals(listOf(photos[i]), main.topics.getValue(name).photos)
            assertTrue(photos[i].recheckable)
            assertFalse(photos[i].copy(categoryOverride = "美食").recheckable)
        }
    }
    @Test fun progressOnlyExposesFullyIndexedCopies() {
        val rows = listOf(item(1), item(2), item(3, "b"), item(4).copy(analyzed = false))
        assertEquals(rows.take(2), ExactCopies.preview(rows).single().members)
        assertTrue(ExactCopies.preview(rows.drop(1)).isEmpty())
    }

    @Test fun skipUnverifiedManualAndVisualOnly() {
        val keep = item(1)
        val rows = listOf(keep, item(2, "b"), item(3).copy(size = 122), item(4).copy(analyzed = false))
        assertTrue(ExactCopies.plan(listOf(DuplicateGroup(keep, rows))).pairs.isEmpty())
        val manual = listOf(item(5).copy(categoryOverride = "美食"), item(6).copy(categoryOverride = "文档"))
        val pair = ExactCopies.plan(listOf(DuplicateGroup(keep, listOf(keep) + manual))).pairs.single()
        assertEquals(keep, pair.remove)
        assertTrue(pair.keep in manual)
    }

    @Test fun limitKeepsFullCountAndNeverDeletesTheLastRemainingFile() {
        val rows = (1..125).map { item(it) }
        val plan = ExactCopies.plan(listOf(DuplicateGroup(rows.first(), rows)))
        assertEquals(124, plan.total)
        assertEquals(100, plan.pairs.size)
        val request = ActionRequest.forCopies(plan)
        request.verifyCopies(rows.associateBy { it.uri })
        assertTrue(request.keepers.all { it == rows.first().uri })
        assertFalse(rows.first().uri in request.uris)
    }
}

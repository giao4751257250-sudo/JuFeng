package com.localalbum.analysis

import com.localalbum.data.Photo
import org.junit.Assert.*
import org.junit.Test

class SimilarityTest {
    private fun photo(id: String, hash: Long = 0, sha: String = id, taken: Long = 1000,
        contrast: Double = 30.0, color: Int = 0x888888, width: Int = 100, tags: String = "风景") =
        Photo("content://test/$id", id, "Pictures/", taken, 1, 1, 100, width, 100,
            sha256 = sha, dHash = hash, contrast = contrast, color = color, tags = tags, analyzed = true)

    @Test fun signedLongDistanceUsesAll64Bits() {
        assertEquals(64, PerceptualHash.distance(0, -1))
        assertEquals(1, PerceptualHash.distance(0, Long.MIN_VALUE))
    }
    @Test fun descendingRowsSetEveryBit() {
        assertEquals(-1L, PerceptualHash.dHash(IntArray(72) { 9 - it % 9 }))
        assertEquals(0L, PerceptualHash.dHash(IntArray(72) { it % 9 }))
    }
    @Test fun exactDuplicatesSurviveLowContrastGuard() {
        val groups = Similarity.groups(listOf(photo("a", sha = "same", contrast = 0.0), photo("b", sha = "same", contrast = 0.0)))
        assertEquals(1, groups.size); assertTrue(groups.single().exact)
    }
    @Test fun solidImagesWithDifferentBytesNeverGroup() {
        assertTrue(Similarity.groups(listOf(photo("a", contrast = 0.0), photo("b", contrast = 0.0))).isEmpty())
    }
    @Test fun unrelatedColorsAndShapesRejected() {
        assertFalse(Similarity.visuallyClose(photo("a"), photo("b", color = 0x111111)))
        assertFalse(Similarity.visuallyClose(photo("a"), photo("b", width = 160)))
    }
    @Test fun similarBurstFormsOneGroup() {
        val groups = Similarity.groups(listOf(photo("a", 0), photo("b", 3), photo("c", 7)))
        assertEquals(3, groups.single().members.size)
        assertFalse(groups.single().exact)
    }
    @Test fun screenshotUsesStrictThreshold() {
        assertTrue(Similarity.visuallyClose(photo("a", tags = "截图"), photo("b", hash = 7, tags = "截图")))
        assertFalse(Similarity.visuallyClose(photo("a", tags = "截图"), photo("b", hash = 15, tags = "截图")))
    }
    @Test fun groupDoesNotExpandThroughSimilarityChain() {
        // 代表 A=0；B 与 A 相差 6 位；C 与 B 相差 6 位但与 A 相差 12 位。
        val groups = Similarity.groups(listOf(photo("a", 0, taken = 3000), photo("b", 63, taken = 2000), photo("c", 4095, taken = 1000)))
        assertEquals(2, groups.single().members.size)
        assertFalse(groups.single().members.any { it.name == "c" })
    }
    @Test fun oldFilterRequiresEveryMemberOldAndHighSimilarity() {
        assertTrue(DuplicateGroup(photo("a"), listOf(photo("a"), photo("b", 3))).oldAndHigh(2000))
        assertFalse(DuplicateGroup(photo("a"), listOf(photo("a"), photo("b", 3, taken = 3000))).oldAndHigh(2000))
        assertFalse(DuplicateGroup(photo("a"), listOf(photo("a"), photo("b", 31))).oldAndHigh(2000))
    }
    @Test fun suggestedKeeperIsHighestResolution() {
        val groups = Similarity.groups(listOf(photo("small", sha = "same"), photo("large", sha = "same", width = 200)))
        assertEquals("large", groups.single().keeper.name)
    }
    @Test fun calendarFilterIncludesOnlyDatesOlderThanThreeMonths() {
        val now = java.time.ZonedDateTime.parse("2024-05-31T08:00:00+08:00")
        val threshold = java.time.Instant.parse("2024-02-29T00:00:00Z").toEpochMilli()
        val cutoff = DuplicateGroup.cutoff(3, now)
        assertEquals(threshold - 1, cutoff)
        val a = photo("old", taken = threshold - 1)
        assertTrue(DuplicateGroup(a, listOf(a, photo("b", taken = threshold - 2))).oldAndHigh(cutoff))
        assertFalse(DuplicateGroup(a, listOf(a, photo("b", taken = threshold))).oldAndHigh(cutoff))
    }
    @Test(expected = IllegalArgumentException::class) fun cannotDeleteEntireGroup() {
        val rows = listOf(photo("a", sha = "same"), photo("b", sha = "same"))
        SelectionSafety.validate(rows.mapTo(HashSet()) { it.uri }, Similarity.groups(rows))
    }
    @Test fun selectingOnlyOtherPhotosPasses() {
        val rows = listOf(photo("a", sha = "same"), photo("b", sha = "same"))
        SelectionSafety.validate(setOf(rows.first().uri), Similarity.groups(rows))
    }
    @Test fun metadataChangeRequiresRescan() {
        val a = photo("a")
        assertTrue(a.sameContent(a.copy(name = "new name")))
        assertFalse(a.sameContent(a.copy(generation = 2)))
        assertFalse(a.sameContent(a.copy(size = 101)))
    }
    @Test fun repeatedHashNodesDoNotCreateStackOverflow() {
        val rows = (0..2000).map { photo("$it", color = if (it % 2 == 0) 0 else 0xFFFFFF) }
        assertEquals(2, Similarity.groups(rows).size)
    }
}

package com.localalbum.analysis

import com.localalbum.data.Photo
import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import kotlin.system.measureNanoTime

class HammingIndexTest {
    private fun sample(id: Int, hash: Long, tagged: Boolean = false, tint: Int = 0x336699): Photo =
        Photo("content://test/$id", "p$id", "DCIM/", 4_000_000_000L - id, 1, 1, 14000, 4000, 3000,
            sha256 = "sha$id", dHash = hash, color = tint, contrast = 27.5,
            tags = if (tagged) "截图" else "风景", analyzed = true)

    // 故意使用简单穷举作为独立参照，逐一校验每个代表、距离阈值和同分选择。
    private fun reference(rows: List<Photo>): List<List<String>> {
        val groups = mutableListOf<MutableList<Photo>>()
        val exact = hashMapOf<String, Int>()
        for (photo in rows) {
            var winner = exact[photo.sha256] ?: -1
            if (winner < 0) {
                var best = Similarity.MAX_DISTANCE + 1
                for ((i, group) in groups.withIndex()) {
                    val keeper = group[0]
                    val d = PerceptualHash.distance(keeper.dHash, photo.dHash)
                    if (d < best && Similarity.visuallyClose(keeper, photo, d)) {
                        best = d
                        winner = i
                    }
                }
            }
            if (winner < 0) {
                winner = groups.size
                groups.add(arrayListOf(photo))
            } else groups[winner].add(photo)
            exact[photo.sha256] = winner
        }
        return groups.filter { it.size > 1 }.map { group -> group.map { it.uri } }.sortedBy { it.first() }
    }

    @Test fun optimizedGroupingMatchesFullSearch() {
        val random = Random(3482)
        for (n in listOf(320, 641, 2500)) {
            val rows = arrayListOf<Photo>()
            while (rows.size < n) {
                val i = rows.size
                val hash = random.nextLong()
                val text = i % 7 == 0
                val color = if (i % 19 == 0) 0x333300 else 0x336699
                rows += sample(i, hash, text, color)
                if (i % 9 == 0) rows += sample(rows.size, hash, text, color).copy(sha256 = "sha$i")
                if (i % 2 == 0) {
                    val bits = (0..63).shuffled(kotlin.random.Random(i))
                    for (distance in 1..8) {
                        val diff = bits.take(distance).fold(0L) { mask, bit -> mask or (1L shl bit) }
                        rows += sample(rows.size, hash xor diff, text, color)
                    }
                }
            }
            val actual = Similarity.groups(rows).map { g -> g.members.map { it.uri } }.sortedBy { it.first() }
            assertEquals(reference(rows), actual)
        }
    }

    @Test fun oneBitPerLaneAndSignedBitsAreReachable() {
        val random = Random(2)
        val rows = (0..900).map { sample(it, random.nextLong()) }.toMutableList()
        val mask = (1L shl 63) or (1L shl 50) or (1L shl 21) or 1L or 16L or 256L
        for (i in 0..899 step 3) rows += sample(rows.size, rows[i].dHash xor mask)
        val actual = Similarity.groups(rows).map { it.members.map(Photo::uri) }.sortedBy { it.first() }
        assertEquals(reference(rows), actual)
        assertEquals(300, actual.size)
    }

    @Test fun largeSyntheticIndex() {
        val random = Random(1988)
        val rows = (0 until 20_000).flatMap { i ->
            val hash = random.nextLong()
            listOf(sample(i * 2, hash), sample(i * 2 + 1, hash xor 7L))
        }
        var total = 0
        val elapsed = measureNanoTime { total = Similarity.groups(rows).sumOf { it.members.size } }
        assertEquals(40_000, total)
        println("40k synthetic grouping ms=${elapsed / 1_000_000}")
    }
    @Test(expected = IllegalStateException::class)
    fun largeGroupingCanBeCancelled() {
        var passes = 0
        Similarity.groups((0..900).map { sample(it, it.toLong()) }) { if (++passes == 2) error("cancel") }
    }
}

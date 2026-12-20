package com.localalbum.analysis

import org.junit.Assert.*
import org.junit.Test

class ChatLayoutTest {
    private fun line(side: Char, row: Int): ChatLayout.Line {
        val start = if (side == 'L') 98 else 452
        return ChatLayout.Line(start, 45 + 89 * row, start + 160, 78 + 89 * row)
    }

    @Test fun acceptsAlternatingMessagesEvenWhenTheTextHasNoAppName() {
        for (pattern in listOf("LRLR", "RLLR", "LLRRLL", "RRLLRRLR")) {
            val rows = pattern.mapIndexed { row, side -> line(side, row) }
            assertTrue(ChatLayout.matches(720, 1280, rows.reversed()))
        }
        val hints = TagRules.textHints("几点出发 明天上午 八点可以吗 可以", conversationLayout = true)
        assertEquals(setOf("聊天记录", "截图"), TagRules.classify("Screenshot_12.jpg", "", emptyMap(), hints))
        assertFalse("聊天记录" in TagRules.classify("IMG_12.jpg", "DCIM/", emptyMap(), hints))
    }

    @Test fun rejectsMenusListsAndTwoColumnPriceTables() {
        for (pattern in listOf("LLLLLL", "RRRRRR", "LRL", "LLLRRR")) {
            val rows = pattern.mapIndexed { row, side -> line(side, row) }
            assertFalse(ChatLayout.matches(720, 1280, rows))
        }
        val rows = (0..8).flatMap { listOf(line('L', it), line('R', it)) }
        assertFalse(ChatLayout.matches(720, 1280, rows))
        val hints = TagRules.textHints("电子发票 价税合计", conversationLayout = true)
        val tags = TagRules.classify("Screenshot_9.jpg", "", emptyMap(), hints)
        assertTrue("票据" in tags && "聊天记录" !in tags)
    }

    @Test fun unevenPriceColumnsStillFormRowsInsteadOfAlternatingBubbles() {
        val rows = "LRLRLR".flatMapIndexed { row, side ->
            val higher = line(side, row)
            val lower = line(if (side == 'L') 'R' else 'L', row)
            listOf(higher, lower.copy(top = lower.top + 18, bottom = lower.bottom + 18))
        }
        assertFalse(ChatLayout.matches(720, 1280, rows))
    }
}

package com.localalbum.analysis

import com.localalbum.data.Photo
import org.junit.Assert.*
import org.junit.Test

class TagRulesTest {
    @Test fun chineseReceiptGetsDocumentAndReceiptTags() {
        val tags = TagRules.tags("a.jpg", "DCIM/", emptySet(), "电子发票 价税合计 付款金额100元")
        assertTrue(tags.containsAll(listOf("文档", "票据")))
    }
    @Test fun chatRequiresScreenshotAndMultipleHints() {
        val tags = TagRules.tags("Screenshot_1.png", "Pictures/Screenshots/", emptySet(), "微信 聊天消息 发送")
        assertTrue(tags.containsAll(listOf("截图", "聊天记录")))
        assertFalse("聊天记录" in TagRules.tags("a.jpg", "DCIM/", emptySet(), "消息"))
    }
    @Test fun portraitIsNotAutomaticallySelfie() {
        assertFalse("自拍" in TagRules.tags("IMG.jpg", "DCIM/", setOf("Person"), ""))
        assertTrue("自拍" in TagRules.tags("selfie.jpg", "DCIM/", setOf("Person"), ""))
    }
    @Test fun modelLabelsMapToFoodAndScenery() {
        assertTrue("美食" in TagRules.tags("a", "", setOf("Food", "Cake"), ""))
        assertTrue("风景" in TagRules.tags("b", "", setOf("Sky", "Mountain"), ""))
    }
    @Test fun unknownContentRemainsOther() {
        assertEquals(setOf("其他"), TagRules.tags("a", "", emptySet(), ""))
    }

    private val sample = Photo("content://test/1", "IMG_1.jpg", "DCIM/Camera/", 1L, 1L, 1L,
        2000L, 1080, 2200, sha256 = "sample", analyzed = true, rulesVersion = 4)

    @Test fun fastScreenshotPathAndClassificationAgreeOnEachSource() {
        assertFalse(TagRules.isScreenshotFile(sample))
        assertFalse(TagRules.isScreenshotFile(sample.copy(path = "Pictures/WeChat/")))
        for (photo in listOf(sample.copy(name = "Screenshot_202606.jpg"),
            sample.copy(name = "Screen_Capture_001.png"), sample.copy(path = "Pictures/Screenshots/"),
            sample.copy(path = "Pictures/截屏/"))) {
            assertTrue(TagRules.isScreenshotFile(photo))
            assertTrue(TagRules.likelyTextFile(photo))
            assertEquals(setOf("截图"), TagRules.classify(photo.name, photo.path, emptyMap(), TagRules.OCR_DONE))
        }
    }

    @Test fun paymentAndNotificationScreensAreNotChatThreads() {
        fun shot(text: String) = TagRules.tags("Screenshot_3.jpg", "", setOf("Text"), text)
        assertEquals(setOf("截图"), shot("微信 消息通知 发送提醒 语音邀请"))
        assertEquals(setOf("截图"), shot("微信 群聊 已读消息"))
        assertEquals(setOf("截图"), shot("微信 语音 未读消息"))
        assertEquals(setOf("截图"), shot("微信 消息已读"))
        assertEquals(setOf("截图"), shot("微信群聊通知 发送"))
        assertEquals(setOf("截图"), shot("微信 48 条未读消息 群聊"))
        assertEquals(setOf("截图", "票据", "文档"), shot("微信支付 消息 已发送 付款金额 23元 交易单号 001"))
        assertEquals(setOf("截图", "票据", "文档"), shot("微信支付 支付成功 ￥ 12.50"))
        assertEquals(setOf("截图", "票据", "文档"), shot("电子发票"))
        assertEquals(setOf("截图", "聊天记录"), shot("微信 对方撤回了一条消息 发票明天再发"))
        assertEquals(setOf("截图"), shot("我的订单 申请发票"))
    }

    @Test fun documentStructureSurvivesScreenshotFastPathAndResistsBackgroundText() {
        fun shot(text: String) = TagRules.tags("截图.jpg", "", emptySet(), text)
        assertEquals(setOf("截图", "文档"), shot("签订合同 甲方 乙方"))
        assertEquals(setOf("截图", "文档"), shot("阅读摘要 第 1 页，共 12 页"))
        assertEquals(setOf("截图"), shot("天气预报".repeat(12)))
        assertEquals(setOf("动物"), TagRules.tags("IMG.jpg", "", setOf("Cat", "Text"), "猫咪日记".repeat(12)))
    }

    @Test fun beachPortraitNeedsCorroborationAndDoesNotInventSelfie() {
        // 来自 1.1 的合成样本，去掉自拍文件名，检验同一张图另存为普通文件时的主体。
        val labels = TagRules.parseLabels("Beach:98|Vacation:92|Smile:90|Skin:89|Mouth:76|Sand:75")
        fun classify(scores: Map<String, Int>) = TagRules.classify("IMG.jpg", "", scores, 0)
        assertEquals(setOf("人像"), classify(labels))
        assertEquals(setOf("风景"), classify(labels - "skin"))
        assertEquals(setOf("风景"), classify(labels - "smile" + ("hair" to 92)))
        assertEquals(setOf("自拍", "人像"), TagRules.classify("Selfie.jpg", "", labels, 0))
    }

    @Test fun upgradeReReadsOnlyUncorrectedConflictingScreenshots() {
        val old = sample.copy(name = "Screenshot.png", tags = "聊天记录|票据|文档|截图", textHints = 15)
        val pending = TagRules.refresh(old)
        assertFalse(pending.analyzed)
        assertEquals(pending, TagRules.refresh(pending))
        assertTrue(TagRules.refresh(old.copy(categoryOverride = "截图")).analyzed)
        assertTrue(TagRules.refresh(old.copy(tags = "聊天记录|截图", textHints = 9)).analyzed)
        assertTrue(TagRules.refresh(sample.copy(textHints = 15)).analyzed)
        assertTrue(TagRules.refresh(old.copy(rulesVersion = 5)).analyzed)
    }
}

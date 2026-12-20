package com.localalbum.analysis

import com.localalbum.data.Photo
import java.util.Locale

/** 标签来自 APK 内置 ML Kit 模型。名称置信度只用于归类，不参与删除判断。 */
object TagRules {
    const val VERSION = 5
    const val PENDING = "待识别"
    const val FAILED = "识别失败"
    const val OTHER = "其他"
    val categories = listOf("人像", "自拍", "风景", "美食", "动物", "花草", "建筑", "交通",
        "截图", "聊天记录", "票据", "文档", OTHER)
    private val visual = mapOf(
        "人像" to setOf("person", "people", "face", "portrait", "smile", "hair", "skin", "baby", "child",
            "eyelash", "human", "beard", "bride", "groom", "grandparent", "laugh", "crowd", "moustache", "selfie"),
        "美食" to setOf("food", "cuisine", "dish", "meal", "fruit", "vegetable", "dessert", "cake", "bread",
            "sushi", "pizza", "bento", "fast food", "hot dog", "cappuccino", "cookie", "pho", "couscous",
            "juice", "cheeseburger", "pie", "gelato", "coffee", "lunch", "supper"),
        "风景" to setOf("landscape", "mountain", "beach", "sky", "forest", "sea", "lake", "waterfall",
            "sunset", "nature", "desert", "jungle", "rainbow", "cliff", "glacier", "river", "canyon", "volcano",
            "dune", "aurora", "prairie", "reef", "field", "iceberg", "park", "moon", "fog", "storm", "underwater"),
        "动物" to setOf("cat", "dog", "pet", "animal", "bird", "butterfly", "insect", "cattle", "bear",
            "turtle", "duck", "horse", "monkey", "penguin", "dalmatian", "basset hound", "sphynx", "gerbil",
            "shetland sheepdog", "cairn terrier", "ragdoll", "waterfowl", "pixie-bob", "crocodile"),
        "花草" to setOf("flower", "flora", "plant", "flowerpot", "garden", "petal", "wreath"),
        "建筑" to setOf("building", "skyline", "skyscraper", "church", "temple", "bridge", "tower", "castle",
            "monument", "palace", "cathedral", "mosque", "lighthouse", "stadium", "ruins", "museum"),
        "交通" to setOf("vehicle", "car", "bus", "van", "train", "bicycle", "motorcycle", "airplane",
            "aircraft", "airliner", "helicopter", "boat", "sailboat", "speedboat", "tractor", "rickshaw")
    )
    private val modelCategory = buildMap {
        visual.forEach { (category, labels) -> labels.forEach { put(it, category) } }
    }
    private val screenshotKeys = listOf("screenshot", "screen_shot", "screen-shot", "screen shot",
        "screen_capture", "screen capture", "截屏", "截图", "截长屏", "屏幕快照")
    private val textFiles = listOf("invoice", "receipt", "scan_", "document", "发票", "小票", "收据", "账单",
        "票据", "扫描", "聊天记录", "文档", "camscanner")
    private val paperLabels = setOf("document", "text", "handwriting", "paper", "receipt", "newspaper",
        "whiteboard", "blackboard", "passport", "presentation")
    private val textLabels = paperLabels + setOf("screenshot", "web page", "menu", "poster", "computer")
    private val receiptHints = listOf("价税合计", "付款金额", "实付", "收款", "小票", "收据", "订单编号", "交易单号",
        "支付成功", "合计金额", "invoice", "subtotal", "receipt", "amountpaid", "totaldue")
    private val receiptNames = listOf("发票", "小票", "收据", "invoice_", "receipt_")
    private val receiptFields = listOf("发票号码", "发票代码", "发票号:", "发票号：", "开票日期")
    private val paid = listOf("支付成功", "付款成功", "付款金额", "交易成功", "实付")
    private val money = Regex("[¥￥][0-9]|[0-9]元")
    private val documentFields = listOf("合同编号", "甲方", "乙方", "签字盖章", "签订日期", "签订地点",
        "摘要", "关键词", "参考文献", "第一章", "第二章")
    private val pageNumbers = Regex("第[0-9]{1,4}页[，,/、·-]?共[0-9]{1,4}页")
    private val faceCues = setOf("person", "people", "face", "portrait", "smile", "child", "baby", "human", "selfie")
    private val chatContexts = listOf("微信", "语音", "聊天", "对方", "消息", "wechat", "whatsapp", "message", "群聊")
    private val chatActions = listOf("发送", "撤回", "按住说话", "转为文字", "send")
    private val notificationMenus = listOf("通知", "提醒", "设置", "免打扰")
    private val spaces = Regex("\\s+")
    // 只保存布尔信号，跨文件复用时重新读取该文件的来源属性，不保存 OCR 正文。
    const val OCR_DONE = 1
    private const val HAS_DOCUMENT = 2
    private const val HAS_RECEIPT = 4
    private const val HAS_CHAT = 8
    private const val STRUCTURED_DOCUMENT = 32
    private fun String.containsPair(words: List<String>): Boolean {
        var found = false
        for (word in words) if (word in this) {
            if (found) return true
            found = true
        }
        return false
    }

    fun textHints(text: String, conversationLayout: Boolean = false): Int {
        val compact = text.replace(spaces, "").lowercase(Locale.ROOT)
        var value = OCR_DONE
        if (compact.isEmpty()) return if (conversationLayout) value or HAS_CHAT else value
        if (compact.length >= 35) value = value or HAS_DOCUMENT
        // 票据结构优先。“微信支付”“消息”会同时出现在支付页，聊天里也常提到发票。
        if (receiptFields.any { it in compact } || compact.containsPair(receiptHints) ||
            "发票" in compact && receiptHints.any { it in compact } ||
            !conversationLayout && paid.any { it in compact } && money.containsMatchIn(compact)) {
            return value or HAS_RECEIPT
        }
        if (compact.containsPair(documentFields) || pageNumbers.containsMatchIn(compact)) {
            return value or STRUCTURED_DOCUMENT
        }
        // 联系人列表、未读数和通知设置不能仅凭“微信 + 消息”算成聊天。
        // 未读消息的尾部也含“已读”。单独出现已读标记不足以证明有对话。
        val voiceRead = "语音" in compact && "已读" in compact && "未读" !in compact
        val dialogue = (voiceRead || chatActions.any { it in compact }) && chatContexts.any { it in compact }
        if (conversationLayout || dialogue && notificationMenus.none { it in compact }) {
            value = value or HAS_CHAT
        } else if ("电子发票" in compact && !conversationLayout) {
            value = value or HAS_RECEIPT
        }
        return value
    }

    private fun meta(photo: Photo) = (photo.name + " " + photo.path).lowercase(Locale.ROOT)
    fun isScreenshotFile(photo: Photo): Boolean = screenshotSource(meta(photo))
    private fun screenshotSource(value: String) = screenshotKeys.any { it in value }
    fun likelyTextFile(photo: Photo): Boolean {
        val value = meta(photo)
        return screenshotSource(value) || textFiles.any { it in value }
    }
    fun needsOcr(photo: Photo, labels: Map<String, Int>, paperLike: Boolean): Boolean {
        if (paperLike || likelyTextFile(photo) || labels.keys.any { it in textLabels }) return true
        // 对没有明确视觉主题的相片保留 OCR，避免漏掉相机拍的纸质票据。
        return labels.none { (key, score) -> key in modelCategory && score >= 78 }
    }
    fun parseLabels(value: String): Map<String, Int> = buildMap {
        if (value.isNotBlank()) for (item in value.split('|')) {
            val key = item.substringBeforeLast(':').lowercase(Locale.ROOT)
            val score = item.substringAfterLast(':').toIntOrNull() ?: continue
            if (key.isNotBlank()) put(key, score)
        }
    }
    fun tags(name: String, path: String, labels: Set<String>, text: String): Set<String> =
        classify(name, path, labels.associate { it.lowercase(Locale.ROOT) to 100 }, textHints(text))

    fun classify(name: String, path: String, scores: Map<String, Int>, hints: Int): Set<String> {
        val meta = "$name $path".lowercase(Locale.ROOT)
        val found = linkedSetOf<String>()
        val screenshot = screenshotSource(meta) || (scores["screenshot"] ?: 0) >= 65
        val receipt = hints and HAS_RECEIPT != 0 || (scores["receipt"] ?: 0) >= 63 ||
            receiptNames.any { it in meta }
        val structured = hints and STRUCTURED_DOCUMENT != 0
        val chat = !receipt && !structured && ((screenshot && hints and HAS_CHAT != 0) || "聊天记录" in meta)
        if (chat) found += "聊天记录"
        if (receipt) found += "票据"
        // 结构明确的资料应当归到文档主分类，截图仍保留为来源标签。
        if (screenshot && structured && !receipt) found += "文档"
        if (screenshot) found += "截图"
        // 截图中文字多不等于文档。合同、论文或页码可独立识别，无须再跑视觉标签模型。
        val document = structured || !screenshot && (
            scores.any { (key, score) -> key != "text" && key in paperLabels && score >= 62 } ||
                (hints and HAS_DOCUMENT != 0 || (scores["text"] ?: 0) >= 62) &&
                scores.none { (key, score) -> key in modelCategory && score >= 78 })
        if (receipt || !chat && document) found += "文档"
        if (found.isEmpty() && ("selfie" in meta || "自拍" in meta || (scores["selfie"] ?: 0) >= 66)) {
            found += "自拍"
            found += "人像"
        }
        // 模型会同时返回主体和背景。只保留一个视觉主体，关联主题必须具有明确关系。
        // 自拍 -> 人像、聊天 -> 截图、票据 -> 文档已在上方处理。建筑可同时是风景照。
        if (found.isNotEmpty()) return found
        val best = mutableMapOf<String, Int>()
        for ((label, score) in scores) {
            val category = modelCategory[label] ?: continue
            if (score < 65) continue
            best[category] = maxOf(score, best[category] ?: 0)
        }
        val subject = best.maxByOrNull { it.value } ?: return setOf(OTHER)
        // 室外人像常同时返回 Beach、Smile、Skin。需有人脸线索和第二个人像信号，
        // 避免仅凭皮肤、头发或低置信度的背景信号覆盖主要分类。
        if (subject.key == "风景" && (best["人像"] ?: 0) >= 78) {
            val people = scores.filter { (key, score) -> score >= 78 && modelCategory[key] == "人像" }
            if (people.size >= 2 && people.keys.any { it in faceCues }) return setOf("人像")
        }
        found += subject.key
        val landscape = best["风景"] ?: 0
        if (subject.key == "建筑" && landscape >= 80 && subject.value - landscape <= 10) found += "风景"
        return found
    }

    /** 1.0 未保存文字，复用它的票据、文档和聊天信号，避免升级后整库重跑模型。 */
    fun refresh(photo: Photo): Photo {
        if (!photo.analyzed) return photo
        // 早期整幅长截图已丢失文字细节。
        if (photo.rulesVersion < 4 && TextRegion.isLong(photo.width, photo.height) &&
            (photo.isTextImage || likelyTextFile(photo))) {
            return photo.copy(analyzed = false, attempts = 0, error = "")
        }
        var hints = photo.textHints
        if (photo.rulesVersion == 0) {
            val old = photo.tagList
            hints = OCR_DONE
            if ("文档" in old) hints = hints or HAS_DOCUMENT
            if ("票据" in old) hints = hints or HAS_RECEIPT
            if ("聊天记录" in old) hints = hints or HAS_CHAT
        }
        // 1.1 没保留 OCR 正文，同时命中票据和聊天时无法还原语境。仅让未纠正的冲突截图重识别。
        if (photo.rulesVersion < 5 && photo.categoryOverride.isEmpty() &&
            hints and HAS_CHAT != 0 && hints and HAS_RECEIPT != 0 &&
            ("截图" in photo.tags || isScreenshotFile(photo))) {
            return photo.copy(analyzed = false, attempts = 0, error = "")
        }
        val tags = classify(photo.name, photo.path, parseLabels(photo.labels), hints)
        return photo.copy(tags = tags.joinToString("|"), textHints = hints, rulesVersion = VERSION)
    }
}

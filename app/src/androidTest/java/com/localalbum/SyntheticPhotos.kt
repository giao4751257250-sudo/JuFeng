package com.localalbum

import android.graphics.*
import java.io.ByteArrayOutputStream

/** 测试图由合成素材和虚构文档生成。打包时只进入测试 APK。 */
object SyntheticPhotos {
    private fun textPage(kind: Int, seq: Int): Bitmap {
        val b = Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(b)
        canvas.drawColor(if (kind == 10) 0xffeef2f2.toInt() else Color.WHITE)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xff1e3733.toInt(); textSize = 43f }
        val lines = when (kind) {
            9 -> listOf("电子发票", "INVOICE RECEIPT", "城市书店  文具部", "编号 100$seq", "Notebook   20.00", "Pen        10.00", "Subtotal   30.00", "价税合计  30 元")
            10 -> listOf("微信聊天", "周六出发去看海吗", "好，上午九点", "消息已发送", "我们在车站见", "给你发一条语音", "刚才的消息已撤回", "发送")
            else -> listOf("读书计划", "READING NOTES", "第一章  大自然的颜色", "记录植物形态与季节变化", "周末观察林间的花和树", "第二章  光与影", "阅读之后写下三个问题", "Page $seq")
        }
        lines.forEachIndexed { i, line ->
            val y = 108f + i * 137
            if (kind == 10 && i in 1..6) {
                p.color = if (i % 2 == 1) Color.WHITE else 0xffc3ebd1.toInt()
                canvas.drawRoundRect(if (i % 2 == 1) 35f else 178f, y - 64, if (i % 2 == 1) 550f else 680f, y + 32, 22f, 22f, p)
            }
            p.color = 0xff22322f.toInt()
            p.isFakeBoldText = i == 0
            canvas.drawText(line, if (kind == 10 && i % 2 == 0 && i in 1..6) 214f else 68f, y, p)
        }
        p.color = 0xff1c705a.toInt()
        canvas.drawRect(60f, 1175f, 550f + seq % 100, 1182f, p)
        return b
    }
    fun sample(sheet: Bitmap, kind: Int, seq: Int): ByteArray {
        val b = if (kind < 9) {
            // 9 个独立题材，模拟连续拍摄、不同压缩质量和不同取景。
            val pad = 3 + (seq * 3) % 38
            val x = (kind % 3) * sheet.width / 3 + pad
            val y = (kind / 3) * sheet.height / 3 + pad
            val edge = sheet.width / 3 - 2 * pad
            val square = Bitmap.createBitmap(sheet, x, y, edge, edge)
            Bitmap.createScaledBitmap(square, 1440, 1440, true).also { square.recycle() }
        } else textPage(kind, seq)
        return ByteArrayOutputStream().use { out ->
            b.compress(Bitmap.CompressFormat.JPEG, 89 + seq % 7, out)
            b.recycle()
            out.toByteArray()
        }
    }
}

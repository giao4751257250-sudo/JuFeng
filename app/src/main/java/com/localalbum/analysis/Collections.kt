package com.localalbum.analysis

import com.localalbum.data.Photo
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 封面与数量都来自同一张有序表，主题可交叉，总张数只按原图计算。 */
data class Topic(val name: String, val photos: List<Photo>, val cover: Photo)
data class Day(val label: String, val photos: List<Photo>, val day: java.time.LocalDate)
data class CollectionIndex(
    val photos: List<Photo> = emptyList(),
    val days: List<Day> = emptyList(),
    val topics: Map<String, Topic> = emptyMap(),
    val recognized: Int = 0,
    val zone: ZoneId = ZoneId.systemDefault()
) {
    /** 复用已分好的日索引，搜索当日不需遍历每张照片，更不需要重读相册。 */
    fun filtered(range: DateRange?, oldest: Boolean, primaryOnly: Boolean = false,
        weekdays: Weekdays = Weekdays.ANY): CollectionIndex {
        val unrestricted = range == null && weekdays.normalized() == Weekdays.ANY
        if (unrestricted && !oldest && !primaryOnly) return this
        // 只在按本机时区分好的日期桶上判断星期，与起止日期取交集，不访问原文件。
        val rows = if (unrestricted) photos else days.flatMap { section ->
            val day = section.day
            if ((range == null || range.contains(day)) && weekdays.matches(day.dayOfWeek)) {
                section.photos
            } else emptyList()
        }
        return Collections.index(if (oldest) rows.asReversed() else rows, zone, primaryOnly)
    }
}

object Collections {
    val subjectNames = listOf("人像", "风景", "美食", "动物", "花草", "自拍", "建筑", "交通")
    val textNames = listOf("截图", "聊天记录", "票据", "文档")
    val restNames = listOf(TagRules.OTHER, TagRules.PENDING, TagRules.FAILED)
    private val dayFormat = DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.CHINA)
    fun displayTags(row: Photo): List<String> = when {
        !row.analyzed && row.attempts >= 3 -> listOf(TagRules.FAILED)
        !row.analyzed -> listOf(TagRules.PENDING)
        row.categoryOverride in TagRules.categories -> listOf(row.categoryOverride)
        else -> row.tagList.filter { it in TagRules.categories }.ifEmpty { listOf(TagRules.OTHER) }
    }

    fun index(ordered: List<Photo>, zone: ZoneId = ZoneId.systemDefault(), primaryOnly: Boolean = false): CollectionIndex {
        val days = linkedMapOf<Long, MutableList<Photo>>()
        val topics = linkedMapOf<String, MutableList<Photo>>()
        val primary = hashMapOf<String, Photo>()
        val parsedTags = hashMapOf<String, List<String>>()
        var dayStart = 0L
        var dayEnd = 0L
        var currentPhotos: MutableList<Photo>? = null
        var count = 0
        for (row in ordered) {
            val second = Math.floorDiv(row.takenAt, 1000L)
            if (currentPhotos == null || second < dayStart || second >= dayEnd) {
                val day = Instant.ofEpochMilli(row.takenAt).atZone(zone).toLocalDate()
                // 以当地午夜为界。跨夏令时的一天并不一定等于 24 小时。
                dayStart = day.atStartOfDay(zone).toEpochSecond()
                dayEnd = day.plusDays(1).atStartOfDay(zone).toEpochSecond()
                currentPhotos = days.getOrPut(day.toEpochDay()) { arrayListOf() }
            }
            currentPhotos.add(row)
            if (row.analyzed) count++
            val tags = if (row.analyzed && row.categoryOverride.isEmpty()) {
                parsedTags.getOrPut(row.tags) { displayTags(row) }
            } else displayTags(row)
            for (tag in tags) {
                if (primaryOnly && tag != tags.first()) break
                topics.getOrPut(tag) { arrayListOf() }.add(row)
                if (row.analyzed && tag == tags.first() && tag !in primary && !row.isTextImage) primary[tag] = row
            }
        }
        val taken = primary.values.mapTo(hashSetOf()) { it.sha256.ifBlank { it.uri } }
        val byName = linkedMapOf<String, Topic>()
        // 主分类照片优先。自拍、聊天记录等重叠分类尽量使用不同的封面。
        for (name in subjectNames + textNames + restNames) {
            val rows = topics[name] ?: continue
            val cover = primary[name] ?: rows.firstOrNull { it.sha256.ifBlank { it.uri } !in taken && !it.isTextImage }
                ?: rows.first()
            taken.add(cover.sha256.ifBlank { cover.uri })
            byName[name] = Topic(name, rows, cover)
        }
        val sections = days.map { (date, list) ->
            java.time.LocalDate.ofEpochDay(date).let { Day(dayFormat.format(it), list, it) }
        }
        return CollectionIndex(ordered, sections, byName, count, zone)
    }
}

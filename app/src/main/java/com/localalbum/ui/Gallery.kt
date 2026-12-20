package com.localalbum.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.localalbum.R
import com.localalbum.analysis.CollectionIndex
import com.localalbum.analysis.Collections
import com.localalbum.analysis.DuplicateGroup
import com.localalbum.analysis.TagRules
import com.localalbum.analysis.Topic
import com.localalbum.data.Photo
import com.localalbum.data.Quarantined

@Composable
internal fun TimeGrid(index: CollectionIndex, state: LazyGridState, scanning: Boolean, preview: (Photo) -> Unit) {
    if (index.photos.isEmpty()) {
        EmptyState(if (scanning) "正在读取照片" else "这里还没有照片", "将显示本机已授权的照片")
        return
    }
    LazyVerticalGrid(GridCells.Adaptive(106.dp), state = state, modifier = Modifier.fillMaxSize().testTag("timeline"),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        for (day in index.days) {
            item(key = "day:${day.label}", span = { GridItemSpan(maxLineSpan) }, contentType = "date") {
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 13.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(7.dp, 16.dp).clip(Shape8).background(Red))
                    Text("${day.label}  ${day.day.dayOfWeek.shortName()}", Modifier.weight(1f).padding(start = 8.dp).semantics { heading() }, fontFamily = TitleFace,
                        fontWeight = FontWeight.Bold, color = Pine, fontSize = 20.sp)
                    Text("${day.photos.size} 张", style = NumberStyle)
                }
            }
            photoRows(day.photos, preview)
        }
    }
}

private fun LazyGridScope.photoRows(rows: List<Photo>, preview: (Photo) -> Unit) {
    items(rows, key = { it.uri }, contentType = { "photo" }) { photo ->
        PhotoTile(photo.uri, photo.generation, onPreview = { preview(photo) }, modifier = Modifier.clip(Shape8))
    }
}

private object TopicCells : GridCells {
    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
        val width = (73 * fontScale.coerceAtLeast(1f)).dp.roundToPx()
        val count = ((availableSize + spacing) / (width + spacing)).coerceIn(2, 4)
        val usable = (availableSize - (count - 1) * spacing).coerceAtLeast(0)
        return List(count) { usable / count + if (it < usable % count) 1 else 0 }
    }
}

@Composable
internal fun Categories(index: CollectionIndex, state: LazyGridState, scanning: Boolean, primaryOnly: Boolean,
    onPrimary: (Boolean) -> Unit, canReview: Boolean, recheck: (List<Photo>) -> Unit, open: (String) -> Unit) {
    if (index.topics.isEmpty()) {
        EmptyState(if (scanning) "正在整理分类" else "还没有分类", "读取照片后，这里会显示分类封面")
        return
    }
    var confirmReview by remember { mutableStateOf(false) }
    val reviewRows = remember(index) { index.photos.filter { it.recheckable } }
    if (confirmReview) AlertDialog(onDismissRequest = { confirmReview = false }, containerColor = Paper,
        title = { Text("重新区分资料？", color = Pine, fontFamily = TitleFace, fontWeight = FontWeight.Bold) },
        text = { Text("复查当前筛选范围内的 ${reviewRows.size} 张截图、聊天记录和票据。保留手动分类，不修改原图。将继续未完成的扫描，可随时暂停。") },
        confirmButton = { TextButton(enabled = canReview && reviewRows.isNotEmpty(), onClick = {
            confirmReview = false
            recheck(reviewRows)
        }) { Text("开始复查") } },
        dismissButton = { TextButton(onClick = { confirmReview = false }) { Text("取消") } })
    val sections = listOf("截图与资料" to Collections.textNames, "人物与生活" to Collections.subjectNames,
        "其他与待处理" to Collections.restNames)
    // 常规手机可在前两行看到 8 个生活主题，系统大字体时自动减少列数。
    LazyVerticalGrid(TopicCells, state = state, modifier = Modifier.fillMaxSize().testTag("category-list"),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
        item(key = "category-mode", span = { GridItemSpan(maxLineSpan) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (primaryOnly) "聊天和票据单独归类" else "同一张照片可有多个标签",
                    Modifier.weight(1f), style = NumberStyle)
                Text("只看主分类", fontSize = 13.sp, modifier = Modifier.padding(end = 6.dp))
                Switch(primaryOnly, onCheckedChange = onPrimary, modifier = Modifier.testTag("primary-only"))
            }
        }
        for ((title, names) in sections) {
            val active = names.mapNotNull(index.topics::get)
            if (active.isEmpty()) continue
            item(key = "section:$title", span = { GridItemSpan(maxLineSpan) }, contentType = "section") {
                Row(Modifier.fillMaxWidth().padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(6.dp, 17.dp).clip(Shape8).background(Red))
                    Text(title, Modifier.weight(1f).padding(start = 8.dp).semantics { heading() }, fontWeight = FontWeight.Bold,
                        fontFamily = TitleFace, color = Pine, fontSize = 21.sp)
                    if (names == Collections.textNames && reviewRows.isNotEmpty()) {
                        TextButton(enabled = canReview, onClick = { confirmReview = true }) { Text("重新区分") }
                    }
                    Text("${active.size} 类", style = NumberStyle)
                }
            }
            items(active, key = { it.name }, contentType = { "topic" }) { topic ->
                Column(Modifier.fillMaxWidth().testTag("topic:${topic.name}")
                    .clickable(onClickLabel = "查看${topic.name}") { open(topic.name) }) {
                    Cover(topic)
                    Column(Modifier.padding(top = 7.dp)) {
                        Text(if (primaryOnly && topic.name == "截图") "普通截图" else topic.name, fontSize = 16.sp,
                            color = Pine, fontFamily = TitleFace, fontWeight = FontWeight.Bold, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, lineHeight = 21.sp)
                        Text("${topic.photos.size} 张", style = NumberStyle)
                    }
                }
            }
        }
        if (index.topics.size > 1) item(span = { GridItemSpan(maxLineSpan) }) {
            Text("点开照片，选择「调整分类」可纠正识别结果。", Modifier.padding(top = 6.dp), color = Muted, fontSize = 13.sp)
        }
    }
}

private data class Symbol(val icon: Int, val background: Color, val tint: Color)
private val textCovers = mapOf(
    "截图" to Symbol(R.drawable.topic_screenshot, Color(0xFFE3EAE5), Color(0xFF28564B)),
    "聊天记录" to Symbol(R.drawable.topic_chat, Color(0xFFD7EAE1), Color(0xFF134F43)),
    "票据" to Symbol(R.drawable.topic_receipt, Color(0xFFF5DFD5), Color(0xFFA23622)),
    "文档" to Symbol(R.drawable.topic_document, Color(0xFFF4E7CE), Color(0xFF84551B))
)

@Composable
private fun Cover(topic: Topic) {
    val symbol = textCovers[topic.name] ?: when {
        topic.name == TagRules.PENDING -> Symbol(R.drawable.nav_time, Ground, Muted)
        topic.name == TagRules.FAILED -> Symbol(R.drawable.nav_topics, Ground, Red)
        topic.cover.isTextImage -> Symbol(R.drawable.nav_topics, Ground, Pine)
        else -> null
    }
    val tile = Modifier.fillMaxWidth().aspectRatio(1f).clip(Shape8)
    // 资料类在总览页不展示聊天或票据正文，进入分类后再加载相应缩略图。
    if (symbol != null) {
        Box(tile.background(symbol.background).border(1.dp, symbol.tint.copy(alpha = 0.13f), Shape8), contentAlignment = Alignment.Center) {
            Icon(painterResource(symbol.icon), null, Modifier.size(35.dp), tint = symbol.tint)
        }
    } else {
        val photo = topic.cover
        LocalPhoto(photo.uri, photo.generation, tile.background(Ground))
    }
}

@Composable
internal fun TopicDetail(name: String, topic: Topic?, names: Set<String>, primaryOnly: Boolean, onCategory: (String?) -> Unit,
    onPreview: (Photo) -> Unit) {
    fun title(tag: String) = if (primaryOnly && tag == "截图") "普通截图" else tag
    val available = remember(names, name) { (names + name).toList() }
    val filters = rememberLazyListState(if (available.indexOf(name) <= 2) 0 else available.indexOf(name) - 1)
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { onCategory(null) }) { Text("‹  全部分类") }
        Spacer(Modifier.weight(1f))
        Text("${title(name)}  ${topic?.photos?.size ?: 0} 张", fontWeight = FontWeight.Bold, fontSize = 17.sp)
    }
    LazyRow(state = filters, contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(available, key = { it }) { label ->
            FilterChip(selected = name == label, onClick = { onCategory(label) }, label = { Text(title(label)) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Pine, selectedLabelColor = Color.White))
        }
    }
    if (topic == null) {
        EmptyState("此分类已无照片", "可切换上方标签，或返回全部分类")
        return
    }
    LazyVerticalGrid(GridCells.Adaptive(106.dp), modifier = Modifier.fillMaxSize().testTag("topic-grid"),
        contentPadding = PaddingValues(start = 3.dp, end = 3.dp, top = 8.dp, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        photoRows(topic.photos, onPreview)
    }
}

@Composable
internal fun PhotoTile(uri: String, generation: Long, onPreview: () -> Unit, modifier: Modifier = Modifier,
    caption: String? = null, kept: Boolean = false, checked: Boolean? = null, enabled: Boolean = true,
    onToggle: (() -> Unit)? = null) {
    Column(modifier.testTag("photo:$uri")) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).background(Ground)) {
            LocalPhoto(uri, generation, Modifier.fillMaxSize().clickable(onClickLabel = "查看照片", onClick = onPreview),
                description = "本机照片")
            if (checked == true) Box(Modifier.matchParentSize().border(3.dp, Pine))
            if (checked != null && onToggle != null) {
                Box(Modifier.align(Alignment.TopEnd).size(48.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(26.dp).clip(Shape8).background(Color.White.copy(alpha = 0.92f)))
                    Checkbox(checked = checked, onCheckedChange = { onToggle() }, enabled = enabled,
                        modifier = Modifier.semantics { contentDescription = if (kept) "勾选建议保留图" else "勾选这张照片" },
                        colors = CheckboxDefaults.colors(uncheckedColor = Muted))
                }
            }
        }
        if (caption != null) Text(caption, Modifier.padding(top = 5.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (kept) Pine else Muted, fontWeight = if (kept) FontWeight.Bold else FontWeight.Normal,
            fontSize = 12.sp, lineHeight = 17.sp)
    }
}

@Composable
internal fun LocalPhoto(uri: String, generation: Long?, modifier: Modifier, full: Boolean = false, description: String? = null) {
    val context = LocalContext.current
    // 同一原图在时间网格和分类封面间复用内存缩略图。相册更新后不能命中旧缓存。
    val request = remember(context, uri, generation, full) {
        val edge = if (full) 1920 else 384
        ImageRequest.Builder(context).data(uri).size(edge, edge)
            // 否则一张超长截图可能按短边填充，解码出数万像素高的缩略图。
            .scale(coil.size.Scale.FIT)
            .diskCachePolicy(CachePolicy.DISABLED)
            .apply {
                if (generation == null) memoryCachePolicy(CachePolicy.DISABLED)
                else memoryCacheKey("$uri@$generation/$edge")
            }
            .crossfade(false).build()
    }
    AsyncImage(model = request, contentDescription = description,
        contentScale = if (full) ContentScale.Fit else ContentScale.Crop, modifier = modifier)
}

@Composable
internal fun Preview(first: Photo?, isolated: Quarantined?, onClose: () -> Unit, group: DuplicateGroup? = null,
    checked: Set<String> = emptySet(), correct: ((Photo, String) -> Unit)? = null) {
    var currentUri by remember(group?.key, first?.uri) { mutableStateOf(first?.uri) }
    val position = remember(group, currentUri) { group?.members?.indexOfFirst { it.uri == currentUri } ?: -1 }
    val photo = group?.members?.getOrNull(position) ?: first
    val uri = photo?.uri ?: isolated?.uri ?: return
    var editing by remember(uri) { mutableStateOf(false) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(photo?.name ?: isolated!!.name, Modifier.weight(1f), fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = onClose) { Text("关闭预览") }
                }
                if (!editing) ZoomPhoto(uri, photo?.generation ?: isolated!!.movedAt, photo,
                    Modifier.fillMaxWidth().weight(1f))
                if (!editing && position >= 0 && group != null) {
                    CompareControls(position, group.members.size, uri == group.keeper.uri, uri in checked) {
                        currentUri = group.members[it].uri
                    }
                    HorizontalDivider(color = Line)
                }
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
                    if (photo != null) {
                        Text(Collections.displayTags(photo).joinToString("  ·  "),
                            fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        val dimensions = if (photo.width > 0 && photo.height > 0) "  ·  ${photo.width} × ${photo.height}" else ""
                        Text("${date(photo.takenAt, true)}  ·  ${bytes(photo.size)}$dimensions", Modifier.padding(top = 4.dp), style = NumberStyle)
                        if (!editing && group != null) Text("双击或双指缩放，切换照片时保留放大位置",
                            Modifier.padding(top = 4.dp), style = NumberStyle)
                        if (photo.analyzed && correct != null) {
                            if (editing) {
                                Text("选择一个分类。只修改本机索引，原图位置不变。", Modifier.padding(vertical = 12.dp), color = Muted)
                                val columns = if (LocalDensity.current.fontScale > 1.1f) 2 else 3
                                for (row in TagRules.categories.chunked(columns)) Row(Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    row.forEach { option ->
                                        FilterChip(selected = option in Collections.displayTags(photo), onClick = { correct(photo, option) },
                                            modifier = Modifier.weight(1f).testTag("correct:$option"), label = { Text(option) },
                                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Pine, selectedLabelColor = Color.White))
                                    }
                                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                                }
                                TextButton(onClick = { editing = false }) { Text("返回预览") }
                            } else Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { editing = true }) { Text("调整分类") }
                                if (photo.categoryOverride.isNotBlank())
                                    TextButton(onClick = { correct(photo, "") }) { Text("恢复自动分类") }
                            }
                        }
                    } else if (isolated != null) {
                        Text("原目录  ${isolated.originalPath}")
                        Text("隔离于 ${date(isolated.movedAt, true)}", style = NumberStyle)
                    }
                }
            }
        }
    }
}

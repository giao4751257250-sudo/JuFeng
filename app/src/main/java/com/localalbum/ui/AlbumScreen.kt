package com.localalbum.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localalbum.R
import com.localalbum.analysis.DuplicateGroup
import com.localalbum.analysis.ExactCopies
import com.localalbum.data.Photo
import com.localalbum.data.Quarantined
import com.localalbum.safety.ActionRequest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val TitleFace = FontFamily(Font(R.font.jufeng_title))
internal val Paper = Color(0xFFFFFDF8)
internal val Gold = Color(0xFFDFC7A1)
internal val Ink = Color(0xFF182321)
internal val Muted = Color(0xFF51615A)
internal val Pine = Color(0xFF173F38)
internal val Ground = Color(0xFFF4F1EA)
internal val Line = Color(0xFFE2DED3)
internal val Red = Color(0xFFAE3726)
internal val Shape8 = RoundedCornerShape(11.dp)
internal val NumberStyle = TextStyle(fontFeatureSettings = "tnum", fontSize = 13.sp, lineHeight = 18.sp, color = Muted)
private val palette = lightColorScheme(primary = Pine, secondary = Ink, onSurface = Ink,
    background = Ground, surface = Paper, surfaceContainer = Paper, error = Red,
    onBackground = Ink, onSurfaceVariant = Muted, outline = Muted, primaryContainer = Color(0xFFDCECE1),
    onPrimaryContainer = Pine, onPrimary = Paper, surfaceTint = Color.Transparent)
private val preciseDate = DateTimeFormatter.ofPattern("yyyy年M月d日  HH:mm", Locale.CHINA)
private val shortDate = DateTimeFormatter.ofPattern("MM月dd日", Locale.CHINA)
internal fun date(ms: Long, details: Boolean = false): String = (if (details) preciseDate else shortDate)
    .format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))
internal fun bytes(size: Long) = when {
    size >= 1048576 -> "%.1f MB".format(Locale.CHINA, size / 1048576.0)
    size >= 1024 -> "%.1f KB".format(Locale.CHINA, size / 1024.0)
    else -> "$size B"
}

private const val TIME = 0
private const val TOPICS = 1
private const val DUPLICATES = 2
private const val ISOLATION = 3
private val navIcons = listOf(R.drawable.nav_time, R.drawable.nav_topics, R.drawable.nav_duplicates, R.drawable.nav_isolation)

@Composable
fun AlbumScreen(model: AlbumViewModel, hasAccess: Boolean, fullAccess: Boolean, systemAccess: Boolean, managePermission: () -> Unit,
    requestPermission: () -> Unit, execute: (ActionRequest) -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(model) { model.messages.collect { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(it) } }
    MaterialTheme(colorScheme = palette) {
        if (hasAccess) Library(model, fullAccess, requestPermission, execute, snackbar)
        else PermissionPage(systemAccess, fullAccess, requestPermission, managePermission)
    }
}

@Composable
private fun Library(model: AlbumViewModel, fullAccess: Boolean, requestPermission: () -> Unit,
    execute: (ActionRequest) -> Unit, snackbar: SnackbarHostState) {
    val content by model.content.collectAsStateWithLifecycle()
    val scopeId by model.scopeId.collectAsStateWithLifecycle()
    val quarantine = content.quarantine
    val scan by model.scan.collectAsStateWithLifecycle()
    val selected by model.selected.collectAsStateWithLifecycle()
    val busy by model.busy.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(TIME) }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    var oldOnly by rememberSaveable { mutableStateOf(false) }
    var months by rememberSaveable { mutableIntStateOf(6) }
    var previewPhoto by remember(scopeId) { mutableStateOf<Photo?>(null) }
    var previewIsolated by remember(scopeId) { mutableStateOf<Quarantined?>(null) }
    var confirm by remember(scopeId) { mutableStateOf<ActionRequest?>(null) }
    val timeScroll = rememberLazyGridState()
    val topicsScroll = rememberLazyGridState()
    val duplicateScroll = rememberLazyListState()
    val isolationScroll = rememberLazyGridState()
    LaunchedEffect(tab) { model.requestGroups(tab == DUPLICATES) }
    if (content.scopeId != scopeId || !fullAccess && scopeId == 0L) {
        Surface(Modifier.fillMaxSize()) { EmptyState("正在核对授权", "只显示已授权的照片") }
        return
    }
    val index = content.index
    val subset = content.filtered
    val options = content.options
    LaunchedEffect(options) {
        if (tab == TIME || tab == TOPICS) {
            timeScroll.requestScrollToItem(0)
            topicsScroll.requestScrollToItem(0)
        }
    }
    val groups = remember(content.groups, oldOnly, months) {
        val cutoff = DuplicateGroup.cutoff(months)
        if (oldOnly) content.groups.filter { it.oldAndHigh(cutoff) } else content.groups
    }
    val copies = remember(groups, content.groupsReady) {
        if (content.groupsReady) ExactCopies.plan(groups) else ExactCopies(emptyList(), 0)
    }
    var review by remember(scopeId, tab, oldOnly, months) { mutableStateOf<ExactCopies?>(null) }
    review?.let { frozen ->
        val valid = !busy && !scan.active && selected.isEmpty() && content.groupsReady && frozen == copies
        ConfirmCopies(frozen, valid, close = { review = null }) {
            review = null
            if (valid) execute(ActionRequest.forCopies(frozen))
        }
    }
    val visibleSelection = remember(tab, selected, groups, quarantine) {
        buildMap<String, String> {
            if (selected.isEmpty()) return@buildMap
            if (tab == ISOLATION) for (row in quarantine) {
                if (selected[row.uri] == row.selectionKey) put(row.uri, row.selectionKey)
            }
            if (tab == DUPLICATES) for (group in groups) for (row in group.members) {
                if (selected[row.uri] == row.sha256) put(row.uri, row.sha256)
            }
        }
    }
    val selectedSet = visibleSelection.keys
    LaunchedEffect(selected, visibleSelection, scan.active, content.groupsReady, busy) {
        if (!busy && !scan.active && model.pending() == null && content.loaded &&
            (tab != DUPLICATES || content.groupsReady) && selected != visibleSelection) {
            model.clearSelection()
            confirm = null
            model.message("所选照片已变化，请重新核对")
        }
    }
    fun changeTab(target: Int) {
        if (busy) return
        if (target == TOPICS) category = null
        tab = target
        model.clearSelection()
    }
    BackHandler(selected.isNotEmpty() || tab == TOPICS && category != null) {
        if (selected.isNotEmpty()) model.clearSelection() else category = null
    }

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }, bottomBar = {
        if (visibleSelection.isNotEmpty()) {
            val legacy = tab == ISOLATION && quarantine.any { it.uri in selectedSet && it.sha256.isEmpty() }
            ActionBar(visibleSelection.size, tab == ISOLATION, !busy && !scan.active, fullAccess, legacy, model::clearSelection) {
                confirm = ActionRequest(it, visibleSelection.keys.toList(), visibleSelection.values.toList())
            }
        } else Navigation(tab, quarantine.size, !busy, ::changeTab)
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            LibraryHeader(index.photos.size, index.recognized, scan, busy, model::scan, model::stop)
            if (!fullAccess) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("仅显示已授权照片", Modifier.weight(1f), color = Muted, fontSize = 13.sp)
                TextButton(onClick = requestPermission) { Text("调整照片访问范围") }
            }
            if (busy && !scan.active) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Pine)
            if ((tab == TIME || tab == TOPICS) && content.loaded && !content.scopeFailed) {
                DateFilter(options, subset.photos.size, model::browse)
            }
            if (content.scopeFailed) {
                EmptyState("暂时无法读取已授权的照片", "请检查照片权限后点增量扫描")
            } else if (!content.loaded && tab != ISOLATION) {
                EmptyState("正在读取相册", "索引保存在这部手机上")
            } else if ((tab == TIME || tab == TOPICS) && options.filtering && subset.photos.isEmpty()) {
                EmptyState("没有符合条件的照片", "换个星期或日期，或清除筛选查看全部已授权照片")
            } else when (tab) {
                TIME -> TimeGrid(subset, timeScroll, scan.active) { previewPhoto = it }
                TOPICS -> {
                    val current = category
                    if (current == null) Categories(subset, topicsScroll, scan.active, options.primaryOnly,
                        { model.browse(options.copy(primaryOnly = it)) }, !busy && !scan.active,
                        { model.recheckText(it, scopeId) }) { category = it }
                    else key(current, options) {
                        TopicDetail(current, subset.topics[current], subset.topics.keys, options.primaryOnly,
                            onCategory = { category = it }, onPreview = { previewPhoto = it })
                    }
                }
                DUPLICATES -> Duplicates(groups, duplicateScroll, oldOnly, months, selectedSet, !busy && !scan.active && content.groupsReady,
                    content.groupsReady, scan.active, model::toggle, model::suggest, copies, reviewCopies = { review = copies },
                    onFilter = { oldOnly = it; model.clearSelection() },
                    onMonths = { months = it; model.clearSelection() },
                    preview = { previewPhoto = it })
                ISOLATION -> Isolation(quarantine, isolationScroll, selectedSet, !busy && !scan.active,
                    model::toggle) { previewIsolated = it }
            }
        }
    }

    confirm?.let { request ->
        val valid = request.uris == visibleSelection.keys.toList() && request.versions == visibleSelection.values.toList() &&
            !busy && !scan.active
        ConfirmAction(request, fullAccess, valid, { confirm = null }) {
            confirm = null
            if (valid) execute(request)
        }
    }
    previewPhoto?.let { photo ->
        val group = if (tab == DUPLICATES) remember(groups, photo.uri, photo.sha256) {
            groups.firstOrNull { group -> group.members.any { it.uri == photo.uri && it.sha256 == photo.sha256 } }
        } else null
        val current = remember(index, photo) { index.photos.firstOrNull { it.uri == photo.uri &&
            it.generation == photo.generation && (!photo.analyzed || it.sha256 == photo.sha256) } }
        if (current != null) Preview(current, null, onClose = { previewPhoto = null },
            group = group, checked = selectedSet) { row, categoryName ->
            previewPhoto = null
            model.correctCategory(row, categoryName)
        } else if (content.loaded) LaunchedEffect(photo) {
            previewPhoto = null
            model.message("照片已变更，请重新预览")
        }
    }
    previewIsolated?.let { record ->
        if (record in quarantine) Preview(null, record, onClose = { previewIsolated = null })
        else if (content.loaded) LaunchedEffect(record) { previewIsolated = null }
    }
}

@Composable
private fun PermissionPage(systemAccess: Boolean, full: Boolean, request: () -> Unit, manage: () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = Ground) {
        Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 40.dp)) {
            Image(painterResource(R.drawable.jufeng_ridge), null, Modifier.fillMaxWidth().aspectRatio(3.7f)
                .clip(RoundedCornerShape(16.dp)), contentScale = ContentScale.FillBounds)
            Text(stringResource(R.string.app_name), Modifier.padding(top = 24.dp), fontSize = 35.sp, fontFamily = TitleFace, color = Pine, fontWeight = FontWeight.Bold)
            Text("按内容找照片，按组整理重复图。", Modifier.padding(top = 8.dp, bottom = 32.dp), color = Muted)
            HorizontalDivider(color = Line)
            Text("照片留在手机上", Modifier.padding(top = 24.dp), fontWeight = FontWeight.SemiBold)
            Text("识别和查重都在本机完成。移动或删除前会再次请你确认。", Modifier.padding(top = 8.dp), color = Muted)
            Text(when {
                full && Build.VERSION.SDK_INT < 34 ->
                    "系统已允许读取全部照片。Android 13 无法只授权部分照片，点下方按钮后才会开始扫描。"
                full -> "系统已允许读取全部照片。点下方按钮后才会开始扫描。只想整理部分照片，可先在系统设置中调整权限。"
                systemAccess -> "系统仅允许访问你选中的照片。确认后开始离线整理。"
                Build.VERSION.SDK_INT < 34 -> "Android 13 需要完整照片权限。允许后会在本机整理全部可见照片。"
                else -> "可以只选部分照片。系统弹窗如提到视频，聚峰也只会读取照片。"
            },
                Modifier.padding(top = 16.dp, bottom = 24.dp), color = Muted)
            Button(onClick = request, shape = Shape8, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
                Text(when {
                    full -> "开始整理全部照片"
                    systemAccess -> "整理已授权照片"
                    else -> "授予照片权限"
                })
            }
            TextButton(onClick = manage, modifier = Modifier.fillMaxWidth()) { Text("在系统设置中调整权限") }
        }
    }
}

@Composable
private fun LibraryHeader(total: Int, recognized: Int, scan: ScanUi, busy: Boolean, start: () -> Unit, pause: () -> Unit) {
    val s = scan.status
    val running = scan.active
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).clip(RoundedCornerShape(15.dp))) {
            Image(painterResource(R.drawable.jufeng_ridge), null, Modifier.matchParentSize(),
                contentScale = ContentScale.FillBounds)
            Row(Modifier.fillMaxWidth().heightIn(min = 84.dp).padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.app_name), fontWeight = FontWeight.Bold, fontSize = 31.sp,
                        fontFamily = TitleFace, color = Paper, letterSpacing = 2.sp, lineHeight = 37.sp, maxLines = 1)
                    Text("影\n集", modifier = Modifier.padding(start = 6.dp).clip(RoundedCornerShape(3.dp))
                        .background(Red).padding(horizontal = 3.dp, vertical = 2.dp), fontSize = 11.sp, lineHeight = 12.sp,
                        fontFamily = TitleFace, color = Paper)
                }
                val caption = when {
                    busy -> "正在核对所选照片"
                    running && s.running && s.total > 0 -> "离线识别  ${s.processed} / ${s.total}"
                    running -> "正在核对相册"
                    s.errors > 0 -> "共 $total 张 · ${s.errors} 张失败"
                    s.phase.contains("暂停") -> "已暂停 · $recognized / $total"
                    s.phase.contains("失败") || s.phase.contains("权限") -> s.phase
                    recognized < total -> "已识别 $recognized / $total"
                    else -> "$total 张照片 · 本机离线"
                }
                Text(caption, style = NumberStyle, color = Color(0xFFFFE7B5), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            FilledTonalButton(onClick = if (running) pause else start, enabled = !busy, shape = Shape8,
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = Color(0xFFFFE8B2), contentColor = Pine),
                contentPadding = PaddingValues(horizontal = 13.dp, vertical = 8.dp)) {
                Text(when {
                    running -> "暂停扫描"
                    s.phase.contains("暂停") -> "继续扫描"
                    else -> "增量扫描"
                }, fontWeight = FontWeight.SemiBold)
            }
        }
        }
        if (running) {
            if (s.total > 0 && s.running)
                LinearProgressIndicator(progress = { (s.processed.toFloat() / s.total).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(), color = Pine, trackColor = Line)
            else LinearProgressIndicator(Modifier.fillMaxWidth(), color = Pine, trackColor = Line)
        }
    }
}

@Composable
private fun Navigation(selected: Int, isolated: Int, enabled: Boolean, choose: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 10.dp, vertical = 6.dp)
        .clip(RoundedCornerShape(15.dp)).background(Paper).border(1.dp, Gold, RoundedCornerShape(15.dp))) {
        Row(Modifier.fillMaxWidth().padding(5.dp).heightIn(min = 54.dp)) {
            listOf("按时间", "AI 内容分类", "重复组", "隔离 $isolated").forEachIndexed { i, label ->
                val chosen = selected == i
                val tint = if (chosen) Paper else Pine
                Column(Modifier.weight(if (i == TOPICS) 1.25f else 1f)
                    .clip(Shape8).background(if (chosen) Pine else Color.Transparent)
                    .selectable(chosen, enabled = enabled, role = Role.Tab, onClick = { choose(i) })
                    .padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(painterResource(navIcons[i]), null, Modifier.size(22.dp), tint = if (chosen) Color(0xFFFFDF9F) else tint)
                    Text(label, Modifier.padding(top = 3.dp), color = tint, fontSize = 14.sp, fontFamily = TitleFace, lineHeight = 18.sp,
                        fontWeight = if (chosen) FontWeight.Bold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
internal fun EmptyState(title: String, hint: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 44.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
        Text(hint, Modifier.padding(top = 6.dp), fontSize = 14.sp, color = Muted)
    }
}

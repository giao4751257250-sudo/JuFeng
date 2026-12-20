package com.localalbum.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localalbum.analysis.DuplicateGroup
import com.localalbum.analysis.ExactCopies
import com.localalbum.data.Photo
import com.localalbum.data.Quarantined
import com.localalbum.safety.ActionKind
import com.localalbum.safety.ActionRequest

@Composable
internal fun Duplicates(groups: List<DuplicateGroup>, scroll: LazyListState, old: Boolean, months: Int,
    selected: Set<String>, enabled: Boolean, ready: Boolean, scanning: Boolean, toggle: (String, String) -> Unit,
    suggest: (DuplicateGroup) -> Unit, copies: ExactCopies, reviewCopies: () -> Unit, onFilter: (Boolean) -> Unit, onMonths: (Int) -> Unit, preview: (Photo) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (ready) "重复与相似  ${groups.size} 组" else "重复与相似", Modifier.weight(1f),
            fontSize = 19.sp, fontFamily = TitleFace, color = Pine, fontWeight = FontWeight.Bold)
        Text("仅老旧高相似组", Modifier.padding(end = 8.dp), fontSize = 13.sp, color = Muted)
        Switch(checked = old, onCheckedChange = onFilter, enabled = enabled)
    }
    if (old) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 16.dp)) {
        items(listOf(3, 6, 12)) { n ->
            FilterChip(selected = months == n, onClick = { onMonths(n) }, enabled = enabled, label = { Text("超过 $n 个月") })
        }
    }
    if (ready && !scanning && copies.pairs.isNotEmpty() && selected.isEmpty()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                val count = if (copies.total > copies.pairs.size) "本批 ${copies.pairs.size} / ${copies.total}" else "${copies.total}"
                Text("$count 张副本 · ${bytes(copies.bytes)}", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text("仅完全重复，每种至少留一张", style = NumberStyle)
            }
            OutlinedButton(onClick = reviewCopies, modifier = Modifier.testTag("delete-exact"), enabled = enabled,
                shape = Shape8, colors = ButtonDefaults.outlinedButtonColors(contentColor = Red)) {
                Text("一键删除副本")
            }
        }
    } else Text(if (scanning) "已找到 ${groups.size} 组完全重复，暂停或完成扫描后可清理" else "点开照片核对细节，每组至少留一张。", Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), style = NumberStyle)
    LazyColumn(Modifier.fillMaxSize().background(Ground).testTag("duplicate-list"), state = scroll,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (scanning && groups.isEmpty()) item { EmptyState("正在查找重复项", "先显示已识别的完整副本，扫描结束后比对相似图") }
        else if (!ready && !scanning) item { EmptyState("正在比对照片", "比对内容和文件摘要") }
        else if (groups.isEmpty()) item {
            EmptyState(if (old) "没有符合条件的组" else "暂无重复组",
                if (old) "试试缩短时间范围" else "扫描后会在这里显示重复或相似照片")
        }
        else items(groups, key = { it.key }) { group ->
            GroupCard(group, selected, toggle, { suggest(group) }, preview, enabled)
        }
    }
}

@Composable
private fun GroupCard(group: DuplicateGroup, selected: Set<String>, toggle: (String, String) -> Unit, suggest: () -> Unit,
    preview: (Photo) -> Unit, enabled: Boolean) {
    // 最后一张从界面直接保护。底层仍会在确认前核验保留图的内容。
    val last = group.members.size <= selected.size + 1 && group.members.count { it.uri !in selected } == 1
    Surface(Modifier.fillMaxWidth().testTag("duplicate-group:${group.key}"), color = Paper, shape = Shape8, border = BorderStroke(1.dp, Line)) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (group.exact) "完全重复" else "视觉相似", Modifier.weight(1f),
                    color = if (group.exact) Ink else Color(0xFF96520D),
                    fontSize = 18.sp, fontFamily = TitleFace, fontWeight = FontWeight.Bold)
                Text("${group.members.size} 张 · 删除可省 ${bytes(group.recoverableBytes)}", style = NumberStyle)
            }
            BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                val tileWidth = if (group.members.size == 2) ((maxWidth - 6.dp) / 2).coerceAtMost(202.dp)
                    else (maxWidth / 2.65f).coerceIn(106.dp, 164.dp)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(group.members, key = { it.uri }) { photo ->
                        val keep = photo.uri == group.keeper.uri
                        PhotoTile(photo.uri, photo.generation, onPreview = { preview(photo) }, modifier = Modifier.width(tileWidth).clip(Shape8),
                            caption = when {
                                last && photo.uri !in selected -> "保留此张"
                                keep -> "建议保留"
                                !group.exact -> "请核对细节"
                                else -> date(photo.takenAt)
                            }, kept = keep,
                            checked = photo.uri in selected, enabled = enabled && (!last || photo.uri in selected),
                            onToggle = { toggle(photo.uri, photo.sha256) })
                    }
                }
            }
            TextButton(onClick = suggest, enabled = enabled, contentPadding = PaddingValues(0.dp)) {
                Text("勾选其他照片，保留推荐图")
            }
        }
    }
}

@Composable
internal fun Isolation(entries: List<Quarantined>, scroll: LazyGridState, selected: Set<String>, enabled: Boolean,
    toggle: (String, String) -> Unit, preview: (Quarantined) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Text("隔离文件夹", fontFamily = TitleFace, color = Pine, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Text("照片保存在 Pictures/LocalAlbumQuarantine/，其他相册仍可能看到。卸载或清除应用数据会丢失原目录记录。",
            Modifier.padding(top = 6.dp), style = NumberStyle)
    }
    if (entries.isEmpty()) {
        EmptyState("隔离文件夹为空", "可先把重复照片移到这里，确认后再处理")
        return
    }
    LazyVerticalGrid(GridCells.Adaptive(100.dp), modifier = Modifier.fillMaxSize(), state = scroll,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items(entries, key = { it.uri }) { item ->
            PhotoTile(item.uri, item.movedAt, onPreview = { preview(item) }, caption = item.name,
                checked = item.uri in selected, enabled = enabled, onToggle = { toggle(item.uri, item.selectionKey) })
        }
    }
}

@Composable
internal fun ActionBar(count: Int, isolated: Boolean, enabled: Boolean, fullAccess: Boolean, legacy: Boolean,
    clear: () -> Unit, choose: (ActionKind) -> Unit) {
    Column(Modifier.fillMaxWidth().background(Paper).navigationBarsPadding()) {
        HorizontalDivider(color = Line)
        if (isolated && (!fullAccess || legacy)) {
            Text(when {
                !fullAccess -> "恢复需完整照片权限，以免覆盖同名文件。"
                else -> "包含旧版隔离记录，请先恢复并重新扫描。"
            }, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp), style = NumberStyle)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("已选 $count 张 · 每批最多 100 张", Modifier.weight(1f), style = NumberStyle)
            TextButton(onClick = clear, enabled = enabled) { Text("取消") }
        }
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { choose(if (isolated) ActionKind.RESTORE else ActionKind.QUARANTINE) },
                enabled = enabled && (!isolated || fullAccess), shape = Shape8, modifier = Modifier.weight(1f)) {
                Text(if (isolated) "恢复原目录" else "一键移入隔离")
            }
            OutlinedButton(onClick = { choose(ActionKind.DELETE) }, shape = Shape8,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Red), enabled = enabled && !legacy) {
                Text("删除")
            }
        }
    }
}

@Composable
internal fun ConfirmAction(request: ActionRequest, full: Boolean, valid: Boolean, close: () -> Unit, submit: () -> Unit) {
    val n = request.uris.size
    val deleting = request.kind == ActionKind.DELETE
    val title = when (request.kind) {
        ActionKind.DELETE -> "确认删除 $n 张？"
        ActionKind.RESTORE -> "恢复原目录？"
        ActionKind.QUARANTINE -> "移入隔离文件夹？"
    }
    val message = if (!valid) "相册正在变化，请取消后重新核对。" else when (request.kind) {
        ActionKind.DELETE -> "系统将删除所选原图，聚峰无法恢复。系统可能隐藏拍摄位置，即使标为完全重复，原图的定位信息也可能不同。请核对后再继续。"
        ActionKind.RESTORE -> "将 $n 张照片移回原目录。遇到同名文件时会停止恢复该照片。"
        ActionKind.QUARANTINE -> "将 $n 张原图移到共享隔离文件夹。隔离不释放空间，之后可恢复。" +
            if (full) "" else "恢复前需要完整照片访问权限以检查同名文件。"
    }
    AlertDialog(onDismissRequest = close, containerColor = Paper, shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
        title = { Text(title, fontWeight = FontWeight.Bold) }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (valid) {
                    // 直接从本地读取勾选图的小预览，避免在不可撤销的确认框看到过期缓存。
                    LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(request.uris, key = { it }) { uri ->
                            LocalPhoto(uri, null, Modifier.size(68.dp).clip(Shape8).background(Ground),
                                description = "本次选中的照片")
                        }
                    }
                    if (n > 3) Text("左右滑动核对全部 $n 张", style = NumberStyle)
                }
                Text(message, color = if (deleting && valid) Red else Ink)
            }
        },
        confirmButton = { TextButton(onClick = submit, enabled = valid) { Text("继续", color = if (!valid) Muted else if (deleting) Red else Pine) } },
        dismissButton = { TextButton(onClick = close) { Text("取消") } })
}

/** 单独预览自动选择，不把批量目标写入手动勾选栏，取消后没有残留选择。 */
@Composable
internal fun ConfirmCopies(plan: ExactCopies, valid: Boolean, close: () -> Unit, submit: () -> Unit) {
    val n = plan.pairs.size
    AlertDialog(onDismissRequest = close, containerColor = Paper,
        title = { Text("确认删除 $n 张副本？", fontWeight = FontWeight.Bold) },
        text = {
            if (!valid) Text("照片或访问范围已变化，请取消并重新核对。", color = Red)
            else LazyColumn(Modifier.testTag("copy-preview"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Text("本批可释放 ${bytes(plan.bytes)}。保留同内容文件，跳过仅视觉相似和手动归类的照片。")
                    if (plan.total > n) Text("还有 ${plan.total - n} 张副本，需另行确认。", color = Pine)
                    Text("删除后聚峰无法恢复。系统可能隐藏定位信息，原图位置数据可能不同。", color = Red,
                        modifier = Modifier.padding(top = 6.dp), fontSize = 14.sp)
                }
                itemsIndexed(plan.pairs, key = { _, pair -> pair.remove.uri }) { i, pair ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        HorizontalDivider(color = Line)
                        Text("${i + 1} / $n", style = NumberStyle)
                        CopyRow(pair.keep, true)
                        CopyRow(pair.remove, false)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = submit, enabled = valid) { Text("继续删除", color = if (valid) Red else Muted) } },
        dismissButton = { TextButton(onClick = close) { Text("取消") } })
}

@Composable
private fun CopyRow(row: Photo, keep: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        LocalPhoto(row.uri, null, Modifier.size(56.dp).clip(Shape8).background(Ground))
        Column(Modifier.weight(1f)) {
            Text((if (keep) "保留" else "删除") + "  " + date(row.takenAt, true),
                fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = if (keep) Pine else Red)
            Text(row.path + row.name, style = NumberStyle)
        }
    }
}

package com.localalbum.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.localalbum.R
import com.localalbum.analysis.DateRange
import com.localalbum.analysis.Weekdays
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val numeric = DateTimeFormatter.BASIC_ISO_DATE
private val short = DateTimeFormatter.ofPattern("M月d日")
private fun DateRange.label(): String = when {
    start == end -> start.toString()
    start.year == end.year -> "$start 至 ${end.format(short)}"
    else -> "$start 至 $end"
}

private val week = DayOfWeek.values().toList()
private const val dayNames = "一二三四五六日"
internal fun DayOfWeek.shortName() = "周" + dayNames[value - 1]

private fun Weekdays.label(): String {
    val days = week.filter { selected(it) }
    return when {
        this == Weekdays.WEEKEND -> "周末（周六、周日）"
        days.size == 6 -> "除${week.single { !selected(it) }.shortName()}外"
        days.size >= 3 && days.last().value - days.first().value == days.size - 1 ->
            "${days.first().shortName()}至${days.last().shortName()}"
        else -> days.joinToString("、") { it.shortName() }
    }
}

@Composable
internal fun DateFilter(options: BrowseOptions, matches: Int, onChange: (BrowseOptions) -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var lastShortcut by rememberSaveable { mutableStateOf<Shortcut?>(null) }
    val byWeekday = options.weekdays != Weekdays.ANY
    val title = options.range?.label() ?: if (byWeekday) options.weekdays.label() else "按日期或星期查找"
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).background(Paper)
        .border(1.dp, Gold).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { editing = true }, modifier = Modifier.weight(1f).testTag("date-search"),
            contentPadding = PaddingValues(horizontal = 4.dp)) {
            Icon(painterResource(R.drawable.nav_time), null, Modifier.size(19.dp))
            Spacer(Modifier.width(7.dp))
            Text(title, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
        VerticalDivider(Modifier.height(24.dp), color = Gold)
        TextButton(onClick = { onChange(options.copy(oldest = !options.oldest)) }, modifier = Modifier.testTag("date-order")) {
            Text(if (options.oldest) "最早在前 ↑" else "最新在前 ↓", color = Ink)
        }
    }
    if (options.filtering) Row(Modifier.fillMaxWidth().background(Ground).padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val summary = if (byWeekday && options.range != null) "${options.weekdays.label()} · 找到 $matches 张"
            else "找到 $matches 张 · 时间与分类"
        Text(summary, style = NumberStyle, modifier = Modifier.weight(1f))
        TextButton(onClick = { onChange(options.copy(range = null, weekdays = Weekdays.ANY)) },
            modifier = Modifier.testTag("clear-dates")) {
            Text(if (byWeekday) "清除筛选" else "清除日期")
        }
    }
    if (editing) DateQuery(options, lastShortcut, close = { editing = false }) { range, weekdays, shortcut ->
        lastShortcut = shortcut
        onChange(options.copy(range = range, weekdays = weekdays))
        editing = false
    }
}

@Composable
private fun WeekdayPicker(days: Weekdays, change: (Weekdays) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("星期", color = Ink, fontWeight = FontWeight.SemiBold)
        Text("  可多选", style = NumberStyle, modifier = Modifier.weight(1f))
        TextButton(onClick = { change(Weekdays.WEEKEND) }, modifier = Modifier.testTag("weekend")) {
            Text("选周末")
        }
        TextButton(onClick = { change(Weekdays.ANY) }, modifier = Modifier.testTag("any-weekday")) {
            Text("不限")
        }
    }
    // 窄屏与大字体分两排，每个选项保持至少 48 dp 的触控高度。
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= (48 * LocalDensity.current.fontScale.coerceAtLeast(1f) * 7).dp) 7 else 4
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (part in week.chunked(columns)) {
                Row(Modifier.fillMaxWidth()) {
                    for (day in part) {
                        val chosen = days.selected(day)
                        val weekend = Weekdays.WEEKEND.selected(day)
                        Box(Modifier.weight(1f).heightIn(min = 48.dp).testTag("weekday-${day.value}")
                            .semantics { contentDescription = "星期" + dayNames[day.value - 1] }
                            .toggleable(value = chosen, role = Role.Checkbox) { change(days.toggle(day)) }
                            .padding(2.dp).clip(Shape8).background(if (chosen) Pine else Ground)
                            .padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                            Text(day.shortName(), fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                                color = if (chosen) Paper else if (weekend) Red else Pine)
                        }
                    }
                    if (part.size < columns) Spacer(Modifier.weight((columns - part.size).toFloat()))
                }
            }
        }
    }
}

private enum class Shortcut(val title: String) {
    ALL("不限日期"), THIS_WEEK("本周"), LAST_WEEK("上周"), TODAY("今天"), SEVEN("近 7 天"), THIRTY("近 30 天");

    fun range(today: LocalDate): DateRange? = when (this) {
        ALL -> null
        THIS_WEEK -> DateRange.weekOf(today)
        LAST_WEEK -> DateRange.weekOf(today.minusWeeks(1))
        TODAY -> DateRange(today)
        SEVEN -> DateRange(today.minusDays(6), today)
        THIRTY -> DateRange(today.minusDays(29), today)
    }
}

@Composable
private fun DateQuery(initial: BrowseOptions, lastShortcut: Shortcut?, close: () -> Unit,
    apply: (DateRange?, Weekdays, Shortcut?) -> Unit) {
    // 单独保存草稿。点取消或点遮罩时，不把未提交的星期写回时间线。
    var from by rememberSaveable { mutableStateOf(initial.range?.start?.format(numeric).orEmpty()) }
    var until by rememberSaveable { mutableStateOf(initial.range?.takeIf { it.start != it.end }?.end?.format(numeric).orEmpty()) }
    var mask by rememberSaveable { mutableIntStateOf(initial.weekdays.bits) }
    val days = Weekdays.restore(mask)
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    // 周日时「本周」和「近 7 天」日期相同。只标记实际点过的快捷项。
    var shortcut by rememberSaveable {
        mutableStateOf(if (initial.range == null) Shortcut.ALL else lastShortcut?.takeIf {
            it.range(LocalDate.now()) == initial.range
        })
    }
    fun selectShortcut(item: Shortcut) {
        shortcut = item
        val range = item.range(LocalDate.now())
        from = range?.start?.format(numeric).orEmpty()
        until = range?.takeIf { it.start != it.end }?.end?.format(numeric).orEmpty()
        error = null
    }
    fun search() {
        val a = DateRange.parse(from)
        val b = if (until.isBlank()) a else DateRange.parse(until)
        val selected = days.normalized()
        when {
            from.isBlank() && until.isBlank() -> apply(null, selected, Shortcut.ALL)
            a == null -> error = "请输入有效日期，例如 20260308"
            b == null -> error = "结束日期无效，可留空只查当天"
            b.isBefore(a) -> error = "结束日期不能早于起始日期"
            a == b && !selected.matches(a.dayOfWeek) -> error = "这天是${a.dayOfWeek.shortName()}，请调整星期或选「不限日期」"
            else -> apply(DateRange(a, b), selected, shortcut)
        }
    }
    // 软键盘出现时只滚动中间表单，底部「查找」和错误提示始终在键盘上方。
    Dialog(onDismissRequest = close, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false
    )) {
        Surface(Modifier.safeDrawingPadding().imePadding().widthIn(max = 472.dp).fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
            shape = RoundedCornerShape(24.dp), color = Paper) {
            val focus = LocalFocusManager.current
            Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("按日期或星期查找", Modifier.weight(1f), fontSize = 21.sp, color = Pine,
                        fontFamily = TitleFace, fontWeight = FontWeight.Bold)
                    TextButton(onClick = { focus.clearFocus(); mask = 0; selectShortcut(Shortcut.ALL) }) { Text("重置") }
                }
                HorizontalDivider(color = Line)
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    WeekdayPicker(days) { focus.clearFocus(); mask = it.bits; error = null }
                    Text("例如只选周六，日期留空，就能查所有周六。", style = NumberStyle, modifier = Modifier.padding(top = 8.dp))
                    Text("日期范围", color = Ink, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 18.dp, bottom = 6.dp))
                    for (row in Shortcut.values().toList().chunked(3)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (item in row) {
                                val active = item == shortcut
                                OutlinedButton(modifier = Modifier.weight(1f).semantics { selected = active }, shape = Shape8,
                                    contentPadding = PaddingValues(horizontal = 3.dp, vertical = 6.dp),
                                    border = BorderStroke(1.dp, if (active) Pine else Line),
                                    colors = ButtonDefaults.outlinedButtonColors(containerColor = if (active)
                                        MaterialTheme.colorScheme.primaryContainer else Paper),
                                    onClick = { focus.clearFocus(); selectShortcut(item) }) {
                                    Text(item.title)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    fun changeDate(first: Boolean, text: String) {
                        if (first) from = text else until = text
                        error = null
                        shortcut = if (from.isBlank() && until.isBlank()) Shortcut.ALL else null
                    }
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        if (maxWidth >= (295 * LocalDensity.current.fontScale).dp) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                DateField(from, true, Modifier.weight(1f), ::search) { changeDate(true, it) }
                                DateField(until, false, Modifier.weight(1f), ::search) { changeDate(false, it) }
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                DateField(from, true, Modifier.fillMaxWidth(), ::search) { changeDate(true, it) }
                                DateField(until, false, Modifier.fillMaxWidth(), ::search) { changeDate(false, it) }
                            }
                        }
                    }
                    Text("输入 8 位年月日。只填起始日期查当天。", style = NumberStyle,
                        modifier = Modifier.padding(top = 8.dp, bottom = 12.dp))
                }
                if (error != null) Text(error.orEmpty(), color = Red, fontSize = 14.sp, modifier = Modifier.padding(vertical = 4.dp))
                HorizontalDivider(color = Line)
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = close, modifier = Modifier.weight(1f)) { Text("取消") }
                    Button(onClick = ::search, shape = Shape8, modifier = Modifier.weight(1.7f).testTag("apply-dates")) {
                        Text("查找")
                    }
                }
            }
        }
    }
}

@Composable
private fun DateField(value: String, first: Boolean, modifier: Modifier, search: () -> Unit, change: (String) -> Unit) {
    OutlinedTextField(value, { change(it.take(16)) },
        modifier.testTag(if (first) "date-start" else "date-end"),
        label = { Text(if (first) "起始日期" else "结束日期（选填）", fontSize = 14.sp) },
        placeholder = { Text(if (first) "20260308" else "20260331") }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { search() }))
}

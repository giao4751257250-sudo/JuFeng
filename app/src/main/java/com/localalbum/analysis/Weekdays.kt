package com.localalbum.analysis

import java.time.DayOfWeek

/** 周一到周日依次占低七位。只保存星期选择，不保存搜索结果或图片。 */
@JvmInline
value class Weekdays private constructor(val bits: Int) {
    fun selected(day: DayOfWeek) = bits and bit(day) != 0
    fun toggle(day: DayOfWeek) = Weekdays(bits xor bit(day))

    // 编辑时保留七天全选的勾选状态。提交后全选与未选择都表示不限星期。
    fun normalized() = if (bits == ALL) ANY else this
    fun matches(day: DayOfWeek) = bits == 0 || selected(day)

    companion object {
        private const val ALL = 0b1111111
        private fun bit(day: DayOfWeek) = 1 shl (day.value - 1)
        val ANY = Weekdays(0)
        val WEEKEND = Weekdays(bit(DayOfWeek.SATURDAY) or bit(DayOfWeek.SUNDAY))
        fun restore(value: Int?) = if (value != null && value in 0..ALL) Weekdays(value) else ANY
    }
}

package com.foldledger.util

import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * 记账节奏（v16.11）：连续记账天数、本月记账天数、最近一次记账时间。
 *
 * 只统计**有流水的自然日**，同一天记 5 笔算 1 天 —— 这是"习惯"的度量，
 * 不是"勤奋"的度量。连续天数不因今天还没记而断：今天没到 24 点之前，
 * 只记到昨天为止仍然算连续（否则每天早上一打开 App 就看到归零，很挫败）。
 */
object LedgerRhythm {

    data class Rhythm(
        /** 连续记账天数（0 = 断了或从没记过） */
        val streak: Int = 0,
        /** 本月有记账的天数 */
        val daysThisMonth: Int = 0,
        /** 最近一次记账的时间戳，null = 一笔都没有 */
        val lastAt: Long? = null
    )

    fun compute(occurredAt: List<Long>, now: Long): Rhythm {
        if (occurredAt.isEmpty()) return Rhythm()
        val days = occurredAt.asSequence()
            .map { DateExt.startOfDay(it) }
            .distinct()
            .sortedDescending()
            .toList()
        if (days.isEmpty()) return Rhythm()

        val today = DateExt.startOfDay(now)
        val dayMs = TimeUnit.DAYS.toMillis(1)

        // 起点：今天记过就从今天算；没记过则从昨天算（今天还有机会补）
        var cursor: Long
        var streak = 0
        if (days[0] == today) {
            cursor = today
            streak = 1
        } else if (days[0] == today - dayMs) {
            cursor = today - dayMs
            streak = 1
        } else {
            cursor = days[0]
            streak = 0
        }
        if (streak > 0) {
            val rest = days.drop(1)
            for (d in rest) {
                cursor -= dayMs
                if (d == cursor) streak++ else break
            }
        }

        val monthStart = DateExt.startOfMonth(now)
        val daysThisMonth = days.count { it >= monthStart }

        return Rhythm(
            streak = streak,
            daysThisMonth = daysThisMonth,
            lastAt = occurredAt.maxOrNull()
        )
    }

    /** 本月剩余天数（含今天），用于「每天还能花」 */
    fun daysLeftInMonth(now: Long): Int {
        val c = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val today = c.get(Calendar.DAY_OF_MONTH)
        val last = c.getActualMaximum(Calendar.DAY_OF_MONTH)
        return (last - today + 1).coerceAtLeast(1)
    }
}

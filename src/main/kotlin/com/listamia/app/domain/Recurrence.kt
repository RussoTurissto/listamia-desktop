package com.listamia.app.domain

import com.listamia.app.data.TaskEntity
import com.listamia.app.data.TaskStatus
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.temporal.ChronoUnit

enum class RepeatRule(val label: String) {
    NONE("Без повторения"), DAILY("Ежедневно"), WEEKLY("Еженедельно"),
    MONTHLY("Ежемесячно"), YEARLY("Ежегодно"),
    MONTHLY_DAY("По числу месяца"), MONTHLY_WEEKDAY("По дню недели месяца"), MONTHLY_LAST("Последний день месяца")
}

object Recurrence {
    // repeatDays is a weekday bitmask for WEEKLY, a date (1..31) for MONTHLY_DAY,
    // and ordinal*7 + weekdayIndex for MONTHLY_WEEKDAY (ordinal 0..4 = first..last).
    // Existing rows use only the original rule names; their interpretation is unchanged.
    val monthlyRules = setOf("MONTHLY", "MONTHLY_DAY", "MONTHLY_WEEKDAY", "MONTHLY_LAST")

    fun validPattern(rule: String, interval: Int, days: Int): Boolean =
        RepeatRule.entries.any { it.name == rule } && interval in 1..999 && when(rule) {
            "WEEKLY" -> days in 1..127
            "MONTHLY_DAY" -> days in 1..31
            "MONTHLY_WEEKDAY" -> days in 0..34
            else -> true
        }

    internal fun monthlyDate(rule: String, days: Int, anchor: LocalDate, month: YearMonth): LocalDate = when(rule) {
        "MONTHLY_LAST" -> month.atEndOfMonth()
        "MONTHLY_DAY" -> month.atDay(minOf(days, month.lengthOfMonth()))
        "MONTHLY_WEEKDAY" -> {
            val ordinal = days / 7
            val weekday = java.time.DayOfWeek.of(days % 7 + 1)
            if (ordinal == 4) month.atEndOfMonth().with(java.time.temporal.TemporalAdjusters.previousOrSame(weekday))
            else month.atDay(1).with(java.time.temporal.TemporalAdjusters.dayOfWeekInMonth(ordinal + 1, weekday))
        }
        else -> month.atDay(minOf(anchor.dayOfMonth, month.lengthOfMonth()))
    }

    // Candidate generation jumps directly between recurrence periods, including long intervals.
    // The same matcher is used by the preview, calendar, overdue list and stored instances.
    fun nextDates(rule: String, interval: Int, days: Int, anchor: LocalDate,
        untilDay: Long? = null, count: Int? = null, limit: Int = 5): List<LocalDate> {
        if (rule == "NONE" || !validPattern(rule, interval, days) || limit <= 0 ||
            (count != null && count <= 0)) return emptyList()
        val result = mutableListOf<LocalDate>()
        val wanted = minOf(limit, count ?: limit)
        val step = interval.toLong()
        for (period in 0L..wanted.toLong()) {
            val candidates = when {
                rule == "DAILY" -> listOf(anchor.plusDays(period * step))
                rule == "WEEKLY" -> {
                    val monday = anchor.minusDays((anchor.dayOfWeek.value - 1).toLong()).plusWeeks(period * step)
                    (0..6).filter { days and (1 shl it) != 0 }.map { monday.plusDays(it.toLong()) }
                }
                rule in monthlyRules -> listOf(monthlyDate(rule, days, anchor, YearMonth.from(anchor).plusMonths(period * step)))
                rule == "YEARLY" -> listOf(anchor.plusYears(period * step))
                else -> emptyList()
            }
            for (date in candidates) {
                if (date < anchor) continue
                if (untilDay != null && date.toEpochDay() > untilDay) return result
                result += date
                if (result.size == wanted) return result
            }
        }
        return result
    }

    fun matches(series: TaskEntity, day: LocalDate): Boolean {
        val anchor = LocalDate.ofEpochDay(series.dateEpochDay)
        if (day < anchor || !validPattern(series.repeatRule, series.repeatInterval, series.repeatDays)) return false
        if (series.repeatUntilDay?.let { day.toEpochDay() > it } == true) return false
        val interval = series.repeatInterval.toLong()
        val matching = when (series.repeatRule) {
            "DAILY" -> ChronoUnit.DAYS.between(anchor, day) % interval == 0L
            "WEEKLY" -> {
                val monday = anchor.minusDays((anchor.dayOfWeek.value - 1).toLong())
                val week = ChronoUnit.DAYS.between(monday, day) / 7
                week % interval == 0L && (series.repeatDays and (1 shl (day.dayOfWeek.value - 1))) != 0
            }
            in monthlyRules -> ChronoUnit.MONTHS.between(YearMonth.from(anchor), YearMonth.from(day)) % interval == 0L &&
                day == monthlyDate(series.repeatRule, series.repeatDays, anchor, YearMonth.from(day))
            "YEARLY" -> (day.year - anchor.year).toLong() % interval == 0L && day.month == anchor.month &&
                day.dayOfMonth == minOf(anchor.dayOfMonth, day.lengthOfMonth())
            else -> false
        }
        if (!matching) return false
        val limit = series.repeatCount ?: return true
        val ordinal = when (series.repeatRule) {
            "DAILY" -> ChronoUnit.DAYS.between(anchor, day) / interval + 1
            in monthlyRules -> ChronoUnit.MONTHS.between(YearMonth.from(anchor), YearMonth.from(day)) / interval + 1 -
                if (monthlyDate(series.repeatRule, series.repeatDays, anchor, YearMonth.from(anchor)) < anchor) 1 else 0
            "YEARLY" -> (day.year - anchor.year).toLong() / interval + 1
            "WEEKLY" -> {
                val monday = anchor.minusDays((anchor.dayOfWeek.value - 1).toLong())
                val week = ChronoUnit.DAYS.between(monday, day) / 7
                val startIndex = anchor.dayOfWeek.value - 1
                val endIndex = day.dayOfWeek.value - 1
                val mask = series.repeatDays and 127
                fun count(from: Int, to: Int): Long =
                    (from..to).count { (mask and (1 shl it)) != 0 }.toLong()
                if (week == 0L) count(startIndex, endIndex)
                else count(startIndex, 6) + (week / interval - 1) * Integer.bitCount(mask) + count(0, endIndex)
            }
            else -> return false
        }
        return ordinal <= limit
    }

    fun occurrenceId(seriesId: String, day: Long) = "$seriesId:$day"

    fun instance(series: TaskEntity, day: Long): TaskEntity = series.copy(
        id = occurrenceId(series.id, day), dateEpochDay = day,
        repeatRule = "NONE", repeatInterval = 1, repeatDays = 0, repeatUntilDay = null, repeatCount = null,
        seriesId = series.id, occurrenceDay = day, status = TaskStatus.PLANNED,
        checklistData = TaskChecklist.reset(series.checklistData),moveHistory=""
    )

    fun effectiveStatus(task: TaskEntity, now: LocalDateTime): TaskEntity {
        val today = now.toLocalDate().toEpochDay()
        val deadline = task.endMinute ?: task.startMinute.takeIf{task.durationDays==0}
        val overdue = task.endDay() < today || (task.endDay() == today &&
            deadline != null && deadline < now.hour * 60 + now.minute)
        return if (task.status == TaskStatus.PLANNED && overdue) task.copy(status = TaskStatus.NOT_DONE) else task
    }

    fun tasksOn(rows: List<TaskEntity>, day: LocalDate, now: LocalDateTime): List<TaskEntity> {
        val epoch = day.toEpochDay()
        val exceptions = rows.filter { it.seriesId != null }.map { it.id }.toHashSet()
        val seriesIds = rows.filter { it.repeatRule != "NONE" }.map { it.id }.toHashSet()
        val direct = rows.filter { it.repeatRule == "NONE" && !it.cancelled && epoch in it.dateEpochDay..it.endDay() &&
            (it.seriesId == null || it.seriesId in seriesIds) }
        val generated = rows.asSequence().filter { it.repeatRule != "NONE" }.flatMap{series->
            (maxOf(series.dateEpochDay,epoch-series.durationDays)..epoch).asSequence()
                .filter{matches(series,LocalDate.ofEpochDay(it))}
                .map{instance(series,it)}
        }.filter { it.id !in exceptions }.toList()
        return (direct + generated).map { effectiveStatus(it, now) }
    }

    fun unfinished(rows: List<TaskEntity>, now: LocalDateTime): List<TaskEntity> =
        (overdue(rows, now) + tasksOn(rows, now.toLocalDate(), now).filter { it.status == TaskStatus.NOT_DONE })
            .distinctBy { it.id }
            .sortedWith(compareBy<TaskEntity> { it.dateEpochDay }.thenByDescending { it.priority }
                .thenBy { it.startMinute ?: Int.MAX_VALUE }.thenBy { it.title }.thenBy { it.id })

    fun markedDays(rows: List<TaskEntity>, month: YearMonth, now: LocalDateTime): Set<LocalDate> =
        (1..month.lengthOfMonth()).map(month::atDay).filter { tasksOn(rows, it, now).isNotEmpty() }.toSet()

    fun overdue(rows: List<TaskEntity>, now: LocalDateTime): List<TaskEntity> {
        val today = now.toLocalDate().toEpochDay()
        val exceptions = rows.filter { it.seriesId != null }.map { it.id }.toHashSet()
        val seriesIds = rows.filter { it.repeatRule != "NONE" }.map { it.id }.toHashSet()
        val direct = rows.filter { it.repeatRule == "NONE" && !it.cancelled && it.endDay() < today &&
            (it.seriesId == null || it.seriesId in seriesIds) }
        val generated = rows.filter { it.repeatRule != "NONE" }.flatMap { series ->
            (series.dateEpochDay until today-series.durationDays).asSequence()
                .filter { matches(series, LocalDate.ofEpochDay(it)) }
                .map { instance(series, it) }.filter { it.id !in exceptions }.toList()
        }
        return (direct + generated).map { effectiveStatus(it, now) }
            .filter { it.status == TaskStatus.PLANNED || it.status == TaskStatus.NOT_DONE }
            .sortedByDescending { it.dateEpochDay }
    }
}

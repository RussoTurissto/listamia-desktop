package com.listamia.app.ui

import com.listamia.app.data.*
import com.listamia.app.domain.Recurrence
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class DiaryDayPage(
    val day:LocalDate,
    val title:String,
    val tasks:List<TaskEntity>,
    val categories:List<DiaryCategory>,
    val sections:List<Pair<String,List<TaskEntity>>>,
    val attachmentCounts:Map<String,Int>,
    val note:String?,
    val ready:Boolean
) {
    val completed get()=tasks.count{it.status==TaskStatus.DONE}
}
private val dayLocale=Locale.forLanguageTag("ru-RU")
private val dayFormatter=DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy",dayLocale)

internal fun diaryDayPage(day:LocalDate,snapshot:DiaryDaySnapshot?,now:LocalDateTime):DiaryDayPage {
    val categories=snapshot?.categories.orEmpty()
    val tasks=Recurrence.tasksOn(snapshot?.rows.orEmpty(),day,now)
        .sortedWith(compareBy<TaskEntity>{it.status==TaskStatus.DONE}.thenBy{it.startMinute?:1440}.thenBy{it.createdAtEpochMillis})
    val known=categories.map{it.id}.toSet()
    val grouped=tasks.filterNot{it.priority}.groupBy{if(it.categoryKey() in known)it.categoryKey() else it.category.name}
    val sections=listOf("Приоритетные" to tasks.filter{it.priority})+categories.map{it.title to grouped[it.id].orEmpty()}
    return DiaryDayPage(day,day.format(dayFormatter).replaceFirstChar{it.titlecase(dayLocale)},tasks,categories,sections,
        snapshot?.attachmentCounts.orEmpty(),snapshot?.takeIf{it.day==day}?.note,snapshot!=null)
}

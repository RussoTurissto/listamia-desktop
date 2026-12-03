package com.listamia.app.data

import java.time.LocalDate

/** The note is scoped to this date; task and catalog data can serve all dates. */
internal data class DiaryDaySnapshot(
    val day:LocalDate,
    val rows:List<TaskEntity>,
    val categories:List<DiaryCategory>,
    val attachmentCounts:Map<String,Int>,
    val note:String
)

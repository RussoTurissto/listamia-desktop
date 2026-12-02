package com.listamia.app.data

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.util.UUID

@Serializable
enum class TaskCategory { WORK, PERSONAL }
@Serializable
enum class TaskStatus { PLANNED, NOT_DONE, MISSED, DONE }

// Logical fields mirror Android 0.9.1; the physical desktop database is independent.
@Serializable
data class TaskEntity(
    val id: String,
    val dateEpochDay: Long,
    val title: String,
    val category: TaskCategory,
    val priority: Boolean = false,
    val status: TaskStatus = TaskStatus.PLANNED,
    val startMinute: Int? = null,
    val endMinute: Int? = null,
    val description: String = "",
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val repeatRule: String = "NONE",
    val repeatInterval: Int = 1,
    val repeatDays: Int = 0,
    val seriesId: String? = null,
    val occurrenceDay: Long? = null,
    val cancelled: Boolean = false,
    val repeatUntilDay: Long? = null,
    val repeatCount: Int? = null,
    val reminderOffsets: String? = null,
    val reminderMinute: Int? = null,
    val checklistData: String = "",
    val customCategoryId: String? = null,
    val durationDays: Int = 0,
    val moveHistory: String = ""
) {
    fun endDay(): Long = dateEpochDay + durationDays
    fun categoryKey(): String = customCategoryId ?: category.name
    companion object {
        fun create(day: LocalDate, title: String, category: TaskCategory, priority: Boolean = false,
                   description: String = "", now: Long = System.currentTimeMillis()): TaskEntity =
            TaskEntity(UUID.randomUUID().toString(), day.toEpochDay(), title.trim(), category, priority,
                description = description, createdAtEpochMillis = now, updatedAtEpochMillis = now)
    }
}
@Serializable
data class DailyNoteEntity(val dateEpochDay: Long, val content: String = "", val updatedAtEpochMillis: Long)
@Serializable
data class AttachmentEntity(val id: String, val owner: String, val name: String, val mime: String,
                            val bytes: Long, val addedAt: Long)

data class DiaryCategory(val id: String, val title: String, val color: Int?) {
    val builtIn get() = TaskCategory.entries.any { it.name == id }
}

package com.listamia.app

import com.listamia.app.data.*
import com.listamia.app.domain.Recurrence
import com.listamia.app.domain.TaskChecklist
import java.nio.file.Files
import java.time.LocalDate
import kotlin.test.*

class DiaryStoreTest {
    @Test fun persistenceAndUnicode() {
        val dir = Files.createTempDirectory("listamia-test")
        try {
            val path = dir.resolve("diary.db")
            val day = LocalDate.of(2026,12,1)
            val task = TaskEntity.create(day,"Проверить проект",TaskCategory.WORK,true,"Описание",100L)
            DiaryStore(path).apply {
                save(task)
                saveNote(DailyNoteEntity(day.toEpochDay(),"Русский текст",101L))
                setPreference("theme","DARK")
            }
            val reopened = DiaryStore(path)
            assertEquals(listOf(task),reopened.tasks())
            assertEquals("Русский текст",reopened.note(day.toEpochDay())?.content)
            assertEquals("DARK",reopened.preference("theme"))
            reopened.save(task.copy(status = TaskStatus.DONE,updatedAtEpochMillis = 200L))
            assertEquals(TaskStatus.DONE,reopened.tasks().single().status)
            reopened.delete(task)
            assertTrue(reopened.tasks().isEmpty())
        } finally { dir.toFile().deleteRecursively() }
    }
    @Test fun recurrenceMatchesAndroidSemantics() {
        val day = LocalDate.of(2026,12,1)
        val checklist = TaskChecklist.encode(listOf(TaskChecklist.newItem("Пункт").copy(done = true)))
        val series = TaskEntity.create(day,"Повтор",TaskCategory.PERSONAL).copy(repeatRule = "DAILY",repeatInterval = 2,checklistData = checklist)
        assertTrue(Recurrence.matches(series,day.plusDays(2)))
        assertFalse(Recurrence.matches(series,day.plusDays(1)))
        val occurrence = Recurrence.instance(series,day.plusDays(2).toEpochDay())
        assertEquals(series.id,occurrence.seriesId)
        assertFalse(TaskChecklist.decode(occurrence.checklistData).single().done)
    }
    @Test fun blankTitleRejected() {
        val dir = Files.createTempDirectory("listamia-test")
        try {
            val store = DiaryStore(dir.resolve("diary.db"))
            assertFailsWith<IllegalArgumentException> { store.save(TaskEntity.create(LocalDate.now()," ",TaskCategory.PERSONAL)) }
            assertTrue(store.tasks().isEmpty())
        } finally { dir.toFile().deleteRecursively() }
    }
}

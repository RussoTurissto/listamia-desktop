package com.listamia.app

import com.listamia.app.data.*
import com.listamia.app.ui.diaryDayPage
import java.nio.file.Files
import java.time.*
import kotlin.test.*

class DiaryDayNavigationTest {
    @Test fun projectedDayNeverReusesPreviousNoteOrTasks() {
        val dir=Files.createTempDirectory("day-navigation")
        try {
            val store=DiaryStore(dir.resolve("diary.db"))
            val a=LocalDate.of(2026,12,31);val b=a.plusDays(1);val c=b.plusDays(1)
            val one=TaskEntity.create(a,"Old day",TaskCategory.WORK)
            val two=TaskEntity.create(b,"New day",TaskCategory.WORK).copy(status=TaskStatus.DONE)
            store.save(one);store.save(two)
            store.saveNote(DailyNoteEntity(a.toEpochDay(),"Note A",1L))
            store.saveNote(DailyNoteEntity(b.toEpochDay(),"Note B",2L))
            val now=a.atTime(8,0)
            val old=store.readDaySnapshot(a)
            assertEquals("Note A",diaryDayPage(a,old,now).note)
            val immediate=diaryDayPage(b,old,now)
            assertEquals(b,immediate.day)
            assertTrue(immediate.title.contains("1 января 2027"))
            assertEquals(listOf(two.id),immediate.tasks.map{it.id})
            assertEquals(1,immediate.completed)
            assertNull(immediate.note)
            val fresh=store.readDaySnapshot(b)
            assertEquals("Note B",diaryDayPage(b,fresh,now).note)
            val empty=diaryDayPage(c,fresh,now)
            assertTrue(empty.tasks.isEmpty());assertNull(empty.note)
            assertEquals("",diaryDayPage(c,store.readDaySnapshot(c),now).note)
            // A late B response cannot put B's note into A's page.
            assertNull(diaryDayPage(a,fresh,now).note)
            assertEquals(listOf(one.id),diaryDayPage(a,fresh,now).tasks.map{it.id})
        } finally {dir.toFile().deleteRecursively()}
    }
    @Test fun recurringAndSpanningTasksFollowSelectedDate() {
        val dir=Files.createTempDirectory("day-recurring")
        try{
            val store=DiaryStore(dir.resolve("diary.db"))
            val day=LocalDate.of(2026,12,3)
            val repeat=TaskEntity.create(day,"Repeat",TaskCategory.WORK).copy(repeatRule="DAILY",repeatInterval=2)
            val span=TaskEntity.create(day,"Span",TaskCategory.WORK).copy(durationDays=1)
            store.save(repeat);store.save(span)
            val snapshot=store.readDaySnapshot(day)
            assertEquals(2,diaryDayPage(day,snapshot,day.atStartOfDay()).tasks.size)
            assertEquals(listOf(span.id),diaryDayPage(day.plusDays(1),snapshot,day.atStartOfDay()).tasks.map{it.id})
            assertEquals(repeat.id,diaryDayPage(day.plusDays(2),snapshot,day.atStartOfDay()).tasks.single().seriesId)
        }finally{dir.toFile().deleteRecursively()}
    }
}

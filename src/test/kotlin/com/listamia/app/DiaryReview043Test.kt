package com.listamia.app

import com.listamia.app.data.*
import com.listamia.app.domain.Recurrence
import com.listamia.app.ui.*
import java.nio.file.Files
import java.time.*
import kotlin.test.*

class DiaryReview043Test {
    private val today=LocalDate.of(2026,12,3)
    private val now=today.atTime(10,0)
    private fun task(day:LocalDate,title:String)=TaskEntity.create(day,title,TaskCategory.WORK,now=1L)
    @Test fun calendarMarksCompletedSpanningAndRecurringButNotCancelled() {
        val done=task(today.minusDays(2),"Done").copy(status=TaskStatus.DONE)
        val span=task(today,"Span").copy(durationDays=2)
        val series=task(today.plusDays(5),"Series").copy(repeatRule="DAILY",repeatInterval=2,repeatCount=3)
        val cancelled=Recurrence.instance(series,today.plusDays(7).toEpochDay()).copy(cancelled=true)
        val marks=Recurrence.markedDays(listOf(done,span,series,cancelled),YearMonth.from(today),now)
        assertEquals(setOf(today.minusDays(2),today,today.plusDays(1),today.plusDays(2),today.plusDays(5),today.plusDays(9)),marks)
    }
    @Test fun unfinishedIncludesTodayExpiredAndPastButNotDoneOrMissed() {
        val past=task(today.minusDays(1),"Past")
        val expired=task(today,"Expired").copy(endMinute=540)
        val future=task(today,"Future").copy(startMinute=660)
        assertEquals(listOf(past.id,expired.id),Recurrence.unfinished(listOf(past,expired,future,
            task(today.minusDays(1),"Done").copy(status=TaskStatus.DONE),task(today.minusDays(2),"Missed").copy(status=TaskStatus.MISSED)),now).map{it.id})
    }
    @Test fun reviewMoveUndoKeepsAttachmentAndRecurringSeries() {
        val dir=Files.createTempDirectory("review-043")
        try {
            val store=DiaryStore(dir.resolve("diary.db"))
            val past=task(today.minusDays(1),"Past")
            val file=dir.resolve("example.txt");Files.writeString(file,"original")
            val staged=AttachmentChanges.stage(file,dir.resolve("stage").also{Files.createDirectories(it)})
            store.save(past,AttachmentChanges(add=listOf(staged)))
            val series=task(today.minusDays(2),"Repeat").copy(repeatRule="DAILY")
            store.save(series)
            val chosen=Recurrence.unfinished(store.tasks(),now)
            val moved=store.reviewUnfinished(chosen,destination=today.plusDays(1),now=now,stamp=20L)
            assertTrue(moved.all{it.after.status==TaskStatus.PLANNED && it.after.dateEpochDay==today.plusDays(1).toEpochDay()})
            assertEquals(1,store.taskAttachmentCounts()[past.id])
            assertEquals(series,store.tasks().first{it.id==series.id})
            store.undoReview(moved,stamp=21L)
            assertEquals(today.minusDays(1).toEpochDay(),store.tasks().first{it.id==past.id}.dateEpochDay)
            assertEquals(2,store.tasks().size)
            val exported=dir.resolve("copy.txt")
            store.exportAttachment("task:"+past.id,staged.id,exported)
            assertEquals("original",Files.readString(exported))
        } finally {dir.toFile().deleteRecursively()}
    }
    @Test fun reviewRejectsStaleBatchAtomicallyAndUndoRejectsNewerEdit() {
        val dir=Files.createTempDirectory("review-stale")
        try {
            val store=DiaryStore(dir.resolve("diary.db"))
            val a=task(today.minusDays(2),"A");val b=task(today.minusDays(1),"B")
            store.save(a);store.save(b)
            val list=Recurrence.unfinished(store.tasks(),now)
            store.save(b.copy(title="Remote edit"))
            assertFailsWith<IllegalArgumentException>{store.reviewUnfinished(list,status=TaskStatus.DONE,now=now)}
            assertEquals(TaskStatus.PLANNED,store.tasks().first{it.id==a.id}.status)
            val changes=store.reviewUnfinished(Recurrence.unfinished(store.tasks(),now),status=TaskStatus.MISSED,now=now)
            store.save(changes.first().after.copy(title="New"))
            assertFailsWith<IllegalArgumentException>{store.undoReview(changes)}
            assertTrue(store.tasks().all{it.status==TaskStatus.MISSED})
        } finally {dir.toFile().deleteRecursively()}
    }
    @Test fun dailySettingsAndPersistentDelivery() {
        val zone=ZoneId.of("Europe/Stockholm")
        val time=today.atTime(9,0).atZone(zone).toInstant().toEpochMilli()
        val rows=listOf(task(today,"Today"),task(today.minusDays(1),"Past"))
        assertTrue(DesktopReminderPolicy.daily(rows,time,zone,DailyReminderSettings()).isEmpty())
        val settings=DailyReminderSettings(true,540,true,540,2,today.toEpochDay())
        val due=DesktopReminderPolicy.daily(rows,time,zone,settings)
        assertEquals(2,due.size)
        assertTrue(DesktopReminderPolicy.daily(rows,time-1,zone,settings).isEmpty())
        assertEquals(1,DesktopReminderPolicy.daily(rows,time,zone,settings.copy(overdueAnchor=today.minusDays(1).toEpochDay())).size)
        val dir=Files.createTempDirectory("review-reminders")
        try {
            val path=dir.resolve("diary.db")
            val store=DiaryStore(path)
            DailyReminderSettings.write(store,settings)
            assertEquals(settings,DailyReminderSettings.read(DiaryStore(path)))
            assertTrue(store.markReminder(due.first().id,due.first().at))
            assertFalse(DiaryStore(path).markReminder(due.first().id,due.first().at))
        } finally {dir.toFile().deleteRecursively()}
    }
}

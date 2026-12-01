package com.listamia.app
import com.listamia.app.data.*
import com.listamia.app.ui.*
import java.time.*
import kotlin.test.*
class EditorRulesTest {
    @Test fun timesAndRepeatValidation(){
        assertEquals(540,EditorRules.minute("09:00"));assertNull(EditorRules.minute("24:00"));assertNull(EditorRules.minute("9:75"))
        val t=TaskEntity.create(LocalDate.of(2026,12,1),"Тест",TaskCategory.WORK)
        assertNull(EditorRules.validate(t))
        assertNotNull(EditorRules.validate(t.copy(startMinute=600,endMinute=540)))
        assertNull(EditorRules.validate(t.copy(startMinute=600,endMinute=540,durationDays=1)))
        assertNotNull(EditorRules.validate(t.copy(repeatRule="WEEKLY",repeatDays=0)))
        assertNotNull(EditorRules.validate(t.copy(reminderOffsets="9999")))
    }
    @Test fun morningReminderNotMidnight(){
        val zone=ZoneId.of("Europe/Moscow");val day=LocalDate.of(2026,12,1)
        val t=TaskEntity.create(day,"Тест",TaskCategory.WORK,now=day.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
        fun at(h:Int)=day.atTime(h,0).atZone(zone).toInstant().toEpochMilli()
        assertTrue(DesktopReminderPolicy.due(listOf(t),at(0),zone).isEmpty())
        assertEquals(1,DesktopReminderPolicy.due(listOf(t),at(9),zone).size)
        assertTrue(DesktopReminderPolicy.due(listOf(t.copy(reminderOffsets="")),at(9),zone).isEmpty())
        assertTrue(DesktopReminderPolicy.due(listOf(t.copy(status=TaskStatus.DONE)),at(9),zone).isEmpty())
    }
}

package com.listamia.app.ui

import androidx.compose.runtime.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import com.listamia.app.data.*
import com.listamia.app.domain.Recurrence
import java.time.*
import kotlinx.coroutines.*
internal data class DueReminder(val id:String,val at:Long,val title:String)
@Serializable
internal data class DailyReminderSettings(
    val morning:Boolean=false, val morningMinute:Int=540,
    val overdue:Boolean=false, val overdueMinute:Int=600, val overdueDays:Int=1,
    val overdueAnchor:Long=0
) {
    companion object {
        private const val KEY="reminders.daily.v1"
        fun read(store:DiaryStore):DailyReminderSettings =
            runCatching { store.preference(KEY)?.let { Json.decodeFromString<DailyReminderSettings>(it) } }
                .getOrNull()?.let { it.copy(morningMinute=it.morningMinute.coerceIn(0,1439),
                    overdueMinute=it.overdueMinute.coerceIn(0,1439),overdueDays=it.overdueDays.coerceIn(1,7)) }
                ?: DailyReminderSettings()
        fun write(store:DiaryStore,value:DailyReminderSettings) = store.setPreference(KEY,Json.encodeToString(value))
    }
}
internal object DesktopReminderPolicy {
    fun daily(rows:List<TaskEntity>,now:Long,zone:ZoneId,settings:DailyReminderSettings):List<DueReminder> {
        val local=Instant.ofEpochMilli(now).atZone(zone).toLocalDateTime()
        val day=local.toLocalDate()
        val result=mutableListOf<DueReminder>()
        fun at(minute:Int)=day.atStartOfDay().plusMinutes(minute.toLong()).atZone(zone).toInstant().toEpochMilli()
        val morningAt=at(settings.morningMinute)
        if(settings.morning && morningAt in (now-3600000)..now) {
            val tasks=Recurrence.tasksOn(rows,day,local)
            if(tasks.isNotEmpty()){
                val active=tasks.filter { it.status in setOf(TaskStatus.PLANNED,TaskStatus.NOT_DONE) }
                val overdue=Recurrence.unfinished(rows,local).size
                result+=DueReminder("daily|MORNING|"+day.toEpochDay(),morningAt,
                    "Утренняя сводка: задач на день — ${tasks.size}, выполнено — ${tasks.count{it.status==TaskStatus.DONE}}, приоритетных — ${active.count{it.priority}}, невыполненных — $overdue"+
                    active.take(3).joinToString(separator="; ",prefix=if(active.isEmpty()) "" else "\n"){it.title})
            }
        }
        val overdueAt=at(settings.overdueMinute)
        if(settings.overdue && overdueAt in (now-3600000)..now &&
            Math.floorMod(day.toEpochDay()-settings.overdueAnchor,settings.overdueDays.coerceIn(1,7).toLong())==0L) {
            val tasks=Recurrence.unfinished(rows,local)
            if(tasks.isNotEmpty())result+=DueReminder("daily|OVERDUE|"+day.toEpochDay(),overdueAt,
                "Невыполненных задач: ${tasks.size}\n"+tasks.take(3).joinToString("; "){it.title})
        }
        return result
    }
    fun due(rows:List<TaskEntity>,now:Long,zone:ZoneId):List<DueReminder>{
        val local=Instant.ofEpochMilli(now).atZone(zone).toLocalDateTime()
        val today=local.toLocalDate()
        return (-1L..1L).flatMap{delta->
            val day=today.plusDays(delta)
            Recurrence.tasksOn(rows,day,local).filter{it.dateEpochDay==day.toEpochDay()&&!it.cancelled&&it.status in setOf(TaskStatus.PLANNED,TaskStatus.NOT_DONE)}.flatMap{t->
                val base=t.reminderMinute?:t.startMinute?:540
                val offsets=(t.reminderOffsets?:"0").split(",").mapNotNull{it.toIntOrNull()?.takeIf{n->n in 0..1440}}
                if(base !in 0..1439)emptyList()else offsets.mapNotNull{lead->
                    val at=day.atStartOfDay().plusMinutes((base-lead).toLong()).atZone(zone).toInstant().toEpochMilli()
                    if(at in (now-3600000)..now&&at>=t.createdAtEpochMillis)DueReminder(t.id+"|"+day.toEpochDay()+"|"+at,at,t.title)else null
                }
            }
        }.distinctBy{it.id}
    }
}
@Composable internal fun RunningReminders(store:DiaryStore,onDue:(List<String>)->Unit){
    val callback by rememberUpdatedState(onDue)
    LaunchedEffect(store){
        while(true){
            val messages=withContext(Dispatchers.IO){
                try {
                    val rows=store.tasks()
                    val now=System.currentTimeMillis()
                    val zone=ZoneId.systemDefault()
                    (DesktopReminderPolicy.daily(rows,now,zone,DailyReminderSettings.read(store))+
                        DesktopReminderPolicy.due(rows,now,zone))
                        .filter{store.markReminder(it.id,it.at)}.map{it.title}
                } catch(e:Exception) {
                    if(e is CancellationException)throw e
                    emptyList()
                }
            }
            if(messages.isNotEmpty())callback(messages)
            delay(15000)
        }
    }
}

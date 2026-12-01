package com.listamia.app.ui

import androidx.compose.runtime.*
import com.listamia.app.data.*
import com.listamia.app.domain.Recurrence
import java.time.*
import kotlinx.coroutines.*
internal data class DueReminder(val id:String,val at:Long,val title:String)
internal object DesktopReminderPolicy {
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
                runCatching{DesktopReminderPolicy.due(store.tasks(),System.currentTimeMillis(),ZoneId.systemDefault()).filter{store.markReminder(it.id,it.at)}.map{it.title}}.getOrDefault(emptyList())
            }
            if(messages.isNotEmpty())callback(messages)
            delay(15000)
        }
    }
}

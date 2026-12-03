package com.listamia.app.domain
import com.listamia.app.data.TaskEntity
import com.listamia.app.data.TaskStatus
import java.time.LocalDate

data class MoveEntry(val fromDay:Long,val toDay:Long,val at:Long)
object TaskMove {
    private const val MAX=10000
    private fun validDay(day:Long)=runCatching{LocalDate.ofEpochDay(day).year in 1..9999}.getOrDefault(false)
    fun decode(value:String):List<MoveEntry>{
        if(value.isEmpty())return emptyList()
        require(value.length<=MAX*75)
        val items=value.split('\n').map{line->
            val p=line.split('|');require(p.size==3)
            MoveEntry(p[0].toLong(),p[1].toLong(),p[2].toLong()).also{require(validDay(it.fromDay)&&validDay(it.toDay)&&it.fromDay!=it.toDay&&it.at>=0)}
        }
        require(items.size<=MAX)
        return items
    }
    fun valid(value:String)=runCatching{decode(value)}.isSuccess
    fun moved(task:TaskEntity,day:Long,now:Long):TaskEntity{
        require(task.repeatRule=="NONE"&&!task.cancelled&&task.status in listOf(TaskStatus.PLANNED,TaskStatus.NOT_DONE)){"Можно перенести только незавершённую задачу"}
        require(validDay(day)&&validDay(day+task.durationDays)){"Недопустимая дата"}
        if(day==task.dateEpochDay)return task
        val entries=decode(task.moveHistory)
        require(entries.size<MAX){"Достигнут предел истории переносов"}
        val history=(entries+MoveEntry(task.dateEpochDay,day,now)).joinToString("\n"){"${it.fromDay}|${it.toDay}|${it.at}"}
        return task.copy(dateEpochDay=day,status=TaskStatus.PLANNED,updatedAtEpochMillis=now,moveHistory=history)
    }
}

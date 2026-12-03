package com.listamia.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.listamia.app.data.DiaryStore
import java.time.LocalDate

@Composable
internal fun DailyReminderSettingsContent(store:DiaryStore) {
    var value by remember(store){mutableStateOf(DailyReminderSettings.read(store))}
    var error by remember { mutableStateOf<String?>(null) }
    fun change(next:DailyReminderSettings) {
        try { DailyReminderSettings.write(store,next); value=next; error=null }
        catch(e:Exception){error=e.message?:"Не удалось сохранить настройки"}
    }
    Text("Уведомления работают, пока Листамия открыта или свёрнута в трей.",style=MaterialTheme.typography.bodySmall)
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
        Text("Утренняя сводка",Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
        Switch(checked=value.morning,onCheckedChange={change(value.copy(morning=it))},modifier=Modifier.testTag("morning-enabled"))
    }
    ReminderClock(value.morningMinute,value.morning){change(value.copy(morningMinute=it))}
    HorizontalDivider()
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
        Text("Невыполненные задачи",Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
        Switch(checked=value.overdue,onCheckedChange={change(value.copy(overdue=it,overdueAnchor=LocalDate.now().toEpochDay()))},
            modifier=Modifier.testTag("overdue-enabled"))
    }
    ReminderClock(value.overdueMinute,value.overdue){change(value.copy(overdueMinute=it))}
    Text("Периодичность",style=MaterialTheme.typography.bodySmall)
    DiaryDropdown(value.overdueDays,listOf(1,2,3,7),{if(it==1)"Ежедневно" else "Каждые $it дн."}) {
        change(value.copy(overdueDays=it,overdueAnchor=LocalDate.now().toEpochDay()))
    }
    error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
}
@Composable
private fun ReminderClock(minute:Int,enabled:Boolean,onSave:(Int)->Unit) {
    var text by remember(minute){mutableStateOf(EditorRules.display(minute))}
    val parsed=EditorRules.minute(text)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp),verticalAlignment=Alignment.CenterVertically){
        OutlinedTextField(text,{text=it.take(5)},label={Text("Время (ЧЧ:ММ)")},singleLine=true,
            enabled=enabled,isError=parsed==null,modifier=Modifier.weight(1f))
        OutlinedButton(onClick={parsed?.let(onSave)},enabled=enabled&&parsed!=null&&parsed!=minute){Text("Применить")}
    }
}

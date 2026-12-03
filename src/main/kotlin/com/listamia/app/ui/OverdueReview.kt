package com.listamia.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.listamia.app.data.TaskEntity
import com.listamia.app.data.TaskStatus
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PaperclipAction(count:Int,rowHeight:Dp,onClick:()->Unit) {
    val tint=MaterialTheme.colorScheme.primary
    TooltipArea(tooltip={Surface(shape=RoundedCornerShape(6.dp),shadowElevation=3.dp){
        Text("Вложений: $count",Modifier.padding(6.dp),style=MaterialTheme.typography.bodySmall)
    }}) {
        Box(Modifier.size(rowHeight).clickable(onClick=onClick).semantics{contentDescription="Вложений: $count"}.testTag("task-paperclip"),
            contentAlignment=Alignment.Center) {
            Canvas(Modifier.size(16.dp)) {
                val w=size.width; val h=size.height; val stroke=1.6.dp.toPx()
                val path=androidx.compose.ui.graphics.Path().apply {
                    moveTo(w*.37f,h*.70f); lineTo(w*.73f,h*.34f)
                    cubicTo(w*.83f,h*.24f,w*.81f,h*.14f,w*.73f,h*.08f)
                    cubicTo(w*.64f,h*.01f,w*.55f,h*.04f,w*.47f,h*.12f)
                    lineTo(w*.13f,h*.46f); cubicTo(w*.02f,h*.57f,w*.03f,h*.71f,w*.14f,h*.82f)
                    cubicTo(w*.25f,h*.93f,w*.38f,h*.93f,w*.49f,h*.82f)
                    lineTo(w*.86f,h*.45f); cubicTo(w*.91f,h*.40f,w*.90f,h*.33f,w*.84f,h*.28f)
                }
                drawPath(path,tint,style=Stroke(stroke,cap=StrokeCap.Round))
            }
        }
    }
}

@Composable
internal fun OverdueReviewDialog(items:List<TaskEntity>,canUndo:Boolean,onClose:()->Unit,
    onEdit:(TaskEntity)->Unit,onApply:(List<TaskEntity>,TaskStatus?,LocalDate?)->String?,onUndo:()->String?) {
    var ids by remember { mutableStateOf(emptySet<String>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var moving by remember { mutableStateOf(false) }
    var confirmSkip by remember { mutableStateOf(false) }
    val selected=items.filter{it.id in ids}
    LaunchedEffect(items){ids=ids.intersect(items.map{it.id}.toSet())}
    fun apply(status:TaskStatus?,date:LocalDate?){
        error=onApply(selected,status,date)
        if(error==null)ids=emptySet()
    }
    if(moving){DateEditor(LocalDate.now(),{moving=false}){date->moving=false;apply(null,date)};return}
    if(confirmSkip){DiaryDialog(onDismissRequest={confirmSkip=false},title={Text("Отметить пропущенными?")},
        text={Text("Задачи останутся в ежедневнике со статусом «Пропущена».")},
        confirmButton={Button(onClick={confirmSkip=false;apply(TaskStatus.MISSED,null)}){Text("Пропустить")}},
        dismissButton={TextButton(onClick={confirmSkip=false}){Text("Отмена")}});return}
    DiaryDialog(onDismissRequest=onClose,title={Text("Невыполненные задачи")},text={
        Text("Всего: ${items.size} · Выбрано: ${selected.size}",style=MaterialTheme.typography.labelMedium)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            OutlinedButton(onClick={ids=items.map{it.id}.toSet()},enabled=items.isNotEmpty(),modifier=Modifier.weight(1f)){Text("Выбрать все")}
            OutlinedButton(onClick={ids=emptySet()},enabled=ids.isNotEmpty(),modifier=Modifier.weight(1f)){Text("Снять выбор")}
        }
        if(items.isEmpty())Text("Нет невыполненных задач")
        val fmt=remember{DateTimeFormatter.ofPattern("d MMMM yyyy",Locale.forLanguageTag("ru-RU"))}
        items.groupBy{it.dateEpochDay}.toSortedMap().forEach{(day,tasks)->
            Text(LocalDate.ofEpochDay(day).format(fmt),style=MaterialTheme.typography.titleSmall,color=MaterialTheme.colorScheme.primary)
            tasks.forEach{task->key(task.id){
                fun toggle(){ids=if(task.id in ids) ids-task.id else ids+task.id}
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    RoundCheckbox(task.id in ids,{toggle()})
                    Text(task.title,Modifier.weight(1f).clickable{toggle()},color=MaterialTheme.colorScheme.error)
                    TextButton(onClick={onEdit(task)}){Text("Изменить")}
                }
                HorizontalDivider()
            }}
        }
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
    },confirmButton={
        Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(4.dp)){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                Button(onClick={apply(TaskStatus.DONE,null)},enabled=selected.isNotEmpty(),modifier=Modifier.weight(1f)){Text("Выполнено")}
                OutlinedButton(onClick={moving=true},enabled=selected.isNotEmpty(),modifier=Modifier.weight(1f)){Text("Перенести")}
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                OutlinedButton(onClick={confirmSkip=true},enabled=selected.isNotEmpty(),modifier=Modifier.weight(1f)){Text("Пропущена")}
                OutlinedButton(onClick=onClose,modifier=Modifier.weight(1f)){Text("Закрыть")}
            }
            if(canUndo)OutlinedButton(onClick={error=onUndo()},modifier=Modifier.fillMaxWidth()){Text("Отменить действие")}
        }
    },stackActions=true)
}

package com.listamia.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.listamia.app.data.*
import com.listamia.app.domain.Recurrence
import com.listamia.app.update.UpdateControls
import com.listamia.app.update.UpdateVersion
import java.awt.Dimension
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

private val ru = Locale.forLanguageTag("ru-RU")
private val dateFormat = DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy",ru)
private val monthFormat = DateTimeFormatter.ofPattern("LLLL yyyy",ru)
private val light = lightColorScheme(primary = Color(0xff536c48), background = Color(0xffe6decb),
    surface = Color(0xfffaf3e6), onSurface = Color(0xff403b32), onBackground = Color(0xff403b32))
private val dark = darkColorScheme(primary = Color(0xffafc59d), background = Color(0xff222623),
    surface = Color(0xff303831), onSurface = Color(0xffe8e4d8), onBackground = Color(0xffe8e4d8))

fun main() = application {
    val opened = remember { runCatching { DiaryStore(DiaryStore.defaultPath()) } }
    Window(onCloseRequest = ::exitApplication, title = "Листамия — " + UpdateVersion.DISPLAY,
        state = rememberWindowState(width = 1100.dp, height = 780.dp)) {
        LaunchedEffect(Unit) { window.minimumSize = Dimension(760,520) }
        val store = opened.getOrNull()
        if (store == null) {
            MaterialTheme { Surface(Modifier.fillMaxSize()) { Box(contentAlignment = Alignment.Center) {
                Text("Не удалось открыть ежедневник.\n" + (opened.exceptionOrNull()?.message ?: "Ошибка базы данных"))
            } } }
        } else Diary(store, onExit = ::exitApplication)
    }
}

@Composable
private fun Diary(store: DiaryStore, onExit: () -> Unit) {
    var selected by remember { mutableStateOf(LocalDate.now()) }
    var month by remember { mutableStateOf(YearMonth.from(selected)) }
    var rows by remember { mutableStateOf(emptyList<TaskEntity>()) }
    var note by remember { mutableStateOf("") }
    var darkMode by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var editor by remember { mutableStateOf<TaskEntity?>(null) }
    var creating by remember { mutableStateOf(false) }
    var editingNote by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<TaskEntity?>(null) }
    fun refresh() { rows = store.tasks(); note = store.note(selected.toEpochDay())?.content.orEmpty() }
    fun attempt(action: () -> Unit) { try { action() } catch(e: Exception) { error = e.message ?: "Не удалось выполнить действие" } }
    fun select(day: LocalDate) { selected = day; month = YearMonth.from(day) }
    LaunchedEffect(Unit) { attempt { darkMode = store.preference("theme") == "DARK" } }
    LaunchedEffect(selected) { attempt { refresh() } }
    val tasks = remember(rows,selected) { Recurrence.tasksOn(rows,selected,LocalDateTime.now())
        .sortedWith(compareBy<TaskEntity> { it.status == TaskStatus.DONE }.thenBy { it.startMinute ?: 1440 }.thenBy { it.createdAtEpochMillis }) }
    MaterialTheme(colorScheme = if(darkMode) dark else light) {
        Surface(Modifier.fillMaxSize(),color = MaterialTheme.colorScheme.background) {
            Row(Modifier.fillMaxSize().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.width(242.dp).fillMaxHeight().clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surface).verticalScroll(rememberScrollState()).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Листамия", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 25.sp)
                    CalendarPane(month,selected, { month = it }, { select(it) })
                    HorizontalDivider()
                    Button(onClick = { select(LocalDate.now()) }, modifier = Modifier.fillMaxWidth()) { Text("Сегодня") }
                    OutlinedButton(onClick = { creating = true }, modifier = Modifier.fillMaxWidth()) { Text("＋ Задача") }
                    OutlinedButton(onClick = { editingNote = true }, modifier = Modifier.fillMaxWidth()) { Text("Заметка дня") }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Тёмная тема",Modifier.weight(1f))
                        Switch(darkMode,{ value -> attempt { store.setPreference("theme",if(value) "DARK" else "LIGHT"); darkMode = value } })
                    }
                    UpdateControls(
                        blocked = creating || editor != null || editingNote || deleting != null || error != null,
                        onExit = onExit
                    )
                    Text("Windows · " + UpdateVersion.DISPLAY, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Column(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surface)) {
                    Box(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(Color(0xff435b43),Color(0xff819477)))).padding(18.dp)) {
                        Column {
                            Text(selected.format(dateFormat).replaceFirstChar { it.titlecase(ru) },fontSize = 24.sp,
                                color = Color.White,fontWeight = FontWeight.Bold,fontFamily = FontFamily.Serif)
                            Text("Личный ежедневник",color = Color.White,fontSize = 13.sp)
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp),verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { select(selected.minusDays(1)) }) { Text("‹ День") }
                        Spacer(Modifier.weight(1f))
                        Text("Выполнено: " + tasks.count { it.status == TaskStatus.DONE } + " / " + tasks.size)
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { select(selected.plusDays(1)) }) { Text("День ›") }
                    }
                    val line = if(darkMode) Color(0xff616b5e) else Color(0xffd7cdb8)
                    key(selected) {
                        Column(Modifier.weight(1f).fillMaxWidth().drawBehind {
                            val spacing = 30.dp.toPx()
                            var y = spacing
                            while(y < size.height) { drawLine(line,Offset(0f,y),Offset(size.width,y),1f); y += spacing }
                            drawLine(line,Offset(18.dp.toPx(),0f),Offset(18.dp.toPx(),size.height),1f)
                        }.verticalScroll(rememberScrollState()).padding(start = 32.dp,end = 20.dp,top = 12.dp,bottom = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val sections = listOf("Приоритетные" to tasks.filter { it.priority },
                                "Работа" to tasks.filter { !it.priority && it.category == TaskCategory.WORK },
                                "Личные" to tasks.filter { !it.priority && it.category == TaskCategory.PERSONAL })
                            sections.forEach { (heading, items) ->
                                Text(heading,fontSize = 19.sp,fontWeight = FontWeight.Bold,fontFamily = FontFamily.Serif,
                                    color = MaterialTheme.colorScheme.primary)
                                if(items.isEmpty()) Text("Нет задач",fontSize = 13.sp,color = MaterialTheme.colorScheme.onSurfaceVariant)
                                items.forEach { task ->
                                    TaskRow(task,onToggle = { attempt { store.save(task.copy(status = if(task.status == TaskStatus.DONE) TaskStatus.PLANNED else TaskStatus.DONE,updatedAtEpochMillis = System.currentTimeMillis())); refresh() } },
                                        onEdit = { editor = task },onDelete = { deleting = task })
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Заметки дня",Modifier.weight(1f),fontSize = 19.sp,fontWeight = FontWeight.Bold,fontFamily = FontFamily.Serif,color = MaterialTheme.colorScheme.primary)
                                TextButton(onClick = { editingNote = true }) { Text("Изменить") }
                            }
                            Text(note.ifBlank { "Пока нет заметок" },fontSize = 16.sp,lineHeight = 30.sp)
                        }
                    }
                }
            }
        }
        if(creating || editor != null) TaskDialog(selected,editor,onClose = { creating = false; editor = null },onSave = { task ->
            attempt { store.save(task); refresh(); creating = false; editor = null }
        })
        if(editingNote) {
            var draft by remember(selected) { mutableStateOf(note) }
            AlertDialog(onDismissRequest = { editingNote = false },title = { Text("Заметки дня") },
                text = { OutlinedTextField(draft,{ draft = it },modifier = Modifier.fillMaxWidth().height(220.dp),label = { Text("Заметка") }) },
                confirmButton = { Button(onClick = { attempt { store.saveNote(DailyNoteEntity(selected.toEpochDay(),draft,System.currentTimeMillis())); refresh(); editingNote = false } },enabled = draft.length <= 100000) { Text("Сохранить") } },
                dismissButton = { TextButton(onClick = { editingNote = false }) { Text("Отмена") } })
        }
        deleting?.let { task -> AlertDialog(onDismissRequest = { deleting = null },title = { Text("Удалить задачу?") },
            text = { Text(task.title) },confirmButton = { Button(onClick = { attempt { store.delete(task); refresh(); deleting = null } }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Отмена") } }) }
        error?.let { message -> AlertDialog(onDismissRequest = { error = null },title = { Text("Ошибка") },
            text = { Text(message) },confirmButton = { TextButton(onClick = { error = null }) { Text("Закрыть") } }) }
    }
}

@Composable
private fun CalendarPane(month: YearMonth, selected: LocalDate, onMonth: (YearMonth)->Unit, onDay: (LocalDate)->Unit) {
    Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { onMonth(month.minusMonths(1)) }, contentPadding = PaddingValues(0.dp), modifier = Modifier.width(30.dp)) { Text("‹") }
        Text(month.format(monthFormat).replaceFirstChar { it.titlecase(ru) },Modifier.weight(1f),fontWeight = FontWeight.Bold,fontSize = 13.sp)
        TextButton(onClick = { onMonth(month.plusMonths(1)) }, contentPadding = PaddingValues(0.dp), modifier = Modifier.width(30.dp)) { Text("›") }
    }
    Row(Modifier.fillMaxWidth()) { listOf("Пн","Вт","Ср","Чт","Пт","Сб","Вс").forEach { label ->
        Box(Modifier.weight(1f),contentAlignment = Alignment.Center) { Text(label,fontSize = 11.sp) }
    } }
    val offset = month.atDay(1).dayOfWeek.value - 1
    repeat(6) { week ->
        Row(Modifier.fillMaxWidth()) {
            repeat(7) { weekday ->
                val d = week*7+weekday-offset+1
                val date = if(d in 1..month.lengthOfMonth()) month.atDay(d) else null
                Box(Modifier.weight(1f).height(30.dp),contentAlignment = Alignment.Center) {
                    if(date != null) {
                        val active = date == selected
                        Box(Modifier.size(28.dp).clip(RoundedCornerShape(7.dp))
                            .background(if(active) MaterialTheme.colorScheme.primary else Color.Transparent)
                            .clickable { onDay(date) },contentAlignment = Alignment.Center) {
                            Text(d.toString(),fontSize = 12.sp,color = if(active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskRow(task: TaskEntity,onToggle: ()->Unit,onEdit: ()->Unit,onDelete: ()->Unit) {
    Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
        Checkbox(task.status == TaskStatus.DONE,{ onToggle() },modifier = Modifier.size(36.dp))
        Column(Modifier.weight(1f).clickable(onClick = onEdit).padding(5.dp)) {
            Text(task.title,fontSize = 16.sp)
            if(task.description.isNotBlank()) Text(task.description,fontSize = 12.sp,maxLines = 2)
        }
        TextButton(onClick = onEdit) { Text("Изменить") }
        TextButton(onClick = onDelete) { Text("Удалить",color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun TaskDialog(day: LocalDate, original: TaskEntity?, onClose: ()->Unit,onSave: (TaskEntity)->Unit) {
    var title by remember(original) { mutableStateOf(original?.title.orEmpty()) }
    var description by remember(original) { mutableStateOf(original?.description.orEmpty()) }
    var category by remember(original) { mutableStateOf(original?.category ?: TaskCategory.PERSONAL) }
    var priority by remember(original) { mutableStateOf(original?.priority ?: false) }
    AlertDialog(onDismissRequest = onClose,title = { Text(if(original == null) "Новая задача" else "Изменить задачу") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(title,{ title = it },label = { Text("Название") },singleLine = true,modifier = Modifier.fillMaxWidth())
            OutlinedTextField(description,{ description = it },label = { Text("Описание") },modifier = Modifier.fillMaxWidth(),minLines = 2,maxLines = 5)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(category == TaskCategory.WORK,{ category = TaskCategory.WORK },{ Text("Работа") })
                FilterChip(category == TaskCategory.PERSONAL,{ category = TaskCategory.PERSONAL },{ Text("Личные") })
            }
            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(priority,{ priority = it }); Text("Приоритетная") }
        } },
        confirmButton = { Button(enabled = title.isNotBlank() && title.trim().length <= 500 && description.length <= 100000,onClick = {
            val now = System.currentTimeMillis()
            onSave(original?.copy(title = title.trim(),description = description,category = category,priority = priority,updatedAtEpochMillis = now)
                ?: TaskEntity.create(day,title,category,priority,description,now))
        }) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Отмена") } })
}

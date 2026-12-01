package com.listamia.app

import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.listamia.app.data.*
import com.listamia.app.domain.Recurrence
import com.listamia.app.update.UpdateControls
import com.listamia.app.update.UpdateVersion
import com.listamia.app.window.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import java.nio.file.Files
import java.nio.file.Path
import java.awt.Frame
import javax.swing.SwingUtilities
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

// Explicit test argument only; the normal launcher never runs the resize harness.
fun main(args: Array<String>) = application {
    val smoke = args.contentEquals(arrayOf("--ci-resize-smoke"))
    val report = remember { if(smoke) Path.of("resize-smoke.txt").toAbsolutePath() else null }
    val opened = remember { runCatching {
        DiaryStore(if(smoke) Path.of("resize-smoke-data","diary.db").toAbsolutePath() else DiaryStore.defaultPath())
    } }
    var observed by remember { mutableStateOf<ResizeObservation?>(null) }
    val store = opened.getOrNull()
    val geometry = remember { WindowGeometry.restore(store) }
    val state = rememberWindowState(
        placement = if (geometry.maximized) WindowPlacement.Maximized else WindowPlacement.Floating,
        position = WindowPosition.Absolute(geometry.x.dp, geometry.y.dp),
        width = geometry.width.dp, height = geometry.height.dp
    )
    Window(onCloseRequest = ::exitApplication, title = "Листамия — " + UpdateVersion.DISPLAY, state = state) {
        PersistWindowGeometry(window, store, geometry)
        if (store == null) {
            MaterialTheme { Surface(Modifier.fillMaxSize()) { Box(contentAlignment = Alignment.Center) {
                Text("Не удалось открыть ежедневник.\n" + (opened.exceptionOrNull()?.message ?: "Ошибка базы данных"))
            } } }
        } else Diary(store, onExit = ::exitApplication, windowHeight = state.size.height,
            onResizeObserved = if(smoke) { value -> observed = value } else null)
        if(smoke && report != null) {
            LaunchedEffect(Unit) {
                val log = mutableListOf<String>()
                try {
                    check(store != null) { "Smoke database could not open" }
                    // Await the first layout and native peer before requesting a resize.
                    withTimeout(12000) {
                        snapshotFlow { observed }.first { it != null }
                        while(!window.isDisplayable || !window.isShowing) delay(50)
                    }
                    delay(800)
                    val work = WindowGeometry.screens().firstOrNull()
                    val wideWidth = if ((work?.width ?: 1024) >= 1250) 1200 else 980
                    val wideHeight = minOf(700,work?.height ?: 700)
                    val wideMode = if(wideWidth >= 1200) WindowMode.EXPANDED else WindowMode.MEDIUM
                    log += "Work area: $work; initial native bounds: " + window.bounds
                    if(wideMode != WindowMode.EXPANDED) log += "Expanded native layout requires a wider monitor; covered by layout unit tests"
                    val sizes = listOf(520 to 420,690 to 500,900 to 600,wideWidth to wideHeight,690 to 500)
                    val modes = listOf(WindowMode.COMPACT,WindowMode.COMPACT,WindowMode.MEDIUM,wideMode,WindowMode.COMPACT)
                    sizes.forEachIndexed { index, (width,height) ->
                        log += "Requesting native bounds " + width + "x" + height
                        Files.write(report,log)
                        // Native resize is equivalent to moving the frame border, and
                        // avoids a startup race with Compose WindowState synchronization.
                        SwingUtilities.invokeLater {
                            window.extendedState = Frame.NORMAL
                            window.setSize(width,height)
                            window.validate()
                        }
                        val actual = withTimeout(8000) {
                            snapshotFlow { observed }.first { value ->
                                value != null && value.mode == modes[index] &&
                                    kotlin.math.abs(value.width-width) < 70f &&
                                    kotlin.math.abs(value.height-height) < 100f &&
                                    kotlin.math.abs(value.dock-(if(value.mode==WindowMode.COMPACT) 0f else 1f)) < 0.02f
                            }!!
                        }
                        delay(250)
                        check(window.isDisplayable && kotlin.math.abs(window.width-width)<70 && kotlin.math.abs(window.height-height)<100) { "Native window bounds did not settle" }
                        log += "Resize smoke: requested " + width + "x" + height + "; layout " + actual.width + "x" + actual.height + "; " + actual.mode
                        Files.write(report,log)
                    }
                    SwingUtilities.invokeLater { window.extendedState = Frame.MAXIMIZED_BOTH }
                    withTimeout(8000) {
                        while((window.extendedState and Frame.MAXIMIZED_BOTH) != Frame.MAXIMIZED_BOTH) delay(50)
                    }
                    delay(500)
                    SwingUtilities.invokeLater { window.extendedState = Frame.NORMAL }
                    withTimeout(8000) {
                        while((window.extendedState and Frame.MAXIMIZED_BOTH) != 0) delay(50)
                    }
                    val restored = withTimeout(8000) {
                        snapshotFlow { observed }.first {
                            it?.mode == WindowMode.COMPACT && it.dock < 0.02f && kotlin.math.abs(it.width-690f)<70f
                        }!!
                    }
                    log += "Maximize/restore: " + restored.mode
                    log += "PASS"
                } catch(e: Exception) {
                    log += "FAIL: ${e.javaClass.simpleName}: ${e.message}"
                    log += "Last layout: $observed; native window: ${window.width}x${window.height}"
                } finally {
                    Files.write(report,log)
                    exitApplication()
                }
            }
        }
    }
}

private data class ResizeObservation(val width: Float,val height: Float,val mode: WindowMode,val dock: Float)

@Composable
private fun Diary(store: DiaryStore, onExit: () -> Unit, windowHeight: Dp, onResizeObserved: ((ResizeObservation)->Unit)? = null) {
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
    var preferredPanel by remember { mutableStateOf(runCatching { store.preference("window.panelWidth")?.toFloatOrNull() }.getOrNull()?.takeIf { it.isFinite() }?.coerceIn(218f,360f) ?: 270f) }
    var drawerOpen by remember { mutableStateOf(false) }
    val sidebarScroll = rememberScrollState()
    val paperScroll = key(selected) { rememberScrollState() }
    val dialogHeight = (windowHeight - 190.dp).coerceIn(100.dp,440.dp)
    val latestPanel by rememberUpdatedState(preferredPanel)
    LaunchedEffect(preferredPanel) {
        delay(400)
        runCatching { store.setPreference("window.panelWidth",preferredPanel.toString()) }
    }
    DisposableEffect(store) {
        onDispose { runCatching { store.setPreference("window.panelWidth",latestPanel.toString()) } }
    }
    fun refresh() { rows = store.tasks(); note = store.note(selected.toEpochDay())?.content.orEmpty() }
    fun attempt(action: () -> Unit) { try { action() } catch(e: Exception) { error = e.message ?: "Не удалось выполнить действие" } }
    fun select(day: LocalDate) { selected = day; month = YearMonth.from(day) }
    LaunchedEffect(Unit) { attempt { darkMode = store.preference("theme") == "DARK" } }
    LaunchedEffect(selected) { attempt { refresh() } }
    val tasks = remember(rows,selected) { Recurrence.tasksOn(rows,selected,LocalDateTime.now())
        .sortedWith(compareBy<TaskEntity> { it.status == TaskStatus.DONE }.thenBy { it.startMinute ?: 1440 }.thenBy { it.createdAtEpochMillis }) }
    MaterialTheme(colorScheme = if(darkMode) dark else light) {
        // Updater and editor state live above adaptive layout branches.
        UpdateControls(
            blocked = creating || editor != null || editingNote || deleting != null || error != null,
            onExit = onExit, dialogHeight = dialogHeight
        ) { openUpdates, updatesEnabled ->
        Surface(Modifier.fillMaxSize(),color = MaterialTheme.colorScheme.background) {
            BoxWithConstraints(Modifier.fillMaxSize().padding(8.dp).clipToBounds()) {
                val metrics = AdaptiveLayout.forWidth(maxWidth.value,preferredPanel)
                val compact = metrics.mode == WindowMode.COMPACT
                LaunchedEffect(compact) { if (!compact) drawerOpen = false }
                // Follow continuous resize directly. Animate only the change of navigation mode.
                val dock by animateFloatAsState(if (compact) 0f else 1f,tween(220))
                val visible by animateFloatAsState(if (!compact || drawerOpen) 1f else 0f,tween(220))
                if(onResizeObserved != null) SideEffect { onResizeObserved(ResizeObservation(maxWidth.value,maxHeight.value,metrics.mode,dock)) }
                val sideWidth = (metrics.drawerWidth * (1f-dock) + metrics.panelWidth*dock).dp
                val pageStart = ((metrics.panelWidth+8f)*dock).dp
                val paperWidth = (maxWidth.value-pageStart.value).coerceAtLeast(1f)
                val narrowPage = paperWidth < 590f
                val density = LocalDensity.current
                val lineStep = with(density) { 30.sp.toDp() }
                Column(Modifier.fillMaxSize().padding(start=pageStart).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surface)) {
                    Row(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(Color(0xff435b43),Color(0xff819477)))).padding(metrics.coverPadding.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        AnimatedVisibility(visible=compact, enter=expandHorizontally()+fadeIn(), exit=shrinkHorizontally()+fadeOut()) {
                            TextButton(onClick={ drawerOpen = !drawerOpen }, modifier=Modifier.semantics { contentDescription = "Календарь и меню" }) {
                                Text("☰",color=Color.White,fontSize=22.sp)
                            }
                        }
                        Column(Modifier.weight(1f)) {
                            Text(selected.format(dateFormat).replaceFirstChar { it.titlecase(ru) },fontSize = metrics.coverFont.sp,
                                color = Color.White,fontWeight = FontWeight.Bold,fontFamily = FontFamily.Serif)
                            Text("Личный ежедневник",color = Color.White,fontSize = 13.sp)
                        }
                        AnimatedVisibility(visible=compact,enter=expandHorizontally()+fadeIn(),exit=shrinkHorizontally()+fadeOut()) {
                            TextButton(onClick={ creating=true },modifier=Modifier.semantics { contentDescription = "Новая задача" }) { Text("＋",color=Color.White,fontSize=22.sp) }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp),verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { select(selected.minusDays(1)) }) { Text("‹ День") }
                        Spacer(Modifier.weight(1f))
                        Text("Выполнено: " + tasks.count { it.status == TaskStatus.DONE } + " / " + tasks.size,fontSize=13.sp)
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { select(selected.plusDays(1)) }) { Text("День ›") }
                    }
                    val line = if(darkMode) Color(0xff616b5e) else Color(0xffd7cdb8)
                    key(selected) {
                        Column(Modifier.weight(1f).fillMaxWidth().drawBehind {
                            val spacing = lineStep.roundToPx().toFloat().coerceAtLeast(1f)
                            var y = ((6.dp.toPx() + spacing*0.9f - paperScroll.value) % spacing + spacing) % spacing
                            while(y < size.height) { drawLine(line,Offset(0f,y),Offset(size.width,y),1.dp.toPx().coerceAtMost(1.5f)); y += spacing }
                            val margin = (metrics.paperInset*0.55f).dp.toPx()
                            drawLine(line,Offset(margin,0f),Offset(margin,size.height),1f)
                        }.verticalScroll(paperScroll).padding(start = metrics.paperInset.dp,end = 16.dp,top = 6.dp,bottom = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(0.dp)) {
                            val sections = listOf("Приоритетные" to tasks.filter { it.priority },
                                "Работа" to tasks.filter { !it.priority && it.category == TaskCategory.WORK },
                                "Личные" to tasks.filter { !it.priority && it.category == TaskCategory.PERSONAL })
                            sections.forEach { (heading, items) ->
                                Text(heading,Modifier.paperRows(lineStep),fontSize = 19.sp,lineHeight=30.sp,fontWeight = FontWeight.Bold,fontFamily = FontFamily.Serif,
                                    color = MaterialTheme.colorScheme.primary)
                                if(items.isEmpty()) Text("Нет задач",Modifier.paperRows(lineStep),fontSize = 13.sp,lineHeight=30.sp,color = MaterialTheme.colorScheme.onSurfaceVariant)
                                items.forEach { task ->
                                    TaskRow(task,narrowPage,lineStep,onToggle = { attempt { store.save(task.copy(status = if(task.status == TaskStatus.DONE) TaskStatus.PLANNED else TaskStatus.DONE,updatedAtEpochMillis = System.currentTimeMillis())); refresh() } },
                                        onEdit = { editor = task },onDelete = { deleting = task })
                                }
                            }
                            Row(Modifier.fillMaxWidth().paperRows(lineStep),verticalAlignment = Alignment.CenterVertically) {
                                Text("Заметки дня",Modifier.weight(1f),fontSize = 19.sp,lineHeight=30.sp,fontWeight = FontWeight.Bold,fontFamily = FontFamily.Serif,color = MaterialTheme.colorScheme.primary)
                                TextButton(onClick = { editingNote = true }) { Text("Изменить") }
                            }
                            Text(note.ifBlank { "Пока нет заметок" },Modifier.paperRows(lineStep),fontSize = 16.sp,lineHeight = 30.sp)
                        }
                    }
                }
                if (compact && visible > 0.001f) {
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha=0.25f*visible)).clickable { drawerOpen=false })
                }
                if (visible > 0.001f || !compact || drawerOpen) {
                    Box(Modifier.offset { IntOffset((-sideWidth.toPx()*(1f-visible)).toInt(),0) }
                        .width(sideWidth).fillMaxHeight().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surface)) {
                        Column(Modifier.fillMaxSize().verticalScroll(sidebarScroll).padding(12.dp),
                            verticalArrangement=Arrangement.spacedBy(10.dp)) {
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Text("Листамия",Modifier.weight(1f),fontFamily=FontFamily.Serif,fontWeight=FontWeight.Bold,fontSize=24.sp)
                                if (compact) TextButton(onClick={ drawerOpen=false }) { Text("×") }
                            }
                            CalendarPane(month,selected,{ month=it },{ select(it); if(compact) drawerOpen=false })
                            HorizontalDivider()
                            Button(onClick={ select(LocalDate.now()); drawerOpen=false },modifier=Modifier.fillMaxWidth()) { Text("Сегодня") }
                            OutlinedButton(onClick={ creating=true; drawerOpen=false },modifier=Modifier.fillMaxWidth()) { Text("＋ Задача") }
                            OutlinedButton(onClick={ editingNote=true; drawerOpen=false },modifier=Modifier.fillMaxWidth()) { Text("Заметка дня") }
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Text("Тёмная тема",Modifier.weight(1f))
                                Switch(darkMode,{ value -> attempt { store.setPreference("theme",if(value) "DARK" else "LIGHT"); darkMode=value } })
                            }
                            OutlinedButton(onClick={ drawerOpen=false; openUpdates() },modifier=Modifier.fillMaxWidth(),enabled=updatesEnabled) { Text("Настройки обновлений") }
                            Text("Windows · "+UpdateVersion.DISPLAY,fontSize=11.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (!compact && dock>0.98f) {
                    Box(Modifier.offset(x=(pageStart-8.dp).coerceAtLeast(0.dp)).width(8.dp).fillMaxHeight()
                        .draggable(orientation=Orientation.Horizontal,state=rememberDraggableState { delta ->
                            preferredPanel = (preferredPanel.coerceAtMost(metrics.panelLimit)+delta/density.density).coerceIn(218f,metrics.panelLimit)
                        }).semantics { contentDescription = "Изменить ширину календаря" },
                        contentAlignment=Alignment.Center) {
                        Box(Modifier.width(2.dp).height(42.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha=0.4f)))
                    }
                }
            }
        }
        }
        if(creating || editor != null) TaskDialog(selected,editor,dialogHeight,onClose = { creating = false; editor = null },onSave = { task ->
            attempt { store.save(task); refresh(); creating = false; editor = null }
        })
        if(editingNote) {
            var draft by remember(selected) { mutableStateOf(note) }
            AlertDialog(onDismissRequest = { editingNote = false },title = { Text("Заметки дня") },
                text = { OutlinedTextField(draft,{ draft = it },modifier = Modifier.fillMaxWidth().height(dialogHeight.coerceAtMost(260.dp)),label = { Text("Заметка") }) },
                confirmButton = { Button(onClick = { attempt { store.saveNote(DailyNoteEntity(selected.toEpochDay(),draft,System.currentTimeMillis())); refresh(); editingNote = false } },enabled = draft.length <= 100000) { Text("Сохранить") } },
                dismissButton = { TextButton(onClick = { editingNote = false }) { Text("Отмена") } })
        }
        deleting?.let { task -> AlertDialog(onDismissRequest = { deleting = null },title = { Text("Удалить задачу?") },
            text = { Column(Modifier.heightIn(max=dialogHeight).verticalScroll(rememberScrollState())) { Text(task.title) } },confirmButton = { Button(onClick = { attempt { store.delete(task); refresh(); deleting = null } }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Отмена") } }) }
        error?.let { message -> AlertDialog(onDismissRequest = { error = null },title = { Text("Ошибка") },
            text = { Column(Modifier.heightIn(max=dialogHeight).verticalScroll(rememberScrollState())) { Text(message) } },confirmButton = { TextButton(onClick = { error = null }) { Text("Закрыть") } }) }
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
private fun TaskRow(task: TaskEntity,narrow: Boolean,lineStep: Dp,onToggle: ()->Unit,onEdit: ()->Unit,onDelete: ()->Unit) {
    Row(Modifier.fillMaxWidth().paperRows(lineStep),verticalAlignment = Alignment.Top) {
        Checkbox(task.status == TaskStatus.DONE,{ onToggle() },modifier = Modifier.size(36.dp))
        Column(Modifier.weight(1f).clickable(onClick = onEdit).padding(horizontal=5.dp)) {
            Text(task.title,fontSize = 16.sp,lineHeight=30.sp)
            if(task.description.isNotBlank()) Text(task.description,fontSize = 13.sp,lineHeight=30.sp,maxLines = 2)
        }
        TextButton(onClick = onEdit,modifier=Modifier.semantics { contentDescription="Изменить задачу" },contentPadding=PaddingValues(horizontal=if(narrow) 6.dp else 12.dp)) { Text(if(narrow) "✎" else "Изменить") }
        TextButton(onClick = onDelete,modifier=Modifier.semantics { contentDescription="Удалить задачу" },contentPadding=PaddingValues(horizontal=if(narrow) 6.dp else 12.dp)) { Text(if(narrow) "×" else "Удалить",color = MaterialTheme.colorScheme.error) }
    }
}

// Quantize content blocks to the paper's line spacing, including multi-line tasks.
private fun Modifier.paperRows(step: Dp): Modifier = layout { measurable, constraints ->
    val p = measurable.measure(constraints.copy(minHeight=0))
    val grid = step.roundToPx().coerceAtLeast(1)
    val h = constraints.constrainHeight(((p.height+grid-1)/grid)*grid)
    layout(p.width,h) { p.placeRelative(0,0) }
}

@Composable
private fun TaskDialog(day: LocalDate, original: TaskEntity?, dialogHeight: Dp, onClose: ()->Unit,onSave: (TaskEntity)->Unit) {
    var title by remember(original) { mutableStateOf(original?.title.orEmpty()) }
    var description by remember(original) { mutableStateOf(original?.description.orEmpty()) }
    var category by remember(original) { mutableStateOf(original?.category ?: TaskCategory.PERSONAL) }
    var priority by remember(original) { mutableStateOf(original?.priority ?: false) }
    AlertDialog(onDismissRequest = onClose,title = { Text(if(original == null) "Новая задача" else "Изменить задачу") },
        text = { Column(Modifier.heightIn(max=dialogHeight).verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(8.dp)) {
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

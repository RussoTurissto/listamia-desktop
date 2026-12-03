package com.listamia.app

import androidx.compose.foundation.*
import androidx.compose.ui.window.WindowScope
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import com.listamia.app.ui.*
import com.listamia.app.media.CameraService
import com.listamia.app.media.AudioDevices
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.geometry.Rect
import kotlinx.coroutines.CancellationException
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.drawWithContent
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
import kotlinx.coroutines.flow.collect
import java.nio.file.Files
import java.nio.file.Path
import java.awt.Frame
import java.awt.Point
import java.awt.Robot
import java.awt.event.InputEvent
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
fun main(args: Array<String>) {
    // Let Skiko synchronize presentation with the active display.
    // No application FPS timer or constant repaint loop; keep the driver's fallback.
    // DXGI frequently discards presents while resizing a swap chain. Keep the
    // renderer override available for driver diagnostics and let Skiko handle fallback.
    if (System.getProperty("os.name").startsWith("Windows") && System.getenv("SKIKO_RENDER_API").isNullOrBlank()) {
        System.getProperties().putIfAbsent("skiko.renderApi", "OPENGL")
    }
    System.setProperty("skiko.vsync.enabled", "true")
    System.setProperty("skiko.vsync.framelimit.fallback.enabled", "true")
    installWindowChrome()
    val smoke = args.firstOrNull() == "--ci-resize-smoke"
    val directory = if (smoke) Path.of("resize-smoke-data").toAbsolutePath() else DiaryStore.defaultPath().parent
    val background = "--startup" in args
    val instance = DesktopInstance.acquireOrShow(directory, showExisting = !background) ?: return
    instance.use { launchDiary(instance, smoke, background && "--tray" in args, smoke && "--test-snap" in args) }
}

private fun launchDiary(instance: DesktopInstance, smoke: Boolean, startHidden: Boolean, testSnap:Boolean) = application {
    val report = remember { if(smoke) Path.of("resize-smoke.txt").toAbsolutePath() else null }
    val opened = remember { runCatching {
        DiaryStore(if(smoke) Path.of("resize-smoke-data","diary.db").toAbsolutePath() else DiaryStore.defaultPath()).also { if(smoke) seedCalendarSmoke(it) }
    } }
    val drawTimes = remember { if (smoke) FrameTimings() else null }
    var observed by remember { mutableStateOf<ResizeObservation?>(null) }
    val calendarProbe=remember { if(smoke) CalendarSmokeProbe() else null }
    var smokeAppearance by remember { mutableStateOf<Appearance?>(null) }
    val store = opened.getOrNull()
    val geometry = remember { WindowGeometry.restore(store) }
    val state = rememberWindowState(
        placement = if (geometry.maximized) WindowPlacement.Maximized else WindowPlacement.Floating,
        position = WindowPosition.Absolute(geometry.x.dp, geometry.y.dp),
        width = geometry.width.dp, height = geometry.height.dp
    )
    var visible by remember { mutableStateOf(!startHidden || store == null) }
    var canExitForUpdate by remember { mutableStateOf(store == null) }
    var backupOpen by remember { mutableStateOf(false) }
    var restoringBackup by remember { mutableStateOf(false) }
    var frame by remember { mutableStateOf<java.awt.Frame?>(null) }
    var tray by remember { mutableStateOf<DesktopTray?>(null) }
    var reminderMessages by remember { mutableStateOf(emptyList<String>()) }
    fun restore() {
        visible = true
        state.isMinimized = false
        SwingUtilities.invokeLater {
            frame?.let { window ->
                window.isVisible = true
                window.extendedState = window.extendedState and Frame.ICONIFIED.inv()
                window.toFront()
                window.requestFocus()
            }
        }
    }
    fun closeWindow() {
        if (tray != null) visible = false else exitApplication()
    }
    DisposableEffect(Unit) {
        val installed = DesktopTray.install(::restore, ::exitApplication)
        tray = installed
        if (installed == null) visible = true
        onDispose { installed?.close() }
    }
    LaunchedEffect(instance) { instance.listen(::restore) { if(canExitForUpdate) exitApplication() else restore() } }
    if (store != null) {
        com.listamia.app.ui.RunningBackups(store)
        if (!restoringBackup) RunningReminders(store) { messages ->
            reminderMessages = (reminderMessages + messages).takeLast(20)
            tray?.notify(messages)
        }
    }
    Window(onCloseRequest = ::closeWindow, visible = visible, title = "Листамия", icon = painterResource("brand/listamia.png"), undecorated = false, state = state) {
        SideEffect { frame = window }
        PersistWindowGeometry(window, store, geometry)
        if (store == null) {
            MaterialTheme { Surface(Modifier.fillMaxSize()) { Box(contentAlignment = Alignment.Center) {
                Column(horizontalAlignment=Alignment.CenterHorizontally) { Text("Не удалось открыть ежедневник.\n" + (opened.exceptionOrNull()?.message ?: "Ошибка базы данных")); Button(onClick=::exitApplication){Text("Закрыть")} }
            } } }
        } else Diary(store, state, onExit = ::exitApplication, onUpdateExitAllowed={canExitForUpdate=it}, reminderMessages = reminderMessages,
            showReminders = visible && !state.isMinimized, dismissReminders = { reminderMessages = emptyList() },
            drawTimings = drawTimes, onResizeObserved = if(smoke) { value -> observed = value } else null, smokeAppearance=smokeAppearance,
            backupOpen = backupOpen, onBackupOpen = { backupOpen = it }, onRestoringBackup = { restoringBackup = it },calendarProbe=calendarProbe)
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
                    log += "Skiko renderer: " + window.renderApi
                    log += "Native title bar: " + com.formdev.flatlaf.ui.FlatNativeWindowBorder.hasCustomDecoration(window)
                    log += "Window theme: " + javax.swing.UIManager.getLookAndFeel().name + "; root UI: " + window.rootPane.ui.javaClass.name + "; native support: " + com.formdev.flatlaf.ui.FlatNativeWindowBorder.isSupported()
                    val sizes = listOf(520 to 420,690 to 500,900 to 600,wideWidth to wideHeight,690 to 500)
                    val modes = listOf(WindowMode.COMPACT,WindowMode.COMPACT,WindowMode.MEDIUM,wideMode,WindowMode.COMPACT)
                    sizes.forEachIndexed { index, (width,height) ->
                        log += "Requesting native bounds " + width + "x" + height
                        Files.write(report,log)
                        // Programmatic layout coverage at fixed dimensions. This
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
                    // Exercise actual pointer input, not just programmatic window positioning.
                    val desktop = WindowGeometry.screens().firstOrNull()
                    if (desktop != null && desktop.width >= 760 && desktop.height >= 570) {
                        SwingUtilities.invokeLater {
                            window.isAlwaysOnTop = true
                            window.setLocation(desktop.x + 20, desktop.y + 20)
                            window.toFront()
                            window.requestFocus()
                        }
                        delay(500)
                        val before = window.location
                        val titleX = before.x + 100
                        val titleY = before.y + 20
                        withContext(Dispatchers.IO) {
                            val robot = Robot().apply { autoDelay = 35 }
                            robot.mouseMove(titleX, titleY)
                            robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
                            try {
                                repeat(10) { step -> robot.mouseMove(titleX + (step+1)*5, titleY + (step+1)*3) }
                            } finally { robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK) }
                        }
                        delay(250)
                        log += "Pointer displacement: " + (window.x-before.x) + "," + (window.y-before.y)
                        check(window.x-before.x in 32..60 && window.y-before.y in 16..40) { "Title drag did not follow pointer" }
                        log += "Pointer drag: actual title bar moved window"
                        val user32 = com.sun.jna.platform.win32.User32.INSTANCE
                        val handle = com.sun.jna.platform.win32.WinDef.HWND(com.sun.jna.Native.getComponentPointer(window))
                        fun nativeBounds() = com.sun.jna.platform.win32.WinDef.RECT().also { check(user32.GetWindowRect(handle,it)) }
                        val originalBounds = nativeBounds()
                        drawTimes?.start()
                        val y = (originalBounds.top + originalBounds.bottom) / 2
                        val x = (originalBounds.right-1 downTo originalBounds.right-18).first { screenX ->
                            val point = com.sun.jna.platform.win32.WinDef.LPARAM(((y shl 16) or (screenX and 0xffff)).toLong())
                            user32.SendMessage(handle,0x84,com.sun.jna.platform.win32.WinDef.WPARAM(0),point).toInt() == 11
                        }
                        withContext(Dispatchers.IO) {
                            val robot = Robot().apply { autoDelay = 20 }
                            check(user32.SetCursorPos(x.toLong(),y.toLong()))
                            robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
                            try {
                                repeat(3) {
                                    for (distance in 0..120 step 2) {
                                        check(user32.SetCursorPos((x-distance).toLong(),y.toLong()))
                                        delay(8)
                                    }
                                    for (distance in 120 downTo 0 step 2) {
                                        check(user32.SetCursorPos((x-distance).toLong(),y.toLong()))
                                        delay(8)
                                    }
                                }
                                check(user32.SetCursorPos((x-72).toLong(),y.toLong()))
                                delay(80)
                            } finally { robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK) }
                        }
                        withTimeout(5000) { while (kotlin.math.abs(nativeBounds().right - (originalBounds.right - 72)) > 8) delay(50) }
                        log += "Pointer resize: right border followed pointer"
                        log += drawTimes!!.finish()
                        delay(600)
                        suspend fun doubleClickTitle() {
                            val p = window.location
                            withContext(Dispatchers.IO) {
                                val robot = Robot().apply { autoDelay = 30 }
                                robot.mouseMove(p.x + 100, p.y + 20)
                                repeat(2) {
                                    robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
                                    robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
                                }
                            }
                        }
                        doubleClickTitle()
                        withTimeout(5000) { while ((window.extendedState and Frame.MAXIMIZED_BOTH) != Frame.MAXIMIZED_BOTH) delay(50) }
                        delay(650)
                        doubleClickTitle()
                        withTimeout(5000) { while ((window.extendedState and Frame.MAXIMIZED_BOTH) != 0) delay(50) }
                        log += "Pointer double click: maximize and restore"
                        window.isAlwaysOnTop = false
                        if (testSnap) {
                            suspend fun snap(key:Int) = withContext(Dispatchers.IO) {
                                val robot = Robot().apply { autoDelay=80 }
                                robot.keyPress(java.awt.event.KeyEvent.VK_WINDOWS)
                                try { robot.keyPress(key); robot.keyRelease(key) }
                                finally { robot.keyRelease(java.awt.event.KeyEvent.VK_WINDOWS) }
                            }
                            snap(java.awt.event.KeyEvent.VK_LEFT)
                            withTimeout(5000) { while (kotlin.math.abs(window.width - desktop.width/2) > 40 || kotlin.math.abs(window.x-desktop.x)>24) delay(50) }
                            log += "Snap: left half " + window.bounds
                            // Dismiss the system's suggestion panel and start the corner drag from a floating frame.
                            withContext(Dispatchers.IO) {
                                val robot = Robot()
                                robot.keyPress(java.awt.event.KeyEvent.VK_ESCAPE)
                                robot.keyRelease(java.awt.event.KeyEvent.VK_ESCAPE)
                            }
                            window.setBounds(desktop.x+120, desktop.y+100, 690, 500)
                            window.toFront()
                            delay(500)
                            val dragBounds=nativeBounds()
                            val startX=dragBounds.left+140
                            val startY=dragBounds.top+25
                            withContext(Dispatchers.IO) {
                                val robot=Robot().apply { autoDelay=40 }
                                check(user32.SetCursorPos(startX.toLong(),startY.toLong()))
                                robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
                                try {
                                    for (i in 40 downTo 0) {
                                        check(user32.SetCursorPos(startX.toLong()*i/40,startY.toLong()*i/40))
                                        delay(20)
                                    }
                                    delay(600)
                                } finally { robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK) }
                            }
                            delay(650)
                            log += "Corner drag bounds: " + window.bounds
                            check(window.height < desktop.height * 0.65 && kotlin.math.abs(window.y-desktop.y)<24 &&
                                kotlin.math.abs(window.width-desktop.width/2)<40) { "Corner snap did not settle" }
                            log += "Snap: upper left quarter " + window.bounds
                        }
                    } else {
                        log += "Pointer smoke skipped: insufficient virtual desktop work area"
                    }
                    check(calendarProbe!=null)
                    runCalendarSmoke(window,calendarProbe,wideWidth,wideHeight,{ smokeAppearance=it },log)
                    log += "Display refresh: " + window.graphicsConfiguration.device.displayMode.refreshRate + " Hz (reported, not measured FPS)"
                    val sample=LocalDate.of(2026,12,1)
                    check(sample.format(dateFormat)=="вторник, 1 декабря 2026"){"Russian locale unavailable: "+sample.format(dateFormat)}
                    check(YearMonth.from(sample).format(monthFormat)=="декабрь 2026"){"Russian month unavailable"}
                    log += "Locale smoke: "+sample.format(dateFormat)
                    for(paper in Paper.entries)for(night in listOf(false,true)){
                        val next=Appearance(paper=paper,dark=night,handwriting=night,headingHandwriting=night)
                        smokeAppearance=next
                        val seen=withTimeout(5000){snapshotFlow{observed}.first{it?.appearance==next}!!}
                        check(seen.pitch>0&&seen.row>=seen.pitch&&seen.row%seen.pitch==0)
                        log += "Appearance smoke: "+paper.name+" dark="+night+" pitch="+seen.pitch+" row="+seen.row
                        delay(60)
                    }
                    for (header in DiaryHeader.entries.filterNot { it == DiaryHeader.NONE }) {
                        for (night in listOf(false,true)) for (height in HeaderHeight.entries) {
                            val next = Appearance(header=header,headerHeight=height,dark=night)
                            smokeAppearance=next
                            withTimeout(5000) { snapshotFlow { observed }.first { it?.appearance == next } }
                            delay(40)
                        }
                        log += "Header smoke: " + header.name + " (three heights, two themes)"
                    }
                    val audio=withContext(Dispatchers.IO){AudioDevices.list(true).size to AudioDevices.list(false).size}
                    log += "Audio enumeration: inputs="+audio.first+" outputs="+audio.second
                    val cameraList=withContext(Dispatchers.IO){CameraService.list()}
                    log += "Camera enumeration: "+cameraList.size+" device(s), no capture"
                    // Launch the packaged executable twice as a shortcut would.
                    // Both children use the smoke profile and must signal this window.
                    val exe = ProcessHandle.current().info().command().orElseThrow()
                    check(tray != null) { "Windows tray icon could not be installed" }
                    closeWindow()
                    withTimeout(5000) { while (window.isShowing) delay(50) }
                    val now = LocalDateTime.now()
                    val title = "Проверка напоминания из трея"
                    val task = TaskEntity.create(now.toLocalDate(), title, TaskCategory.WORK,
                        now = System.currentTimeMillis() - 120000).copy(reminderMinute = now.hour * 60 + now.minute)
                    store.save(task)
                    store.save(TaskEntity.create(now.toLocalDate().minusDays(1),"Проверка невыполненной задачи",TaskCategory.WORK))
                    DailyReminderSettings.write(store,DailyReminderSettings(morning=true,
                        morningMinute=now.hour*60+now.minute,overdue=true,overdueMinute=now.hour*60+now.minute,
                        overdueAnchor=now.toLocalDate().toEpochDay()))
                    withTimeout(40000) { snapshotFlow { reminderMessages }.first { messages ->
                        title in messages && messages.any { it.startsWith("Утренняя сводка:") } &&
                            messages.any { it.startsWith("Невыполненных задач:") }
                    } }
                    log += "Daily reminders: morning and overdue notification processed with window hidden"
                    check(!window.isShowing) { "Reminder unexpectedly showed the hidden window" }
                    log += "Scheduled reminder: stored task processed with window hidden"
                    val children = List(2) { ProcessBuilder(exe, "--ci-resize-smoke").start() }
                    try {
                        withTimeout(15000) {
                            while (children.any { it.isAlive } || !window.isShowing || state.isMinimized) delay(50)
                        }
                        check(children.all { it.exitValue() == 0 })
                    } finally {
                        children.filter { it.isAlive }.forEach { it.destroyForcibly() }
                    }
                    log += "Tray smoke: window hidden, notification requested, two launches restored primary"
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

// The test samples Compose draw calls without requesting an additional frame.
private class FrameTimings {
    private var active=false
    private val starts=mutableListOf<Long>()
    private val durations=mutableListOf<Long>()
    @Synchronized fun start() { starts.clear(); durations.clear(); active=true }
    @Synchronized fun record(start:Long, duration:Long) {
        if (active) { starts.add(start); durations.add(duration) }
    }
    @Synchronized fun finish():String {
        active=false
        fun summary(values:List<Long>):String {
            if (values.isEmpty()) return "no samples"
            val sorted=values.sorted()
            return listOf(50,95,99).joinToString(" ") { percentile ->
                val index=kotlin.math.ceil(sorted.size * percentile / 100.0).toInt()-1
                "p" + percentile + "=" + String.format(Locale.ROOT,"%.2f",sorted[index]/1e6)
            }
        }
        return "Compose draw samples=" + starts.size + "; intervals ms " + summary(starts.zipWithNext { a,b -> b-a }) +
            "; CPU-side draw duration ms " + summary(durations)
    }
}

private data class ResizeObservation(val width:Float,val height:Float,val mode:WindowMode,val dock:Float,val appearance:Appearance,val pitch:Int,val row:Int)

@Composable
private fun WindowScope.Diary(store: DiaryStore, windowState: WindowState, onExit: () -> Unit, onUpdateExitAllowed:(Boolean)->Unit, reminderMessages:List<String>, showReminders:Boolean, dismissReminders:()->Unit, drawTimings: FrameTimings?, onResizeObserved: ((ResizeObservation)->Unit)? = null, smokeAppearance:Appearance?=null, backupOpen: Boolean = false, onBackupOpen: (Boolean) -> Unit = {}, onRestoringBackup: (Boolean) -> Unit = {},calendarProbe:CalendarSmokeProbe?=null) {
    val lanProbe = com.listamia.app.ui.rememberLanProbe(store.taskSync, store.localProfile, disabled = drawTimings != null)
    var selected by remember { mutableStateOf(LocalDate.now()) }
    var month by remember { mutableStateOf(YearMonth.from(selected)) }
    var data by remember(store) { mutableStateOf<DiaryDaySnapshot?>(null) }
    var refreshRevision by remember(store) { mutableStateOf(0L) }
    val remoteRevision by store.taskSync.updates.collectAsState()
    val rows=data?.rows.orEmpty()
    val categories=data?.categories.orEmpty()
    var viewingAttachments by remember { mutableStateOf<String?>(null) }
    var overdueOpen by remember { mutableStateOf(false) }
    var reviewUndo by remember { mutableStateOf<List<DiaryStore.ReviewChange>>(emptyList()) }
    var clock by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) { while(true) { clock=LocalDateTime.now(); delay(30000) } }
    val unfinished = remember(rows,clock) { Recurrence.unfinished(rows,clock) }
    val markedDays = remember(rows,month) { Recurrence.markedDays(rows,month,clock) }
    // Read this state directly inside the constrained page composition. A date
    // change invalidates the page even when its native dimensions do not change.
    val pageState=remember(store) { derivedStateOf(androidx.compose.runtime.structuralEqualityPolicy()) {
        diaryDayPage(selected,data,clock)
    } }
    var appearance by remember { mutableStateOf(runCatching { Appearance.read(store) }.getOrDefault(Appearance())) }
    val effectiveAppearance=smokeAppearance?:appearance
    val darkMode = effectiveAppearance.dark
    var settingsOpen by remember { mutableStateOf(false) }
    var devicesOpen by remember { mutableStateOf(false) }
    fun applyAppearance(a:Appearance) { store.setPreference("appearance.v1",a.encode()); appearance=a }
    var error by remember { mutableStateOf<String?>(null) }
    var editor by remember { mutableStateOf<TaskEntity?>(null) }
    var creating by remember { mutableStateOf(false) }
    var editingNote by remember { mutableStateOf(false) }
    SideEffect { store.taskSync.editingNoteDay = selected.toEpochDay().takeIf { editingNote } }
    var deleting by remember { mutableStateOf<TaskEntity?>(null) }
    var preferredPanel by remember { mutableStateOf(runCatching { store.preference("window.panelWidth")?.toFloatOrNull() }.getOrNull()?.takeIf { it.isFinite() }?.coerceIn(218f,360f) ?: 270f) }
    var drawerOpen by remember { mutableStateOf(false) }
    val sidebarScroll = rememberScrollState()
    val paperScroll = rememberScrollState()
    LaunchedEffect(selected) { paperScroll.scrollTo(0) }
    val dialogHeight by remember(windowState) { derivedStateOf { (windowState.size.height - 190.dp).coerceIn(100.dp,440.dp) } }
    val latestPanel by rememberUpdatedState(preferredPanel)
    LaunchedEffect(preferredPanel) {
        delay(400)
        runCatching { store.setPreference("window.panelWidth",preferredPanel.toString()) }
    }
    DisposableEffect(store) {
        onDispose { runCatching { store.setPreference("window.panelWidth",latestPanel.toString()) } }
    }
    fun refresh() { refreshRevision++ }
    fun attempt(action: () -> Unit) { try { action() } catch(e: Exception) { error = e.message ?: "Не удалось выполнить действие" } }
    fun select(day: LocalDate) {
        if(day==selected && month==YearMonth.from(day))return
        selected = day
        month = YearMonth.from(day)
    }
    LaunchedEffect(store,selected,refreshRevision,remoteRevision) {
        val requestedDay=selected
        val requestedRevision=refreshRevision
        val requestedRemote=remoteRevision
        try {
            val loaded=withContext(Dispatchers.IO){store.readDaySnapshot(requestedDay)}
            // Cancellation alone is not enough if a blocking JDBC read finishes
            // just after another click. Never publish an obsolete result.
            if(selected==requestedDay && refreshRevision==requestedRevision &&
                store.taskSync.updates.value==requestedRemote) data=loaded
        } catch(e:CancellationException){throw e}
        catch(e:Exception){
            if(selected==requestedDay && refreshRevision==requestedRevision){
                if(data?.day!=requestedDay)editingNote=false
                error=e.message?:"Не удалось загрузить записи дня"
            }
        }
    }
    val coverBrush = remember { Brush.linearGradient(listOf(Color(0xff435b43),Color(0xff819477))) }
    MaterialTheme(colorScheme = if(darkMode) dark else light) {
      CompositionLocalProvider(LocalAppearance provides effectiveAppearance, LocalDiaryDialogSize provides windowState.size) {
        val grid = paperGrid()
        CompositionLocalProvider(LocalGrid provides grid) {
        // Updater and editor state live above adaptive layout branches.
        UpdateControls(
            blocked = creating || editor != null || editingNote || deleting != null || error != null || settingsOpen || devicesOpen || backupOpen || overdueOpen || viewingAttachments != null || reminderMessages.isNotEmpty(),
            onExit = onExit, dialogHeight = dialogHeight
        ) { openUpdates, updatesEnabled ->
        SideEffect { onUpdateExitAllowed(updatesEnabled && !creating && editor==null && !editingNote && deleting==null && error==null && !settingsOpen && !devicesOpen && !backupOpen && !overdueOpen && viewingAttachments==null) }
        val frameProbe = if (drawTimings == null) Modifier else Modifier.drawWithContent {
            val start = System.nanoTime()
            drawContent()
            drawTimings.record(start, System.nanoTime() - start)
        }
        Column(Modifier.fillMaxSize().then(frameProbe).background(MaterialTheme.colorScheme.background)) {
            WindowChrome(window as javax.swing.JFrame, darkMode)
            Surface(Modifier.weight(1f).fillMaxWidth(),color = MaterialTheme.colorScheme.background) {
            BoxWithConstraints(Modifier.fillMaxSize().padding(8.dp).clipToBounds()) {
                val page=pageState.value
                if(calendarProbe!=null) SideEffect { calendarProbe.page=page; calendarProbe.month=month }
                // The native renderer receives an additional event-driven repaint
                // request after a different day or its loaded content is committed.
                // No continuous timer, frame loop, resize, or window recreation.
                LaunchedEffect(page) {
                    if(window.isShowing && !window.isMinimized) {
                        SwingUtilities.invokeLater {
                            if(window.isShowing && !window.isMinimized && pageState.value==page) {
                                window.contentPane.repaint()
                                window.repaint()
                            }
                        }
                    }
                }
                val maxTransition = maxHeight * 0.22f
                val metrics = AdaptiveLayout.forWidth(maxWidth.value,preferredPanel)
                val compact = metrics.mode == WindowMode.COMPACT
                LaunchedEffect(compact) { if (!compact) drawerOpen = false }
                // Apply the new pane geometry in the same layout pass as its breakpoint.
                val dock = if (compact) 0f else 1f
                val visible = if (!compact || drawerOpen) 1f else 0f
                if(onResizeObserved != null) SideEffect { onResizeObserved(ResizeObservation(maxWidth.value,maxHeight.value,metrics.mode,dock,effectiveAppearance,grid.pitch,grid.row)) }
                val sideWidth = (metrics.drawerWidth * (1f-dock) + metrics.panelWidth*dock).dp
                val pageStart = ((metrics.panelWidth+8f)*dock).dp
                val density = LocalDensity.current
                Column(Modifier.fillMaxSize().padding(start=pageStart).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surface)) {
                    Box(Modifier.fillMaxWidth().background(coverBrush)) {
                    val header = effectiveAppearance.header
                    if (header != DiaryHeader.NONE) HeaderArtwork(header,
                        Color(if (darkMode) effectiveAppearance.paper.dark else effectiveAppearance.paper.light),
                        Modifier.matchParentSize())
                    val transition = if (header == DiaryHeader.NONE) 0.dp else
                        effectiveAppearance.headerHeight.transition.dp.coerceAtMost(maxTransition)
                    Row(Modifier.fillMaxWidth().padding(bottom=transition).padding(metrics.coverPadding.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (compact) {
                            TextButton(onClick={ drawerOpen = !drawerOpen }, modifier=Modifier.then(calendarProbe?.region("drawer")?:Modifier).semantics { contentDescription = "Календарь и меню" }) {
                                Text("☰",color=Color.White,fontSize=22.sp)
                            }
                        }
                        Column(Modifier.weight(1f)) {
                            Text(page.title,modifier=Modifier.then(calendarProbe?.region("title")?:Modifier),fontSize = metrics.coverFont.sp,
                                color = Color.White,fontWeight = FontWeight.Bold,fontFamily = FontFamily.Serif)
                            Text("Личный ежедневник",color = Color.White,fontSize = 13.sp)
                        }
                        if (compact) {
                            TextButton(onClick={ creating=true },modifier=Modifier.semantics { contentDescription = "Новая задача" }) { Text("＋",color=Color.White,fontSize=22.sp) }
                        }
                    }
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp),verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { select(selected.minusDays(1)) }) { Text("‹ День") }
                        Spacer(Modifier.weight(1f))
                        Text(if(page.ready) "Выполнено: " + page.completed + " / " + page.tasks.size else "Загрузка…",fontSize=13.sp)
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { select(selected.plusDays(1)) }) { Text("День ›") }
                    }
                        Box(Modifier.weight(1f).fillMaxWidth().sheet(paperScroll)) {
                        Column(Modifier.fillMaxSize().then(calendarProbe?.region("body")?:Modifier).verticalScroll(paperScroll)
                            .padding(start=alignedPaperInset(metrics.paperInset.dp.coerceAtLeast(28.dp)),end=22.dp,bottom=20.dp),
                            verticalArrangement=Arrangement.spacedBy(0.dp)) {
                            if(!page.ready) PaperText("Загрузка задач…",small=true)
                            else page.sections.forEachIndexed { index, (heading, items) ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    page.categories.getOrNull(index-1)?.color?.let { color ->
                                        Box(Modifier.padding(end=6.dp).size(10.dp).background(Color(color), RoundedCornerShape(50)))
                                    }
                                    PaperText(heading,heading=true)
                                }
                                if(items.isEmpty()) PaperText("Нет задач",small=true)
                                items.forEach { task -> key(task.id) {
                                    TaskRow(task,category=page.categories.find { it.id==task.categoryKey() },onStatus={ status -> attempt { store.save(task.copy(status=status,updatedAtEpochMillis=System.currentTimeMillis()),expected=task); refresh() } },
                                        onEdit = { editor = task },onDelete = { deleting = task },
                                        attachmentCount=page.attachmentCounts[task.id]?:0,onAttachments={viewingAttachments=task.id})
                                } }
                            }
                            PaperText("Заметки дня",Modifier.fillMaxWidth().clickable(enabled=page.note!=null){editingNote=true},heading=true)
                            PaperText(page.note?.ifBlank { "Пока нет заметок" } ?: "Загрузка заметки…",
                                Modifier.fillMaxWidth().clickable(enabled=page.note!=null){editingNote=true},rich=true)
                        }
                            VerticalScrollbar(
                                adapter = rememberScrollbarAdapter(paperScroll),
                                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 3.dp),
                                style = LocalScrollbarStyle.current.copy(
                                    unhoverColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .46f),
                                    hoverColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .8f),
                                ),
                            )
                        }
                }
                if (compact && visible > 0.001f) {
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha=0.25f*visible)).clickable { drawerOpen=false })
                }
                if (visible > 0.001f || !compact || drawerOpen) {
                    Box(Modifier.offset { IntOffset((-sideWidth.toPx()*(1f-visible)).toInt(),0) }
                        .width(sideWidth).fillMaxHeight().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surface)) {
                        Column(Modifier.fillMaxSize().padding(12.dp)) {
                          Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(sidebarScroll),
                            verticalArrangement=Arrangement.spacedBy(10.dp)) {
                            if (compact) TextButton(onClick={ drawerOpen=false }) { Text("Закрыть меню") }
                            CalendarPane(month,page.day,{ month=it },{ select(it); if(compact) drawerOpen=false },markedDays,calendarProbe)
                            HorizontalDivider()
                            Button(onClick={ select(LocalDate.now()); drawerOpen=false },modifier=Modifier.fillMaxWidth()) { Text("Сегодня") }
                            OutlinedButton(onClick={ creating=true; drawerOpen=false },modifier=Modifier.fillMaxWidth()) { Text("＋ Задача") }
                            OutlinedButton(onClick={ editingNote=true; drawerOpen=false },enabled=page.note!=null,modifier=Modifier.fillMaxWidth()) { Text("Заметка дня") }
                            OutlinedButton(onClick={ overdueOpen=true; drawerOpen=false },modifier=Modifier.fillMaxWidth()) { Text("Невыполненные задачи (${unfinished.size})") }
                          }
                          HorizontalDivider(Modifier.padding(top=6.dp,bottom=4.dp))
                          SettingsGear(enabled=updatesEnabled,onClick={drawerOpen=false;settingsOpen=true},
                              modifier=Modifier.align(Alignment.CenterHorizontally))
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
        if(settingsOpen) SettingsDialog(appearance,{ a -> attempt { applyAppearance(a) } },dialogHeight,openUpdates,{devicesOpen=true},{settingsOpen=false},UpdateVersion.DISPLAY, store, categories, lanProbe, { onBackupOpen(true) }) { refresh() }
        if(devicesOpen) DeviceSettingsDialog(store,dialogHeight,{devicesOpen=false})
        if(backupOpen) com.listamia.app.ui.DiaryBackupDialog(store, onClose = { onBackupOpen(false) }, onRestoring = onRestoringBackup) {
            dismissReminders()
            attempt {
                reviewUndo = emptyList()
                appearance = Appearance.read(store)
                data = null
                preferredPanel = store.preference("window.panelWidth")?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(218f,360f) ?: 270f
                refresh()
            }
        }
        }
        viewingAttachments?.let { id ->
            val draft=rememberAttachmentDraft(store,"task:"+id)
            AttachmentPanel(store,draft,dialogHeight,{viewingAttachments=null},readOnly=true)
        }
        if(overdueOpen && editor==null) OverdueReviewDialog(unfinished,reviewUndo.isNotEmpty(),
            onClose={overdueOpen=false},onEdit={editor=it},
            onApply={ chosen,status,date ->
                try { reviewUndo=store.reviewUnfinished(chosen,status,date); refresh(); null }
                catch(e:Exception) { runCatching{refresh()}; e.message ?: "Не удалось изменить задачи" }
            },
            onUndo={
                try { store.undoReview(reviewUndo); reviewUndo=emptyList(); refresh(); null }
                catch(e:Exception) { runCatching{refresh()}; e.message ?: "Не удалось отменить действие" }
            })
        if(creating || editor != null) TaskEditorDialog(store,selected,editor,dialogHeight,
            onClose = { creating = false; editor = null },onSaved = { attempt{refresh()}; creating=false; editor=null })
        if(editingNote && pageState.value.note!=null) NoteEditorDialog(store,selected,pageState.value.note.orEmpty(),dialogHeight,
            onClose = { attempt{refresh()}; editingNote=false },
            onDay = { day -> select(day) })
        if(showReminders&&reminderMessages.isNotEmpty()&&!creating&&editor==null&&!editingNote&&!settingsOpen&&!devicesOpen&&!backupOpen&&deleting==null&&error==null&&!overdueOpen&&viewingAttachments==null) {
            DiaryDialog(onDismissRequest=dismissReminders,title={Text("Напоминания")},
                text={Column(Modifier.heightIn(max=dialogHeight).verticalScroll(rememberScrollState())){reminderMessages.forEach{Text(it)}}},
                confirmButton={TextButton(onClick=dismissReminders){Text("Закрыть")}},
                dismissButton=if(reminderMessages.any{it.startsWith("Невыполненных задач:")}) {{ TextButton(onClick={dismissReminders();overdueOpen=true}){Text("К задачам")} }} else null)
        }
        deleting?.let { task -> DiaryDialog(onDismissRequest = { deleting = null },title = { Text("Удалить задачу?") },
            text = { Column(Modifier.heightIn(max=dialogHeight).verticalScroll(rememberScrollState())) { Text(task.title) } },confirmButton = { Button(onClick = { attempt { store.delete(task, ensureCurrent = true); refresh(); deleting = null } }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Отмена") } }) }
        error?.let { message -> DiaryDialog(onDismissRequest = { error = null },title = { Text("Ошибка") },
            text = { Column(Modifier.heightIn(max=dialogHeight).verticalScroll(rememberScrollState())) { Text(message) } },confirmButton = { TextButton(onClick = { error = null }) { Text("Закрыть") } }) }
        }
      }
    }
}

@Composable
private fun CalendarPane(month: YearMonth, selected: LocalDate, onMonth: (YearMonth)->Unit, onDay: (LocalDate)->Unit, markedDays:Set<LocalDate> = emptySet(),calendarProbe:CalendarSmokeProbe?=null) {
    Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { onMonth(month.minusMonths(1)) }, contentPadding = PaddingValues(0.dp), modifier = Modifier.width(30.dp).then(calendarProbe?.region("previous-month")?:Modifier)) { Text("‹") }
        Text(remember(month) { month.format(monthFormat).replaceFirstChar { it.titlecase(ru) } },Modifier.weight(1f),fontWeight = FontWeight.Bold,fontSize = 13.sp)
        TextButton(onClick = { onMonth(month.plusMonths(1)) }, contentPadding = PaddingValues(0.dp), modifier = Modifier.width(30.dp).then(calendarProbe?.region("next-month")?:Modifier)) { Text("›") }
    }
    Row(Modifier.fillMaxWidth()) { listOf("Пн","Вт","Ср","Чт","Пт","Сб","Вс").forEach { label ->
        Box(Modifier.weight(1f),contentAlignment = Alignment.Center) { Text(label,fontSize = 11.sp) }
    } }
    val cells=remember(month) {
        val first=month.atDay(1)
        List(42) { index -> (index-first.dayOfWeek.value+2).takeIf { it in 1..month.lengthOfMonth() }?.let(month::atDay) }
    }
    repeat(6) { week ->
        Row(Modifier.fillMaxWidth()) {
            repeat(7) { weekday ->
                val date = cells[week*7+weekday]
                Box(Modifier.weight(1f).height(30.dp),contentAlignment = Alignment.Center) {
                    if(date != null) {
                        val active = date == selected
                        Box(Modifier.size(28.dp).then(calendarProbe?.region(date.toString())?:Modifier).clip(RoundedCornerShape(7.dp))
                            .background(if(active) MaterialTheme.colorScheme.primary else Color.Transparent)
                            .clickable { onDay(date) }.semantics {
                                contentDescription = date.format(dateFormat) + if(date in markedDays) ", есть задачи" else ""
                            },contentAlignment = Alignment.Center) {
                            val ink=if(active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary
                            Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
                                Text(date.dayOfMonth.toString(),fontSize=12.sp,lineHeight=14.sp,color=if(active) ink else MaterialTheme.colorScheme.onSurface)
                                Box(Modifier.size(4.dp).background(if(date in markedDays) ink else Color.Transparent,RoundedCornerShape(50)))
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TaskRow(task: TaskEntity,category:DiaryCategory?,onStatus:(TaskStatus)->Unit,onEdit:()->Unit,onDelete:()->Unit,attachmentCount:Int=0,onAttachments:()->Unit={}) {
    fun label(s:TaskStatus)=when(s){TaskStatus.PLANNED->"Запланирована";TaskStatus.DONE->"Выполнена";TaskStatus.NOT_DONE->"Не выполнена";TaskStatus.MISSED->"Пропущена"}
    val g=LocalGrid.current
    val rowDp=with(LocalDensity.current){g.row.toDp()}
    val color=when(task.status){TaskStatus.DONE->if(LocalAppearance.current.dark)Color(0xFF91C9A0)else Color(0xFF357A49);TaskStatus.NOT_DONE->MaterialTheme.colorScheme.error;TaskStatus.MISSED->MaterialTheme.colorScheme.onSurfaceVariant;TaskStatus.PLANNED->MaterialTheme.colorScheme.primary}
    Row(Modifier.fillMaxWidth().paperAligned(false),verticalAlignment=Alignment.Top) {
        ContextMenuArea(items={TaskStatus.entries.map{v->ContextMenuItem((if(v==task.status)"✓  "else"    ")+label(v)){onStatus(v)}}}) {
            Box(Modifier.size(rowDp).clickable{onStatus(if(task.status==TaskStatus.DONE)TaskStatus.PLANNED else TaskStatus.DONE)}
                .semantics{contentDescription="Статус: "+label(task.status)},contentAlignment=Alignment.Center) {
                Canvas(Modifier.size(18.dp)) {
                    val stroke=1.6.dp.toPx();fun p(x:Float,y:Float)=Offset(x*size.width,y*size.height)
                    fun l(x:Float,y:Float,x2:Float,y2:Float)=drawLine(color,p(x,y),p(x2,y2),stroke,cap=StrokeCap.Round)
                    drawCircle(color, size.minDimension * .44f, style = Stroke(stroke))
                    when (task.status) {
                        TaskStatus.PLANNED -> Unit
                        TaskStatus.DONE -> { l(.28f,.51f,.43f,.65f); l(.43f,.65f,.73f,.36f) }
                        TaskStatus.NOT_DONE -> { l(.5f,.29f,.5f,.53f); drawCircle(color, stroke / 2, p(.5f,.70f)) }
                        TaskStatus.MISSED -> l(.31f,.5f,.69f,.5f)
                    }
                }
            }
        }
        Box(Modifier.weight(1f)) {
            ContextMenuArea(items={listOf(ContextMenuItem("Редактировать",onEdit),ContextMenuItem("Удалить",onDelete))}) {
                Column(Modifier.fillMaxWidth().clickable(onClick=onEdit)) {
                    PaperText(task.title)
                    if (task.priority && category!=null) PaperText(category.title,small=true)
                    if(task.description.isNotBlank())PaperText(task.description,small=true,rich=true)
                }
            }
        }
        if(attachmentCount>0) PaperclipAction(attachmentCount,rowDp,onAttachments)
    }
}


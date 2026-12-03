package com.listamia.app

import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import com.listamia.app.data.*
import com.listamia.app.ui.*
import kotlinx.coroutines.*
import java.awt.Frame
import java.awt.Rectangle
import java.awt.Robot
import java.awt.event.InputEvent
import java.awt.image.BufferedImage
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.*

/** Only instantiated by --ci-resize-smoke. Never requests a redraw itself. */
internal class CalendarSmokeProbe {
    val regions=mutableMapOf<String,Rect>()
    var page:DiaryDayPage?=null
    var month:YearMonth?=null
    fun region(id:String):Modifier=Modifier.onGloballyPositioned { regions[id]=it.boundsInWindow() }
}

private fun smokeDays():List<LocalDate> {
    val month=YearMonth.now()
    return listOf(month.atDay(10),month.atDay(11),month.plusMonths(1).atDay(10))
}
private fun fixtureTitle(day:LocalDate)="Проверка календаря: "+if(day.dayOfMonth==10)"АААААААААААА" else "ББББББББ"
private fun fixtureNote(day:LocalDate)="Запись на "+day.toString()

internal fun seedCalendarSmoke(store:DiaryStore) {
    smokeDays().forEachIndexed { index,day ->
        val task=TaskEntity.create(day,fixtureTitle(day),TaskCategory.WORK,true).copy(
            id="calendar-smoke-$index",reminderOffsets="",status=if(index==1)TaskStatus.DONE else TaskStatus.PLANNED)
        store.save(task)
        store.saveNote(DailyNoteEntity(day.toEpochDay(),fixtureNote(day),System.currentTimeMillis()))
    }
}

internal suspend fun runCalendarSmoke(window:ComposeWindow,probe:CalendarSmokeProbe,wideWidth:Int,wideHeight:Int,
    appearance:(Appearance)->Unit,log:MutableList<String>) {
    val days=smokeDays()
    val robot=withContext(Dispatchers.IO){Robot().apply{autoDelay=25}}
    val work=window.graphicsConfiguration.bounds
    fun rectangle(r:Rect):Rectangle {
        val origin=window.contentPane.locationOnScreen
        val scale=window.graphicsConfiguration.defaultTransform
        return Rectangle(origin.x+floor(r.left/scale.scaleX).toInt(),origin.y+floor(r.top/scale.scaleY).toInt(),
            max(1,floor(r.width/scale.scaleX).toInt()),max(1,floor(r.height/scale.scaleY).toInt()))
    }
    suspend fun click(id:String) {
        withTimeout(5000){while(probe.regions[id]?.let{it.width>0&&it.height>0}!=true)delay(20)}
        val r=rectangle(requireNotNull(probe.regions[id]))
        withContext(Dispatchers.IO){
            robot.mouseMove(r.x+r.width/2,r.y+r.height/2)
            robot.mousePress(InputEvent.BUTTON1_DOWN_MASK);robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
        }
    }
    suspend fun awaitDay(day:LocalDate) {
        withTimeout(5000) {
            while(true){
                val p=probe.page
                if(p?.day==day && p.note==fixtureNote(day) && p.tasks.any{it.title==fixtureTitle(day)} &&
                    p.tasks.none{it.title.startsWith("Проверка календаря:")&&it.dateEpochDay!=day.toEpochDay()}) {
                    check(p.title.contains(day.dayOfMonth.toString()))
                    check(p.completed==if(day==days[1])1 else 0)
                    break
                }
                delay(20)
            }
        }
        check(window.isShowing&&!window.isMinimized)
    }
    suspend fun awaitMonth(month:YearMonth) = withTimeout(5000){while(probe.month!=month)delay(20)}
    suspend fun capture(rect:Rectangle)=withContext(Dispatchers.IO){robot.createScreenCapture(rect)}
    fun changed(a:BufferedImage,b:BufferedImage):Int {
        var count=0
        for(y in 0 until a.height)for(x in 0 until a.width){
            val p=a.getRGB(x,y);val q=b.getRGB(x,y)
            val delta=abs((p shr 16 and 255)-(q shr 16 and 255))+abs((p shr 8 and 255)-(q shr 8 and 255))+abs((p and 255)-(q and 255))
            if(delta>45)count++
        }
        return count
    }
    suspend fun verifyPixels(a:BufferedImage,b:BufferedImage,titleRect:Rectangle,bodyRect:Rectangle){
        withTimeout(4000){
            while(true){
                if(changed(a,capture(titleRect))>=25 && changed(b,capture(bodyRect))>=25)break
                delay(80)
            }
        }
    }
    window.extendedState=Frame.NORMAL
    window.setBounds(work.x+8,work.y+8,min(wideWidth,work.width-16),min(wideHeight,work.height-40))
    window.isAlwaysOnTop=true
    window.toFront();window.requestFocus()
    try {
        for(night in listOf(false,true)){
            appearance(Appearance(header=DiaryHeader.NONE,dark=night))
            delay(550)
            if(probe.month!=YearMonth.from(days[0])){
                click("previous-month");awaitMonth(YearMonth.from(days[0]))
            }
            click(days[0].toString());awaitDay(days[0]);delay(350)
            val titleRect=rectangle(requireNotNull(probe.regions["title"]))
            val bodyRect=rectangle(requireNotNull(probe.regions["body"])).apply{height=min(height,190)}
            val a=capture(titleRect);val b=capture(bodyRect)
            val bounds=window.bounds
            click(days[1].toString());awaitDay(days[1])
            verifyPixels(a,b,titleRect,bodyRect)
            check(bounds==window.bounds){"Calendar click must not resize the window"}
            click(days[0].toString());awaitDay(days[0])
            log+="Calendar pixels: dark=$night; real click changed title, task list and note without hiding/resizing"
        }
        click("next-month");awaitMonth(YearMonth.from(days[2]))
        click(days[2].toString());awaitDay(days[2])
        click("previous-month");awaitMonth(YearMonth.from(days[0]))
        click(days[1].toString());awaitDay(days[1])
        log+="Calendar month: switched to next month and back by mouse"
        // Use the narrow menu as the user does, not a direct state assignment.
        window.setSize(690,500);delay(500)
        probe.regions.remove(days[0].toString())
        click("drawer");click(days[0].toString());awaitDay(days[0])
        probe.regions.remove(days[1].toString())
        click("drawer");click(days[1].toString());awaitDay(days[1])
        log+="Calendar compact: selected two dates via drawer"
    } finally {window.isAlwaysOnTop=false}
}

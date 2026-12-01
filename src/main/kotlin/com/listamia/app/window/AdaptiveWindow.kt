package com.listamia.app.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import com.listamia.app.data.DiaryStore
import java.awt.Dimension
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.WindowStateListener
import javax.swing.JFrame
import javax.swing.Timer
import kotlin.math.min

internal enum class WindowMode { COMPACT, MEDIUM, EXPANDED }

internal data class AdaptiveLayout(
    val mode: WindowMode, val panelWidth: Float, val panelLimit: Float, val drawerWidth: Float,
    val coverFont: Float, val coverPadding: Float, val paperInset: Float
) {
    companion object {
        // Inputs are logical dp, not physical monitor pixels.
        fun forWidth(width: Float, preferred: Float): AdaptiveLayout {
            val available = width.takeIf { it.isFinite() }?.coerceAtLeast(1f) ?: 1100f
            val wide = ((available-740f)/360f).coerceIn(0f,1f)
            val limit = (218f + 142f*wide).coerceAtMost((available-420f).coerceAtLeast(218f))
            val requested = preferred.takeIf { it.isFinite() } ?: 270f
            val panel = requested.coerceIn(218f,limit)
            val drawer = requested.coerceIn(248f,330f).coerceAtMost((available-28f).coerceAtLeast(1f))
            val mode = when {
                available < 740f -> WindowMode.COMPACT
                available < 1050f -> WindowMode.MEDIUM
                else -> WindowMode.EXPANDED
            }
            val scale = ((available-440f)/660f).coerceIn(0f,1f)
            return AdaptiveLayout(mode,panel,limit,drawer,19f+6f*scale,10f+8f*scale,22f+12f*scale)
        }
    }
}

internal data class WindowGeometry(val x: Int,val y: Int,val width: Int,val height: Int,val maximized: Boolean) {
    fun encode(): String = listOf("1",x,y,width,height,if(maximized) 1 else 0).joinToString(",")
    fun bounds() = Rectangle(x,y,width,height)
    companion object {
        const val KEY = "window.geometry.v1"
        const val MIN_WIDTH = 480
        const val MIN_HEIGHT = 360
        fun decode(raw: String?): WindowGeometry? {
            val p = raw?.split(",") ?: return null
            if (p.size != 6 || p[0] != "1" || p[5] !in listOf("0","1")) return null
            val n = p.subList(1,5).map { it.toIntOrNull() ?: return null }
            if (n[2] !in 1..100000 || n[3] !in 1..100000 || n[0] !in -100000..100000 || n[1] !in -100000..100000) return null
            return WindowGeometry(n[0],n[1],n[2],n[3],p[5]=="1")
        }
        fun fit(saved: WindowGeometry?, screens: List<Rectangle>): WindowGeometry {
            val valid = screens.filter { it.width > 0 && it.height > 0 }
            val primary = valid.firstOrNull() ?: Rectangle(0,0,1100,780)
            val source = saved?.bounds()
            val target = if (source == null) primary else valid.maxByOrNull {
                val i = it.intersection(source)
                if(i.isEmpty) 0L else i.width.toLong()*i.height
            }?.takeIf { it.intersects(source) } ?: primary
            val width = (saved?.width ?: 1100).coerceIn(min(MIN_WIDTH,target.width),target.width)
            val height = (saved?.height ?: 780).coerceIn(min(MIN_HEIGHT,target.height),target.height)
            val x = (saved?.x ?: (target.x+(target.width-width)/2)).coerceIn(target.x,target.x+target.width-width)
            val y = (saved?.y ?: (target.y+(target.height-height)/2)).coerceIn(target.y,target.y+target.height-height)
            return WindowGeometry(x,y,width,height,saved?.maximized ?: false)
        }
        fun screens(): List<Rectangle> = runCatching {
            val env = GraphicsEnvironment.getLocalGraphicsEnvironment()
            val devices = listOf(env.defaultScreenDevice)+env.screenDevices.filter { it != env.defaultScreenDevice }
            devices.map { device ->
                val gc=device.defaultConfiguration
                val b=gc.bounds
                val i=Toolkit.getDefaultToolkit().getScreenInsets(gc)
                Rectangle(b.x+i.left,b.y+i.top,b.width-i.left-i.right,b.height-i.top-i.bottom)
            }
        }.getOrDefault(emptyList())
        fun restore(store: DiaryStore?): WindowGeometry =
            fit(decode(runCatching { store?.preference(KEY) }.getOrNull()),screens())
    }
}

// Save after resizing settles. Keep normal bounds when maximized or minimized.
@Composable
internal fun PersistWindowGeometry(window: JFrame,store: DiaryStore?,initial: WindowGeometry) {
    DisposableEffect(window,store) {
        val primary = WindowGeometry.screens().firstOrNull()
        window.minimumSize = Dimension(min(WindowGeometry.MIN_WIDTH,primary?.width ?: WindowGeometry.MIN_WIDTH),
            min(WindowGeometry.MIN_HEIGHT,primary?.height ?: WindowGeometry.MIN_HEIGHT))
        var normal=initial.bounds()
        var maximized=initial.maximized
        var lastSaved=initial.encode()
        fun save() {
            val flags=window.extendedState
            if ((flags and Frame.ICONIFIED) == 0) {
                maximized = (flags and Frame.MAXIMIZED_BOTH) == Frame.MAXIMIZED_BOTH
                if (flags == Frame.NORMAL && window.width >= 1 && window.height >= 1) normal=window.bounds
            }
            val value=WindowGeometry(normal.x,normal.y,normal.width,normal.height,maximized).encode()
            if(value != lastSaved && store != null) {
                if(runCatching { store.setPreference(WindowGeometry.KEY,value) }.isSuccess) lastSaved=value
            }
        }
        val timer=Timer(450) { save() }.apply { isRepeats=false }
        val component=object:ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) { timer.restart() }
            override fun componentMoved(e: ComponentEvent) { timer.restart() }
        }
        val stateListener=WindowStateListener { timer.restart() }
        window.addComponentListener(component)
        window.addWindowStateListener(stateListener)
        onDispose {
            timer.stop()
            window.removeComponentListener(component)
            window.removeWindowStateListener(stateListener)
            save()
        }
    }
}

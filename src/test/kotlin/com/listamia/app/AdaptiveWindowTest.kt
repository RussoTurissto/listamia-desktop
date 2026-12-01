package com.listamia.app

import com.listamia.app.window.*
import java.awt.Rectangle
import kotlin.test.*

class AdaptiveWindowTest {
    @Test fun breakpointAndContinuousDimensions() {
        assertEquals(WindowMode.COMPACT,AdaptiveLayout.forWidth(480f,270f).mode)
        assertEquals(WindowMode.COMPACT,AdaptiveLayout.forWidth(739f,270f).mode)
        assertEquals(WindowMode.MEDIUM,AdaptiveLayout.forWidth(740f,270f).mode)
        assertEquals(WindowMode.EXPANDED,AdaptiveLayout.forWidth(1050f,270f).mode)
        for(width in 480..3000) {
            val a=AdaptiveLayout.forWidth(width.toFloat(),320f)
            val b=AdaptiveLayout.forWidth(width+1f,320f)
            assertTrue(kotlin.math.abs(a.coverFont-b.coverFont)<0.1f)
            assertTrue(kotlin.math.abs(a.panelWidth-b.panelWidth)<1f)
            assertTrue(a.drawerWidth<=width-28f)
            assertTrue(a.coverFont in 19f..25f)
            if(a.mode != WindowMode.COMPACT) assertTrue(width-a.panelWidth>=420f)
        }
    }
    @Test fun panelRespectsAvailableWidthAndInvalidPreferences() {
        assertEquals(218f,AdaptiveLayout.forWidth(740f,360f).panelWidth)
        assertEquals(360f,AdaptiveLayout.forWidth(1600f,999f).panelWidth)
        assertEquals(218f,AdaptiveLayout.forWidth(1600f,-1f).panelWidth)
        assertEquals(270f,AdaptiveLayout.forWidth(1600f,Float.NaN).panelWidth)
    }
    @Test fun geometryRoundTripAndMonitorRemoval() {
        val g=WindowGeometry(-1400,80,900,650,true)
        assertEquals(g,WindowGeometry.decode(g.encode()))
        assertNull(WindowGeometry.decode("invalid"))
        assertNull(WindowGeometry.decode("1,0,0,-1,900,0"))
        val primary=Rectangle(0,0,1920,1040)
        val secondary=Rectangle(-1600,0,1600,900)
        assertEquals(g,WindowGeometry.fit(g,listOf(primary,secondary)))
        val restored=WindowGeometry.fit(g,listOf(primary))
        assertTrue(primary.contains(restored.bounds()))
        assertTrue(restored.maximized)
    }
    @Test fun fitsLogicalScreenAtHighDpiAndTinyWorkArea() {
        val huge=WindowGeometry(9000,9000,3840,2160,false)
        for(screen in listOf(Rectangle(0,0,960,500),Rectangle(0,0,1280,680),Rectangle(-640,0,640,420),Rectangle(0,0,400,300))) {
            val fitted=WindowGeometry.fit(huge,listOf(screen))
            assertTrue(screen.contains(fitted.bounds()))
            assertTrue(fitted.width>=minOf(480,screen.width))
            assertTrue(fitted.height>=minOf(360,screen.height))
        }
    }
}

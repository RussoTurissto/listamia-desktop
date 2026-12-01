package com.listamia.app
import com.listamia.app.ui.*
import kotlin.test.*
class AppearanceTest {
    @Test fun roundTrip() {
        Paper.entries.forEach { paper -> val a=Appearance(paper,Ink.VIOLET,true,true,false,true);assertEquals(a,Appearance.decode(a.encode())) }
        assertEquals(Appearance(dark=true),Appearance.decode("bad",true))
    }
    @Test fun baselineAlignment() {
        for(pitch in listOf(8,24,31,45))for(inset in 0 until pitch)for(b in 1..100) {
            val shift=alignedShift(b,pitch,inset)
            assertTrue(shift in 0 until pitch)
            assertEquals(0,(b+shift+inset)%pitch)
        }
    }
}

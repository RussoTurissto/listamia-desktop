package com.listamia.app
import com.listamia.app.ui.*
import kotlin.test.*
class AppearanceTest {
    @Test fun roundTrip() {
        Paper.entries.forEach { paper -> val a=Appearance(paper,Ink.VIOLET,true,true,false,true);assertEquals(a,Appearance.decode(a.encode())) }
        assertEquals(Appearance(dark=true),Appearance.decode("bad",true))
    }
    @Test fun legacyAppearanceAndMalformedExtension() {
        val legacy="GRID|VIOLET|true|false|false|true"
        val expected=Appearance(Paper.GRID,Ink.VIOLET,true,false,false,true)
        assertEquals(expected,Appearance.decode(legacy))
        assertEquals(expected,Appearance.decode(legacy+"|unknown|invalid"))
    }
    @Test fun headingModesAndIndependentInk() {
        val blue=parseHeadingHex("#28558C")!!
        val custom=Appearance(ink=Ink.GREEN,headingColor=blue,priorityColor=0xFFA43737.toInt(),
            workColor=0xFF112233.toInt(),notesColor=0xFFABCDEF.toInt())
        assertEquals(custom,Appearance.decode(custom.encode()))
        assertEquals(blue,custom.rawHeadingColor(HeadingSection.PERSONAL))
        val individual=custom.copy(headingColorMode=HeadingColorMode.INDIVIDUAL)
        assertEquals(custom.workColor,individual.rawHeadingColor(HeadingSection.WORK))
        assertNull(individual.rawHeadingColor(HeadingSection.PERSONAL))
        assertEquals(custom.ink,individual.withSectionColor(HeadingSection.WORK,blue).ink)
        assertEquals(HeadingSection.PRIORITY.suggested,custom.copy(headingColorMode=HeadingColorMode.IMPORTANCE).rawHeadingColor(HeadingSection.PRIORITY))
        assertEquals(individual,Appearance.decode(individual.encode()))
        assertNull(parseHeadingHex("12345"));assertNull(parseHeadingHex("abcdefg"));assertNull(parseHeadingHex("00000x"))
    }
    @Test fun headingContrastOnEveryPaper() {
        for(paper in Paper.entries)for(dark in listOf(false,true))for(mode in HeadingColorMode.entries)for((_,color)in headingPalette) {
            val a=Appearance(paper=paper,dark=dark,headingColorMode=mode,headingColor=color,
                priorityColor=color,workColor=color,personalColor=color,notesColor=color)
            val background=androidx.compose.ui.graphics.Color(if(dark)paper.dark else paper.light)
            for(section in HeadingSection.entries) {
                val actual=paperHeadingColor(a,section)
                assertTrue(headingContrast(actual,background)>=4.49f,"$paper $dark $mode $color $section")
                assertEquals(actual,paperHeadingColor(a.copy(ink=Ink.BLUE),section))
            }
        }
    }
    @Test fun bundledIconHasTransparentCorners() {
        val resource=checkNotNull(javaClass.getResourceAsStream("/brand/listamia.png"))
        val png=resource.use{javax.imageio.ImageIO.read(it)}
        assertEquals(256,png.width);assertEquals(256,png.height)
        assertEquals(0,png.getRGB(0,0) ushr 24)
        assertEquals(0,png.getRGB(255,255) ushr 24)
        assertEquals(255,png.getRGB(128,128) ushr 24)
        val ico=java.nio.file.Files.readAllBytes(java.nio.file.Path.of("assets/listamia.ico"))
        val header=java.nio.ByteBuffer.wrap(ico).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(0,header.short.toInt());assertEquals(1,header.short.toInt())
        val count=header.short.toInt();assertEquals(10,count)
        val sizes=mutableListOf<Int>()
        repeat(count) {
            val width=header.get().toInt() and 255;val height=header.get().toInt() and 255
            assertEquals(width,height);sizes.add(if(width==0)256 else width)
            header.get();header.get();header.short;assertEquals(32,header.short.toInt())
            val bytes=header.int;val offset=header.int
            assertTrue(bytes>0 && offset>=6+16*count && offset+bytes<=ico.size)
        }
        assertEquals(listOf(16,20,24,32,40,48,64,96,128,256),sizes)
    }
    @Test fun baselineAlignment() {
        for(pitch in listOf(8,24,31,45))for(inset in 0 until pitch)for(b in 1..100) {
            val shift=alignedShift(b,pitch,inset)
            assertTrue(shift in 0 until pitch)
            assertEquals(0,(b+shift+inset)%pitch)
        }
    }
}

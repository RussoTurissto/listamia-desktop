package com.listamia.app.domain
import org.junit.Assert.*
import org.junit.Test
class RichTextTest{
    @Test fun roundTripLegacyAndEdit(){
        val original="**Старый текст** и https://example.com"
        assertEquals(original,RichText.plain(original))
        val marked=RichText.toggle(RichDocument(original),2,8,InkMark.BOLD)
        val restored=RichText.decode(RichText.encode(marked))
        assertEquals(marked,restored)
        val changed=RichText.edit(restored,"А "+original)
        assertEquals(4,changed.spans.single().start)
        assertEquals(10,changed.spans.single().end)
        assertEquals(original,RichText.decode(RichText.encode(RichText.toggle(restored,2,8,InkMark.BOLD))).text)
    }
    @Test fun numberedListAcrossSelectedLines(){
        val doc=RichText.toggle(RichDocument("Один\nДва\nТри"),0,4,InkMark.BOLD)
        val (list,_)=RichText.list(doc,0,doc.text.length,true)
        assertEquals("1. Один\n2. Два\n3. Три",list.text)
        assertEquals("Один",list.text.substring(list.spans.single().start,list.spans.single().end))
        assertEquals(list.text,RichText.list(list,0,list.text.length,true).first.text)
    }
    @Test fun linkValidation(){
        assertTrue(RichText.safeLink("https://example.com/path"))
        assertFalse(RichText.safeLink("javascript:alert(1)"))
        assertFalse(RichText.safeLink("file:///data/private"))
    }
}

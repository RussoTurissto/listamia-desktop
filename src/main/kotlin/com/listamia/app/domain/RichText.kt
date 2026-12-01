package com.listamia.app.domain

import java.util.Base64

enum class InkMark { BOLD, ITALIC, UNDERLINE, STRIKE, HIGHLIGHT, LINK }
data class InkSpan(val start:Int,val end:Int,val mark:InkMark,val value:String="")
data class RichDocument(val text:String,val spans:List<InkSpan> = emptyList())

/** Explicit version marker; ordinary historical text is never parsed as Markdown or HTML. */
object RichText {
    private const val PREFIX="\u001eLISTAMIA-RICH-1\n"
    private const val MAX_SPANS=2000
    private val encoder=Base64.getUrlEncoder().withoutPadding()
    private val decoder=Base64.getUrlDecoder()
    private fun enc(s:String)=encoder.encodeToString(s.toByteArray(Charsets.UTF_8))
    private fun dec(s:String)=decoder.decode(s).toString(Charsets.UTF_8)
    fun safeLink(value:String):Boolean=runCatching{
        val uri=java.net.URI(value)
        uri.scheme?.lowercase(java.util.Locale.ROOT) in listOf("http","https") &&
            !uri.host.isNullOrBlank() && uri.rawUserInfo==null && value.length<=2048
    }.getOrDefault(false)
    private fun valid(doc:RichDocument)=doc.spans.size<=MAX_SPANS &&
        doc.spans.all{it.start>=0&&it.end>it.start&&it.end<=doc.text.length&&
            (if(it.mark==InkMark.LINK)safeLink(it.value) else it.value.isEmpty())}
    fun encode(doc:RichDocument):String{
        require(valid(doc))
        if(doc.spans.isEmpty()&&!doc.text.startsWith(PREFIX))return doc.text
        return PREFIX+enc(doc.text)+"\n"+doc.spans.joinToString("\n"){
            "${it.start}|${it.end}|${it.mark.name}|${enc(it.value)}"
        }
    }
    fun decode(value:String):RichDocument{
        if(!value.startsWith(PREFIX))return RichDocument(value)
        return runCatching{
            val parts=value.removePrefix(PREFIX).split('\n')
            require(parts.size in 2..MAX_SPANS+1)
            val doc=RichDocument(dec(parts.first()),parts.drop(1).filter{it.isNotEmpty()}.map{
                val f=it.split('|');require(f.size==4)
                InkSpan(f[0].toInt(),f[1].toInt(),InkMark.valueOf(f[2]),dec(f[3]))
            })
            require(valid(doc) && encode(doc)==value)
            doc
        }.getOrElse{RichDocument(value)}
    }
    fun plain(value:String)=decode(value).text
    fun edit(doc:RichDocument,text:String):RichDocument{
        if(doc.text==text)return doc
        val old=doc.text
        val common=minOf(old.length,text.length)
        var a=0;while(a<common&&old[a]==text[a])a++
        var suffix=0;while(suffix<common-a&&old[old.lastIndex-suffix]==text[text.lastIndex-suffix])suffix++
        val b=old.length-suffix
        val delta=text.length-old.length
        val insertionEnd=b+delta
        val spans=doc.spans.mapNotNull{s->
            val start=when{ s.start<a->s.start;s.start>=b->s.start+delta;else->a }
            val end=when{ s.end<=a->s.end;s.end>=b->s.end+delta;else->insertionEnd }
            if(start<end && start>=0 && end<=text.length)s.copy(start=start,end=end)else null
        }
        return RichDocument(text,spans)
    }
    /** Prefix all selected lines, preserving the ranges of existing formatting. */
    fun list(doc:RichDocument,start:Int,end:Int,numbered:Boolean):Pair<RichDocument,Int>{
        val text=doc.text
        val a=start.coerceIn(0,text.length)
        val b=end.coerceIn(a,text.length)
        val first=if(a==0)0 else text.lastIndexOf('\n',a-1)+1
        val last=if(b>a&&text[b-1]=='\n')b-1 else b
        val starts=mutableListOf(first)
        for(i in first until last)if(text[i]=='\n')starts+=i+1
        val previous=if(first>0)text.substring(0,first-1).substringAfterLast('\n')else ""
        val pattern=Regex("^(?:• |[0-9]+\\. )")
        val priorNumber=Regex("^([0-9]+)\\. ").find(previous)?.groupValues?.get(1)?.toIntOrNull()?:0
        var next=doc
        starts.asReversed().forEachIndexed{idx,pos->
            val ordinal=starts.size-idx+priorNumber
            val prefix=if(numbered)"$ordinal. " else "• "
            val old=pattern.find(next.text.substring(pos))?.value.orEmpty()
            next=edit(next,next.text.replaceRange(pos,pos+old.length,prefix))
        }
        return next to (b+next.text.length-text.length).coerceIn(0,next.text.length)
    }
    fun toggle(doc:RichDocument,start:Int,end:Int,mark:InkMark,value:String=""):RichDocument{
        if(start<0||end>doc.text.length||start>=end)return doc
        if(mark==InkMark.LINK&&!safeLink(value))return doc
        val same=doc.spans.filter{it.mark==mark&&it.start<end&&it.end>start}
        val remove=same.any{it.start<=start&&it.end>=end&&it.value==value}
        val rest=doc.spans.flatMap{s->
            if(s.mark!=mark||s.end<=start||s.start>=end)listOf(s)else buildList{
                if(s.start<start)add(s.copy(end=start))
                if(s.end>end)add(s.copy(start=end))
            }
        }
        val next=RichDocument(doc.text,if(remove)rest else rest+InkSpan(start,end,mark,value))
        return if(valid(next))next else doc
    }
}

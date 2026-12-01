package com.listamia.app.domain

import java.util.Base64
import java.util.UUID

data class ChecklistItem(val id:String,val text:String,val done:Boolean=false)

/** A bounded, canonical, lossless representation stored with the task, including occurrence overrides. */
object TaskChecklist {
    const val MAX_ITEMS=100
    const val MAX_TEXT=300
    private val encoder=Base64.getUrlEncoder().withoutPadding()
    private val decoder=Base64.getUrlDecoder()
    fun encode(items:List<ChecklistItem>):String {
        require(items.size<=MAX_ITEMS && items.map{it.id}.toSet().size==items.size)
        return items.joinToString("\n"){item->
            require(UUID.fromString(item.id).toString()==item.id)
            require(item.text.isNotBlank() && item.text.length<=MAX_TEXT && item.text.none{it.isISOControl()})
            item.id+"|"+(if(item.done)"1" else "0")+"|"+encoder.encodeToString(item.text.toByteArray(Charsets.UTF_8))
        }
    }
    fun decode(value:String):List<ChecklistItem> {
        if(value.isEmpty())return emptyList()
        require(value.length<=MAX_ITEMS*(MAX_TEXT*6+40))
        val result=value.split('\n').map{line->
            val p=line.split('|');require(p.size==3 && p[1] in listOf("0","1"))
            ChecklistItem(p[0],decoder.decode(p[2]).toString(Charsets.UTF_8),p[1]=="1")
        }
        require(encode(result)==value)
        return result
    }
    fun valid(value:String)=runCatching{decode(value)}.isSuccess
    fun newItem(text:String)=ChecklistItem(UUID.randomUUID().toString(),text.trim())
    fun reset(value:String)=encode(decode(value).map{it.copy(done=false)})
    fun toggle(value:String,id:String,done:Boolean)=encode(decode(value).map{if(it.id==id)it.copy(done=done) else it})
    fun summary(value:String):String {
        val items=decode(value)
        return "${items.count{it.done}} из ${items.size}"
    }
}

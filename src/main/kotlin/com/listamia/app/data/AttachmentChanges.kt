package com.listamia.app.data
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
data class PendingAttachment(val id:String,val name:String,val mime:String,val path:Path)
data class AttachmentChanges(val add:List<PendingAttachment> = emptyList(),val remove:Set<String> = emptySet(),val rename:Map<String,String> = emptyMap()) {
    companion object {
        const val MAX_FILE=50L*1024*1024
        const val MAX_TOTAL=200L*1024*1024
        const val MAX_COUNT=20
        fun validName(name:String)=name.isNotBlank()&&name.length<=255&&name.none{it.isISOControl()||it=='/'||it=='\\'}&&name !in listOf(".","..")
        fun stage(source:Path,dir:Path):PendingAttachment {
            val name=source.fileName.toString()
            require(validName(name)){"Некорректное имя файла"}
            require(Files.isRegularFile(source)&&Files.size(source)<=MAX_FILE){"Файл недоступен или больше 50 МБ"}
            val id=UUID.randomUUID().toString()
            val dest=dir.resolve(id)
            try {
                Files.newInputStream(source).use { input ->
                    Files.newOutputStream(dest,java.nio.file.StandardOpenOption.CREATE_NEW).use { out ->
                        val buffer=ByteArray(65536);var count=0L
                        while(true){val n=input.read(buffer);if(n<0)break;count+=n;require(count<=MAX_FILE){"Файл больше 50 МБ"};out.write(buffer,0,n)}
                    }
                }
                return PendingAttachment(id,name,Files.probeContentType(source)?:"application/octet-stream",dest)
            } catch(e:Exception){Files.deleteIfExists(dest);throw e}
        }
    }
}

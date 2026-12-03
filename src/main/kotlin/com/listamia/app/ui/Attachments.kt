package com.listamia.app.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.*
import com.listamia.app.data.*
import com.listamia.app.media.Devices
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Desktop
import java.nio.file.*
import java.util.UUID
import kotlinx.coroutines.*

internal class AttachmentDraft(val owner:String,val directory:Path) {
    var existing by mutableStateOf(emptyList<AttachmentEntity>())
    var pending by mutableStateOf(emptyList<PendingAttachment>())
    var removed by mutableStateOf(emptySet<String>())
    var renamed by mutableStateOf(emptyMap<String,String>())
    var busy by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
    val count get()=existing.count{it.id !in removed}+pending.size
    val dirty get()=pending.isNotEmpty()||removed.isNotEmpty()||renamed.isNotEmpty()
    fun changes()=AttachmentChanges(pending,removed,renamed)
}
@Composable internal fun rememberAttachmentDraft(store:DiaryStore,owner:String):AttachmentDraft {
    val state=remember(owner){AttachmentDraft(owner,Files.createTempDirectory("listamia-draft-"))}
    LaunchedEffect(state){try{state.existing=withContext(Dispatchers.IO){store.attachments(owner)}}catch(e:Exception){if(e is CancellationException)throw e;state.error=e.message?:"Вложения недоступны"}finally{state.busy=false}}
    DisposableEffect(state){onDispose{runCatching{state.directory.toFile().deleteRecursively()}}}
    return state
}
internal fun chooseLocalFiles():List<Path> {
    val dialog=FileDialog(null as Frame?,"Добавить вложения",FileDialog.LOAD)
    return try{dialog.isMultipleMode=true;dialog.isVisible=true;dialog.files.map{it.toPath()}}finally{dialog.dispose()}
}
internal fun safeSuffix(name:String):String {
    val ext=name.substringAfterLast('.', "").lowercase()
    return if(ext in setOf("txt","pdf","jpg","jpeg","png","gif","bmp","webp","wav","mp3","m4a","aac","flac","ogg","doc","docx","xls","xlsx","ppt","pptx","rtf","csv","zip","mp4"))"."+ext else ".bin"
}
@Composable internal fun AttachmentPanel(store:DiaryStore,state:AttachmentDraft,height:Dp,onClose:()->Unit,readOnly:Boolean=false) {
    val scope=rememberCoroutineScope()
    var confirmRemove by remember{mutableStateOf<String?>(null)}
    var renameId by remember{mutableStateOf<String?>(null)};var renameText by remember{mutableStateOf("")}
    var preview by remember{mutableStateOf<Pair<Path,String>?>(null)}
    var record by remember{mutableStateOf(false)}
    var camera by remember{mutableStateOf(false)}
    val devices=remember{runCatching{Devices.read(store)}.getOrDefault(Devices())}
    fun add(paths:List<Path>){
        if(state.busy||paths.isEmpty())return
        state.busy=true;state.error=null
        scope.launch{
            try{
                require(state.count+paths.size<=AttachmentChanges.MAX_COUNT){"Не более 20 вложений"}
                val staged=withContext(Dispatchers.IO){
                    val result=mutableListOf<PendingAttachment>()
                    try{paths.forEach{result+=AttachmentChanges.stage(it,state.directory)};result}
                    catch(e:Exception){result.forEach{Files.deleteIfExists(it.path)};throw e}
                }
                state.pending=state.pending+staged
            }catch(e:Exception){if(e is CancellationException)throw e;state.error=e.message?:"Не удалось добавить файл"}finally{state.busy=false}
        }
    }
    fun open(id:String,name:String){
        if(state.busy)return
        state.busy=true;scope.launch{
            try{
                val file=withContext(Dispatchers.IO){
                    val dest=state.directory.resolve(UUID.randomUUID().toString()+safeSuffix(name))
                    val pending=state.pending.firstOrNull{it.id==id}
                    if(pending!=null)Files.copy(pending.path,dest)else store.exportAttachment(state.owner,id,dest)
                    dest
                }
                preview=file to name
            }catch(e:Exception){if(e is CancellationException)throw e;state.error=e.message?:"Не удалось открыть вложение"}finally{state.busy=false}
        }
    }
    val visible=state.existing.filterNot{it.id in state.removed}.map{it.id to (state.renamed[it.id]?:it.name)}+state.pending.map{it.id to it.name}
    if(preview==null&&renameId==null&&confirmRemove==null&&!record&&!camera)DiaryDialog(onDismissRequest={if(!state.busy)onClose()},title={Text("Вложения")},text={Column(Modifier.heightIn(max=height).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)){
        if (!readOnly) {
        OutlinedButton(onClick={runCatching{chooseLocalFiles()}.onSuccess{add(it)}.onFailure{state.error=it.message}},modifier=Modifier.fillMaxWidth(),enabled=!state.busy){Text("Добавить файлы")}
        OutlinedButton(onClick={record=true},modifier=Modifier.fillMaxWidth(),enabled=!state.busy){Text("Записать голос")}
        OutlinedButton(onClick={camera=true},modifier=Modifier.fillMaxWidth(),enabled=!state.busy){Text("Снимок с камеры")}
        }
        Text("Локальные копии · до 50 МБ на файл",style=MaterialTheme.typography.bodySmall)
        if(visible.isEmpty())Text("Пока нет вложений")
        visible.forEach{(id,name)->key(id){Row(verticalAlignment=Alignment.CenterVertically){Text(name,Modifier.weight(1f).clickable{open(id,name)});if(!readOnly){TextButton(onClick={renameId=id;renameText=name},enabled=!state.busy){Text("Имя")};TextButton(onClick={confirmRemove=id},enabled=!state.busy){Text("×")}}}}}
        if(state.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        state.error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
    }},confirmButton={Button(onClick=onClose,enabled=!state.busy){Text("Готово")}})
    confirmRemove?.let{id->DiaryDialog(onDismissRequest={confirmRemove=null},title={Text("Удалить вложение?")},confirmButton={Button(onClick={
        val pending=state.pending.firstOrNull{it.id==id}
        if(pending!=null){runCatching{Files.deleteIfExists(pending.path)};state.pending=state.pending.filterNot{it.id==id}}else{state.removed=state.removed+id;state.renamed=state.renamed-id}
        confirmRemove=null
    }){Text("Удалить")}},dismissButton={TextButton(onClick={confirmRemove=null}){Text("Отмена")}})}
    renameId?.let{id->DiaryDialog(onDismissRequest={renameId=null},title={Text("Переименовать вложение")},text={OutlinedTextField(renameText,{renameText=it.take(255)},singleLine=true)},confirmButton={Button(enabled=AttachmentChanges.validName(renameText),onClick={
        if(state.pending.any{it.id==id})state.pending=state.pending.map{if(it.id==id)it.copy(name=renameText)else it}else state.renamed=state.renamed+(id to renameText);renameId=null
    }){Text("Сохранить")}},dismissButton={TextButton(onClick={renameId=null}){Text("Отмена")}})}
    if(record)RecordDialog(devices,state.directory,false,{record=false}){file->record=false;add(listOf(file))}
    if(camera)CameraDialog(devices,state.directory,false,{camera=false}){file->camera=false;add(listOf(file))}
    preview?.let{(file,name)->MediaPreview(file,name,devices,height,{preview=null}){
        runCatching{require(Desktop.isDesktopSupported());Desktop.getDesktop().open(file.toFile())}.onFailure{state.error=it.message}
    }}
}

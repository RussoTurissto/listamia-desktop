package com.listamia.app.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.*
import com.listamia.app.data.DiaryStore
import com.listamia.app.media.*
import java.nio.file.*
import javax.imageio.ImageIO
import javax.sound.sampled.Clip
import kotlinx.coroutines.*

internal fun imagePreview(path:Path):ImageBitmap {
    ImageIO.createImageInputStream(path.toFile()).use{input->
        require(input!=null){"Не удалось открыть изображение"}
        val readers=ImageIO.getImageReaders(input)
        require(readers.hasNext()){"Формат изображения не поддерживается"}
        val reader=readers.next()
        try{
            reader.input=input
            val w=reader.getWidth(0);val h=reader.getHeight(0)
            require(w>0&&h>0&&w.toLong()*h<=200_000_000L){"Изображение слишком большое"}
            val sample=maxOf(1,(maxOf(w,h)+2047)/2048)
            val param=reader.defaultReadParam;param.setSourceSubsampling(sample,sample,0,0)
            return reader.read(0,param).toComposeImageBitmap()
        }finally{reader.dispose()}
    }
}
@Composable private fun ChoiceField(title:String,selected:String,options:List<Pair<String,String>>,onChange:(String)->Unit) {
    Text(title,style=MaterialTheme.typography.labelLarge)
    val current=options.firstOrNull{it.first==selected} ?: (selected to "Выбранное устройство недоступно")
    DiaryDropdown(current,options,{it.second}) { onChange(it.first) }
}
@Composable internal fun DeviceSettingsDialog(store:DiaryStore,height:Dp,onClose:()->Unit) {
    var devices by remember{mutableStateOf(runCatching{Devices.read(store)}.getOrDefault(Devices()))}
    var microphones by remember{mutableStateOf(emptyList<SoundDevice>())};var outputs by remember{mutableStateOf(emptyList<SoundDevice>())}
    var cameras by remember{mutableStateOf(emptyList<CameraDevice>())};var sizes by remember{mutableStateOf(emptyList<CameraSize>())}
    var error by remember{mutableStateOf<String?>(null)};var cameraError by remember{mutableStateOf<String?>(null)}
    var busy by remember{mutableStateOf(false)};var testMic by remember{mutableStateOf(false)};var testCamera by remember{mutableStateOf(false)}
    var refresh by remember{mutableIntStateOf(0)}
    val scope=rememberCoroutineScope()
    val dir=remember{Files.createTempDirectory("listamia-device-test-")}
    DisposableEffect(dir){onDispose{runCatching{dir.toFile().deleteRecursively()}}}
    fun change(v:Devices){
        try{v.write(store);devices=v;error=null}catch(e:Exception){error=e.message?:"Не удалось сохранить настройки"}
    }
    LaunchedEffect(refresh){
        busy=true
        try{
            microphones=withContext(Dispatchers.IO){AudioDevices.list(true)}
            outputs=withContext(Dispatchers.IO){AudioDevices.list(false)}
            try{cameras=withContext(Dispatchers.IO){CameraService.list()};cameraError=null}catch(e:Exception){if(e is CancellationException)throw e;cameraError=e.message?:"Камеры недоступны"}
        }catch(e:Exception){if(e is CancellationException)throw e;error=e.message?:"Устройства недоступны"}finally{busy=false}
    }
    if(!testMic&&!testCamera)DiaryDialog(onDismissRequest={if(!busy)onClose()},title={Text("Устройства")},text={Column(Modifier.heightIn(max=height).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
        ChoiceField("Микрофон",devices.microphone,microphones.map{it.id to it.name}){change(devices.copy(microphone=it))}
        ChoiceField("Качество записи",devices.rate.toString(),listOf("16000" to "16 кГц · компактная","44100" to "44,1 кГц · стандартная","48000" to "48 кГц · высокая")){change(devices.copy(rate=it.toInt()))}
        OutlinedButton(onClick={testMic=true},modifier=Modifier.fillMaxWidth(),enabled=!busy){Text("Проверить микрофон")}
        HorizontalDivider()
        ChoiceField("Камера",devices.camera,listOf("" to "Системная камера")+cameras.map{it.id to it.name}){change(devices.copy(camera=it,resolution=""));sizes=emptyList()}
        ChoiceField("Разрешение",devices.resolution,listOf("" to "Автоматически")+sizes.map{(it.width.toString()+"x"+it.height) to it.label}+(if(devices.resolution.isNotEmpty()&&sizes.none{it.width.toString()+"x"+it.height==devices.resolution})listOf(devices.resolution to devices.resolution.replace("x"," × ")+" (сохранено)")else emptyList())){change(devices.copy(resolution=it))}
        OutlinedButton(onClick={
            busy=true;scope.launch{
                try{sizes=withContext(Dispatchers.IO){CameraService.sizes(devices.camera)};cameraError=null}
                catch(e:Exception){if(e is CancellationException)throw e;cameraError=e.message}finally{busy=false}
            }
        },enabled=!busy,modifier=Modifier.fillMaxWidth()){Text("Получить разрешения камеры")}
        OutlinedButton(onClick={testCamera=true},enabled=!busy,modifier=Modifier.fillMaxWidth()){Text("Проверить камеру")}
        cameraError?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        HorizontalDivider()
        ChoiceField("Устройство воспроизведения",devices.output,outputs.map{it.id to it.name}){change(devices.copy(output=it))}
        OutlinedButton(onClick={busy=true;scope.launch{
            try{withContext(Dispatchers.IO){AudioDevices.testOutput(devices.output)};error=null}catch(e:Exception){if(e is CancellationException)throw e;error=e.message}finally{busy=false}
        }},enabled=!busy,modifier=Modifier.fillMaxWidth()){Text("Проверить звук")}
        TextButton(onClick={refresh++},enabled=!busy){Text("Обновить список устройств")}
        Text("Камера и микрофон включаются только при явной проверке или записи.",style=MaterialTheme.typography.bodySmall)
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
    }},confirmButton={Button(onClick=onClose,enabled=!busy){Text("Готово")}})
    if(testMic)RecordDialog(devices,dir,true,{testMic=false},{testMic=false})
    if(testCamera)CameraDialog(devices,dir,true,{testCamera=false},{testCamera=false})
}
@Composable internal fun RecordDialog(devices:Devices,dir:Path,testOnly:Boolean,onClose:()->Unit,onFile:(Path)->Unit) {
    val scope=rememberCoroutineScope()
    var session by remember{mutableStateOf<RecordingSession?>(null)}
    var busy by remember{mutableStateOf(false)}
    var time by remember{mutableIntStateOf(0)}
    var paused by remember{mutableStateOf(false)}
    var waveform by remember{mutableStateOf(emptyList<Float>())}
    var draft by remember{mutableStateOf<Path?>(null)}
    var preview by remember{mutableStateOf<Clip?>(null)}
    var playing by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    val latest by rememberUpdatedState(session)
    DisposableEffect(Unit){onDispose{
        latest?.cancel()
        runCatching { preview?.close() }
        draft?.let { runCatching { Files.deleteIfExists(it) } }
    }}
    LaunchedEffect(session,paused){
        val active=session?:return@LaunchedEffect
        while(!paused){
            time=active.seconds()
            waveform=(waveform+active.level()).takeLast(48)
            if(active.finished())break
            delay(100)
        }
    }
    LaunchedEffect(preview){
        val clip=preview?:return@LaunchedEffect
        while(true){playing=clip.isRunning;delay(150)}
    }
    fun start(){busy=true;scope.launch{
        try{
            time=0
            waveform=emptyList()
            paused=false
            session=withContext(Dispatchers.IO){RecordingSession.start(devices.microphone,devices.rate,dir)}
            error=null
        }
        catch(e:Exception){if(e is CancellationException)throw e;error=e.message?:"Микрофон недоступен"}finally{busy=false}
    }}
    fun stop(save:Boolean){
        val active=session?:run{onClose();return}
        busy=true;scope.launch{
            try{
                val file=withContext(Dispatchers.IO){active.stop(save&&!testOnly)}
                session=null
                if(file==null){
                    onClose()
                }else{
                    draft=file
                    try{preview=withContext(Dispatchers.IO){AudioDevices.openClip(file,devices.output)}}
                    catch(e:Exception){
                        if(e is CancellationException)throw e
                        error="Предпрослушивание недоступно. Запись можно сохранить."
                    }
                }
            }
            catch(e:Exception){if(e is CancellationException)throw e;session=null;error=e.message?:"Ошибка записи"}finally{busy=false}
        }
    }
    DiaryDialog(onDismissRequest={if(!busy)stop(false)},title={Text(if(testOnly)"Проверка микрофона"else"Записать голос")},text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text("PCM WAV · "+devices.rate+" Гц · 16 бит")
        RecordingWaveform(waveform)
        Text("Запись: "+time/60+":"+String.format(java.util.Locale.ROOT,"%02d",time%60))
        if(session==null&&draft==null)OutlinedButton(onClick={start()},enabled=!busy,modifier=Modifier.fillMaxWidth()){Text("Начать")}
        session?.takeUnless{it.finished()}?.let{ active ->
            OutlinedButton(onClick={paused=!paused;active.setPaused(paused)},enabled=!busy,modifier=Modifier.fillMaxWidth()){
                Text(if(paused)"Продолжить"else"Пауза")
            }
        }
        preview?.let{ clip ->
            OutlinedButton(onClick={
                if(clip.isRunning)clip.stop()else{
                    if(clip.microsecondPosition>=clip.microsecondLength)clip.microsecondPosition=0
                    clip.start()
                }
                playing=clip.isRunning
            },enabled=!busy,modifier=Modifier.fillMaxWidth()){Text(if(playing)"Пауза прослушивания"else"Прослушать")}
        }
        if(session?.finished()==true)Text("Запись завершена или достигнут предел размера.")
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
    }},confirmButton={Button(onClick={
        val file=draft
        if(file!=null){
            preview?.close()
            preview=null
            draft=null
            onFile(file)
        }else if(session==null)onClose()else stop(true)
    },enabled=!busy){Text(when{
        draft!=null->"Сохранить"
        session!=null->"Остановить"
        else->"Закрыть"
    })}},dismissButton={TextButton(onClick={stop(false)},enabled=!busy){Text("Отмена")}})
}
@Composable internal fun CameraDialog(devices:Devices,dir:Path,testOnly:Boolean,onClose:()->Unit,onFile:(Path)->Unit){
    val scope=rememberCoroutineScope()
    var file by remember{mutableStateOf<Path?>(null)};var bitmap by remember{mutableStateOf<ImageBitmap?>(null)}
    var busy by remember{mutableStateOf(false)};var error by remember{mutableStateOf<String?>(null)}
    fun close(){file?.let{runCatching{Files.deleteIfExists(it)}};onClose()}
    DiaryDialog(onDismissRequest={if(!busy)close()},title={Text(if(testOnly)"Проверка камеры"else"Снимок с камеры")},text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
        bitmap?.let{Image(it,contentDescription="Снимок камеры",modifier=Modifier.fillMaxWidth().height(180.dp),contentScale=ContentScale.Fit)}
        Text("Предпросмотр — пробный снимок, не непрерывное видео.",style=MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick={
            busy=true;scope.launch{
                try{
                    val previous=file
                    val result=withContext(Dispatchers.IO){val f=CameraService.photo(devices.camera,devices.resolution,dir);try{f to imagePreview(f)}catch(e:Exception){Files.deleteIfExists(f);throw e}}
                    previous?.let{runCatching{Files.deleteIfExists(it)}};file=result.first;bitmap=result.second;error=null
                }catch(e:Exception){if(e is CancellationException)throw e;error=e.message?:"Камера недоступна"}finally{busy=false}
            }
        },enabled=!busy,modifier=Modifier.fillMaxWidth()){Text(if(bitmap==null)"Сделать снимок"else"Повторить снимок")}
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
    }},confirmButton={Button(onClick={if(testOnly)close()else file?.let(onFile)},enabled=!busy&&(testOnly||file!=null)){Text(if(testOnly)"Готово"else"Добавить")}},dismissButton={TextButton(onClick={close()},enabled=!busy){Text("Отмена")}})
}
@Composable internal fun MediaPreview(path:Path,name:String,devices:Devices,height:Dp,onClose:()->Unit,onExternal:()->Unit){
    val scope=rememberCoroutineScope()
    val suffix=safeSuffix(name)
    val image=suffix in setOf(".jpg",".jpeg",".png",".gif",".bmp",".webp")
    val audio=suffix in setOf(".wav",".mp3",".m4a",".aac",".flac",".ogg")
    var bitmap by remember{mutableStateOf<ImageBitmap?>(null)}
    var clip by remember{mutableStateOf<Clip?>(null)}
    var error by remember{mutableStateOf<String?>(null)}
    var zoom by remember{mutableStateOf(1f)}
    var position by remember{mutableStateOf(0f)}
    var playing by remember{mutableStateOf(false)}
    var loading by remember{mutableStateOf(image||audio)}
    val latest by rememberUpdatedState(clip)
    DisposableEffect(Unit){onDispose{runCatching{latest?.close()}}}
    LaunchedEffect(path){
        try{
            if(image)bitmap=withContext(Dispatchers.IO){imagePreview(path)}
            if(audio)clip=withContext(Dispatchers.IO){AudioDevices.openClip(path,devices.output)}
        }catch(e:Exception){if(e is CancellationException)throw e;error="Встроенный просмотр недоступен. Можно открыть поддерживаемый файл в системном приложении."}
        finally{loading=false}
    }
    LaunchedEffect(clip){val c=clip?:return@LaunchedEffect;while(true){position=if(c.microsecondLength>0)c.microsecondPosition.toFloat()/c.microsecondLength else 0f;playing=c.isRunning;delay(150)}}
    DiaryDialog(onDismissRequest={if(!loading)onClose()},title={Text(name)},text={Column(Modifier.heightIn(max=height).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)){
        bitmap?.let{b->
            BoxWithConstraints(Modifier.fillMaxWidth().height(height.coerceAtMost(240.dp)).horizontalScroll(rememberScrollState()).verticalScroll(rememberScrollState())){
                val width=280.dp*zoom
                Image(b,contentDescription=name,modifier=Modifier.size(width,width*b.height.toFloat()/b.width),contentScale=ContentScale.Fit)
            }
            Slider(zoom,{zoom=it},valueRange=1f..3f)
            Text("Масштаб: "+(zoom*100).toInt()+"%")
        }
        clip?.let{c->
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){Button(onClick={if(c.isRunning)c.stop()else{if(c.microsecondPosition>=c.microsecondLength)c.microsecondPosition=0;c.start()}}){Text(if(playing)"Пауза"else"Воспроизвести")};TextButton(onClick={c.stop();c.microsecondPosition=0}){Text("Стоп")}}
            Slider(position,{v->c.microsecondPosition=(v*c.microsecondLength).toLong().coerceIn(0,c.microsecondLength);position=v})
            Text((c.microsecondPosition/1000000).toString()+" / "+c.microsecondLength/1000000+" с")
        }
        if(loading)LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        if(!image&&!audio)Text("Локальная копия файла")
        if(suffix!=".bin")TextButton(onClick=onExternal,enabled=!loading){Text("Открыть в системном приложении")}
    }},confirmButton={Button(onClick=onClose,enabled=!loading){Text("Назад")}})
}

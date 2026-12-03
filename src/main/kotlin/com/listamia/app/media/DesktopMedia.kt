package com.listamia.app.media

import com.listamia.app.data.AttachmentChanges
import com.listamia.app.data.DiaryStore
import java.nio.file.*
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.sound.sampled.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal data class SoundDevice(val id:String,val name:String,val info:Mixer.Info?)
@Serializable internal data class CameraDevice(val id:String,val name:String)
@Serializable internal data class CameraSize(val width:Int,val height:Int) { val label get()=width.toString()+" × "+height }
internal data class Devices(val microphone:String="",val output:String="",val camera:String="",val rate:Int=48000,val resolution:String="") {
    companion object {
        fun read(store:DiaryStore)=Devices(store.preference("device.mic").orEmpty(),store.preference("device.output").orEmpty(),
            store.preference("device.camera").orEmpty(),store.preference("device.rate")?.toIntOrNull()?.takeIf{it in listOf(16000,44100,48000)}?:48000,
            store.preference("device.resolution").orEmpty())
    }
    fun write(store:DiaryStore){
        store.setPreferences(mapOf("device.mic" to microphone,"device.output" to output,"device.camera" to camera,
            "device.rate" to rate.toString(),"device.resolution" to resolution))
    }
}
internal object AudioDevices {
    private fun id(info:Mixer.Info):String {
        val raw=listOf(info.name,info.vendor,info.description,info.version).joinToString("\u001f")
        return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8)))
    }
    fun list(input:Boolean):List<SoundDevice>{
        val infos=AudioSystem.getMixerInfo().filter{info->runCatching{
            val m=AudioSystem.getMixer(info)
            if(input)m.targetLineInfo.any{TargetDataLine::class.java.isAssignableFrom(it.lineClass)}
            else m.sourceLineInfo.any{SourceDataLine::class.java.isAssignableFrom(it.lineClass)||Clip::class.java.isAssignableFrom(it.lineClass)}
        }.getOrDefault(false)}
        val seen=mutableMapOf<String,Int>()
        return listOf(SoundDevice("",if(input)"Системный микрофон"else"Системное устройство",null))+infos.map{info->
            val base=id(info);val ordinal=seen.getOrDefault(base,0);seen[base]=ordinal+1
            SoundDevice(base+":"+ordinal,info.name,info)
        }
    }
    private fun selected(id:String,input:Boolean):Mixer.Info? {
        if(id.isEmpty())return null
        return list(input).firstOrNull{it.id==id}?.info?:error("Выбранное устройство недоступно. Проверьте настройки устройств.")
    }
    fun format(rate:Int)=AudioFormat(rate.toFloat(),16,1,true,false)
    fun input(id:String,format:AudioFormat):TargetDataLine{
        val info=selected(id,true)
        return if(info==null)AudioSystem.getTargetDataLine(format)else AudioSystem.getTargetDataLine(format,info)
    }
    fun clip(id:String):Clip {
        val info=selected(id,false)
        return if(info==null)AudioSystem.getClip()else AudioSystem.getClip(info)
    }
    fun openClip(path:Path,id:String):Clip {
        val clip=clip(id)
        try{
            AudioSystem.getAudioInputStream(path.toFile()).use{source->
                val original=source.format
                val pcm=if(original.encoding==AudioFormat.Encoding.PCM_SIGNED)original else AudioFormat(AudioFormat.Encoding.PCM_SIGNED,original.sampleRate,16,original.channels,original.channels*2,original.sampleRate,false)
                if(original==pcm)clip.open(source)else AudioSystem.getAudioInputStream(pcm,source).use{clip.open(it)}
            }
            return clip
        }catch(e:Exception){clip.close();throw e}
    }
    fun testOutput(id:String) {
        val clip=clip(id);val rate=44100;val pcm=ByteArray(rate*2/2)
        for(i in 0 until pcm.size/2){
            val sample=(kotlin.math.sin(2.0*Math.PI*440*i/rate)*5000).toInt()
            pcm[i*2]=(sample and 255).toByte();pcm[i*2+1]=(sample shr 8).toByte()
        }
        try{clip.open(format(rate),pcm,0,pcm.size);clip.start();Thread.sleep(650)}finally{clip.close()}
    }
}
internal class RecordingSession private constructor(private val line:TargetDataLine,private val format:AudioFormat,private val raw:Path,private val target:Path) {
    private val stopping=AtomicBoolean(false)
    private val cancelled=AtomicBoolean(false)
    private val captureState=AtomicInteger(0)
    private val peak=AtomicInteger(0)
    private val length=AtomicInteger(0)
    @Volatile private var failure:Exception?=null
    private val worker=Thread({
        try{
            Files.newOutputStream(raw,StandardOpenOption.CREATE_NEW).use{out->
                val buffer=ByteArray(4096)
                while(!stopping.get()){
                    val state=captureState.get()
                    val n=line.read(buffer,0,buffer.size)
                    if(n<=0 || state % 2 != 0 || state != captureState.get())continue
                    val remaining=(AttachmentChanges.MAX_FILE-44-length.get()).coerceAtLeast(0).toInt()
                    val allowed=minOf(n,remaining) and -2
                    if(allowed<=0)break
                    out.write(buffer,0,allowed);length.addAndGet(allowed)
                    var max=0;var i=0
                    while(i+1<allowed){val sample=(buffer[i].toInt() and 255) or (buffer[i+1].toInt() shl 8);max=maxOf(max,kotlin.math.abs(sample));i+=2}
                    peak.set(max)
                    if(allowed<n)break
                }
            }
        }catch(e:Exception){if(!stopping.get())failure=e}
        finally{
            runCatching{line.stop()}
            runCatching{line.close()}
            stopping.set(true)
            if(cancelled.get())runCatching{Files.deleteIfExists(raw)}
        }
    },"listamia-audio-record").apply{isDaemon=true}
    fun level()=peak.get()/32768f
    fun seconds()=length.get()/(format.sampleRate.toInt()*2)
    fun finished()=stopping.get()
    fun setPaused(paused:Boolean){
        captureState.updateAndGet { state -> if((state % 2 != 0)==paused)state else state+1 }
        if(paused)peak.set(0)
    }
    fun stop(save:Boolean):Path? {
        stopping.set(true)
        runCatching{line.stop()};runCatching{line.close()}
        worker.join(5000)
        check(!worker.isAlive){"Микрофон не завершил запись"}
        try{
            if(!save)return null
            failure?.let{throw it}
            require(length.get()>0){"Запись пуста"}
            Files.newInputStream(raw).use{input->
                AudioInputStream(input,format,length.get().toLong()/format.frameSize).use{audio->
                    AudioSystem.write(audio,AudioFileFormat.Type.WAVE,target.toFile())
                }
            }
            require(Files.size(target)<=AttachmentChanges.MAX_FILE){"Запись слишком большая"}
            return target
        }catch(e:Exception){Files.deleteIfExists(target);throw e}
        finally{Files.deleteIfExists(raw)}
    }
    fun cancel(){
        cancelled.set(true)
        stopping.set(true)
        runCatching{line.close()}
        runCatching{Files.deleteIfExists(raw)}
    }
    companion object {
        fun start(id:String,rate:Int,dir:Path):RecordingSession{
            val f=AudioDevices.format(rate);val line=AudioDevices.input(id,f)
            try{
                line.open(f);line.start()
                val raw=dir.resolve(UUID.randomUUID().toString()+".pcm")
                val target=dir.resolve("Голос-"+UUID.randomUUID().toString().take(8)+".wav")
                return RecordingSession(line,f,raw,target).also{it.worker.start()}
            }catch(e:Exception){line.close();throw e}
        }
    }
}
internal object CameraService {
    private val json=Json{ignoreUnknownKeys=true}
    private fun run(mode:String,id:String="",size:String="",target:Path?=null):String {
        require(System.getProperty("os.name").startsWith("Windows",true)){"Камера поддерживается в Windows"}
        val script=CameraService::class.java.getResourceAsStream("/media/camera.ps1")?.use{it.readBytes().toString(Charsets.UTF_8)}?:error("Модуль камеры не найден")
        val encoded=Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))
        val log=Files.createTempFile("listamia-camera-",".log")
        var process:Process?=null
        try{
            val exe=Path.of(System.getenv("SystemRoot")?:"C:\\Windows","System32","WindowsPowerShell","v1.0","powershell.exe")
            val p=ProcessBuilder(exe.toString(),"-NoLogo","-NoProfile","-NonInteractive","-STA","-EncodedCommand",encoded)
                .redirectErrorStream(true).redirectOutput(log.toFile())
            p.environment()["LISTAMIA_CAM_MODE"]=mode;p.environment()["LISTAMIA_CAM_ID"]=id
            p.environment()["LISTAMIA_CAM_SIZE"]=size;p.environment()["LISTAMIA_CAM_TARGET"]=target?.toAbsolutePath()?.toString().orEmpty()
            process=p.start()
            if(!process.waitFor(30,TimeUnit.SECONDS)){process.descendants().forEach{it.destroyForcibly()};process.destroyForcibly();error("Камера не ответила за 30 секунд")}
            val result=Files.newInputStream(log).use{it.readNBytes(65536)}.toString(Charsets.UTF_8).trim().removePrefix("\uFEFF")
            require(process.exitValue()==0){"Камера недоступна: "+result.take(400)}
            return result
        }finally{if(process?.isAlive==true)process.destroyForcibly();Files.deleteIfExists(log)}
    }
    fun list():List<CameraDevice> = json.decodeFromString<List<CameraDevice>>(run("LIST"))
    fun sizes(id:String):List<CameraSize> = json.decodeFromString<List<CameraSize>>(run("SIZES",id)).distinct().sortedByDescending{it.width.toLong()*it.height}
    fun photo(id:String,resolution:String,dir:Path):Path {
        val file=dir.resolve("Фото-"+UUID.randomUUID().toString().take(8)+".jpg")
        try{run("PHOTO",id,resolution,file);require(Files.isRegularFile(file)&&Files.size(file) in 1..AttachmentChanges.MAX_FILE){"Не удалось получить снимок"};return file}
        catch(e:Exception){Files.deleteIfExists(file);throw e}
    }
}

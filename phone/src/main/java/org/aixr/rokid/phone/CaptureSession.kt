package org.aixr.rokid.phone

import android.graphics.BitmapFactory
import android.os.SystemClock
import org.aixr.rokid.common.*
import org.json.*
import java.io.*

class CaptureSession(root:File,title:String,raw:Boolean,private val offsetNs:Long,rttNs:Long,val rotationDegrees:Int=0,audioSource:String="direct_glasses",private val audioAdvanceMs:Int=0,val experimentMode:ExperimentMode=ExperimentMode.NORMAL,val autoAnalyze:Boolean=false,val autoCompare:Boolean=false,startPhoneNs:Long=SystemClock.elapsedRealtimeNanos(),directoryName:String?=null,private val allowSilentAudio:Boolean=false,private val targetDurationMs:Long=experimentMode.limitMs):AutoCloseable {
    val dir=File(root,directoryName?.also{require(Regex("capture-[0-9]+").matches(it))}?:"capture-${System.currentTimeMillis()}").apply{check(mkdirs())}
    private val origin=startPhoneNs
    private val meta=JSONObject().put("schema_version",1).put("title",title.trim().ifBlank{"未命名任务"}).put("created_at_ms",System.currentTimeMillis()).put("phone_start_elapsed_ns",origin).put("state","recording").put("source","Rokid glasses only").put("phone_minus_glasses_ns",offsetNs).put("clock_sync_round_trip_ns",rttNs).put("clock_sync_method","single software round-trip estimate; not hardware synchronization").put("video_transport","JPEG, not sensor RAW").put("audio_format","PCM16 LE mono 16000 Hz").put("imu_axes","Android sensor axes on glasses; acceleration includes gravity").put("raw_stream_format","Wire v1: big-endian magic(int), kind(int), glasses_timestamp_ns(long), length(int), payload")
    private val events=JSONArray();private val errors=JSONArray()
    private val index=File(dir,"frames.csv").bufferedWriter().apply{write("frame,glasses_timestamp_ns,phone_receive_ns,task_offset_ms\n")}
    private val imu=File(dir,"imu.csv").bufferedWriter().apply{write("glasses_timestamp_ns,phone_receive_ns,type,x,y,z,accuracy,unit\n")}
    private val audioIndex=File(dir,"audio.csv").bufferedWriter().apply{write("glasses_timestamp_ns,phone_receive_ns,pcm_bytes\n")}
    private val status=File(dir,"status.jsonl").bufferedWriter()
    private val rawOut=if(raw)DataOutputStream(BufferedOutputStream(FileOutputStream(File(dir,"stream.bin")))) else null
    private var video:VideoWriter?=null;private var wav:WavWriter?=null;private var closed=false
    private var videoFailed=false;private var audioFailed=false
    private var firstVideoNs=0L;private var lastVideoNs=0L;private var lastImageNs=Long.MIN_VALUE
    private var firstReceivedVideoNs=0L;private var lastReceivedVideoNs=0L
    private var incomingFrames=0L;private var incomingVideoBytes=0L;private var incomingAudioBytes=0L
    private val sampledImages=JSONArray()
    private var audioPeak=0
    var videos=0;private set;var audioBytes=0L;private set;var imuSamples=0;private set
    init{require(audioAdvanceMs in 0..1000);require(targetDurationMs==0L||targetDurationMs in 1000L..60000L);meta.put("auto_analyze",autoAnalyze).put("auto_compare",autoCompare);meta.put("experiment_mode",experimentMode.name).put("experiment_label",if(targetDurationMs>0)"${targetDurationMs/1000}秒${if(experimentMode.audio)"有声" else "无声"}视频" else experimentMode.label).put("target_duration_ms",targetDurationMs).put("image_interval_ms",if(experimentMode==ExperimentMode.IMAGES)6000 else 0).put("requested_video_fps",30).put("jpeg_quality",65);meta.put("audio_advance_ms",audioAdvanceMs).put("audio_calibration_basis","manual clap calibration; hardware and firmware dependent");meta.put("video_rotation_degrees",rotationDegrees).put("raw_video_rotation_applied",false).put("audio_source",audioSource).put("audio_time_basis",if(audioSource=="official")"first phone callback arrival estimate minus clock offset, then sample count; transport latency unknown" else "glasses AudioTimestamp or software sample origin");saveMeta()}
    @Synchronized fun event(label:String,phoneNs:Long=SystemClock.elapsedRealtimeNanos()){check(!closed);val v=label.trim();require(v.isNotEmpty()&&v.length<=500);events.put(JSONObject().put("text",v).put("task_offset_ms",(phoneNs-origin)/1_000_000).put("estimated_glasses_timestamp_ns",phoneNs-offsetNs).put("source","manual"));saveMeta()}
    @Synchronized fun accept(p:Packet){if(closed)return;val recv=SystemClock.elapsedRealtimeNanos();val relativeNs=p.timeNs+offsetNs-origin
        if(experimentMode!=ExperimentMode.NORMAL && (relativeNs<0 || (targetDurationMs>0&&relativeNs>=targetDurationMs*1_000_000)))return
        if(p.kind==Wire.VIDEO){if(incomingFrames==0L)firstReceivedVideoNs=p.timeNs;lastReceivedVideoNs=p.timeNs;incomingFrames++;incomingVideoBytes+=p.bytes.size}
        if(p.kind==Wire.AUDIO)incomingAudioBytes+=p.bytes.size
        if(p.kind==Wire.AUDIO&&!experimentMode.audio)return
        if(experimentMode==ExperimentMode.IMAGES&&p.kind==Wire.VIDEO){
            if(lastImageNs!=Long.MIN_VALUE&&p.timeNs-lastImageNs<6_000_000_000L)return
            lastImageNs=p.timeNs
        }
        rawOut?.let{Wire.write(it,p)}
        when(p.kind){
            Wire.VIDEO->{if(!videoFailed)try{
                val decoded=BitmapFactory.decodeByteArray(p.bytes,0,p.bytes.size)?:error("JPEG 无法解码")
                val b=FrameOrientation.rotate(decoded,rotationDegrees);if(b!==decoded)decoded.recycle()
                try{
                    if(experimentMode==ExperimentMode.IMAGES){
                        val name="image-%04d.jpg".format(videos+1)
                        File(dir,name).outputStream().use{check(b.compress(android.graphics.Bitmap.CompressFormat.JPEG,95,it))}
                        sampledImages.put(JSONObject().put("file",name).put("mime_type","image/jpeg").put("glasses_timestamp_ns",p.timeNs).put("task_offset_ms",relativeNs/1_000_000))
                    } else {
                    val v=video?:VideoWriter(File(dir,"video-silent.mp4"),b.width,b.height).also{video=it};v.write(b,p.timeNs)}
                    if(videos==0)firstVideoNs=p.timeNs;lastVideoNs=p.timeNs
                    meta.put("saved_width",b.width).put("saved_height",b.height)
                    videos++;index.write("$videos,${p.timeNs},$recv,${(p.timeNs+offsetNs-origin)/1_000_000}\n")}finally{b.recycle()}
            }catch(e:Exception){videoFailed=true;failure("视频编码：${e.message}")}}
            Wire.AUDIO->{if(!audioFailed)try{for(i in 0 until p.bytes.size-1 step 2){val v=((p.bytes[i].toInt() and 255) or (p.bytes[i+1].toInt() shl 8)).toShort().toInt();audioPeak=maxOf(audioPeak,kotlin.math.abs(v))};val w=wav?:WavWriter(File(dir,"audio.wav")).also{wav=it};w.write(p.bytes,p.timeNs);audioBytes+=p.bytes.size;audioIndex.write("${p.timeNs},$recv,${p.bytes.size}\n")}catch(e:Exception){audioFailed=true;failure("音频保存：${e.message}")}}
            Wire.IMU->{val j=JSONObject(p.bytes.toString(Charsets.UTF_8));val type=j.getInt("type");require(type==1||type==4);imu.write("${p.timeNs},$recv,$type,${j.getDouble("x")},${j.getDouble("y")},${j.getDouble("z")},${j.getInt("accuracy")},${j.getString("unit")}\n");imuSamples++}
            Wire.STATUS->{val j=JSONObject(p.bytes.toString(Charsets.UTF_8));meta.put("glasses_status",j);status.write(JSONObject().put("source_ns",p.timeNs).put("receive_ns",recv).put("status",j).toString()+"\n")}
        }
    }
    @Synchronized private fun failure(s:String){errors.put(s);saveMeta()}
    @Synchronized override fun close(){if(closed)return;closed=true
        val captureDurationMs=(SystemClock.elapsedRealtimeNanos()-origin)/1_000_000
        val closeables=listOfNotNull<AutoCloseable>(index,imu,audioIndex,status,rawOut,video,wav)
        closeables.forEach{try{it.close()}catch(e:Exception){errors.put("结束保存：${e.message}")}}
        val v=video;val w=wav
        val gain=if(audioPeak>0)minOf(4.0,28000.0/audioPeak).coerceAtLeast(1.0) else 1.0
        meta.put("encoded_audio_gain",gain).put("raw_audio_gain",1.0)
        if(w!=null&&w.bytes>0)try{AudioVideo.encodeAudio(w.file,File(dir,"audio.m4a"),gain)}catch(e:Exception){errors.put("音频编码：${e.message}")}
        if(v!=null&&v.frames>0){
            val silent=File(dir,"video-silent.mp4");val audio=File(dir,"audio.m4a")
            try{check(AudioVideo.inspect(silent).any{it.startsWith("video/")});meta.put("video_file","video-silent.mp4")
                if(w!=null&&audio.exists()&&audio.length()>0){val combined=File(dir,"video.mp4");AudioVideo.combine(silent,audio,combined,(w.firstNs-v.firstNs)/1000-audioAdvanceMs*1000L,v.lastUs+100_000);check(AudioVideo.inspect(combined).size>=2);meta.put("video_file","video.mp4")}
            }catch(e:Exception){errors.put("视频检查或音视频合并：${e.message}；原始音频和无声视频仍保留")}
            meta.put("video_first_glasses_ns",v.firstNs).put("video_duration_us",v.lastUs+100000)
        }
        if(experimentMode!=ExperimentMode.NORMAL&&videos==0)errors.put("未收到有效图像，实验输入为空")
        if(experimentMode.audio&&experimentMode!=ExperimentMode.NORMAL&&audioBytes==0L)errors.put("未收到眼镜声音，不能算带声音实验")
        meta.put("allow_silent_audio",allowSilentAudio).put("audio_silent",audioBytes>0&&audioPeak==0)
        if(audioBytes>0&&audioPeak==0&&!allowSilentAudio)errors.put("眼镜音频样本全部为零，不能算有效声音；检查系统静音或音源占用")
        meta.put("state",if(errors.length()==0)"completed" else "completed_with_errors").put("ended_at_ms",System.currentTimeMillis()).put("duration_ms",captureDurationMs).put("video_frames",videos).put("audio_pcm_bytes",audioBytes).put("audio_peak",audioPeak).put("imu_samples",imuSamples).put("audio_silence_inserted_samples",w?.insertedSilence?:0).put("audio_first_glasses_ns",w?.firstNs?:0)
        meta.put("sampled_images",sampledImages).put("received_video_frames",incomingFrames).put("received_jpeg_bytes",incomingVideoBytes).put("received_pcm_bytes",incomingAudioBytes)
            .put("received_frame_rate_fps",if(incomingFrames>1&&lastReceivedVideoNs>firstReceivedVideoNs)(incomingFrames-1)*1e9/(lastReceivedVideoNs-firstReceivedVideoNs) else 0.0)
            .put("saved_frame_rate_fps",if(videos>1&&lastVideoNs>firstVideoNs)(videos-1)*1e9/(lastVideoNs-firstVideoNs) else 0.0)
            .put("saved_source_span_ms",if(videos>1)(lastVideoNs-firstVideoNs)/1_000_000 else 0)
            .put("ended_before_target",targetDurationMs>0&&captureDurationMs<targetDurationMs)
        saveMeta()
        Experiment.prepare(dir,meta)
    }
    private fun saveMeta(){meta.put("events",events).put("errors",errors);val temp=File(dir,"session.json.tmp");temp.writeText(meta.toString(2));check(temp.renameTo(File(dir,"session.json"))){"任务元数据无法保存"}}
}

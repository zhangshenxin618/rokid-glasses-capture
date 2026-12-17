package org.aixr.rokid.phone

import android.media.MediaMetadataRetriever
import org.aixr.rokid.common.*
import org.json.*
import java.io.*

/** Replays selected source windows only. The complete source file never enters an API request. */
object VideoReplay {
    fun source(dir:File):File {
        val meta=JSONObject(File(dir,"session.json").readText());check(meta.optString("state")!="recording"){"请先停止并保存录像"}
        return AnalysisInputs.child(dir,if(File(dir,"video-silent.mp4").isFile)"video-silent.mp4" else meta.getString("video_file"))
    }
    fun sourceDurationMs(dir:File):Long {
        val r=MediaMetadataRetriever();return try{r.setDataSource(source(dir).path);r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf{it>0}?:error("视频时长无效")}finally{r.release()}
    }
    fun createGroup(dir:File,plan:LongPlan,goal:String):File {
        val source=source(dir);val meta=JSONObject(File(dir,"session.json").readText())
        if(plan.input==LongInput.AUDIO_VIDEO)require(File(dir,"audio.wav").length()>44&&meta.optLong("audio_first_glasses_ns")>0){"源记录没有可用的原始眼镜录音，请选择图片或无声视频"}
        val group=File(dir,"evaluations/eval-${System.currentTimeMillis()}").apply{check(mkdirs())}
        File(group,"session.json").writeText(JSONObject().put("state","completed").put("title",goal).put("created_at_ms",System.currentTimeMillis()).put("experiment_mode","NORMAL").toString(2))
        File(group,"replay.json").writeText(JSONObject().put("source_record",dir.name).put("source_video",source.name).put("source_bytes",source.length())
            .put("goal",goal).put("input",plan.input.name).put("period_ms",plan.periodMs).put("carry_history",plan.history)
            .put("clip_ms",plan.clipMs).put("interval_mode",plan.intervalMode.name).put("interval_value_ms",plan.intervalValueMs)
            .put("preprocessing","视频按10fps从同一源录像重建${plan.clipMs/1000}秒窗口；图片取指定时刻近邻帧。源录像画面已旋转，不再旋转。音频读取原始PCM并沿用源音画补偿；视频采样可能遗漏短暂动作。")
            .put("created_at_ms",System.currentTimeMillis()).toString(2))
        return group
    }
    fun process(sourceDir:File,group:File,run:LongTaskRun,plan:LongPlan,progress:(String)->Unit,resuming:Boolean=false){
        val source=source(sourceDir);val meta=JSONObject(File(sourceDir,"session.json").readText())
        val origin=meta.getLong("phone_start_elapsed_ns");val offset=meta.optLong("phone_minus_glasses_ns")
        val firstVideo=meta.getLong("video_first_glasses_ns");val firstTask=((firstVideo+offset-origin)/1_000_000).coerceAtLeast(0)
        val retriever=MediaMetadataRetriever();var pcm:RandomAccessFile?=null
        try{
            retriever.setDataSource(source.path)
            val duration=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:error("视频时长无效")
            val endTask=firstTask+duration
            if(plan.input==LongInput.AUDIO_VIDEO)pcm=RandomAccessFile(File(sourceDir,"audio.wav"),"r")
            val sourceHash=PcSync.hash(source);val description=File(group,"replay.json");val saved=JSONObject(description.readText())
            if(resuming){check(saved.optLong("source_bytes")==source.length()&&saved.optString("source_video")==source.name){"源录像已变化，请新建评估组"};check(!saved.has("source_sha256")||saved.getString("source_sha256")==sourceHash){"源录像校验不一致，请新建评估组"}}
            description.writeText(saved.put("source_sha256",sourceHash).put("source_video_first_task_ms",firstTask).put("source_end_task_ms",endTask).toString(2))
            var start=0L
            while(start<endTask&&run.canSend){
                if(run.reuseSavedWindow(start)){start+=plan.periodMs;continue}
                progress("同源评估：读取${start/1000}秒，${plan.input.label}")
                val begin=maxOf(start,firstTask);val end=minOf(if(plan.input==LongInput.IMAGE)begin+1 else start+plan.clipMs,endTask)
                var t=begin
                while(t<end&&!run.cancelled){
                    val bitmap=retriever.getFrameAtTime((t-firstTask)*1000,MediaMetadataRetriever.OPTION_CLOSEST)?:error("源视频在${t}毫秒无法读取画面")
                    val bytes=ByteArrayOutputStream();try{check(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG,95,bytes))}finally{bitmap.recycle()}
                    run.accept(Packet(Wire.VIDEO,origin-offset+t*1_000_000,bytes.toByteArray()))
                    if(plan.input==LongInput.IMAGE)break
                    pcm?.let{file->
                        val audioStart=meta.getLong("audio_first_glasses_ns")
                        val taskAudioStart=(audioStart+offset-origin)/1_000_000
                        val audioT=maxOf(t,taskAudioStart)
                        val audioEnd=minOf(t+100,end)
                        if(audioT<audioEnd){
                            val sampleIndex=(audioT-taskAudioStart)*16
                            val position=44+sampleIndex*2
                            val size=minOf((audioEnd-audioT)*32,file.length()-position).coerceAtLeast(0).toInt()/2*2
                            if(size>0){file.seek(position);val data=ByteArray(size);file.readFully(data);run.accept(Packet(Wire.AUDIO,audioStart+sampleIndex*1_000_000_000/16000,data))}
                        }
                    }
                    t+=100
                }
                if(plan.input!=LongInput.IMAGE)run.accept(Packet(Wire.STATUS,origin-offset+end*1_000_000,"{}".toByteArray()))
                // Recorded-source evaluations wait for each response; they do not drop windows for realtime load.
                run.awaitIdle()
                start+=plan.periodMs
            }
            if(!run.cancelled)run.accept(Packet(Wire.STATUS,origin-offset+endTask*1_000_000,"{}".toByteArray()))
        }finally{pcm?.close();retriever.release()}
    }
}

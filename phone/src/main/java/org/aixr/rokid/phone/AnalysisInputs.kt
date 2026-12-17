package org.aixr.rokid.phone

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import org.json.*
import java.io.File

data class AnalysisFrame(val file:File,val offsetMs:Long)
data class AnalysisMaterial(val mode:ExperimentMode,val frames:List<AnalysisFrame>,val audio:File?,val description:JSONObject)

object AnalysisInputs {
    fun child(root:File,path:String):File {
        val f=File(root,path).canonicalFile
        require(f.toPath().startsWith(root.canonicalFile.toPath())&&f!=root.canonicalFile&&f.isFile){"实验文件不存在或路径无效"}
        return f
    }
    fun prepare(record:File,run:File):AnalysisMaterial {
        val meta=JSONObject(File(record,"session.json").readText())
        check(meta.optString("state")!="recording"){"请先结束录制"}
        val mode=ExperimentMode.valueOf(meta.getString("experiment_mode")).let{if(it==ExperimentMode.COMPARE)ExperimentMode.AUDIO_VIDEO else it}
        check(mode!=ExperimentMode.NORMAL){"请使用实验采集记录进行分析"}
        val manifest=JSONObject(File(record,"model-input.json").readText())
        check(manifest.optString("state")!in listOf("missing_input","incomplete_audio")){"实验输入不完整，请检查图像或眼镜录音"}
        val frames=mutableListOf<AnalysisFrame>()
        if(mode==ExperimentMode.IMAGES){
            val images=manifest.getJSONArray("inputs")
            check(images.length() in 1..20){"单次分析支持1–20张图片，请缩短实验"}
            for(i in 0 until images.length()){
                val item=images.getJSONObject(i)
                frames.add(AnalysisFrame(child(record,item.getString("file")),item.getLong("task_offset_ms")))
            }
            require(frames.zipWithNext().all{(a,b)->b.offsetMs>=a.offsetMs}){"图片时间顺序无效"}
        }else {
            val video=child(record,meta.getString("video_file"))
            val retriever=MediaMetadataRetriever()
            try {
                retriever.setDataSource(video.path)
                val duration=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:error("无法读取视频时长")
                check(duration>0){"视频为空"}
                val framesDir=File(run,"frames").apply{check(mkdirs())}
                val sourceStartMs=(meta.getLong("video_first_glasses_ns")+meta.getLong("phone_minus_glasses_ns")-meta.getLong("phone_start_elapsed_ns"))/1_000_000
                for(ms in 0L until minOf(duration,6000L) step 500L){
                    val b=retriever.getFrameAtTime(ms*1000,MediaMetadataRetriever.OPTION_CLOSEST)?:error("视频抽帧失败：${ms}ms")
                    val file=File(framesDir,"frame-%04d.jpg".format(frames.size+1))
                    try{file.outputStream().use{check(b.compress(Bitmap.CompressFormat.JPEG,85,it))}}finally{b.recycle()}
                    frames.add(AnalysisFrame(file,sourceStartMs+ms))
                }
            } finally {retriever.release()}
        }
        check(frames.isNotEmpty()&&frames.sumOf{it.file.length()}<=8*1024*1024){"无有效图像或图像总量超过8MB"}
        val audio=if(mode==ExperimentMode.AUDIO_VIDEO){
            check(meta.optLong("audio_pcm_bytes")>0&&meta.optInt("audio_peak")>0){"录音没有有效声音，不能作为有声实验"}
            child(record,"audio.wav").also{check(it.length() in 45..(25L*1024*1024)){"录音大小无效或超过25MB"}}
        }else null
        val desc=JSONObject().put("mode",mode.name).put("native_video_input",false).put("native_joint_audio_visual_input",false)
            .put("visual_method",if(mode==ExperimentMode.IMAGES)"interval_images" else "video_sampled_at_2fps_up_to_6_seconds")
            .put("audio_method",if(audio==null)"none" else "speech_transcription_then_text_fusion")
            .put("frame_count",frames.size).put("frame_timestamp_basis",if(mode==ExperimentMode.IMAGES)"saved source timestamp relative to task start" else "requested MP4 extraction time plus video origin; decoder may select nearest frame")
            .put("audio_advance_ms",meta.optInt("audio_advance_ms"))
            .put("audio_start_relative_to_video_ms",if(audio!=null)(meta.optLong("audio_first_glasses_ns")-meta.optLong("video_first_glasses_ns"))/1_000_000 else JSONObject.NULL)
            .put("limitations","视频抽帧可能遗漏短暂动作；声音仅转写语言，不完整保留环境声；转写没有逐词时序，不保证音画事件对齐；当前输入不含IMU、人工事件或任务名称。")
            .put("frames",JSONArray().apply{frames.forEach{put(JSONObject().put("file",it.file.relativeTo(record).invariantSeparatorsPath).put("task_offset_ms",it.offsetMs))}})
        return AnalysisMaterial(mode,frames,audio,desc)
    }
}

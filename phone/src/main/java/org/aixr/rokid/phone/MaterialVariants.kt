package org.aixr.rokid.phone

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import org.json.*
import java.io.File

enum class InputVariant(val label:String){
    ORIGINAL("原采集方式"), IMAGE("单张图片（6秒间隔基线）"), FRAMES("每秒抽帧（额外对照）"), VIDEO("无声视频"), AUDIO_VIDEO("有声视频")
}
data class VariantSelection(val mode:ExperimentMode,val images:JSONArray?=null,val video:File?=null)

object MaterialVariants {
    val comparison=listOf(InputVariant.IMAGE,InputVariant.VIDEO,InputVariant.AUDIO_VIDEO)
    fun available(record:File):List<InputVariant>{
        val m=JSONObject(File(record,"session.json").readText())
        if(m.optString("experiment_mode")=="IMAGES")return listOf(InputVariant.ORIGINAL)
        val result=mutableListOf(InputVariant.IMAGE,InputVariant.FRAMES,InputVariant.VIDEO)
        if(File(record,"video.mp4").isFile&&m.optLong("audio_pcm_bytes")>0&&m.optInt("audio_peak")>0)result.add(InputVariant.AUDIO_VIDEO)
        return result
    }
    @Synchronized fun select(record:File,variant:InputVariant):VariantSelection{
        val meta=JSONObject(File(record,"session.json").readText())
        val sourceMode=ExperimentMode.valueOf(meta.getString("experiment_mode"))
        val mode=if(sourceMode==ExperimentMode.COMPARE)ExperimentMode.AUDIO_VIDEO else sourceMode
        if(variant==InputVariant.ORIGINAL){
            return if(mode==ExperimentMode.IMAGES)VariantSelection(mode,JSONObject(File(record,"model-input.json").readText()).getJSONArray("inputs"))
            else VariantSelection(mode,video=AnalysisInputs.child(record,if(mode==ExperimentMode.VIDEO)"video-silent.mp4" else "video.mp4"))
        }
        check(variant in available(record)){"该记录没有此输入所需的材料；无声录像无法恢复声音"}
        if(variant==InputVariant.VIDEO)return VariantSelection(ExperimentMode.VIDEO,video=AnalysisInputs.child(record,"video-silent.mp4"))
        if(variant==InputVariant.AUDIO_VIDEO)return VariantSelection(ExperimentMode.AUDIO_VIDEO,video=AnalysisInputs.child(record,"video.mp4"))
        val video=AnalysisInputs.child(record,"video-silent.mp4")
        val dense=variant==InputVariant.FRAMES
        val target=File(record,if(dense)"derived/frames-1fps" else "derived/image-6s").apply{mkdirs()}
        val r=MediaMetadataRetriever();val images=JSONArray()
        try{
            r.setDataSource(video.path)
            val duration=r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:error("无法读取源视频")
            check(duration in 1..6500){"请使用6秒实验录像"}
            val start=(meta.getLong("video_first_glasses_ns")+meta.getLong("phone_minus_glasses_ns")-meta.getLong("phone_start_elapsed_ns"))/1_000_000
            val times=if(dense)(0L until minOf(duration,6000) step 1000).toList()else listOf(0L)
            for((i,ms)in times.withIndex()){
                val file=File(target,"image-%03d.jpg".format(i+1));val b=r.getFrameAtTime(ms*1000,MediaMetadataRetriever.OPTION_CLOSEST)?:error("抽帧失败")
                try{file.outputStream().use{check(b.compress(Bitmap.CompressFormat.JPEG,95,it))}}finally{b.recycle()}
                images.put(JSONObject().put("file",file.relativeTo(record).invariantSeparatorsPath).put("mime_type","image/jpeg").put("task_offset_ms",start+ms).put("requested_video_time_ms",ms))
            }
        }finally{r.release()}
        File(target,"images.json").writeText(JSONObject().put("source_file","video-silent.mp4").put("variant",variant.name).put("inputs",images).put("note",if(dense)"每秒抽帧额外对照，不是每6秒一张图" else "同一6秒窗口取首帧；模拟每6秒采样时本窗口只有一张").toString(2))
        return VariantSelection(ExperimentMode.IMAGES,images)
    }
}

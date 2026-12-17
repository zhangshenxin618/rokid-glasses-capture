package org.aixr.rokid.phone

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class ExperimentMode(val label:String, val audio:Boolean, val limitMs:Long) {
    NORMAL("普通录制",true,0),
    COMPARE("6秒统一采集（一次录制，多模态对比）",true,6000),
    VIDEO("6 秒视频（无声）",false,6000),
    IMAGES("每 6 秒一张图片",false,0),
    AUDIO_VIDEO("6 秒视频＋眼镜声音",true,6000)
}

object Experiment {
    const val PROMPT="请根据提供的第一视角材料回答：1. 当前场景；2. 正在进行的任务；3. 按时间顺序列出可观察到的动作步骤；4. 可能的下一步；5. 不确定或缺失的信息。区分观察事实和推测，不要编造未出现的动作。"
    fun prepare(dir:File, meta:JSONObject) {
        val mode=ExperimentMode.valueOf(meta.getString("experiment_mode"))
        if(mode==ExperimentMode.NORMAL)return
        val files=JSONArray()
        if(mode==ExperimentMode.IMAGES){
            val frames=meta.optJSONArray("sampled_images")?:JSONArray()
            for(i in 0 until frames.length())files.put(frames.getJSONObject(i))
        } else {
            val name=meta.optString("video_file")
            if(name.isNotBlank()&&File(dir,name).isFile)files.put(JSONObject().put("file",name).put("mime_type","video/mp4"))
        }
        val audioFile=File(dir,"audio.wav")
        val soundValid=!mode.audio||(meta.optLong("audio_pcm_bytes")>0&&(meta.optInt("audio_peak")>0||meta.optBoolean("allow_silent_audio"))&&audioFile.isFile&&meta.optString("video_file")=="video.mp4")
        val request=JSONObject().put("schema_version",1).put("mode",mode.name).put("prompt",PROMPT)
            .put("inputs",files).put("include_audio",mode.audio).put("audio_advance_ms",meta.optInt("audio_advance_ms"))
            .put("state",if(files.length()==0)"missing_input" else if(!soundValid)"incomplete_audio" else "prepared_not_sent")
            .put("audio_file",if(mode.audio&&audioFile.isFile)"audio.wav" else JSONObject.NULL)
            .put("requires","模型服务地址、模型名称和调用凭证；视频/音频需适配服务商协议")
            .put("capture_scope","手机端定时保存；眼镜仍持续采集与传输，不代表间歇传输已实现")
        File(dir,"model-input.json").writeText(request.toString(2))
        if(mode==ExperimentMode.COMPARE&&File(dir,"video-silent.mp4").isFile){MaterialVariants.select(dir,InputVariant.IMAGE);MaterialVariants.select(dir,InputVariant.FRAMES)}
        File(dir,"evaluation.json").writeText(JSONObject().put("state","not_evaluated")
            .put("scene_accuracy",JSONObject.NULL).put("task_accuracy",JSONObject.NULL)
            .put("step_decomposition",JSONObject.NULL).put("next_step_plausibility",JSONObject.NULL)
            .put("notes","").toString(2))
    }
}

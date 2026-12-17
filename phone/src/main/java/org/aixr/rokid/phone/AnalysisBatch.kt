package org.aixr.rokid.phone

import android.content.Context
import org.json.*
import java.io.File

object AnalysisBatch {
    @Volatile private var active:File?=null
    fun isBusy(record:File)=active==record.canonicalFile
    internal fun run(record:File,variants:List<InputVariant>,analyze:(InputVariant)->String):String {
        synchronized(this){check(active==null){"已有批次正在分析"};active=record.canonicalFile}
        val state=JSONObject().put("state","running").put("started_at_ms",System.currentTimeMillis()).put("variants",JSONArray(variants.map{it.name}))
        val results=JSONArray();val file=File(record,"analysis-batch-latest.json")
        fun save(){file.writeText(state.put("results",results).toString(2))}
        val text=StringBuilder()
        try{
            save()
            for(v in variants){
                val answer=analyze(v)
                val response=JSONObject(File(record,"model-response.json").readText())
                results.put(JSONObject().put("variant",v.name).put("state","received").put("run_directory",response.optString("run_directory")).put("usage",response.optJSONObject("usage")?:JSONObject.NULL));save()
                text.append(v.label).append("\n").append(answer).append("\n").append(TokenUsage.text(response.optJSONObject("usage"))).append("\n\n")
            }
            state.put("state","received").put("ended_at_ms",System.currentTimeMillis());save()
            return text.toString()
        }catch(e:Exception){state.put("state","failed").put("completed_count",results.length()).put("ended_at_ms",System.currentTimeMillis()).put("note","本批次停止，未自动重试；已完成结果仍保留");save();throw e}finally{active=null}
    }
}

object AutomaticAnalysis {
    fun execute(context:Context,record:File,compare:Boolean,progress:(String)->Unit,analyzer:((InputVariant)->String)?=null):String {
        val m=JSONObject(File(record,"session.json").readText())
        val plan=JSONObject().put("state","preparing").put("compare",compare)
        val file=File(record,"auto-analysis.json")
        fun skip(reason:String):String{file.writeText(plan.put("state","skipped").put("reason",reason).toString(2));return reason}
        if(m.optString("state")!="completed"||m.optBoolean("ended_before_target"))return skip("自动分析未执行：采集提前结束或存在错误，请检查记录")
        val prefs=context.getSharedPreferences("model_service",Context.MODE_PRIVATE)
        val base=prefs.getString("base_url","").orEmpty();val model=prefs.getString("model","").orEmpty()
        if(ModelGateway.apiKey.isBlank()||base.isBlank()||model.isBlank())return skip("自动分析未执行：请重新填写并保存模型Key")
        val qwen=prefs.getString("provider","qwen")=="qwen"
        if(!qwen)return skip("自动分析当前仅支持千问模式")
        val variants=if(compare)MaterialVariants.comparison else listOf(when(m.optString("experiment_mode")){"COMPARE","AUDIO_VIDEO"->InputVariant.AUDIO_VIDEO;"VIDEO"->InputVariant.VIDEO;else->InputVariant.ORIGINAL})
        if(compare&&!MaterialVariants.available(record).containsAll(variants))return skip("自动三种对比未执行：本次没有完整有声源录像，请选6秒统一采集")
        file.writeText(plan.put("state","running").put("variants",JSONArray(variants.map{it.name})).toString(2))
        try{
            AnalysisBatch.run(record,variants){variant->
                progress("自动分析：${variant.label}")
                analyzer?.invoke(variant)?:GptAnalysis.analyze(record,base,model,prefs.getString("transcribe_model",GptAnalysis.TRANSCRIBE).orEmpty(),false,true,variant,progress=progress)
            }
            file.writeText(plan.put("state","received").toString(2));return "自动分析完成，请在记录中查看回答与Token用量"
        }catch(e:Exception){file.writeText(plan.put("state","failed").put("error",e.message.orEmpty()).toString(2));throw e}
    }
}

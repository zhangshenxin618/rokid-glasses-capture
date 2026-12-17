package org.aixr.rokid.phone

import org.json.*
import java.io.File

object TokenUsage {
    fun text(usage:JSONObject?):String{
        if(usage==null)return "平台未返回Token用量，不能按0计算。"
        val input=usage.optLong("prompt_tokens",usage.optLong("input_tokens",-1))
        val output=usage.optLong("completion_tokens",usage.optLong("output_tokens",-1))
        val total=usage.optLong("total_tokens",if(input>=0&&output>=0)input+output else -1)
        return "Token用量：输入 ${if(input>=0)input else "未知"}，输出 ${if(output>=0)output else "未知"}，合计 ${if(total>=0)total else "未知"}。\n平台额度扣减和余额以百炼控制台为准。"
    }
    fun response(response:JSONObject)=response.optString("answer")+"\n\n"+text(response.optJSONObject("usage"))+"\n输入方式："+response.optJSONObject("input_method")?.optString("variant_label","").orEmpty()
    fun summary(record:File):String{
        if(File(record,"long-task.json").isFile||File(record,"evaluations").isDirectory){val r=ExperimentReport.load(record);return "全部结果组已知用量 ${r.optLong("known_total_tokens")} Token；${r.optInt("answered_runs")} 次有回答，${r.optInt("usage_unknown_runs")} 次用量未知。失败请求可能另有消耗，非账户余额。"}
        val runs=File(record,"analysis-runs").listFiles()?.filter{it.isDirectory}.orEmpty()
        val files=runs.map{File(it,"model-response.json")}.filter{it.isFile}.ifEmpty{listOf(File(record,"model-response.json")).filter{it.isFile}}
        var total=0L;var known=0;var unknown=0
        files.forEach{runCatching{val u=JSONObject(it.readText()).optJSONObject("usage");if(u!=null&&u.has("total_tokens")){total+=u.getLong("total_tokens");known++}else unknown++}.onFailure{unknown++}}
        return "本记录已返回用量：$total Token（$known 次）"+(if(unknown>0)"；另有 $unknown 次用量未知" else "")+"。\n仅累计独立成功响应；不重复计算根目录副本。失败／超时请求可能另有消耗，非账号余额。"
    }
}

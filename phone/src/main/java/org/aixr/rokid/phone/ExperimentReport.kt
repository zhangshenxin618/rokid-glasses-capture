package org.aixr.rokid.phone

import org.json.*
import java.io.*
import java.security.MessageDigest
import java.util.zip.*

/** Offline evidence bundle. Never invokes a model or modifies its original answer. */
object ExperimentReport {
    private fun read(file:File,warnings:JSONArray):JSONObject {
        if(!file.isFile)return JSONObject()
        return try{JSONObject(file.readText())}catch(e:Exception){warnings.put("无法读取 ${file.name}：${e.message}");JSONObject()}
    }
    fun load(dir:File):JSONObject {
        require(dir.isDirectory){"记录不存在"}
        val warnings=JSONArray();val runs=JSONArray()
        val folders=File(dir,"analysis-runs").listFiles()?.filter{it.isDirectory&&it.canonicalFile.parentFile==File(dir,"analysis-runs").canonicalFile}?.sortedBy{it.name}.orEmpty()
        val responses=mutableListOf<JSONObject>()
        folders.forEach{folder->
            val attempt=read(File(folder,"attempt.json"),warnings)
            val response=read(File(folder,"model-response.json"),warnings)
            if(response.length()>0)responses.add(response)
            runs.put(JSONObject().put("id","analysis-runs/${folder.name}").put("attempt",attempt).put("response",response)
                .put("input",read(File(folder,"analysis-input.json"),warnings)).put("evaluation",read(File(folder,"human-evaluation.json"),warnings)))
        }
        val latest=read(File(dir,"model-response.json"),warnings)
        fun same(a:JSONObject,b:JSONObject):Boolean {
            val id=a.optString("response_id")
            if(id.isNotBlank()&&id==b.optString("response_id"))return true
            return a.optLong("received_at_ms",-1)==b.optLong("received_at_ms",-2)&&a.optString("answer")==b.optString("answer")
        }
        if(latest.length()>0&&!responses.any{same(latest,it)})runs.put(JSONObject().put("id","legacy-root").put("attempt",JSONObject().put("state","received"))
            .put("response",latest).put("input",latest.optJSONObject("input_method")?:JSONObject()).put("evaluation",read(File(dir,"legacy-human-evaluation.json"),warnings)))
        val longTask=read(File(dir,"long-task.json"),warnings)
        val timeline=longTask.optJSONArray("segments")?:JSONArray()
        for(i in 0 until timeline.length()){
            val segment=timeline.getJSONObject(i);val path=segment.optString("folder")
            if(!Regex("long-task/segments/capture-[0-9]+").matches(path)){warnings.put("时间线片段路径无效");continue}
            val child=File(dir,path)
            if(!child.isDirectory||!child.canonicalPath.startsWith(dir.canonicalPath+File.separator)){warnings.put("时间线片段缺失：$path");continue}
            val childRuns=load(child).getJSONArray("runs")
            for(j in 0 until childRuns.length()){
                val run=childRuns.getJSONObject(j);run.put("id",path+"/"+run.getString("id")).put("source_record_path",path).put("window_start_ms",segment.optLong("start_ms")).put("window_end_ms",segment.optLong("end_ms"))
                runs.put(run)
            }
        }
        val evaluations=JSONArray()
        File(dir,"evaluations").listFiles()?.filter{it.isDirectory&&Regex("eval-[0-9]+").matches(it.name)}?.sortedBy{it.name}?.forEach{group->
            if(group.canonicalPath.startsWith(dir.canonicalPath+File.separator)){
                val relative="evaluations/${group.name}";val report=load(group);val condition=read(File(group,"replay.json"),warnings)
                evaluations.put(JSONObject().put("folder",relative).put("condition",condition).put("timeline",report.optJSONObject("long_task")?:JSONObject()))
                val groupRuns=report.getJSONArray("runs")
                for(i in 0 until groupRuns.length()){
                    val run=groupRuns.getJSONObject(i)
                    val kind=LongInput.entries.find{it.name==condition.optString("input")}?.label?:condition.optString("input")
                    val time=java.text.SimpleDateFormat("MM-dd HH:mm",java.util.Locale.getDefault()).format(java.util.Date(condition.optLong("created_at_ms")))
                    run.put("id",relative+"/"+run.getString("id")).put("source_record_path",relative+"/"+run.optString("source_record_path",""))
                        .put("group",kind+(if(condition.optString("input")=="IMAGE")"" else " · 每段${condition.optLong("clip_ms",6000)/1000}秒")+" · 起点间隔"+condition.optLong("period_ms")/1000+"秒 · "+(if(condition.optBoolean("carry_history"))"含历史" else "无历史")+" · "+time)
                    runs.put(run)
                }
            }
        }
        var known=0L;var unknown=0;var answered=0
        for(i in 0 until runs.length()){
            val run=runs.getJSONObject(i);val response=run.getJSONObject("response")
            if(response.length()>0){answered++;val usage=response.optJSONObject("usage");if(usage!=null&&usage.has("total_tokens"))known+=usage.optLong("total_tokens") else unknown++}
            val input=response.optJSONObject("input_method")?:run.getJSONObject("input")
            val refs=input.optJSONArray("source_files")?:input.optJSONArray("frames")?:JSONArray()
            for(j in 0 until refs.length()){
                val path=refs.optJSONObject(j)?.optString("file").orEmpty()
                if(path.isNotBlank())runCatching{AnalysisInputs.child(File(dir,run.optString("source_record_path","")),path)}.onFailure{warnings.put("${run.getString("id")} 输入证据缺失或路径无效：$path")}
            }
            val evaluation=run.getJSONObject("evaluation");val truth=read(File(dir,"ground-truth.json"),warnings)
            if(evaluation.length()>0&&evaluation.optLong("ground_truth_updated_at_ms")!=truth.optLong("updated_at_ms"))warnings.put("${run.getString("id")} 的实际步骤已修改，请复核原评价")
        }
        return JSONObject().put("schema_version",1).put("generated_at_ms",System.currentTimeMillis()).put("source_record",dir.name)
            .put("session",read(File(dir,"session.json"),warnings)).put("ground_truth",read(File(dir,"ground-truth.json"),warnings))
            .put("legacy_record_evaluation",read(File(dir,"evaluation.json"),warnings)).put("long_task",longTask).put("evaluations",evaluations).put("runs",runs).put("warnings",warnings)
            .put("answered_runs",answered).put("known_total_tokens",known).put("usage_unknown_runs",unknown)
            .put("note","仅汇总本地证据，不请求模型。Token不是账户余额；失败请求也可能产生费用。无人工对照时不自动给出准确率。旧版整条评价不归属于某次回答。")
    }
    fun evaluationFile(dir:File,id:String):File {
        if(id=="legacy-root")return File(dir,"legacy-human-evaluation.json")
        require(Regex("(?:evaluations/eval-[0-9]+/)?(?:long-task/segments/capture-[0-9]+/)?analysis-runs/run-[A-Za-z0-9_-]+").matches(id)){"无效分析记录"}
        val folder=File(dir,id);require(folder.isDirectory&&folder.canonicalPath.startsWith(dir.canonicalPath+File.separator)){"分析记录不存在"}
        return File(folder,"human-evaluation.json")
    }
    fun saveTruth(dir:File,value:JSONObject){require(dir.isDirectory);File(dir,"ground-truth.json").writeText(value.put("source","human").put("updated_at_ms",System.currentTimeMillis()).toString(2))}
    fun saveEvaluation(dir:File,id:String,value:JSONObject){
        val truth=read(File(dir,"ground-truth.json"),JSONArray())
        evaluationFile(dir,id).writeText(value.put("run_id",id).put("source","human").put("updated_at_ms",System.currentTimeMillis()).put("ground_truth_updated_at_ms",truth.optLong("updated_at_ms")).toString(2))
    }
    fun escape(s:String)=s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&#39;")
    fun csvCell(s:String):String {val safe=if(s.trimStart().firstOrNull() in listOf('=','+','-','@'))"'$s" else s;return "\""+safe.replace("\"","\"\"")+"\""}
    fun summary(r:JSONObject):String="${r.getJSONObject("session").optString("title",r.getString("source_record"))}\n${r.getJSONArray("runs").length()} 次分析记录 · ${r.optInt("answered_runs")} 次有回答\n已知用量 ${r.optLong("known_total_tokens")} Token（${r.optInt("usage_unknown_runs")} 次用量未知）\n实际步骤：${if(r.getJSONObject("ground_truth").optString("steps").isBlank())"待填写" else "已填写"}\n只整理已有结果，不消耗模型额度。"
    fun title(run:JSONObject):String {
        val input=run.optJSONObject("input")?:JSONObject();val response=run.getJSONObject("response");val method=response.optJSONObject("input_method")?:input
        val attempt=run.getJSONObject("attempt")
        val time=if(run.has("window_start_ms"))"${run.optLong("window_start_ms")/1000}–${run.optLong("window_end_ms")/1000}秒 · " else ""
        return (if(run.has("group"))run.optString("group")+"\n" else "")+time+"${method.optString("variant_label",attempt.optString("variant","原输入"))} · ${response.optString("requested_model",attempt.optString("requested_model","未知模型"))} · ${if(response.length()>0)"已回答" else attempt.optString("state","无回答") }"
    }
    fun html(r:JSONObject):String=buildString {
        append("<!doctype html><html lang='zh'><meta charset='utf-8'><meta name='viewport' content='width=device-width'><title>实验报告</title><style>body{font:16px system-ui;margin:24px auto;max-width:1100px;padding:16px;background:#f4f7f5;color:#172b27}article{background:white;padding:20px;border-radius:16px;margin:16px 0}pre{white-space:pre-wrap;overflow-wrap:anywhere}h2{color:#0f705a}</style><h1>实验报告</h1><pre>")
        append(escape(summary(r))).append("</pre><h2>人工填写的实际情况</h2><pre>").append(escape(r.getJSONObject("ground_truth").toString(2))).append("</pre>")
        val timeline=r.optJSONObject("long_task")?:JSONObject()
        if(timeline.length()>0)append("<h2>长程任务与采样时间线</h2><pre>").append(escape(timeline.toString(2))).append("</pre>")
        if(r.optJSONArray("evaluations")?.length()!=0)append("<h2>同源评估条件与时间线</h2><pre>").append(escape(r.optJSONArray("evaluations")?.toString(2).orEmpty())).append("</pre>")
        val runs=r.getJSONArray("runs")
        for(i in 0 until runs.length()){
            val run=runs.getJSONObject(i);val response=run.getJSONObject("response")
            append("<article><h2>").append(escape(title(run))).append("</h2><p>").append(escape(run.getString("id"))).append("</p><h3>模型原始回答</h3><pre>")
            append(escape(response.optString("answer",run.getJSONObject("attempt").optString("error","没有成功回答")))).append("</pre><p>")
            append(escape(TokenUsage.text(response.optJSONObject("usage")))).append("</p><h3>该次人工评价</h3><pre>")
            append(escape(if(run.getJSONObject("evaluation").length()==0)"待人工评价" else run.getJSONObject("evaluation").toString(2)))
            append("</pre><details><summary>输入与请求信息</summary><pre>").append(escape(run.getJSONObject("input").toString(2))).append("\n").append(escape(run.getJSONObject("attempt").toString(2))).append("</pre></details></article>")
        }
        append("<h2>旧版整条记录评价（未分配到单次回答）</h2><pre>").append(escape(r.getJSONObject("legacy_record_evaluation").toString(2))).append("</pre><pre>").append(escape(r.getString("note"))).append("\n").append(escape(r.getJSONArray("warnings").toString(2))).append("</pre></html>")
    }
    fun export(dir:File,output:OutputStream){
        require(!GptAnalysis.isBusy(dir)){"分析中，请完成后再导出"}
        val report=load(dir);val root=dir.canonicalFile
        val files=dir.walkTopDown().onEnter{(it.canonicalFile==root||it.canonicalPath.startsWith(root.path+File.separator))&&it.name!="report"}.filter{it.isFile&&!it.name.endsWith(".tmp")&&it.name!="stream.bin"}.toList()
        val manifest=JSONArray()
        ZipOutputStream(BufferedOutputStream(output)).use{zip->
            fun entry(name:String,data:ByteArray){zip.putNextEntry(ZipEntry(name));zip.write(data);zip.closeEntry()}
            files.forEach{file->
                require(file.canonicalPath.startsWith(root.path+File.separator)){"文件超出记录目录"}
                val path=file.relativeTo(dir).invariantSeparatorsPath;val digest=MessageDigest.getInstance("SHA-256");var bytes=0L
                zip.putNextEntry(ZipEntry(path));file.inputStream().use{input->val buffer=ByteArray(65536);while(true){val n=input.read(buffer);if(n<0)break;zip.write(buffer,0,n);digest.update(buffer,0,n);bytes+=n}};zip.closeEntry()
                manifest.put(JSONObject().put("file",path).put("bytes",bytes).put("sha256",digest.digest().joinToString(""){"%02x".format(it)}))
            }
            report.put("export_manifest",manifest).put("export_note","包含该条记录的原视频、音频、IMU及本地分析证据；不包含额外原始传输包stream.bin。空缺文件不代表已采集。")
            entry("report/report.json",report.toString(2).toByteArray())
            entry("report/report.html",html(report).toByteArray())
            val csv=buildString{append("run_id,input,model,state,total_tokens,evaluation\r\n");val runs=report.getJSONArray("runs");for(i in 0 until runs.length()){val run=runs.getJSONObject(i);append(listOf(run.getString("id"),title(run),run.getJSONObject("response").optString("requested_model"),run.getJSONObject("attempt").optString("state"),run.getJSONObject("response").optJSONObject("usage")?.optString("total_tokens").orEmpty(),run.getJSONObject("evaluation").toString()).joinToString(","){csvCell(it)}).append("\r\n")}}
            entry("report/comparison.csv",("\uFEFF"+csv).toByteArray())
            entry("report/README.txt","解压后打开report.html查看回答与评价；report.json包含完整输入描述与文件校验清单。根目录保留采集证据，可将整个ZIP交给分析者核对。未填写实际步骤时无法计算实测准确率。整理与导出不会调用模型。".toByteArray())
        }
    }
}

package org.aixr.rokid.phone

import org.json.*
import java.io.File

/** Resume reads only this group's existing evidence; it never edits a successful response. */
object LongTaskResume {
    fun folder(group:File,entry:JSONObject):File {
        val path=entry.getString("folder")
        require(Regex("long-task/segments/capture-[0-9]+").matches(path)){"无效样本路径"}
        return File(group,path).canonicalFile.also{require(it.path.startsWith(group.canonicalPath+File.separator)){"样本超出评估组目录"}}
    }
    fun answer(folder:File):String? {
        val files=listOf(File(folder,"model-response.json"))+File(folder,"analysis-runs").listFiles()?.filter{it.isDirectory}?.sortedByDescending{it.name}?.map{File(it,"model-response.json")}.orEmpty()
        return files.firstNotNullOfOrNull{f->runCatching{JSONObject(f.readText()).optString("answer").takeIf{it.isNotBlank()}}.getOrNull()}
    }
    fun retryable(entry:JSONObject)=entry.optString("state") in listOf("failed","not_sent","not_sent_backlog","queued","requesting","preparing","sampling")&&!entry.optBoolean("partial")
    fun available(group:File):Boolean=runCatching{
        val state=JSONObject(File(group,"long-task.json").readText());val entries=state.getJSONArray("segments")
        (0 until entries.length()).any{retryable(entries.getJSONObject(it))}||
            (File(group,"replay.json").isFile&&state.optLong("max_requests")>entries.length())
    }.getOrDefault(false)
    fun plan(state:JSONObject):LongPlan {
        val input=LongInput.valueOf(state.getString("input"));val clip=if(input==LongInput.IMAGE)0L else state.optLong("clip_ms",6000L)
        val period=state.getLong("period_ms");val mode=LongInterval.valueOf(state.optString("interval_mode","START"))
        return LongPlan(state.getLong("duration_ms"),period,input,state.optBoolean("carry_history"),clip,mode,state.optLong("interval_value_ms",if(mode==LongInterval.GAP)period-clip else period))
    }
}

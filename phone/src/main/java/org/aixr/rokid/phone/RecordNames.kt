package org.aixr.rokid.phone

import org.json.*
import java.io.File

object RecordNames {
    fun rename(captures:File,dir:File,title:String,active:File?=null){
        val name=title.trim();require(name.isNotBlank()&&name.length<=500){"任务名称请填写1–500字"}
        require(dir.canonicalFile.parentFile==captures.canonicalFile&&dir.name.matches(Regex("capture-[0-9]+"))){"无效任务目录"}
        check(active?.canonicalFile!=dir.canonicalFile&&!GptAnalysis.isBusy(dir)&&!PcSync.isBusy(dir)){"任务正在录制、分析或同步，请稍后改名"}
        val file=File(dir,"session.json");val meta=JSONObject(file.readText());check(meta.optString("state")!="recording"){"请先保存录像"}
        val changes=meta.optJSONArray("name_changes")?:JSONArray();changes.put(JSONObject().put("previous_title",meta.optString("title")).put("new_title",name).put("at_ms",System.currentTimeMillis()))
        meta.put("title",name).put("name_changes",changes)
        val temp=File(dir,"session.json.tmp");temp.writeText(meta.toString(2));check(temp.renameTo(file)){"任务名称未能保存"}
    }
}

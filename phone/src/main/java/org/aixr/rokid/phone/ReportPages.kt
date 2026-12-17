package org.aixr.rokid.phone

import org.json.JSONObject

/** A view of saved evidence; switching pages never sends a model request. */
object ReportPages {
    data class Page(val id:String,val title:String,val condition:JSONObject,val timeline:JSONObject,val runs:List<JSONObject>)
    fun groups(report:JSONObject):List<Page> {
        val runs=report.getJSONArray("runs").let{a->(0 until a.length()).map{a.getJSONObject(it)}}
        val pages=mutableListOf<Page>()
        val live=report.optJSONObject("long_task")?:JSONObject()
        if(live.length()>0)pages.add(Page("live","录制时评估",live,live,runs.filter{it.getString("id").startsWith("long-task/segments/")}))
        val groups=report.optJSONArray("evaluations")
        if(groups!=null)for(i in 0 until groups.length()){
            val group=groups.getJSONObject(i);val path=group.getString("folder")
            pages.add(Page(path,"评估组 ${i+1}",group.getJSONObject("condition"),group.getJSONObject("timeline"),runs.filter{it.getString("id").startsWith("$path/")}))
        }
        val assigned=pages.flatMap{it.runs}.map{it.getString("id")}.toSet()
        val older=runs.filter{it.getString("id") !in assigned}
        if(older.isNotEmpty())pages.add(Page("legacy","早期分析",JSONObject(),JSONObject(),older))
        return pages
    }
}

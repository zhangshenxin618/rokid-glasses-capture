package org.aixr.rokid.phone

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.content.Intent
import android.graphics.Bitmap
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File
import org.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReportPagesTest {
    @Test fun groupsRemainSeparateIncludingEmptyFailedAndLegacyRuns(){
        fun run(id:String)=JSONObject().put("id",id)
        fun group(id:String)=JSONObject().put("folder",id).put("condition",JSONObject()).put("timeline",JSONObject())
        val report=JSONObject().put("long_task",JSONObject().put("state","completed"))
            .put("evaluations",JSONArray().put(group("evaluations/eval-1")).put(group("evaluations/eval-10")).put(group("evaluations/eval-20")))
            .put("runs",JSONArray().put(run("long-task/segments/capture-1/analysis-runs/run-a"))
                .put(run("evaluations/eval-1/long-task/segments/capture-1/analysis-runs/run-b"))
                .put(run("evaluations/eval-10/long-task/segments/capture-1/analysis-runs/run-c"))
                .put(run("legacy-root")))
        val before=report.toString();val pages=ReportPages.groups(report)
        assertEquals(listOf("live","evaluations/eval-1","evaluations/eval-10","evaluations/eval-20","legacy"),pages.map{it.id})
        assertEquals(listOf(1,1,1,0,1),pages.map{it.runs.size})
        assertTrue(pages[1].runs.single().getString("id").contains("eval-1/"))
        assertTrue(pages[2].runs.single().getString("id").contains("eval-10/"))
        assertEquals(before,report.toString())
    }
    @Test fun emptyReportDoesNotInventAnEvaluationGroup(){
        assertTrue(ReportPages.groups(JSONObject().put("runs",JSONArray())).isEmpty())
    }
    @Test fun switchingTabsShowsOnlySelectedGroupsEvidence(){
        val inst=InstrumentationRegistry.getInstrumentation();val app=inst.targetContext
        val dir=File(app.cacheDir,"report-tabs-${System.nanoTime()}").apply{mkdirs()}
        File(dir,"session.json").writeText("{\"title\":\"离线页面检查\"}")
        for(i in 1..2){
            val group=File(dir,"evaluations/eval-$i").apply{mkdirs()}
            File(group,"session.json").writeText("{}")
            if(i==2)File(group,"long-task.json").writeText("{\"state\":\"interrupted\",\"max_requests\":2,\"segments\":[]}")
            File(group,"replay.json").writeText(JSONObject().put("input",if(i==1)"IMAGE" else "AUDIO_VIDEO").put("period_ms",i*6000).put("goal","离线测试任务").put("carry_history",i==1).put("created_at_ms",1796046504323L).toString())
            val run=File(group,"analysis-runs/run-fixture").apply{mkdirs()}
            File(run,"attempt.json").writeText("{\"state\":\"received\"}")
            File(run,"model-response.json").writeText(JSONObject().put("answer","仅属于第${i}组的回答").toString())
        }
        val activity=inst.startActivitySync(Intent(app,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        try{
            inst.runOnMainSync{MainActivity::class.java.getDeclaredMethod("experimentReport",File::class.java,String::class.java).apply{isAccessible=true}.invoke(activity,dir,"overview")}
            inst.waitForIdleSync()
            fun click(title:String){
                val deadline=System.currentTimeMillis()+4000
                var nodes=emptyList<AccessibilityNodeInfo>()
                while(System.currentTimeMillis()<deadline){
                    nodes=inst.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(title).orEmpty()
                    if(nodes.any{it.text?.toString()==title})break
                    Thread.sleep(100)
                }
                assertTrue("Missing tab $title",nodes.any{it.text?.toString()==title&&it.performAction(AccessibilityNodeInfo.ACTION_CLICK)})
                inst.waitForIdleSync();Thread.sleep(200)
            }
            click("评估组 1")
            assertTrue(inst.uiAutomation.rootInActiveWindow.findAccessibilityNodeInfosByText("仅属于第1组的回答").isNotEmpty())
            assertTrue(inst.uiAutomation.rootInActiveWindow.findAccessibilityNodeInfosByText("仅属于第2组的回答").isEmpty())
            click("评估组 2")
            assertTrue(inst.uiAutomation.rootInActiveWindow.findAccessibilityNodeInfosByText("仅属于第2组的回答").isNotEmpty())
            assertTrue(inst.uiAutomation.rootInActiveWindow.findAccessibilityNodeInfosByText("仅属于第1组的回答").isEmpty())
            click("继续未完成评估")
            assertTrue(inst.uiAutomation.rootInActiveWindow.findAccessibilityNodeInfosByText("继续本组评估？").isNotEmpty())
            click("取消")
            val shot=inst.uiAutomation.takeScreenshot()
            File(app.getExternalFilesDir(null),"report-tabs-test.png").outputStream().use{shot.compress(Bitmap.CompressFormat.PNG,100,it)};shot.recycle()
            click("总览")
            assertTrue(inst.uiAutomation.rootInActiveWindow.findAccessibilityNodeInfosByText("仅属于第2组的回答").isEmpty())
        }finally{inst.runOnMainSync{activity.finish()};dir.deleteRecursively()}
    }
}

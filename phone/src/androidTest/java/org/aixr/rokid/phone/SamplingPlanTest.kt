package org.aixr.rokid.phone

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File
import org.json.*
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SamplingPlanTest {
    @Test fun independentLengthAndBothIntervalDefinitionsHaveExplicitSchedules(){
        assertEquals("0–1秒、1–2秒、2–3秒",LongPlan(0,1000,LongInput.VIDEO,clipMs=1000).preview())
        assertEquals("0–3秒、5–8秒、10–13秒",LongPlan(0,5000,LongInput.VIDEO,clipMs=3000).preview())
        val gap=LongPlan(0,8000,LongInput.AUDIO_VIDEO,clipMs=3000,intervalMode=LongInterval.GAP,intervalValueMs=5000)
        assertEquals("0–3秒、8–11秒、16–19秒",gap.preview())
        assertEquals(13,gap.copy(durationMs=100000).calls)
        try{LongPlan(0,1000,LongInput.VIDEO,clipMs=3000);fail("Overlapping windows accepted")}catch(expected:IllegalArgumentException){}
        try{LongPlan(0,6000,LongInput.VIDEO,clipMs=0);fail("Zero length accepted")}catch(expected:IllegalArgumentException){}
    }
    @Test fun resumePreservesCustomTimingAndOldGroupsKeepSixSeconds(){
        val state=JSONObject().put("duration_ms",0).put("period_ms",8000).put("input","VIDEO").put("carry_history",true)
            .put("clip_ms",3000).put("interval_mode","GAP").put("interval_value_ms",5000)
        val p=LongTaskResume.plan(state);assertEquals(3000,p.clipMs);assertEquals(LongInterval.GAP,p.intervalMode);assertEquals(5000,p.intervalValueMs)
        state.remove("clip_ms");state.remove("interval_mode");state.remove("interval_value_ms")
        val old=LongTaskResume.plan(state);assertEquals(6000,old.clipMs);assertEquals(LongInterval.START,old.intervalMode);assertEquals(8000,old.periodMs)
    }
    @Test fun setupShowsCustomLengthAndBothTimingPreviewsWithoutSending(){
        val inst=InstrumentationRegistry.getInstrumentation();val app=inst.targetContext
        val activity=inst.startActivitySync(Intent(app,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        try{
            inst.runOnMainSync{MainActivity::class.java.getDeclaredMethod("evaluationSetup",File::class.java).apply{isAccessible=true}.invoke(activity,null)}
            fun node(text:String):AccessibilityNodeInfo {
                val end=System.currentTimeMillis()+4000
                while(System.currentTimeMillis()<end){
                    val nodes=inst.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(text).orEmpty()
                    nodes.firstOrNull{it.text?.toString()==text||it.contentDescription?.toString()==text}?.let{return it}
                    Thread.sleep(100)
                };error("Missing control $text")
            }
            fun click(text:String){var n=node(text);while(!n.isClickable&&n.parent!=null)n=n.parent;assertTrue("Cannot click $text",n.performAction(AccessibilityNodeInfo.ACTION_CLICK));inst.waitForIdleSync();Thread.sleep(200)}
            fun set(text:String,value:String){assertTrue(node(text).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,Bundle().apply{putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,value)}));inst.waitForIdleSync()}
            click("间隔图片");click("间隔有声视频")
            set("每段视频长度","3");set("自定义采样间隔","5")
            assertNotNull(node("采样示例：0–3秒、5–8秒、10–13秒…"))
            click("相邻片段起点之间的间隔");click("上一段结束后留空的时间")
            assertNotNull(node("采样示例：0–3秒、8–11秒、16–19秒…"))
            Thread.sleep(800)
            val shot=inst.uiAutomation.takeScreenshot();File(app.getExternalFilesDir(null),"custom-timing-ui-test.png").outputStream().use{shot.compress(Bitmap.CompressFormat.PNG,100,it)};shot.recycle()
        }finally{inst.runOnMainSync{activity.finish()}}
    }
}

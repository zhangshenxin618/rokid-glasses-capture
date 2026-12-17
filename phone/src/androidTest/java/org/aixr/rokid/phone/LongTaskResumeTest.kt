package org.aixr.rokid.phone

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class LongTaskResumeTest {
    private val app get()=InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var dir:File
    private var active:LongTaskRun?=null
    @Before fun setup(){dir=File(app.cacheDir,"resume-${System.nanoTime()}").apply{mkdirs()}}
    @After fun cleanup(){active?.let{if(LongTaskRun.isBusy(dir))finish(it)};dir.deleteRecursively()}
    private fun seed(history:Boolean=true):JSONObject {
        val entries=JSONArray()
        listOf("received","failed","received","not_sent").forEachIndexed{i,status->
            val folder=File(dir,"long-task/segments/capture-${i+1}").apply{mkdirs()}
            File(folder,"session.json").writeText("{}")
            if(status=="received")File(folder,"model-response.json").writeText(JSONObject().put("answer","saved-${i+1}").toString())
            if(status=="failed"){val old=File(folder,"analysis-runs/run-old").apply{mkdirs()};File(old,"attempt.json").writeText("{\"state\":\"failed\",\"error\":\"offline fixture\"}")}
            entries.put(JSONObject().put("index",i+1).put("start_ms",i*6000).put("end_ms",i*6000).put("folder",folder.relativeTo(dir).invariantSeparatorsPath).put("state",status).put("note","previous note"))
        }
        val state=JSONObject().put("state","interrupted").put("goal","fixture goal").put("duration_ms",24000).put("period_ms",6000).put("carry_history",history).put("input","IMAGE")
            .put("model",QwenInputs.MODEL).put("max_requests",4).put("observed_until_ms",23999).put("segments",entries)
        File(dir,"long-task.json").writeText(state.toString());return state
    }
    private fun make(analyze:(File,String)->String):LongTaskRun {
        val state=JSONObject(File(dir,"long-task.json").readText())
        return LongTaskRun(app,dir,1,0,0,0,400,LongTaskResume.plan(state),"fixture goal",QwenInputs.BASE,QwenInputs.MODEL,{},analyzer=analyze,resume=true).also{active=it}
    }
    private fun finish(run:LongTaskRun):JSONObject {
        val done=CountDownLatch(1);run.finish{done.countDown()};assertTrue(done.await(15,TimeUnit.SECONDS));active=null
        return JSONObject(File(dir,"long-task.json").readText())
    }
    @Test fun retriesOnlyMissingAnswersAndRestoresChronologicalHistory(){
        seed();val untouched=File(dir,"long-task/segments/capture-1/model-response.json").readBytes()
        val old=File(dir,"long-task/segments/capture-2/analysis-runs/run-old/attempt.json").readBytes()
        val calls=mutableListOf<String>();val backgrounds=mutableListOf<String>()
        val run=make{folder,_->
            calls.add(folder.name);backgrounds.add(File(folder,"long-context.json").readText())
            "new-${folder.name}".also{File(folder,"model-response.json").writeText(JSONObject().put("answer",it).toString())}
        }
        assertTrue(LongTaskRun.isBusy(dir));run.retrySavedSamples();val result=finish(run)
        assertEquals(listOf("capture-2","capture-4"),calls)
        val first=JSONObject(backgrounds[0]).getJSONArray("previous_model_answers")
        assertEquals(1,first.length());assertEquals("saved-1",first.getJSONObject(0).getString("answer_excerpt"))
        assertFalse(backgrounds[0].contains("saved-3"))
        val last=JSONObject(backgrounds[1]).getJSONArray("previous_model_answers")
        assertEquals(3,last.length());assertEquals("saved-3",last.getJSONObject(2).getString("answer_excerpt"))
        assertArrayEquals(untouched,File(dir,"long-task/segments/capture-1/model-response.json").readBytes())
        assertArrayEquals(old,File(dir,"long-task/segments/capture-2/analysis-runs/run-old/attempt.json").readBytes())
        assertEquals("completed",result.getString("state"));assertEquals(4,result.getInt("answered_count"))
        assertEquals(1,result.getJSONArray("resume_sessions").length());assertFalse(LongTaskResume.available(dir))
        val again=make{_,_->fail("Successful answers must never be sent again");""};again.retrySavedSamples();finish(again)
    }
    @Test fun anotherFailureStopsAndNextManualResumeContinues(){
        seed();var calls=0
        val run=make{_,_->calls++;error("offline disconnect")};run.retrySavedSamples();finish(run)
        assertEquals(1,calls);assertTrue(LongTaskResume.available(dir))
        val second=make{folder,_->calls++;"recovered".also{File(folder,"model-response.json").writeText(JSONObject().put("answer",it).toString())}}
        second.retrySavedSamples();val result=finish(second)
        assertEquals(3,calls);assertEquals(4,result.getInt("answered_count"));assertEquals(2,result.getJSONArray("resume_sessions").length())
    }
    @Test fun crashAfterResponseBeforeTimelineSaveDoesNotResend(){
        val state=seed();val e=state.getJSONArray("segments").getJSONObject(1);e.put("state","requesting")
        File(dir,"long-task.json").writeText(state.toString())
        val folder=File(dir,e.getString("folder"));val saved=File(folder,"analysis-runs/run-after-crash").apply{mkdirs()}
        File(saved,"model-response.json").writeText("{\"answer\":\"already received before crash\"}")
        val calls=mutableListOf<String>();val run=make{f,_->calls.add(f.name);"new answer"}
        run.retrySavedSamples();finish(run);assertEquals(listOf("capture-4"),calls)
    }
    @Test fun disabledHistoryStaysDisabledAndPartialSampleIsNotSent(){
        val state=seed(false);state.getJSONArray("segments").getJSONObject(3).put("state","skipped_partial").put("partial",true)
        File(dir,"long-task.json").writeText(state.toString());var calls=0
        val run=make{folder,_->calls++;assertEquals(0,JSONObject(File(folder,"long-context.json").readText()).getJSONArray("previous_model_answers").length());"fixture"}
        run.retrySavedSamples();finish(run);assertEquals(1,calls)
        try{LongTaskResume.folder(dir,JSONObject().put("folder","../outside"));fail("Traversal accepted")}catch(expected:IllegalArgumentException){}
    }
}

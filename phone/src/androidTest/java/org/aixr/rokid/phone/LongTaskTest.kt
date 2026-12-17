package org.aixr.rokid.phone

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.aixr.rokid.common.*
import org.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.*
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class LongTaskTest {
    private val app get()=InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var dir:File
    private lateinit var jpeg:ByteArray
    private var run:LongTaskRun?=null
    private var origin=0L
    private val prompts=mutableListOf<String>()
    private val calls=AtomicInteger()
    @Before fun setup(){
        dir=File(app.cacheDir,"long-test-${System.nanoTime()}").apply{mkdirs()};origin=SystemClock.elapsedRealtimeNanos()
        File(dir,"session.json").writeText("{\"state\":\"completed\",\"title\":\"OFFLINE LONG TEST\"}")
        val bitmap=Bitmap.createBitmap(64,48,Bitmap.Config.ARGB_8888);val bytes=ByteArrayOutputStream();bitmap.compress(Bitmap.CompressFormat.JPEG,65,bytes);bitmap.recycle();jpeg=bytes.toByteArray()
        ModelGateway.apiKey="offline-fixture-key"
    }
    @After fun cleanup(){run?.let{if(LongTaskRun.isBusy(dir)){val latch=CountDownLatch(1);it.finish{latch.countDown()};latch.await(30,TimeUnit.SECONDS)}};dir.deleteRecursively();ModelGateway.apiKey=""}
    private fun make(plan:LongPlan,fail:Boolean=false):LongTaskRun {
        return LongTaskRun(app,dir,origin,0,0,0,400,plan,"organize desk",QwenInputs.BASE,QwenInputs.MODEL,{},analyzer={folder,prompt->
            prompts.add(prompt);calls.incrementAndGet()
            GptAnalysis.analyzeWith(folder,QwenInputs.BASE,QwenInputs.MODEL,GptAnalysis.TRANSCRIBE,false,object:AnalysisTransport{
                override fun post(path:String,contentType:String,body:ByteArray):JSONObject {
                    if(fail)throw IOException("offline simulated disconnect")
                    val request=JSONObject(body.toString(Charsets.UTF_8));assertTrue(request.toString().contains("organize desk"))
                    return JSONObject().put("id","fixture-${calls.get()}").put("model","offline-fixture").put("usage",JSONObject().put("total_tokens",10))
                        .put("choices",JSONArray().put(JSONObject().put("finish_reason","stop").put("message",JSONObject().put("content","fixture observed step ${calls.get()}"))))
                }
            },qwen=true,prompt=prompt)
        },pendingLimit=100).also{run=it}
    }
    private fun video(r:LongTaskRun,ms:Long){r.accept(Packet(Wire.VIDEO,origin+ms*1_000_000,jpeg))}
    private fun sound(r:LongTaskRun,ms:Long){val pcm=ByteArray(3200);for(i in 0 until 1600){val v=(kotlin.math.sin(i*2*Math.PI*440/16000)*4000).toInt();pcm[2*i]=v.toByte();pcm[2*i+1]=(v shr 8).toByte()};r.accept(Packet(Wire.AUDIO,origin+ms*1_000_000,pcm))}
    private fun finish(r:LongTaskRun):JSONObject {val latch=CountDownLatch(1);r.finish{latch.countDown()};assertTrue("Long task did not drain",latch.await(45,TimeUnit.SECONDS));run=null;return JSONObject(File(dir,"long-task.json").readText())}
    @Test fun imageSequenceIsBoundedAndCarriesOnlyEarlierModelHistory(){
        val r=make(LongPlan(60000,6000,LongInput.IMAGE))
        for(ms in 0L..60000L step 3000)video(r,ms)
        val state=finish(r);assertEquals(10,calls.get());assertEquals(10,state.getInt("answered_count"));assertEquals(0,state.getInt("missing_scheduled_samples"))
        assertFalse(prompts.first().contains("fixture observed step"));assertTrue(prompts[1].contains("fixture observed step 1"));assertFalse(prompts[1].contains("fixture observed step 2"))
        assertTrue(prompts.last().contains("fixture observed step 9"));assertFalse(prompts.last().contains("fixture observed step 1\""))
        val report=ExperimentReport.load(dir);assertEquals(10,report.getJSONArray("runs").length());assertEquals(100,report.getInt("known_total_tokens"));assertEquals(0,report.getJSONArray("warnings").length())
        val first=report.getJSONArray("runs").getJSONObject(0);ExperimentReport.saveEvaluation(dir,first.getString("id"),JSONObject().put("task_accuracy","fixture only"))
        assertTrue(ExperimentReport.evaluationFile(dir,first.getString("id")).isFile)
    }
    @Test fun videoWindowsOmitGapsAndPreserveActualMediaInputs(){
        val r=make(LongPlan(60000,12000,LongInput.VIDEO,false))
        for(ms in 0L..24000L step 500)video(r,ms)
        val state=finish(r);assertEquals(2,calls.get()) // Final window has no duration; retained, not sent.
        val segments=state.getJSONArray("segments");assertEquals(0,segments.getJSONObject(0).getLong("start_ms"));assertEquals(6000,segments.getJSONObject(0).getLong("end_ms"))
        assertEquals(12000,segments.getJSONObject(1).getLong("start_ms"));assertEquals("skipped_partial",segments.getJSONObject(2).getString("state"))
        assertFalse(prompts[1].contains("fixture observed step 1"))
        for(i in 0..1){val folder=File(dir,segments.getJSONObject(i).getString("folder"));val response=JSONObject(File(folder,"model-response.json").readText());val input=response.getJSONObject("input_method")
            assertTrue(input.getBoolean("native_video_input"));assertEquals(1,input.getJSONArray("source_files").length());assertEquals("video-silent.mp4",input.getJSONArray("source_files").getJSONObject(0).getString("file"))
            assertFalse(AudioVideo.inspect(File(folder,"video-silent.mp4")).any{it.startsWith("audio/")})
        }
    }
    @Test fun audioVideoWindowContainsActualGlassesAudio(){
        val r=make(LongPlan(60000,18000,LongInput.AUDIO_VIDEO))
        for(ms in 0L..5500L step 500){video(r,ms);sound(r,ms)};video(r,6000)
        val state=finish(r);assertEquals(1,calls.get());val folder=File(dir,state.getJSONArray("segments").getJSONObject(0).getString("folder"))
        assertTrue(AudioVideo.inspect(File(folder,"video.mp4")).any{it.startsWith("audio/")})
        assertTrue(JSONObject(File(folder,"model-response.json").readText()).getJSONObject("input_method").getBoolean("native_joint_audio_visual_input"))
    }
    @Test fun oneSecondContiguousAudioVideoWindowsKeepTheirOwnMedia(){
        val r=make(LongPlan(3000,1000,LongInput.AUDIO_VIDEO,clipMs=1000))
        for(ms in 0L..3000L step 100){video(r,ms);sound(r,ms)}
        val state=finish(r);assertEquals(3,calls.get());assertEquals(1000,state.getLong("clip_ms"))
        val entries=state.getJSONArray("segments")
        for(i in 0..2){
            val entry=entries.getJSONObject(i);assertEquals(i*1000L,entry.getLong("start_ms"));assertEquals((i+1)*1000L,entry.getLong("end_ms"))
            val folder=File(dir,entry.getString("folder"));val meta=JSONObject(File(folder,"session.json").readText())
            assertEquals(1000,meta.getLong("target_duration_ms"));assertEquals(10,meta.getInt("video_frames"));assertTrue(meta.getLong("audio_pcm_bytes")>0)
            assertTrue(AudioVideo.inspect(File(folder,"video.mp4")).any{it.startsWith("audio/")})
        }
    }
    @Test fun threeSecondClipsHonorFiveSecondStartInterval(){
        val r=make(LongPlan(13000,5000,LongInput.VIDEO,clipMs=3000))
        for(ms in 0L..13000L step 100)video(r,ms)
        val state=finish(r);assertEquals(3,calls.get())
        val entries=state.getJSONArray("segments")
        for(i in 0..2){val e=entries.getJSONObject(i);assertEquals(i*5000L,e.getLong("start_ms"));assertEquals(i*5000L+3000,e.getLong("end_ms"))
            val m=JSONObject(File(dir,e.getString("folder")+"/session.json").readText());assertEquals(30,m.getInt("video_frames"));assertEquals(3000,m.getLong("target_duration_ms"))}
    }
    @Test fun tenSecondClipIsNotSilentlyTruncatedAtLegacySixSeconds(){
        val r=make(LongPlan(10000,10000,LongInput.VIDEO,clipMs=10000))
        for(ms in 0L..10000L step 500)video(r,ms)
        val state=finish(r);assertEquals(1,calls.get())
        val m=JSONObject(File(dir,"long-task/segments/capture-1/session.json").readText())
        assertEquals(20,m.getInt("video_frames"));assertEquals(10000,m.getLong("target_duration_ms"));assertTrue(m.getLong("saved_source_span_ms")>6000)
        val input=JSONObject(File(dir,"long-task/segments/capture-1/model-response.json").readText()).getJSONObject("input_method")
        assertEquals(10000,input.getLong("target_duration_ms"))
    }
    @Test fun failureStopsFurtherRequestsButKeepsLaterSamples(){
        val r=make(LongPlan(60000,6000,LongInput.IMAGE),true)
        for(ms in 0L..18000L step 6000)video(r,ms)
        val state=finish(r);assertEquals(1,calls.get());assertEquals("completed_with_errors",state.getString("state"))
        val segments=state.getJSONArray("segments");assertEquals(4,segments.length());assertEquals("failed",segments.getJSONObject(0).getString("state"));assertEquals("not_sent",segments.getJSONObject(3).getString("state"))
        assertTrue(File(dir,segments.getJSONObject(3).getString("folder")+"/image-0001.jpg").isFile)
    }
    @Test fun invalidPlansAndInterruptedRunDoNotTriggerRequests(){
        try{LongPlan(120000,1000,LongInput.VIDEO);fail("Invalid interval accepted")}catch(expected:IllegalArgumentException){}
        assertEquals(-1,LongPlan(0,6000,LongInput.IMAGE).calls)
        assertEquals(600,LongPlan(3600000,6000,LongInput.IMAGE).calls)
        val root=File(app.filesDir,"captures/capture-long-recovery-${System.nanoTime()}").apply{mkdirs()}
        try{File(root,"long-task.json").writeText("{\"state\":\"processing\"}");LongTaskRun.recover(app);assertEquals("interrupted",JSONObject(File(root,"long-task.json").readText()).getString("state"));assertEquals(0,calls.get())}finally{root.deleteRecursively()}
    }
    @Test fun unlimitedRecordingSamplesBeyondTwoMinutes(){
        val r=make(LongPlan(0,6000,LongInput.IMAGE));for(ms in 0L..180000L step 6000)video(r,ms)
        val state=finish(r);assertEquals(31,calls.get());assertEquals(180000,state.getLong("observed_until_ms"));assertFalse(state.getBoolean("stopped_early"));assertTrue(r.latestAnswer.contains("fixture observed step"))
    }
    @Test fun realtimeBacklogIsExplicitAndDoesNotStopSampling(){
        val started=CountDownLatch(1);val release=CountDownLatch(1);val count=AtomicInteger()
        val r=LongTaskRun(app,dir,origin,0,0,0,400,LongPlan(0,6000,LongInput.IMAGE),"goal",QwenInputs.BASE,QwenInputs.MODEL,{},analyzer={_,_->count.incrementAndGet();started.countDown();release.await(10,TimeUnit.SECONDS);"fixture"}).also{run=it}
        try{
            video(r,0);assertTrue(started.await(5,TimeUnit.SECONDS));for(ms in 6000L..18000L step 6000)video(r,ms)
            val deadline=System.currentTimeMillis()+5000
            while(System.currentTimeMillis()<deadline&&!File(dir,"long-task.json").readText().contains("not_sent_backlog"))Thread.sleep(50)
            assertTrue(File(dir,"long-task.json").readText().contains("not_sent_backlog"))
        }finally{release.countDown()}
        val state=finish(r);assertEquals(4,state.getInt("saved_samples"));assertTrue(count.get()<=2)
    }
    @Test fun closingLiveClipKeepsFullRecordingEncoderUsable(){
        val full=CaptureSession(File(dir,"full").apply{mkdirs()},"full evidence",false,0,0,startPhoneNs=origin)
        val r=make(LongPlan(0,12000,LongInput.VIDEO))
        try{
            for(ms in 0L..6000L step 500){val p=Packet(Wire.VIDEO,origin+ms*1_000_000,jpeg);full.accept(p);r.accept(p)}
            r.awaitIdle() // The first clip's encoder has been closed; full encoder must remain valid.
            for(ms in 6500L..12000L step 500){val p=Packet(Wire.VIDEO,origin+ms*1_000_000,jpeg);full.accept(p);r.accept(p)}
        }finally{full.close();finish(r)}
        val meta=JSONObject(File(full.dir,"session.json").readText());assertEquals(25,meta.getInt("video_frames"));assertEquals(0,meta.getJSONArray("errors").length());assertTrue(AudioVideo.inspect(File(full.dir,"video-silent.mp4")).any{it.startsWith("video/")})
    }
}

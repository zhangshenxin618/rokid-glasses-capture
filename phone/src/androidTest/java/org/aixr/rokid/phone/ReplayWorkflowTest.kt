package org.aixr.rokid.phone

import android.graphics.Bitmap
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
class ReplayWorkflowTest {
    private val app get()=InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root:File
    private lateinit var source:File
    @Before fun setup(){
        root=File(app.cacheDir,"replay-${System.nanoTime()}").apply{mkdirs()};ModelGateway.apiKey="offline-test-key"
        val capture=CaptureSession(root,"source task",false,0,0)
        val start=JSONObject(File(capture.dir,"session.json").readText()).getLong("phone_start_elapsed_ns")+1_000_000
        val image=Bitmap.createBitmap(64,48,Bitmap.Config.ARGB_8888);val out=ByteArrayOutputStream();image.compress(Bitmap.CompressFormat.JPEG,65,out);image.recycle()
        val pcm=ByteArray(3200);for(i in 0 until 1600){val v=(kotlin.math.sin(i*2*Math.PI*440/16000)*3000).toInt();pcm[2*i]=v.toByte();pcm[2*i+1]=(v shr 8).toByte()}
        for(ms in 0L..20000L step 500){capture.accept(Packet(Wire.VIDEO,start+ms*1_000_000,out.toByteArray()));capture.accept(Packet(Wire.AUDIO,start+ms*1_000_000,pcm))}
        capture.close();source=capture.dir
    }
    @After fun cleanup(){root.deleteRecursively();ModelGateway.apiKey=""}
    private fun evaluate(input:LongInput,period:Long,clip:Long=if(input==LongInput.IMAGE)0 else 6000):File {
        val plan=LongPlan(VideoReplay.sourceDurationMs(source)+1,period,input,clipMs=clip)
        val group=VideoReplay.createGroup(source,plan,"same source goal");val m=JSONObject(File(source,"session.json").readText());val count=AtomicInteger()
        val run=LongTaskRun(app,group,m.getLong("phone_start_elapsed_ns"),0,0,0,400,plan,"same source goal",QwenInputs.BASE,QwenInputs.MODEL,{},analyzer={folder,prompt->
            GptAnalysis.analyzeWith(folder,QwenInputs.BASE,QwenInputs.MODEL,GptAnalysis.TRANSCRIBE,false,object:AnalysisTransport{
                override fun post(path:String,contentType:String,body:ByteArray):JSONObject{
                    val request=JSONObject(body.toString(Charsets.UTF_8));assertTrue(request.toString().contains("same source goal"));count.incrementAndGet()
                    return JSONObject().put("id",group.name+"-"+count.get()).put("usage",JSONObject().put("total_tokens",10))
                        .put("choices",JSONArray().put(JSONObject().put("finish_reason","stop").put("message",JSONObject().put("content","offline fixture answer"))))
                }
            },qwen=true,prompt=prompt)
        },owner=source)
        try{VideoReplay.process(source,group,run,plan,{})}finally{val done=CountDownLatch(1);run.finish{done.countDown()};assertTrue(done.await(40,TimeUnit.SECONDS))}
        return group
    }
    @Test fun sameSourceDifferentConditionsProduceIndependentReports(){
        val sourceHash=PcSync.hash(VideoReplay.source(source));val originalMeta=File(source,"session.json").readText()
        val images=evaluate(LongInput.IMAGE,6000);val video=evaluate(LongInput.VIDEO,12000)
        assertNotEquals(images,video);assertEquals(sourceHash,PcSync.hash(VideoReplay.source(source)));assertEquals(originalMeta,File(source,"session.json").readText())
        val a=JSONObject(File(images,"replay.json").readText());val b=JSONObject(File(video,"replay.json").readText());assertEquals(a.getString("source_sha256"),b.getString("source_sha256"));assertNotEquals(a.getString("input"),b.getString("input"))
        val report=ExperimentReport.load(source);assertEquals(2,report.getJSONArray("evaluations").length());assertEquals(6,report.getInt("answered_runs"));assertEquals(60,report.getInt("known_total_tokens"));assertEquals(0,report.getJSONArray("warnings").length())
        val first=report.getJSONArray("runs").getJSONObject(0);ExperimentReport.saveEvaluation(source,first.getString("id"),JSONObject().put("notes","fixture evaluation"));assertTrue(ExperimentReport.evaluationFile(source,first.getString("id")).isFile)
        val zip=ByteArrayOutputStream();ExperimentReport.export(source,zip);assertTrue(zip.size()>0)
    }
    @Test fun audioModeUsesSourceRecordingAudioAndKeepsWindowBounded(){
        val group=evaluate(LongInput.AUDIO_VIDEO,18000)
        val timeline=JSONObject(File(group,"long-task.json").readText());assertEquals(1,timeline.getInt("answered_count"))
        val segment=timeline.getJSONArray("segments").getJSONObject(0);val folder=File(group,segment.getString("folder"));assertTrue(AudioVideo.inspect(File(folder,"video.mp4")).any{it.startsWith("audio/")})
        val response=JSONObject(File(folder,"model-response.json").readText());assertTrue(response.getJSONObject("input_method").getBoolean("native_joint_audio_visual_input"));assertTrue(File(folder,"video.mp4").length()<10*1024*1024)
    }
    @Test fun renameKeepsDirectoryMediaAndExistingAnswers(){
        val group=evaluate(LongInput.IMAGE,12000);val hash=PcSync.hash(VideoReplay.source(source));val oldAnswers=File(group,"long-task.json").readText()
        RecordNames.rename(root,source,"new display name")
        assertEquals("new display name",JSONObject(File(source,"session.json").readText()).getString("title"));assertEquals(hash,PcSync.hash(VideoReplay.source(source)));assertEquals(oldAnswers,File(group,"long-task.json").readText())
        assertEquals(1,JSONObject(File(source,"session.json").readText()).getJSONArray("name_changes").length())
        try{RecordNames.rename(root,source," ");fail("Empty name accepted")}catch(expected:IllegalArgumentException){}
    }
    @Test fun silentAudioWindowIsLabeledWithoutInventingSound(){
        RandomAccessFile(File(source,"audio.wav"),"rw").use{f->f.seek(44);val zeros=ByteArray(8192);var remaining=f.length()-44;while(remaining>0){val n=minOf(remaining,zeros.size.toLong()).toInt();f.write(zeros,0,n);remaining-=n}}
        val group=evaluate(LongInput.AUDIO_VIDEO,18000)
        val segment=JSONObject(File(group,"long-task.json").readText()).getJSONArray("segments").getJSONObject(0)
        val response=JSONObject(File(group,segment.getString("folder")+"/model-response.json").readText())
        assertTrue(response.getJSONObject("input_method").getBoolean("audio_silent"));assertEquals("received",segment.getString("state"))
    }
    @Test fun resumeReconstructsOnlyWindowsNotYetSampledAfterInterruption(){
        val group=evaluate(LongInput.IMAGE,6000)
        val file=File(group,"long-task.json");val state=JSONObject(file.readText());val entries=state.getJSONArray("segments")
        val original=File(group,entries.getJSONObject(0).getString("folder")+"/model-response.json").readBytes()
        val keep=JSONArray().put(entries.getJSONObject(0))
        for(i in 1 until entries.length())File(group,entries.getJSONObject(i).getString("folder")).deleteRecursively()
        state.put("state","interrupted").put("segments",keep);file.writeText(state.toString())
        val plan=LongTaskResume.plan(state);val meta=JSONObject(File(source,"session.json").readText());var count=0
        val run=LongTaskRun(app,group,meta.getLong("phone_start_elapsed_ns"),0,0,0,400,plan,"same source goal",QwenInputs.BASE,QwenInputs.MODEL,{},analyzer={_,_->count++;"offline resumed"},owner=source,resume=true)
        try{VideoReplay.process(source,group,run,plan,{},resuming=true)}finally{val done=CountDownLatch(1);run.finish{done.countDown()};assertTrue(done.await(30,TimeUnit.SECONDS))}
        assertEquals(entries.length()-1,count)
        assertArrayEquals(original,File(group,keep.getJSONObject(0).getString("folder")+"/model-response.json").readBytes())
        val resumed=JSONObject(file.readText());assertEquals(entries.length(),resumed.getInt("answered_count"));assertEquals("completed",resumed.getString("state"))
        assertEquals(1,File(source,"evaluations").listFiles()!!.size)
    }
    @Test fun customReplayTimingIsSavedAndMatchesActualVideoAndAudio(){
        val group=evaluate(LongInput.AUDIO_VIDEO,5000,3000)
        val condition=JSONObject(File(group,"replay.json").readText());assertEquals(3000,condition.getLong("clip_ms"));assertEquals(5000,condition.getLong("period_ms"))
        val timeline=JSONObject(File(group,"long-task.json").readText());assertEquals(4,timeline.getInt("answered_count"))
        val first=timeline.getJSONArray("segments").getJSONObject(0);assertEquals(3000,first.getLong("end_ms"))
        val folder=File(group,first.getString("folder"));val meta=JSONObject(File(folder,"session.json").readText());assertEquals(3000,meta.getLong("target_duration_ms"))
        assertEquals(30,meta.getInt("video_frames"));assertTrue(AudioVideo.inspect(File(folder,"video.mp4")).any{it.startsWith("audio/")})
        assertEquals(3000,LongTaskResume.plan(timeline).clipMs)
    }
}

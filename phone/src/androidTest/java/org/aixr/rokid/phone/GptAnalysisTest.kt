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

/** Offline protocol tests; fixture answers are never shipped as user results. */
@RunWith(AndroidJUnit4::class)
class GptAnalysisTest {
    private lateinit var root:File
    @Before fun setup(){root=File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,"gpt-test-${System.nanoTime()}").apply{mkdirs()};ModelGateway.apiKey="test-only-key-not-a-real-credential"}
    @After fun cleanup(){root.deleteRecursively();ModelGateway.apiKey=""}
    private fun record(mode:ExperimentMode):File {
        val s=CaptureSession(root,"task-label-must-not-be-sent",false,0,0,experimentMode=mode)
        val origin=JSONObject(File(s.dir,"session.json").readText()).getLong("phone_start_elapsed_ns")+1_000_000
        val b=Bitmap.createBitmap(64,48,Bitmap.Config.ARGB_8888);val bytes=ByteArrayOutputStream();b.compress(Bitmap.CompressFormat.JPEG,65,bytes);b.recycle()
        val pcm=ByteArray(3200);for(i in 0 until 1600){val value=(kotlin.math.sin(i*2*Math.PI*440/16000)*4000).toInt();pcm[2*i]=value.toByte();pcm[2*i+1]=(value shr 8).toByte()}
        val times=if(mode==ExperimentMode.IMAGES)listOf(0L,6000) else (0L..5500L step 500L).toList()
        for(ms in times){s.accept(Packet(Wire.VIDEO,origin+ms*1_000_000,bytes.toByteArray()));if(mode.audio)s.accept(Packet(Wire.AUDIO,origin+ms*1_000_000,pcm))}
        s.event("manual-event-must-not-be-sent");s.close();return s.dir
    }
    private fun reply()=JSONObject("""{"status":"completed","id":"fixture-response","model":"fixture-model","output":[{"type":"message","content":[{"type":"output_text","text":"[TEST FIXTURE]"}]}],"usage":{"input_tokens":1,"output_tokens":1}}""")
    private fun run(dir:File,transport:AnalysisTransport,responses:Boolean=true)=GptAnalysis.analyzeWith(dir,"https://example.com/v1","vision-test","asr-test",responses,transport)
    @Test fun imageRequestUsesResponsesAndExcludesTaskLabelsEventsAndAudio(){
        val dir=record(ExperimentMode.IMAGES);var requests=0
        val answer=run(dir,object:AnalysisTransport{override fun post(path:String,contentType:String,body:ByteArray):JSONObject {
            requests++;assertEquals("/responses",path);val text=body.toString(Charsets.UTF_8);val json=JSONObject(text)
            assertFalse(json.getBoolean("store"));assertEquals("vision-test",json.getString("model"))
            assertFalse(text.contains("task-label-must-not-be-sent"));assertFalse(text.contains("manual-event-must-not-be-sent"));assertFalse(text.contains("input_audio"))
            val content=json.getJSONArray("input").getJSONObject(0).getJSONArray("content")
            assertEquals(2,(0 until content.length()).count{content.getJSONObject(it).optString("type")=="input_image"})
            return reply()
        }})
        assertEquals("[TEST FIXTURE]",answer);assertEquals(1,requests)
        val saved=JSONObject(File(dir,"model-response.json").readText());assertEquals("interval_images",saved.getJSONObject("input_method").getString("visual_method"))
        assertFalse(File(dir,"analysis-runs").walkTopDown().filter{it.isFile&&it.extension=="json"}.any{it.readText().contains(ModelGateway.apiKey)})
    }
    @Test fun videoIsSampledInOrderWithoutSendingMp4OrSound(){
        val dir=record(ExperimentMode.VIDEO)
        run(dir,object:AnalysisTransport{override fun post(path:String,contentType:String,body:ByteArray):JSONObject{assertEquals("/responses",path);assertFalse(body.toString(Charsets.UTF_8).contains("video/mp4"));return reply()}})
        val desc=JSONObject(File(dir,"model-response.json").readText()).getJSONObject("input_method")
        assertFalse(desc.getBoolean("native_video_input"));assertEquals("none",desc.getString("audio_method"))
        val frames=desc.getJSONArray("frames");assertTrue(frames.length() in 10..12)
        for(i in 1 until frames.length())assertEquals(500L,frames.getJSONObject(i).getLong("task_offset_ms")-frames.getJSONObject(i-1).getLong("task_offset_ms"))
        for(i in 0 until frames.length())assertTrue(AnalysisInputs.child(dir,frames.getJSONObject(i).getString("file")).isFile)
    }
    @Test fun audioIsUploadedThenTranscriptIsFusedWithFrames(){
        val dir=record(ExperimentMode.AUDIO_VIDEO);val paths=mutableListOf<String>()
        run(dir,object:AnalysisTransport{override fun post(path:String,contentType:String,body:ByteArray):JSONObject {
            paths.add(path)
            if(path=="/audio/transcriptions"){
                assertTrue(contentType.startsWith("multipart/form-data; boundary="));val content=body.toString(Charsets.ISO_8859_1)
                assertTrue(content.contains("asr-test"));assertTrue(content.contains("RIFF"));assertTrue(content.contains("filename=\"audio.wav\""));return JSONObject().put("text","fixture speech")
            }
            assertTrue(body.toString(Charsets.UTF_8).contains("fixture speech"));return reply()
        }})
        assertEquals(listOf("/audio/transcriptions","/responses"),paths)
        val saved=JSONObject(File(dir,"model-response.json").readText());assertEquals("speech_transcription_then_text_fusion",saved.getJSONObject("input_method").getString("audio_method"))
        assertTrue(File(dir,saved.getString("run_directory")+"/transcription.json").isFile)
    }
    @Test fun failedTranscriptionNeverFallsBackToSilentAnalysisOrOverwritesOldAnswer(){
        val dir=record(ExperimentMode.AUDIO_VIDEO);File(dir,"model-response.json").writeText("old-result")
        var calls=0
        try{run(dir,object:AnalysisTransport{override fun post(path:String,contentType:String,body:ByteArray):JSONObject{calls++;assertEquals("/audio/transcriptions",path);throw IOException("fixture timeout")}});fail("Failure accepted")}catch(expected:IllegalStateException){}
        assertEquals(1,calls);assertEquals("old-result",File(dir,"model-response.json").readText());assertFalse(GptAnalysis.isBusy(dir))
        val attempt=File(dir,"analysis-runs").listFiles()!!.single().resolve("attempt.json");assertEquals("failed",JSONObject(attempt.readText()).getString("state"))
    }
    @Test fun partialResponsesAndRefusalsAreNotSuccessfulAnswers(){
        for(json in listOf(reply().put("status","incomplete"),reply().put("output",JSONArray("""[{"type":"message","content":[{"type":"refusal","refusal":"fixture"}]}]""")))){
            try{GptAnalysis.responseText(json,true);fail("Incomplete output accepted")}catch(expected:IllegalStateException){}
        }
    }
    @Test fun missingKeyDoesNotCallAnyService(){
        val dir=record(ExperimentMode.IMAGES);ModelGateway.apiKey=""
        try{run(dir,object:AnalysisTransport{override fun post(path:String,contentType:String,body:ByteArray):JSONObject{fail("Request sent without key");return reply()}});fail("Missing key accepted")}catch(expected:IllegalStateException){}
        assertFalse(File(dir,"model-response.json").exists());assertFalse(File(dir,"analysis-runs").exists())
    }
    @Test fun compatibilityModeKeepsChatCompletionsFormat(){
        val dir=record(ExperimentMode.IMAGES)
        run(dir,object:AnalysisTransport{override fun post(path:String,contentType:String,body:ByteArray):JSONObject{
            assertEquals("/chat/completions",path);assertTrue(JSONObject(body.toString(Charsets.UTF_8)).has("messages"))
            return JSONObject("""{"choices":[{"finish_reason":"stop","message":{"content":"[TEST FIXTURE]"}}]}""")
        }},false)
    }
}

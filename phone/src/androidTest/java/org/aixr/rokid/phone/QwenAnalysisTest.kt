package org.aixr.rokid.phone

import android.graphics.Bitmap
import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.aixr.rokid.common.*
import org.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.*

@RunWith(AndroidJUnit4::class)
class QwenAnalysisTest {
    private lateinit var root:File
    @Before fun setup(){root=File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,"qwen-test-${System.nanoTime()}").apply{mkdirs()};ModelGateway.apiKey="test-fixture-only-not-a-real-key"}
    @After fun cleanup(){root.deleteRecursively();ModelGateway.apiKey=""}
    private fun record(mode:ExperimentMode):File{
        val s=CaptureSession(root,"task-label-not-for-model",false,0,0,experimentMode=mode)
        val t=JSONObject(File(s.dir,"session.json").readText()).getLong("phone_start_elapsed_ns")+1_000_000
        val b=Bitmap.createBitmap(64,48,Bitmap.Config.ARGB_8888);val jpg=ByteArrayOutputStream();b.compress(Bitmap.CompressFormat.JPEG,65,jpg);b.recycle()
        val pcm=ByteArray(3200);for(i in 0 until 1600){val v=(kotlin.math.sin(i*2*Math.PI*440/16000)*5000).toInt();pcm[2*i]=v.toByte();pcm[2*i+1]=(v shr 8).toByte()}
        val times=if(mode==ExperimentMode.IMAGES)listOf(0L,6000)else (0L..5500L step 500L).toList()
        for(ms in times){s.accept(Packet(Wire.VIDEO,t+ms*1_000_000,jpg.toByteArray()));if(mode.audio)s.accept(Packet(Wire.AUDIO,t+ms*1_000_000,pcm))}
        s.event("manual-label-not-for-model");s.close();return s.dir
    }
    private fun run(dir:File,fn:(JSONObject)->Unit):String=GptAnalysis.analyzeWith(dir,QwenInputs.BASE,QwenInputs.MODEL,"unused-asr",true,object:AnalysisTransport{
        override fun post(path:String,contentType:String,body:ByteArray):JSONObject {
            assertEquals("/chat/completions",path);assertEquals("application/json",contentType)
            val text=body.toString(Charsets.UTF_8);assertFalse(text.contains("task-label-not-for-model"));assertFalse(text.contains("manual-label-not-for-model"))
            val json=JSONObject(text);assertEquals(QwenInputs.MODEL,json.getString("model"));assertEquals("none",json.getString("reasoning_effort"));assertFalse(json.getBoolean("stream"));assertEquals("text",json.getJSONArray("modalities").getString(0));assertFalse(json.has("input"))
            fn(json);return JSONObject("""{"model":"fixture-model","choices":[{"finish_reason":"stop","message":{"content":"[TEST FIXTURE]"}}],"usage":{"total_tokens":1}}""")
        }
    },qwen=true)
    @Test fun imagesUseImageUrlsInChronologicalOrder(){
        val dir=record(ExperimentMode.IMAGES);var calls=0
        run(dir){json->calls++;val content=json.getJSONArray("messages").getJSONObject(0).getJSONArray("content");assertEquals(2,(0 until content.length()).count{content.getJSONObject(it).optString("type")=="image_url"});assertTrue(content.getJSONObject(3).getString("text").contains("6001"))}
        assertEquals(1,calls);val m=JSONObject(File(dir,"model-response.json").readText()).getJSONObject("input_method");assertEquals("none",m.getString("audio_method"));assertFalse(m.getBoolean("native_video_input"))
    }
    @Test fun silentVideoIsUploadedAsActualMp4WithoutAudio(){
        val dir=record(ExperimentMode.VIDEO);val expected=File(dir,"video-silent.mp4").readBytes()
        run(dir){json->val content=json.getJSONArray("messages").getJSONObject(0).getJSONArray("content");val uri=content.getJSONObject(1).getJSONObject("video_url").getString("url");assertArrayEquals(expected,Base64.decode(uri.substringAfter(','),Base64.DEFAULT))}
        assertFalse(AudioVideo.inspect(File(dir,"video-silent.mp4")).any{it.startsWith("audio/")})
        val desc=JSONObject(File(dir,"model-response.json").readText()).getJSONObject("input_method");assertTrue(desc.getBoolean("native_video_input"));assertFalse(desc.getBoolean("native_joint_audio_visual_input"))
        assertFalse(File(dir,"analysis-runs").walkTopDown().any{it.name=="transcription.json"||it.name=="frames"})
    }
    @Test fun audiovisualExperimentMakesOneRequestWithEmbeddedSound(){
        val dir=record(ExperimentMode.AUDIO_VIDEO);val expected=File(dir,"video.mp4").readBytes();var calls=0
        assertTrue(AudioVideo.inspect(File(dir,"video.mp4")).any{it.startsWith("audio/")})
        run(dir){json->calls++;val content=json.getJSONArray("messages").getJSONObject(0).getJSONArray("content");assertArrayEquals(expected,Base64.decode(content.getJSONObject(1).getJSONObject("video_url").getString("url").substringAfter(','),Base64.DEFAULT))}
        assertEquals(1,calls);val saved=JSONObject(File(dir,"model-response.json").readText());assertEquals("embedded_audio_in_mp4",saved.getJSONObject("input_method").getString("audio_method"));assertTrue(saved.getJSONObject("input_method").getBoolean("native_joint_audio_visual_input"))
        assertFalse(File(dir,"analysis-runs").walkTopDown().filter{it.isFile&&it.extension=="json"}.any{it.readText().contains(ModelGateway.apiKey)})
    }
    @Test fun missingAudioVideoDoesNotFallBackToSilentFile(){
        val dir=record(ExperimentMode.AUDIO_VIDEO);assertTrue(File(dir,"video.mp4").delete())
        try{run(dir){fail("Incomplete sound experiment sent")};fail("Missing video accepted")}catch(expected:IllegalStateException){}
        assertFalse(File(dir,"model-response.json").exists());assertFalse(GptAnalysis.isBusy(dir))
    }
    @Test fun oversizedEncodedVideoIsRejectedBeforeNetwork(){
        val dir=record(ExperimentMode.VIDEO);RandomAccessFile(File(dir,"video-silent.mp4"),"rw").use{it.setLength(8*1024*1024)}
        assertTrue(QwenInputs.encodedSize(8*1024*1024)>=10*1024*1024)
        try{run(dir){fail("Oversized video uploaded")};fail("Oversized video accepted")}catch(expected:IllegalStateException){}
        assertFalse(File(dir,"model-response.json").exists())
    }
}

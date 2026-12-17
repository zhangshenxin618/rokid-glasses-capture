package org.aixr.rokid.phone

import android.content.Context
import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.aixr.rokid.common.*
import org.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.*

@RunWith(AndroidJUnit4::class)
class ComparisonTest {
    private lateinit var root:File
    private val app get()=InstrumentationRegistry.getInstrumentation().targetContext
    @Before fun setup(){root=File(app.cacheDir,"comparison-test-${System.nanoTime()}").apply{mkdirs()};ModelGateway.apiKey="offline-fixture-key"}
    @After fun cleanup(){root.deleteRecursively();ModelGateway.apiKey="";app.getSharedPreferences("model_service",Context.MODE_PRIVATE).edit().clear().commit()}
    private fun record():File {
        val s=CaptureSession(root,"same-source",false,0,0,experimentMode=ExperimentMode.COMPARE)
        val start=JSONObject(File(s.dir,"session.json").readText()).getLong("phone_start_elapsed_ns")+1_000_000
        val b=Bitmap.createBitmap(64,48,Bitmap.Config.ARGB_8888);val jpg=ByteArrayOutputStream();b.compress(Bitmap.CompressFormat.JPEG,65,jpg);b.recycle()
        val pcm=ByteArray(3200);for(i in 0 until 1600){val v=(kotlin.math.sin(i*2*Math.PI*440/16000)*4000).toInt();pcm[2*i]=v.toByte();pcm[2*i+1]=(v shr 8).toByte()}
        for(ms in 0L..5500L step 500L){s.accept(Packet(Wire.VIDEO,start+ms*1_000_000,jpg.toByteArray()));s.accept(Packet(Wire.AUDIO,start+ms*1_000_000,pcm))};s.close();return s.dir
    }
    private fun configure(){app.getSharedPreferences("model_service",Context.MODE_PRIVATE).edit().putString("provider","qwen").putString("base_url",QwenInputs.BASE).putString("model",QwenInputs.MODEL).commit()}
    private fun fakeAnswer(dir:File,v:InputVariant):String{File(dir,"model-response.json").writeText(JSONObject().put("answer","[TEST FIXTURE]").put("run_directory",v.name).put("usage",JSONObject().put("total_tokens",10)).toString());return "[TEST FIXTURE]"}
    @Test fun oneCaptureProvidesSingleImageDenseFramesAndBothVideoModes(){
        val dir=record();assertTrue(MaterialVariants.available(dir).containsAll(MaterialVariants.comparison))
        val single=QwenInputs.prepare(dir,InputVariant.IMAGE);val dense=QwenInputs.prepare(dir,InputVariant.FRAMES)
        assertEquals(1,single.description.getJSONArray("source_files").length());assertEquals(6,dense.description.getJSONArray("source_files").length())
        for(v in MaterialVariants.comparison){val input=QwenInputs.prepare(dir,v);assertEquals(dir.name,input.description.getString("source_record"));assertEquals("COMPARE",input.description.getString("source_mode"));assertEquals(v.name,input.description.getString("variant"))}
        assertFalse(AudioVideo.inspect(File(dir,"video-silent.mp4")).any{it.startsWith("audio/")});assertTrue(AudioVideo.inspect(File(dir,"video.mp4")).any{it.startsWith("audio/")})
        val manifest=JSONObject(File(dir,"derived/image-6s/images.json").readText());assertEquals("video-silent.mp4",manifest.getString("source_file"));assertEquals(0,manifest.getJSONArray("inputs").getJSONObject(0).getLong("requested_video_time_ms"))
    }
    @Test fun comparisonBatchUsesSameRecordAndStopsAfterFailure(){
        val dir=record();val seen=mutableListOf<InputVariant>()
        try{AnalysisBatch.run(dir,MaterialVariants.comparison){v->seen.add(v);if(v==InputVariant.VIDEO)error("fixture failure");fakeAnswer(dir,v)};fail("Batch failure swallowed")}catch(expected:IllegalStateException){}
        assertEquals(listOf(InputVariant.IMAGE,InputVariant.VIDEO),seen);assertFalse(AnalysisBatch.isBusy(dir))
        val state=JSONObject(File(dir,"analysis-batch-latest.json").readText());assertEquals("failed",state.getString("state"));assertEquals(1,state.getJSONArray("results").length())
    }
    @Test fun tokenSummaryDoesNotDoubleCountRootCopy(){
        val dir=record();val response=JSONObject().put("usage",JSONObject().put("prompt_tokens",1924).put("completion_tokens",457).put("total_tokens",2381))
        val run=File(dir,"analysis-runs/run-fixture").apply{mkdirs()};File(run,"model-response.json").writeText(response.toString());File(dir,"model-response.json").writeText(response.toString())
        val text=TokenUsage.summary(dir);assertTrue(text.contains("2381"));assertFalse(text.contains("4762"));assertTrue(TokenUsage.text(response.getJSONObject("usage")).contains("1924"));assertFalse(TokenUsage.text(null).contains("合计 0"))
    }
    @Test fun autoAnalysisSkipsEarlyStopWithoutMakingRequests(){
        val dir=record();configure();val state=AutomaticAnalysis.execute(app,dir,true,{},analyzer={fail("Early capture uploaded");""})
        assertTrue(state.contains("未执行"));assertEquals("skipped",JSONObject(File(dir,"auto-analysis.json").readText()).getString("state"))
    }
    @Test fun autoAnalysisSkipsMissingKey(){
        val dir=record();configure();val f=File(dir,"session.json");f.writeText(JSONObject(f.readText()).put("ended_before_target",false).toString());ModelGateway.apiKey=""
        AutomaticAnalysis.execute(app,dir,true,{},analyzer={fail("Missing key uploaded");""})
        assertEquals("skipped",JSONObject(File(dir,"auto-analysis.json").readText()).getString("state"))
    }
    @Test fun completedAutoComparisonExecutesExactlyThreeSelectedInputs(){
        val dir=record();configure();val f=File(dir,"session.json");f.writeText(JSONObject(f.readText()).put("ended_before_target",false).toString())
        val seen=mutableListOf<InputVariant>();AutomaticAnalysis.execute(app,dir,true,{},analyzer={v->seen.add(v);fakeAnswer(dir,v)})
        assertEquals(MaterialVariants.comparison,seen);assertEquals("received",JSONObject(File(dir,"auto-analysis.json").readText()).getString("state"))
        assertEquals(3,JSONObject(File(dir,"analysis-batch-latest.json").readText()).getJSONArray("results").length())
    }
}

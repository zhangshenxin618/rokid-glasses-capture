package org.aixr.rokid.phone

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.*
import java.util.zip.*

@RunWith(AndroidJUnit4::class)
class ExperimentReportTest {
    private lateinit var dir:File
    @Before fun setup(){dir=File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,"report-${System.nanoTime()}").apply{mkdirs()};File(dir,"session.json").writeText("{\"title\":\"offline fixture\"}")}
    @After fun cleanup(){dir.deleteRecursively()}
    private fun run(name:String,answer:Boolean=true):File {
        val folder=File(dir,"analysis-runs/$name").apply{mkdirs()}
        File(folder,"attempt.json").writeText(JSONObject().put("state",if(answer)"received" else "failed").put("error","fixture failure").toString())
        if(answer)File(folder,"model-response.json").writeText(JSONObject().put("response_id",name).put("received_at_ms",42).put("answer","<script>fixture</script>").put("usage",JSONObject().put("total_tokens",123)).toString())
        return folder
    }
    @Test fun rootCopyIsNotCountedAndFailureRemainsSeparate(){
        val folder=run("run-one");File(folder,"model-response.json").copyTo(File(dir,"model-response.json"));run("run-failed",false)
        val report=ExperimentReport.load(dir);assertEquals(2,report.getJSONArray("runs").length());assertEquals(1,report.getInt("answered_runs"));assertEquals(123,report.getInt("known_total_tokens"))
        assertTrue(report.getJSONArray("runs").getJSONObject(0).getJSONObject("response").length()==0)
    }
    @Test fun orphanRootAndUnknownUsageArePreserved(){
        run("run-one");File(dir,"model-response.json").writeText("{\"answer\":\"older response\",\"response_id\":\"old\"}")
        val r=ExperimentReport.load(dir);assertEquals(2,r.getJSONArray("runs").length());assertEquals(1,r.getInt("usage_unknown_runs"))
    }
    @Test fun assessmentsAreBoundToIndividualAnswersAndPreserveLegacy(){
        val first=run("run-one");run("run-two");val original=File(first,"model-response.json").readText()
        File(dir,"evaluation.json").writeText("{\"notes\":\"legacy\"}")
        ExperimentReport.saveTruth(dir,JSONObject().put("steps","pick up cup"))
        ExperimentReport.saveEvaluation(dir,"analysis-runs/run-one",JSONObject().put("task_accuracy","partial"))
        val r=ExperimentReport.load(dir);assertEquals("partial",r.getJSONArray("runs").getJSONObject(0).getJSONObject("evaluation").getString("task_accuracy"))
        assertEquals(0,r.getJSONArray("runs").getJSONObject(1).getJSONObject("evaluation").length());assertEquals(original,File(first,"model-response.json").readText());assertEquals("legacy",r.getJSONObject("legacy_record_evaluation").getString("notes"))
        try{ExperimentReport.evaluationFile(dir,"../../outside");fail("Traversal accepted")}catch(expected:IllegalArgumentException){}
    }
    @Test fun exportEscapesContentAndIncludesEvidenceAndHashes(){
        run("run-one");File(dir,"video.mp4").writeBytes(byteArrayOf(1,2,3));File(dir,"stream.bin").writeText("excluded packet data");File(dir,"unfinished.tmp").writeText("not ready")
        val bytes=ByteArrayOutputStream();ExperimentReport.export(dir,bytes)
        val entries=mutableMapOf<String,ByteArray>();ZipInputStream(ByteArrayInputStream(bytes.toByteArray())).use{z->while(true){val e=z.nextEntry?:break;entries[e.name]=z.readBytes()}}
        assertArrayEquals(byteArrayOf(1,2,3),entries["video.mp4"]);assertFalse(entries.containsKey("stream.bin"));assertFalse(entries.containsKey("unfinished.tmp"))
        val html=String(entries.getValue("report/report.html"));assertFalse(html.contains("<script>"));assertTrue(html.contains("&lt;script&gt;"));assertTrue(html.contains("待人工评价"))
        val report=JSONObject(String(entries.getValue("report/report.json")));assertTrue(report.getJSONArray("export_manifest").toString().contains("039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81"))
        assertTrue(ExperimentReport.csvCell("=1+1").startsWith("\"'="))
    }
    @Test fun corruptAndMissingEvidenceAreVisible(){
        val folder=run("run-one");File(folder,"analysis-input.json").writeText("{\"source_files\":[{\"file\":\"missing.mp4\"}]}")
        File(dir,"ground-truth.json").writeText("broken json")
        val r=ExperimentReport.load(dir);assertTrue(r.getJSONArray("warnings").length()>=2);assertEquals(0,r.getJSONObject("ground_truth").length())
    }
}

package org.aixr.rokid.phone

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File

/** Requires the offline fixture receiver on host port 8767; emulator only. */
@RunWith(AndroidJUnit4::class)
class PcSyncTest {
    private val app get()=InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var dir:File
    private val code="http://10.0.2.2:8767|offline-test-pairing-token-0000000000000000"
    @Before fun setup(){
        PcSync.prefs(app).edit().clear().commit()
        dir=File(app.filesDir,"captures/capture-sync-test-${System.nanoTime()}").apply{mkdirs()}
        File(dir,"session.json").writeText("{\"title\":\"OFFLINE SYNC TEST\",\"state\":\"completed\"}")
        File(dir,"video.mp4").writeBytes(byteArrayOf(1,2,3));File(dir,"stream.bin").writeText("excluded fixture")
    }
    @After fun cleanup(){PcSync.prefs(app).edit().clear().commit();PcSync.schedule(app);dir.deleteRecursively()}
    private fun waitState(expected:String):JSONObject {
        val deadline=System.currentTimeMillis()+25000
        while(System.currentTimeMillis()<deadline){val state=runCatching{JSONObject(File(dir,"pc-sync.json").readText())}.getOrDefault(JSONObject());if(state.optString("state")==expected)return state;Thread.sleep(100)}
        error("Sync did not reach $expected: "+runCatching{File(dir,"pc-sync.json").readText()}.getOrDefault("no state"))
    }
    @Test fun rejectsPublicAddressesAndCredentials(){
        for(url in listOf("http://8.8.8.8:8766","http://example.com","http://user:pass@192.168.1.2","https://192.168.1.2","http://192.168.1.2/other")){
            try{PcSync.endpoint(url);fail("Unsafe endpoint accepted")}catch(expected:IllegalArgumentException){}
        }
        assertEquals("192.168.1.2",PcSync.endpoint("http://192.168.1.2:8766").host)
        assertEquals("100.79.85.89",PcSync.endpoint("http://100.79.85.89:8766").host)
        for(url in listOf("http://100.63.255.255:8766","http://100.128.0.1:8766")){
            try{PcSync.endpoint(url);fail("Outside shared range accepted")}catch(expected:IllegalArgumentException){}
        }
    }
    @Test fun disabledDoesNotUploadOrWriteStatus(){PcSync.queue(app,dir);Thread.sleep(200);assertFalse(File(dir,"pc-sync.json").exists())}
    @Test fun syncAndIncrementalUpdateUseRealReceiver(){
        PcSync.configure(app,code,true);assertTrue(PcSync.ping(app).contains("成功"));PcSync.queue(app,dir)
        val first=waitState("synced");assertEquals(4,first.getInt("files"));assertTrue(File(dir,"video.mp4").exists())
        File(dir,"ground-truth.json").writeText("{\"steps\":\"fixture action\"}");PcSync.queue(app,dir)
        val second=waitState("synced");assertEquals(5,second.getInt("files"));assertTrue(second.getInt("uploaded_files")<5)
    }
    @Test fun wrongPairingFailsThenRetryRecovers(){
        PcSync.configure(app,"http://10.0.2.2:8767|wrong-test-pairing-token-00000000000000000",true);PcSync.queue(app,dir)
        assertTrue(waitState("failed").getString("note").contains("配对"));assertTrue(File(dir,"video.mp4").isFile)
        PcSync.configure(app,code,true);PcSync.retry(app);waitState("synced")
    }
}

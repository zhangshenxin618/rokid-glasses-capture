package org.aixr.rokid.phone

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.aixr.rokid.common.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.*

@RunWith(AndroidJUnit4::class)
class ExperimentTest {
    private lateinit var root:File
    @Before fun setup(){root=File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,"experiment-test-${System.nanoTime()}").apply{mkdirs()}}
    @After fun cleanup(){root.deleteRecursively()}
    private fun jpeg():ByteArray {val b=Bitmap.createBitmap(64,48,Bitmap.Config.ARGB_8888);return try{ByteArrayOutputStream().also{b.compress(Bitmap.CompressFormat.JPEG,65,it)}.toByteArray()}finally{b.recycle()}}
    @Test fun intervalImagesHaveSixSecondSpacingNoAudioAndPreparedInput(){
        val s=CaptureSession(root,"interval",false,0,0,90,experimentMode=ExperimentMode.IMAGES)
        val start=JSONObject(File(s.dir,"session.json").readText()).getLong("phone_start_elapsed_ns")+1_000_000
        val image=jpeg()
        for(ms in listOf(0L,1000,5999,6000,6100,12000))s.accept(Packet(Wire.VIDEO,start+ms*1_000_000,image))
        s.accept(Packet(Wire.AUDIO,start,ByteArray(3200)));s.close()
        val m=JSONObject(File(s.dir,"session.json").readText())
        assertEquals(3,m.getJSONArray("sampled_images").length());assertEquals(6,m.getInt("received_video_frames"))
        assertEquals(0,m.getLong("audio_pcm_bytes"));assertFalse(File(s.dir,"audio.wav").exists());assertFalse(File(s.dir,"video-silent.mp4").exists())
        val first=android.graphics.BitmapFactory.decodeFile(File(s.dir,"image-0001.jpg").path);assertEquals(48,first.width);assertEquals(64,first.height);first.recycle()
        val input=JSONObject(File(s.dir,"model-input.json").readText());assertEquals("prepared_not_sent",input.getString("state"));assertEquals(3,input.getJSONArray("inputs").length());assertFalse(input.getBoolean("include_audio"))
        assertFalse(File(s.dir,"model-response.json").exists())
    }
    @Test fun sixSecondVideoRejectsOldAndOutOfWindowFramesAndAudio(){
        val s=CaptureSession(root,"silent",false,0,0,experimentMode=ExperimentMode.VIDEO)
        val start=JSONObject(File(s.dir,"session.json").readText()).getLong("phone_start_elapsed_ns")
        val image=jpeg()
        for(ms in listOf(-1L,0,100,5900,6000,6100))s.accept(Packet(Wire.VIDEO,start+ms*1_000_000,image))
        s.accept(Packet(Wire.AUDIO,start,ByteArray(3200)));s.close()
        val m=JSONObject(File(s.dir,"session.json").readText());assertEquals(m.toString(),"completed",m.getString("state"));assertEquals(3,m.getInt("video_frames"));assertTrue(m.getBoolean("ended_before_target"))
        assertFalse(AudioVideo.inspect(File(s.dir,m.getString("video_file"))).any{it.startsWith("audio/")})
        assertEquals("VIDEO",JSONObject(File(s.dir,"model-input.json").readText()).getString("mode"))
    }
    @Test fun missingStreamsDoNotProduceUsableModelInput(){
        val s=CaptureSession(root,"empty",false,0,0,experimentMode=ExperimentMode.AUDIO_VIDEO);s.close()
        val m=JSONObject(File(s.dir,"session.json").readText());assertEquals("completed_with_errors",m.getString("state"))
        assertEquals("missing_input",JSONObject(File(s.dir,"model-input.json").readText()).getString("state"))
    }
    @Test fun onlySecureBaseUrlsAreAccepted(){
        ModelGateway.validate("https://example.com/v1","vision")
        for(base in listOf("http://example.com/v1","https://user:pass@example.com/v1","https://example.com/v1?key=secret")){
            try{ModelGateway.validate(base,"vision");fail("Invalid base accepted")}catch(expected:IllegalArgumentException){}
        }
    }
}

package org.aixr.rokid.phone

import android.graphics.*
import android.media.MediaMetadataRetriever
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.aixr.rokid.common.*
import org.json.JSONObject
import java.io.*
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class RecordingTest {
    private lateinit var root:File
    @Before fun prepare(){root=File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,"recording-test-${System.nanoTime()}").apply{mkdirs()}}
    @After fun cleanup(){root.deleteRecursively()}
    @Test fun colorVideoAudioImuAndEventsAreSaved(){
        val now=SystemClock.elapsedRealtimeNanos();val s=CaptureSession(root,"测试任务",true,0,1000000,90,"glasses_unprocessed_4ch_ch2",400)
        val b=Bitmap.createBitmap(320,240,Bitmap.Config.ARGB_8888).apply{eraseColor(Color.rgb(210,40,20));Canvas(this).drawRect(0f,0f,40f,40f,Paint().apply{color=Color.GREEN})};val out=ByteArrayOutputStream();b.compress(Bitmap.CompressFormat.JPEG,80,out);b.recycle()
        val pcm=ByteArray(3200);for(i in 0 until 1600){val v=(kotlin.math.sin(i*2*Math.PI*440/16000)*4000).toInt();pcm[i*2]=v.toByte();pcm[i*2+1]=(v shr 8).toByte()}
        for(i in 0 until 12){val t=now+i*100_000_000L;s.accept(Packet(Wire.VIDEO,t,out.toByteArray()));s.accept(Packet(Wire.AUDIO,t,pcm));s.accept(Packet(Wire.IMU,t,"{\"type\":1,\"x\":1,\"y\":2,\"z\":9.8,\"accuracy\":3,\"unit\":\"m/s^2\"}".toByteArray()))}
        s.event("拿杯子",now+500_000_000);s.close()
        val m=JSONObject(File(s.dir,"session.json").readText());assertEquals(m.toString(),"completed",m.getString("state"));assertEquals(12,m.getInt("video_frames"));assertEquals(12,m.getInt("imu_samples"));assertEquals(38400L,m.getLong("audio_pcm_bytes"));assertEquals((now+500_000_000-m.getLong("phone_start_elapsed_ns"))/1_000_000,m.getJSONArray("events").getJSONObject(0).getLong("task_offset_ms"))
        assertEquals(400,m.getInt("audio_advance_ms"));assertEquals(4.0,m.getDouble("encoded_audio_gain"),0.001);assertEquals(1.0,m.getDouble("raw_audio_gain"),0.001)
        val rawPcm=File(s.dir,"audio.wav").readBytes();assertArrayEquals(pcm,rawPcm.copyOfRange(44,44+pcm.size))
        val mp4=File(s.dir,m.getString("video_file"));val formats=AudioVideo.inspect(mp4);assertTrue(formats.toString(),formats.any{it.startsWith("video/")});assertTrue(formats.toString(),formats.any{it.startsWith("audio/")})
        val retriever=MediaMetadataRetriever();try{retriever.setDataSource(mp4.path);val frame=retriever.getFrameAtTime(0)!!;assertEquals(240,frame.width);assertEquals(320,frame.height);val color=frame.getPixel(100,100);assertTrue(Color.red(color)>Color.green(color)+80);val corner=frame.getPixel(220,20);assertTrue("GPU encode must not vertically flip the rotated frame",Color.green(corner)>Color.red(corner)+80);frame.recycle()}finally{retriever.release()}
        var packets=0;DataInputStream(FileInputStream(File(s.dir,"stream.bin"))).use{d->while(d.available()>0){Wire.read(d);packets++}};assertEquals(36,packets)
    }
    @Test fun gainScalesBothSignsAndSaturates(){
        val samples=intArrayOf(0,1000,-1000,20000,-20000);val bytes=ByteArray(10)
        for(i in samples.indices){bytes[i*2]=samples[i].toByte();bytes[i*2+1]=(samples[i] shr 8).toByte()}
        AudioVideo.applyGain(bytes,bytes.size,4.0)
        val actual=IntArray(5){i->((bytes[i*2].toInt() and 255) or (bytes[i*2+1].toInt() shl 8)).toShort().toInt()}
        assertArrayEquals(intArrayOf(0,4000,-4000,32767,-32768),actual)
    }
    @Test fun deletionProtectsActiveAndOutsideRecords(){
        val records=File(root,"records").apply{mkdirs()};val old=File(records,"capture-123").apply{mkdirs()};File(old,"video.mp4").writeText("fixture")
        val active=File(records,"capture-456").apply{mkdirs()};File(active,"session.json").writeText("active")
        val outside=File(root,"capture-789").apply{mkdirs()}
        try{CaptureRecords.delete(records,active,active);fail("Active record deleted")}catch(expected:IllegalArgumentException){}
        try{CaptureRecords.delete(records,outside,null);fail("Outside record deleted")}catch(expected:IllegalArgumentException){}
        assertTrue(CaptureRecords.delete(records,old,active));assertFalse(old.exists());assertTrue(active.exists());assertTrue(outside.exists())
    }
    @Test fun absentStreamsAreNotFabricated(){val s=CaptureSession(root,"仅事件",false,0,0);s.event("测试");s.close();val m=JSONObject(File(s.dir,"session.json").readText());assertEquals(0,m.getInt("video_frames"));assertEquals(0,m.getInt("imu_samples"));assertFalse(File(s.dir,"audio.wav").exists());assertFalse(m.has("video_file"))}
    @Test fun rightAngleRotationsPreserveCorner(){val b=Bitmap.createBitmap(4,2,Bitmap.Config.ARGB_8888).apply{eraseColor(Color.BLACK);setPixel(0,0,Color.RED)};val r=FrameOrientation.rotate(b,90);assertEquals(2,r.width);assertEquals(4,r.height);assertEquals(Color.RED,r.getPixel(1,0));val back=FrameOrientation.rotate(r,270);assertEquals(Color.RED,back.getPixel(0,0));assertSame(b,FrameOrientation.rotate(b,0));b.recycle();r.recycle();back.recycle()}
    @Test fun allZeroAudioIsReportedAsInvalidSound(){val s=CaptureSession(root,"零音频",false,0,0);s.accept(Packet(Wire.AUDIO,SystemClock.elapsedRealtimeNanos(),ByteArray(3200)));s.close();val m=JSONObject(File(s.dir,"session.json").readText());assertEquals("completed_with_errors",m.getString("state"));assertEquals(0,m.getInt("audio_peak"));assertTrue(m.getJSONArray("errors").toString().contains("全部为零"))}
    @Test fun audioGapsHaveExplicitSilenceAndValidHeader(){val w=WavWriter(File(root,"gap.wav"));w.write(ByteArray(3200),1_000_000_000);w.write(ByteArray(3200),1_200_000_000);w.close();assertEquals(1600L,w.insertedSilence);assertEquals(44+9600, w.file.length());AudioVideo.encodeAudio(w.file,File(root,"gap.m4a"));assertTrue(AudioVideo.inspect(File(root,"gap.m4a")).contains("audio/mp4a-latm"))}
    @Test fun socketHandshakeAndFraming(){val ready=CountDownLatch(1);val got=CountDownLatch(1);var captured:Packet?=null
        val r=Receiver({}, {_,_->ready.countDown()}, {p->captured=p;got.countDown()}, {})
        try{r.start();Socket("127.0.0.1",r.port).use{s->val input=DataInputStream(s.getInputStream());val out=DataOutputStream(s.getOutputStream());out.writeUTF(r.token);out.flush();input.readLong();val t=SystemClock.elapsedRealtimeNanos();out.writeLong(t);out.writeLong(SystemClock.elapsedRealtimeNanos());out.flush();assertTrue(ready.await(5,TimeUnit.SECONDS));Wire.write(out,Packet(Wire.STATUS,t,"hello".toByteArray()));out.flush();assertTrue(got.await(5,TimeUnit.SECONDS));assertEquals("hello",captured!!.bytes.toString(Charsets.UTF_8))}}finally{r.close()}
    }
}

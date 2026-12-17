package org.aixr.rokid.phone

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.aixr.rokid.common.*
import org.json.JSONObject
import java.io.*
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class BackgroundCaptureTest {
    @Test fun receiverAndRecordingSurviveActivityDestruction()=runRecording(false)
    @Test fun sixSecondExperimentStopsInBackground()=runRecording(true)
    private fun runRecording(experiment:Boolean){
        val inst=InstrumentationRegistry.getInstrumentation();val app=inst.targetContext
        val activity=inst.startActivitySync(Intent(app,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        val engine=CaptureEngine.get(app);val running=AtomicBoolean(true);var peer:Thread?=null;var recorded:File?=null
        val b=Bitmap.createBitmap(320,240,Bitmap.Config.ARGB_8888).apply{eraseColor(Color.BLUE)};val bytes=ByteArrayOutputStream();b.compress(Bitmap.CompressFormat.JPEG,70,bytes);b.recycle()
        try{
            inst.runOnMainSync{engine.openReceiver(listOf("127.0.0.1")){cmd->peer=Thread{
                Socket("127.0.0.1",cmd.getInt("port")).use{s->val out=DataOutputStream(s.getOutputStream());val input=DataInputStream(s.getInputStream());out.writeUTF(cmd.getString("token"));out.flush();input.readLong();val t=SystemClock.elapsedRealtimeNanos();out.writeLong(t);out.writeLong(SystemClock.elapsedRealtimeNanos());out.flush()
                    Wire.write(out,Packet(Wire.STATUS,t,"{\"app_version\":\"0.4.0\",\"video_format\":{\"sensor_orientation\":0}}".toByteArray()));out.flush()
                    while(running.get()){val now=SystemClock.elapsedRealtimeNanos();Wire.write(out,Packet(Wire.VIDEO,now,bytes.toByteArray()));Wire.write(out,Packet(Wire.AUDIO,now,ByteArray(1280)));Wire.write(out,Packet(Wire.IMU,now,"{\"type\":1,\"x\":0,\"y\":0,\"z\":9.8,\"accuracy\":3,\"unit\":\"m/s^2\"}".toByteArray()));out.flush();Thread.sleep(40)}
                }
            }.also{it.start()}}}
            val readyDeadline=SystemClock.elapsedRealtime()+5000
            while((engine.videos<3||CaptureService.current==null)&&SystemClock.elapsedRealtime()<readyDeadline)Thread.sleep(30)
            assertTrue(engine.receiving.get());assertEquals("0.4.0",engine.glassesVersion)
            inst.runOnMainSync{engine.startRecording("自动测试·后台录制",false,0,0,if(experiment)ExperimentMode.VIDEO else ExperimentMode.NORMAL)};recorded=engine.session!!.dir
            val before=engine.videos;inst.runOnMainSync{activity.finish()};inst.waitForIdleSync();Thread.sleep(1600)
            assertTrue("Activity destruction must detach the UI",engine.observer==null)
            assertNotNull("Service must survive Activity destruction",CaptureService.current)
            assertNotNull("Recording must remain active: ${engine.report}",engine.session)
            assertTrue("Packets must continue in background",engine.videos>before+10)
            if(experiment){val end=SystemClock.elapsedRealtime()+6500;while(engine.session!=null&&SystemClock.elapsedRealtime()<end)Thread.sleep(30);assertNull("Six second experiment must auto stop",engine.session)}else engine.finishRecording();val deadline=SystemClock.elapsedRealtime()+7000
            while(engine.saving&&SystemClock.elapsedRealtime()<deadline)Thread.sleep(30)
            val meta=JSONObject(File(recorded,"session.json").readText());assertTrue(meta.getInt("video_frames")>10);if(experiment){assertEquals(0,meta.getLong("audio_pcm_bytes"));assertEquals("VIDEO",meta.getString("experiment_mode"));assertTrue(meta.getLong("duration_ms")>=6000);assertTrue(meta.getLong("saved_source_span_ms")<6000)}else assertTrue(meta.getLong("audio_pcm_bytes")>0);assertTrue(meta.getInt("imu_samples")>10)
            assertTrue(AudioVideo.inspect(File(recorded,meta.getString("video_file"))).any{it.startsWith("video/")})
        }finally{running.set(false);peer?.join(1500);engine.stopPreview();recorded?.deleteRecursively();inst.runOnMainSync{if(!activity.isFinishing)activity.finish()};inst.waitForIdleSync();val stopped=SystemClock.elapsedRealtime()+3000;while(CaptureService.current!=null&&SystemClock.elapsedRealtime()<stopped)Thread.sleep(30)}
    }
}

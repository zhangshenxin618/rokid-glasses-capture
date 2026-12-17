package org.aixr.rokid.glasses

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.*
import android.hardware.*
import android.hardware.camera2.*
import android.media.*
import android.os.*
import android.util.Size
import org.aixr.rokid.common.*
import org.json.*
import java.io.*
import java.net.*
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Runs exclusively on glasses: Android camera/audio/sensor APIs never execute on phone. */
class GlassCapture(private val context:Context,private val cmd:JSONObject,private val show:(String)->Unit):AutoCloseable,SensorEventListener {
    private val active=AtomicBoolean(true)
    private val queue=ArrayBlockingQueue<Packet>(96)
    private val latestVideo=AtomicReference<Packet?>(null)
    private val drops=AtomicLong();private val videoDrops=AtomicLong();private val audioDrops=AtomicLong();private val imuDrops=AtomicLong()
    private var socket:Socket?=null
    private var device:CameraDevice?=null;private var session:CameraCaptureSession?=null;private var reader:ImageReader?=null
    private var cameraThread:HandlerThread?=null
    private var recorder:AudioRecord?=null
    private val sensors=context.getSystemService(SensorManager::class.java)
    private val states=JSONObject().put("app_version","0.4.0").put("display_mode","black_no_overlay").put("device",Build.MODEL).put("source","glasses")
    private var lastImage=0L
    @Synchronized private fun status(key:String,value:Any){
        states.put(key,value);states.put("dropped_packets",drops.get());states.put("video_drops",videoDrops.get());states.put("audio_drops",audioDrops.get());states.put("imu_drops",imuDrops.get())
        val msg=states.toString();enqueue(Packet(Wire.STATUS,SystemClock.elapsedRealtimeNanos(),msg.toByteArray()));show(msg)
    }
    private fun enqueue(p:Packet){if(!active.get())return
        if(p.kind==Wire.VIDEO){if(latestVideo.getAndSet(p)!=null){drops.incrementAndGet();videoDrops.incrementAndGet()};return}
        if(!queue.offer(p)){drops.incrementAndGet();when(p.kind){Wire.AUDIO->audioDrops.incrementAndGet();Wire.IMU->imuDrops.incrementAndGet()}}}
    fun start(){Thread({
        try {
            val hosts=cmd.getJSONArray("hosts");var connected:Socket?=null;var last:Exception?=null
            for(i in 0 until hosts.length()){
                if(!active.get())return@Thread
                try {val s=Socket();socket=s;s.connect(InetSocketAddress(hosts.getString(i),cmd.getInt("port")),2500);connected=s;break}catch(e:Exception){last=e;runCatching{socket?.close()}}
            }
            val s=connected?:throw IOException("无法连接手机。检查双方 Wi-Fi / 手机热点，避免访客网络隔离。${last?.message}")
            s.tcpNoDelay=true;s.soTimeout=8000;s.sendBufferSize=65536
            val input=DataInputStream(s.getInputStream());val out=DataOutputStream(BufferedOutputStream(s.getOutputStream(),65536))
            out.writeUTF(cmd.getString("token"));out.flush()
            input.readLong();val g1=SystemClock.elapsedRealtimeNanos();out.writeLong(g1);out.writeLong(SystemClock.elapsedRealtimeNanos());out.flush()
            if(!active.get())return@Thread
            status("connection","已连接手机")
            startSensors();if(cmd.optString("audio_mode")=="official")status("audio","通过官方音频通道，请看手机音量指示") else startAudio();startCamera()
            var lastReport=SystemClock.elapsedRealtime()
            while(active.get()){
                queue.poll(5,TimeUnit.MILLISECONDS)?.let {Wire.write(out,it)}
                latestVideo.getAndSet(null)?.let{Wire.write(out,it)}
                out.flush()
                if(SystemClock.elapsedRealtime()-lastReport>1500){status("heartbeat",SystemClock.elapsedRealtime());lastReport=SystemClock.elapsedRealtime()}
            }
        }catch(e:Exception){if(active.get())show("采集连接结束：${e.message}")}
        finally{close()}
    },"rokid-sender").start()}
    private fun startSensors(){
        val list=JSONArray();sensors.getSensorList(Sensor.TYPE_ALL).forEach {list.put(JSONObject().put("name",it.name).put("type",it.type).put("vendor",it.vendor).put("min_delay_us",it.minDelay))}
        status("sensor_inventory",list)
        for((type,name) in listOf(Sensor.TYPE_ACCELEROMETER to "accelerometer",Sensor.TYPE_GYROSCOPE to "gyroscope")){
            val sensor=sensors.getDefaultSensor(type)
            if(sensor==null)status(name,"不可用：眼镜系统未开放此传感器")
            else status(name,if(sensors.registerListener(this,sensor,20_000))"已注册，等待数据" else "注册失败")
        }
    }
    override fun onSensorChanged(e:SensorEvent){
        if(!active.get())return
        val obj=JSONObject().put("type",e.sensor.type).put("name",e.sensor.name).put("accuracy",e.accuracy).put("x",e.values[0].toDouble()).put("y",e.values[1].toDouble()).put("z",e.values[2].toDouble()).put("unit",if(e.sensor.type==Sensor.TYPE_ACCELEROMETER)"m/s^2" else "rad/s")
        enqueue(Packet(Wire.IMU,e.timestamp,obj.toString().toByteArray()))
    }
    override fun onAccuracyChanged(s:Sensor?,a:Int){}
    private fun startAudio(){
        if(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){status("audio","不可用：眼镜录音权限未授予");return}
        try{
            val am=context.getSystemService(AudioManager::class.java)
            val built=am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull{it.type==AudioDeviceInfo.TYPE_BUILTIN_MIC}
                ?:error("眼镜未提供内置麦克风输入")
            // Request four indexed channels: mono MIC can expose only a suppressed DSP output.
            // Export a fixed channel, never silently substitute the phone microphone.
            val format=AudioFormat.Builder().setSampleRate(16000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelIndexMask(15).build()
            val a=AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.UNPROCESSED).setAudioFormat(format).setBufferSizeInBytes(64000).build()
            recorder=a;check(a.state==AudioRecord.STATE_INITIALIZED);check(a.setPreferredDevice(built));a.startRecording()
            check(a.channelCount==4&&a.sampleRate==16000){"眼镜未接受四通道16000Hz：${a.channelCount}ch / ${a.sampleRate}Hz"}
            status("audio_format",JSONObject().put("rate",16000).put("channels",1).put("input_channels",4).put("selected_channel_zero_based",2).put("source","UNPROCESSED").put("bits",16).put("device",built.productName.toString()))
            Thread({
                try{
                    val buf=ByteArray(5120);var readFrames=0L;var fallbackOrigin=0L;var warned=false;var zeros=0;var lastMeter=0L
                    while(active.get()){
                        val n=a.read(buf,0,buf.size);check(n>0&&n%8==0){"眼镜四通道音频读取失败：$n"}
                        val mono=ByteArray(n/4);val peaks=IntArray(4)
                        for(f in 0 until n/8){for(c in 0..3){val i=f*8+c*2;val v=((buf[i].toInt() and 255) or (buf[i+1].toInt() shl 8)).toShort().toInt();peaks[c]=maxOf(peaks[c],kotlin.math.abs(v))};mono[f*2]=buf[f*8+4];mono[f*2+1]=buf[f*8+5]}
                        if(peaks[2]==0)zeros++ else zeros=0
                        if(SystemClock.elapsedRealtime()-lastMeter>1000){status("audio_channel_peaks",JSONArray(peaks.toList()));lastMeter=SystemClock.elapsedRealtime()}
                        if(zeros==25){status("audio","警告：连续1秒全零，可能被系统静音或占用");if(Build.VERSION.SDK_INT>=29)status("audio_client_silenced",am.activeRecordingConfigurations.firstOrNull{it.clientAudioSessionId==a.audioSessionId}?.isClientSilenced?:false)}
                        val routed=a.routedDevice
                        check(routed==null||routed.type==AudioDeviceInfo.TYPE_BUILTIN_MIC){"音源已切换，停止以避免录错麦克风"}
                        val stamp=AudioTimestamp();val precise=a.getTimestamp(stamp,AudioTimestamp.TIMEBASE_BOOTTIME)==AudioRecord.SUCCESS
                        if(fallbackOrigin==0L)fallbackOrigin=SystemClock.elapsedRealtimeNanos()-(readFrames+n/8)*1_000_000_000L/16000
                        val t=if(precise)stamp.nanoTime+(readFrames-stamp.framePosition)*1_000_000_000L/16000 else fallbackOrigin+readFrames*1_000_000_000L/16000
                        if(!warned){status("audio", "采集中：眼镜四通道输入，第3通道输出；声音待验证");status("audio_time_basis",if(precise)"AudioTimestamp BOOTTIME" else "软件估算起点 + 采样计数");warned=true}
                        enqueue(Packet(Wire.AUDIO,t.coerceAtLeast(0),mono));readFrames+=n/8
                    }
                }catch(e:Exception){if(active.get())status("audio","不可用：${e.message}")}
                finally{runCatching{a.stop()};runCatching{a.release()}}
            },"rokid-mic").start()
        }catch(e:Exception){status("audio","不可用：${e.message}");runCatching{recorder?.release()};recorder=null}
    }
    private fun startCamera(){
        if(context.checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED){status("video","不可用：眼镜相机权限未授予");return}
        try{
            val manager=context.getSystemService(CameraManager::class.java)
            val ids=manager.cameraIdList;val id=ids.firstOrNull{manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING)==CameraCharacteristics.LENS_FACING_BACK}?:ids.firstOrNull()?:error("系统未开放眼镜摄像头")
            val chars=manager.getCameraCharacteristics(id)
            val sizes=chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!.getOutputSizes(ImageFormat.YUV_420_888)
            val size=sizes.filter{it.width<=1280&&it.height<=720&&it.width%2==0&&it.height%2==0}.minByOrNull{kotlin.math.abs(it.width*it.height-640*480)}?:error("没有兼容 YUV 图像尺寸")
            status("video_format",JSONObject().put("width",size.width).put("height",size.height).put("camera_id",id).put("sensor_orientation",chars.get(CameraCharacteristics.SENSOR_ORIENTATION)).put("timestamp_source",chars.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)).put("transport","JPEG / 目标30fps，实际取决于设备与网络"))
            val thread=HandlerThread("rokid-camera");cameraThread=thread;thread.start();val handler=Handler(thread.looper)
            val r=ImageReader.newInstance(size.width,size.height,ImageFormat.YUV_420_888,3);reader=r
            r.setOnImageAvailableListener({v->val im=v.acquireLatestImage()?:return@setOnImageAvailableListener
                try{
                    val now=SystemClock.elapsedRealtimeNanos();if(!active.get())return@setOnImageAvailableListener;lastImage=now
                    val raw=yuvToNv21(im);val bytes=ByteArrayOutputStream();check(YuvImage(raw,ImageFormat.NV21,im.width,im.height,null).compressToJpeg(Rect(0,0,im.width,im.height),65,bytes))
                    val isRealtime=chars.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)==CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
                    enqueue(Packet(Wire.VIDEO,if(isRealtime)im.timestamp else now,bytes.toByteArray()))
                }catch(e:Exception){status("video","图像处理失败：${e.message}")}finally{im.close()}
            },handler)
            manager.openCamera(id,object:CameraDevice.StateCallback(){
                override fun onOpened(c:CameraDevice){device=c;if(!active.get()){c.close();return};c.createCaptureSession(listOf(r.surface),object:CameraCaptureSession.StateCallback(){
                    override fun onConfigured(s:CameraCaptureSession){session=s;if(!active.get()){s.close();return};try{val req=c.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply{addTarget(r.surface);set(CaptureRequest.CONTROL_AF_MODE,CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);val range=chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.filter{it.upper==30}?.maxByOrNull{it.lower};if(range!=null)set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,range)};s.setRepeatingRequest(req.build(),null,handler);status("video","采集中：眼镜摄像头")}catch(e:Exception){status("video","启动失败：${e.message}")}}
                    override fun onConfigureFailed(s:CameraCaptureSession){status("video","摄像头会话配置失败")}
                },handler)}
                override fun onDisconnected(c:CameraDevice){c.close();status("video","摄像头已断开")}
                override fun onError(c:CameraDevice,e:Int){c.close();status("video","摄像头错误 $e；可能被系统功能占用")}
            },handler)
        }catch(e:Exception){status("video","不可用：${e.message}")}
    }
    override fun close(){if(!active.getAndSet(false))return;sensors.unregisterListener(this);runCatching{session?.close()};runCatching{device?.close()};runCatching{reader?.close()};cameraThread?.quitSafely();runCatching{recorder?.stop()};runCatching{socket?.close()};queue.clear()}
    companion object {
        fun yuvToNv21(im:Image):ByteArray{
            val w=im.width;val h=im.height;val out=ByteArray(w*h*3/2)
            for(i in 0..2){val p=im.planes[i];val b=p.buffer.duplicate();val origin=b.position();val cw=if(i==0)w else w/2;val ch=if(i==0)h else h/2;val row=ByteArray((cw-1)*p.pixelStride+1)
                for(y in 0 until ch){b.position(origin+y*p.rowStride)
                    if(i==0&&p.pixelStride==1){b.get(out,y*w,w);continue}
                    b.get(row);for(x in 0 until cw){val dest=if(i==0)y*w+x else w*h+y*w+x*2+if(i==1)1 else 0;out[dest]=row[x*p.pixelStride]}
                }}
            return out
        }
    }
}

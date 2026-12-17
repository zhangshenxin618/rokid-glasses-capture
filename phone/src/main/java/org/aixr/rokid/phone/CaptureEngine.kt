package org.aixr.rokid.phone

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.aixr.rokid.common.*
import org.json.*
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Process lifetime owner. No Activity, View, or Activity context is retained here. */
class CaptureEngine private constructor(private val app:Context){
    interface Observer { fun info(text:String); fun packet(p:Packet); fun changed() }
    @Volatile var observer:Observer?=null
    private val main=Handler(Looper.getMainLooper())
    private val writer=Executors.newSingleThreadExecutor()
    val link=RokidLink(app,::info)
    @Volatile var receiver:Receiver?=null;private set
    val receiving=AtomicBoolean(false)
    @Volatile var session:CaptureSession?=null;private set
    @Volatile var saving=false;private set
    @Volatile var autoAnalyzing=false;private set
    @Volatile var longTask:LongTaskRun?=null;private set
    @Volatile var lastLongAnswer="";private set
    @Volatile var recordingStarted=0L;private set
    @Volatile var videos=0L;private set
    @Volatile var audio=0L;private set
    @Volatile var acc=0L;private set
    @Volatile var gyro=0L;private set
    @Volatile var audioPeak=0;private set
    @Volatile var videoLatencyMs=0L;private set
    @Volatile var sensorRotation=0;private set
    @Volatile var started=0L;private set
    @Volatile var latestStatus="等待眼镜状态";private set
    @Volatile var lastMessage="连接眼镜即可开始采集";private set
    @Volatile var glassesVersion="";private set
    val report=StringBuilder()
    private var offset=0L;private var rtt=0L;private var generation=0L
    private var versionWarned=false
    val active get()=receiver!=null||session!=null||saving||autoAnalyzing
    private fun changed(){main.post{observer?.changed();CaptureService.current?.refresh()}}
    fun info(s:String){android.util.Log.i("AixrCapture",s);lastMessage=s;synchronized(report){report.append(s).append('\n');if(report.length>14000)report.delete(0,report.length-10000)};main.post{observer?.info(s)}}
    fun startPreview(){
        check(link.connected){"请先完成官方授权与连接"};check(session==null&&!saving&&!autoAnalyzing){"请先停止并保存录制"}
        openReceiver(Receiver.addresses()){link.command(it.toString())}
    }
    internal fun openReceiver(hosts:List<String>,sendControl:(JSONObject)->Unit){
        check(session==null&&!saving&&!autoAnalyzing){"请先停止并保存录制"};stopPreview();check(hosts.isNotEmpty()){"请连接 Wi-Fi 或手机热点"}
        app.startForegroundService(Intent(app,CaptureService::class.java))
        generation++;val gen=generation;videos=0;audio=0;acc=0;gyro=0;audioPeak=0;glassesVersion="";versionWarned=false;started=SystemClock.elapsedRealtime();latestStatus="等待眼镜状态"
        val r=Receiver(::info,{o,round->if(gen==generation){offset=o;rtt=round;receiving.set(true);info("眼镜已连接，正在检查采集程序版本");changed()}},
            {p->if(gen==generation)accept(p)},
            {if(gen==generation){receiving.set(false);receiver=null;finishRecording();changed()}})
        receiver=r;r.start();changed()
        try{sendControl(JSONObject().put("op","start").put("hosts",JSONArray(hosts)).put("port",r.port).put("token",r.token).put("audio_mode","glasses_unprocessed_4ch_ch2"))}catch(e:Exception){stopPreview();throw e}
        main.postDelayed({if(gen==generation&&!receiving.get()){info("未收到眼镜数据，请检查双方 Wi-Fi 和眼镜程序");stopPreview()}},15000)
    }
    fun accept(p:Packet){
        when(p.kind){
            Wire.VIDEO->{videos++;videoLatencyMs=((SystemClock.elapsedRealtimeNanos()-offset-p.timeNs)/1000000).coerceAtLeast(0)}
            Wire.AUDIO->{audio+=p.bytes.size;var peak=0;for(i in 0 until p.bytes.size-1 step 2){val v=((p.bytes[i].toInt() and 255) or (p.bytes[i+1].toInt() shl 8)).toShort().toInt();peak=maxOf(peak,kotlin.math.abs(v))};audioPeak=peak}
            Wire.IMU->{val type=JSONObject(p.bytes.toString(Charsets.UTF_8)).optInt("type");if(type==1)acc++ else if(type==4)gyro++}
            Wire.STATUS->{latestStatus=p.bytes.toString(Charsets.UTF_8);val j=JSONObject(latestStatus);glassesVersion=j.optString("app_version","");val deg=j.optJSONObject("video_format")?.optInt("sensor_orientation",0)?:0;if(deg in listOf(0,90,180,270))sensorRotation=deg
                if(!versionWarned){versionWarned=true;info(if(glassesVersion=="0.4.0")"眼镜已连接 · 无显示采集已就绪" else "检测到旧版眼镜程序，请先在设置中安装 / 更新，避免绿色提示遮挡视野")}}
        }
        try{session?.let{it.accept(p);longTask?.accept(p)}}catch(e:Exception){info("写入失败，正在保存：${e.message}");finishRecording()}
        observer?.packet(p)
    }
    @Synchronized fun startRecording(title:String,raw:Boolean,rotation:Int,advanceMs:Int,mode:ExperimentMode=ExperimentMode.NORMAL){
        check(receiving.get()&&receiver!=null){"请先连接眼镜"};check(session==null&&!saving&&!autoAnalyzing){"已有录制或正在保存"}
        check(glassesVersion=="0.4.0"){"请先更新眼镜程序到0.4.0，确保眼镜不显示录制提示"}
        val autoPrefs=app.getSharedPreferences("model_service",Context.MODE_PRIVATE)
        session=CaptureSession(File(app.filesDir,"captures").apply{mkdirs()},title,raw,offset,rtt,rotation,"glasses_unprocessed_4ch_ch2",advanceMs,mode,mode!=ExperimentMode.NORMAL&&autoPrefs.getBoolean("auto_analyze",false),autoPrefs.getBoolean("auto_compare",false))
        val currentSession=session
        if(mode.limitMs>0)main.postDelayed({if(session===currentSession)finishRecording()},mode.limitMs)
        recordingStarted=SystemClock.elapsedRealtime();info("录制中 · 切到后台或锁屏仍继续");changed()
    }
    fun finishRecording(){
        val s=synchronized(this){val v=session?:return;session=null;saving=true;v};val long=longTask;long?.stopCapture();changed()
        writer.execute{
            var saved=false
            try{s.close();saved=true;info("已保存：${s.dir.name}；视频 ${s.videos} 帧，音频 ${s.audioBytes} 字节，IMU ${s.imuSamples} 条")}
            catch(e:Exception){info("保存出现错误：${e.message}；已有文件保留")}
            finally{
                if(long!=null){
                    autoAnalyzing=true;saving=false;changed()
                    long.finish{lastLongAnswer=long.latestAnswer;longTask=null;autoAnalyzing=false;info("长程任务已保存，分段回答已汇总，正在安排电脑同步");PcSync.queue(app,s.dir);changed()}
                }else{
                autoAnalyzing=saved&&s.autoAnalyze;saving=false;changed()
                if(autoAnalyzing)try{info(AutomaticAnalysis.execute(app,s.dir,s.autoCompare,::info))}catch(e:Exception){info("自动分析失败：${e.message}；未自动重试，录像已保留")}
                autoAnalyzing=false;if(saved)PcSync.queue(app,s.dir);changed()
                }
            }
        }
    }
    @Synchronized fun startLongTask(goal:String,rotation:Int,advanceMs:Int,plan:LongPlan){
        check(!GptAnalysis.hasActiveRequest()){"请等待当前模型请求完成"}
        require(goal.isNotBlank()&&goal.length<=500){"请填写1–500字任务目标"}
        val prefs=app.getSharedPreferences("model_service",Context.MODE_PRIVATE)
        val base=prefs.getString("base_url",QwenInputs.BASE).orEmpty();val model=prefs.getString("model",QwenInputs.MODEL).orEmpty()
        check(prefs.getString("provider","qwen")=="qwen"&&model==QwenInputs.MODEL){"长程任务请先配置千问 Omni 非realtime服务"}
        ModelGateway.validate(base,model);check(ModelGateway.apiKey.isNotBlank()){"请先在设置中重新填写模型 API Key"}
        startRecording(goal,false,rotation,advanceMs)
        val s=session!!
        try{
            val origin=JSONObject(File(s.dir,"session.json").readText()).getLong("phone_start_elapsed_ns")
            longTask=LongTaskRun(app,s.dir,origin,offset,rtt,rotation,advanceMs,plan,goal,base,model,::info)
            lastLongAnswer=""
            if(plan.durationMs>0)main.postDelayed({if(session===s)finishRecording()},plan.durationMs)
            info("长程录制中：${plan.input.label}，间隔${plan.periodMs/1000}秒，手动停止；模型回答将显示在采集页")
        }catch(e:Exception){finishRecording();throw e}
    }
    @Synchronized fun startReplay(source:File,settings:LongPlan,goal:String){
        check(session==null&&!saving&&!autoAnalyzing&&!GptAnalysis.hasActiveRequest()){ "请先结束当前录制或评估" }
        check(!GptAnalysis.isBusy(source)&&!PcSync.isBusy(source)){"源记录正在使用，请稍后再试"}
        require(goal.isNotBlank()&&goal.length<=500){"请填写任务目标"}
        val p=app.getSharedPreferences("model_service",Context.MODE_PRIVATE)
        val base=p.getString("base_url",QwenInputs.BASE).orEmpty();val model=p.getString("model",QwenInputs.MODEL).orEmpty()
        check(p.getString("provider","qwen")=="qwen"&&model==QwenInputs.MODEL){"请配置千问 Omni 非realtime服务"}
        ModelGateway.validate(base,model);check(ModelGateway.apiKey.isNotBlank()){"请先重新填写模型Key"}
        val meta=JSONObject(File(source,"session.json").readText())
        val firstTask=((meta.getLong("video_first_glasses_ns")+meta.optLong("phone_minus_glasses_ns")-meta.getLong("phone_start_elapsed_ns"))/1_000_000).coerceAtLeast(0)
        val plan=settings.copy(durationMs=firstTask+VideoReplay.sourceDurationMs(source))
        val group=VideoReplay.createGroup(source,plan,goal)
        val run=LongTaskRun(app,group,meta.getLong("phone_start_elapsed_ns"),meta.optLong("phone_minus_glasses_ns"),0,0,meta.optInt("audio_advance_ms",400),plan,goal,base,model,::info,owner=source)
        longTask=run;lastLongAnswer="";autoAnalyzing=true;changed()
        app.startForegroundService(Intent(app,CaptureService::class.java))
        writer.execute{
            try{VideoReplay.process(source,group,run,plan,::info)}catch(e:Exception){info("同源评估未全部完成：${e.message}；本组已完成结果保留");run.cancelSending()}
            finally{run.finish{lastLongAnswer=run.latestAnswer;longTask=null;autoAnalyzing=false;info("本组评估已保存，已安排电脑同步");PcSync.queue(app,source);changed()}}
        }
    }
    @Synchronized fun resumeEvaluation(source:File,group:File){
        check(session==null&&!saving&&!autoAnalyzing&&!GptAnalysis.hasActiveRequest()){ "请先结束当前录制或评估" }
        check(!GptAnalysis.isBusy(source)&&!PcSync.isBusy(source)){"记录正在使用，请稍后再试"}
        val root=source.canonicalFile;val target=group.canonicalFile
        require(target==root||(target.parentFile==File(root,"evaluations")&&Regex("eval-[0-9]+").matches(target.name))){"无效评估组"}
        check(LongTaskResume.available(target)){"本组没有可继续的样本"}
        val state=JSONObject(File(target,"long-task.json").readText());val plan=LongTaskResume.plan(state)
        val prefs=app.getSharedPreferences("model_service",Context.MODE_PRIVATE)
        val base=prefs.getString("base_url",QwenInputs.BASE).orEmpty();val model=prefs.getString("model",QwenInputs.MODEL).orEmpty()
        check(prefs.getString("provider","qwen")=="qwen"&&model==state.getString("model")&&model==QwenInputs.MODEL){"请使用与本组相同的千问模型；更换模型请新建评估组"}
        check(!state.has("service_base_url")||state.getString("service_base_url")==base){"请恢复本组原模型服务地址，或新建评估组"}
        ModelGateway.validate(base,model);check(ModelGateway.apiKey.isNotBlank()){"请先在设置中重新填写模型 API Key"}
        val meta=JSONObject(File(root,"session.json").readText());val replay=target!=root
        val run=LongTaskRun(app,target,meta.getLong("phone_start_elapsed_ns"),meta.optLong("phone_minus_glasses_ns"),0,if(replay)0 else meta.optInt("video_rotation_degrees"),meta.optInt("audio_advance_ms",400),plan,state.getString("goal"),base,model,::info,owner=root,resume=true)
        longTask=run;lastLongAnswer="";autoAnalyzing=true;changed()
        app.startForegroundService(Intent(app,CaptureService::class.java))
        writer.execute{
            try{if(replay)VideoReplay.process(root,target,run,plan,::info,resuming=true)else run.retrySavedSamples()}
            catch(e:Exception){info("续评中断：${e.message}；已有回答保留");run.cancelSending()}
            finally{run.finish{lastLongAnswer=run.latestAnswer;longTask=null;autoAnalyzing=false;info("续评已保存，可在原评估组查看结果");PcSync.queue(app,root);changed()}}
        }
    }
    fun stopPreview(){generation++;receiving.set(false);receiver?.close();receiver=null;runCatching{if(link.connected)link.command("{\"op\":\"stop\"}")};finishRecording();changed()}
    companion object{
        @Volatile private var instance:CaptureEngine?=null
        fun get(context:Context):CaptureEngine=instance?:synchronized(this){instance?:CaptureEngine(context.applicationContext).also{instance=it}}
    }
}

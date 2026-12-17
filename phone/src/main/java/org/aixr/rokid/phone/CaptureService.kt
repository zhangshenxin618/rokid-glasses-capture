package org.aixr.rokid.phone

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.*

/** The phone receives an external device's streams; it never opens the phone camera/mic. */
class CaptureService:Service(){
    private lateinit var engine:CaptureEngine
    private var wake:PowerManager.WakeLock?=null
    private val main=Handler(Looper.getMainLooper())
    override fun onCreate(){super.onCreate();current=this;engine=CaptureEngine.get(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("capture","眼镜采集",NotificationManager.IMPORTANCE_LOW))
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        val n=notification()
        if(Build.VERSION.SDK_INT>=29)startForeground(41,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) else startForeground(41,n)
        if(wake==null){wake=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"aixr:glasses-capture").apply{setReferenceCounted(false);acquire()}}
        if(intent?.action=="stop"){if(engine.session==null)engine.longTask?.cancelSending();engine.stopPreview();refresh()}
        return START_NOT_STICKY
    }
    private fun notification():Notification{
        val open=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop=PendingIntent.getService(this,1,Intent(this,CaptureService::class.java).setAction("stop"),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this,"capture").setSmallIcon(R.drawable.app_icon).setContentTitle(if(engine.session!=null)"正在录制眼镜数据" else if(engine.autoAnalyzing)"正在评估任务" else if(engine.saving)"正在保存录制" else "眼镜已连接")
            .setContentText("视频、眼镜麦克风和 IMU · 后台继续运行").setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null,"停止并保存",stop).build()).build()
    }
    fun refresh(){main.post{if(current!==this)return@post
        if(!engine.active){stopForeground(STOP_FOREGROUND_REMOVE);wake?.let{if(it.isHeld)it.release()};wake=null;stopSelf()}
        else getSystemService(NotificationManager::class.java).notify(41,notification())
    }}
    override fun onBind(intent:Intent?)=null
    override fun onDestroy(){current=null;wake?.let{if(it.isHeld)it.release()};wake=null;engine.stopPreview();engine.link.close();super.onDestroy()}
    companion object{ @Volatile var current:CaptureService?=null;private set }
}

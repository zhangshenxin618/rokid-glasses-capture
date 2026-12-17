package org.aixr.rokid.glasses

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import android.view.View
import android.util.Log
import com.rokid.cxr.CXRServiceBridge
import com.rokid.cxr.Caps
import org.json.JSONObject

class MainActivity: Activity() {
    private var bridge:CXRServiceBridge?=null
    private var capture:GlassCapture?=null
    private var pending:JSONObject?=null
    // Never draw the camera preview or telemetry into the wearer's field of view.
    // Keep this Activity foreground for capture permissions; do not power off the device.
    private fun show(s:String){Log.i("AixrCapture",s)}
    override fun onCreate(b:Bundle?) {
        super.onCreate(b);window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.setBackgroundDrawableResource(android.R.color.black)
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.attributes=window.attributes.apply{screenBrightness=0f}
        window.decorView.systemUiVisibility=View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        setContentView(View(this).apply{setBackgroundColor(Color.BLACK);importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO})
        show("等待手机发送开始指令。\n请将眼镜和手机连接同一个 Wi-Fi，或将眼镜连接手机热点。")
        try {
            bridge=CXRServiceBridge().apply {
                setStatusListener(object:CXRServiceBridge.StatusListener {
                    override fun onConnected(a:String?,b:String?,t:Int){appLaunch()}
                    override fun onDisconnected(){runOnUiThread { stopCapture();show("控制连接已断开，采集已停止") }}
                    override fun onConnecting(a:String?,b:String?,t:Int){}
                    override fun onARTCStatus(a:Float,b:Boolean){}
                    override fun onRokidAccountChanged(s:String?){}
                    override fun onAudioNoise(v:Float){}
                })
                subscribe("aixr_capture_control",object:CXRServiceBridge.MsgCallback {
                    override fun onReceive(n:String?,args:Caps?,bytes:ByteArray?) {
                        runOnUiThread {
                            runCatching {
                                val raw=if(args!=null&&args.size()>0) args.at(args.size()-1).string else bytes?.toString(Charsets.UTF_8)
                                val cmd=JSONObject(raw?:error("指令为空"))
                                if(cmd.optString("op")=="stop") {stopCapture();show("已停止")}
                                else if(cmd.optString("op")=="start") {pending=cmd;ensurePermissions()}
                            }.onFailure {show("无法处理手机指令：${it.message}")}
                        }
                    }
                })
                appLaunch()
            }
        }catch(e:Throwable){show("Rokid 运行服务不可用：${e.message}")}
        ensurePermissions()
    }
    private fun ensurePermissions(){
        val denied=listOf(Manifest.permission.CAMERA,Manifest.permission.RECORD_AUDIO).filter {checkSelfPermission(it)!=PackageManager.PERMISSION_GRANTED}
        if(denied.isNotEmpty()) requestPermissions(denied.toTypedArray(),10) else startPending()
    }
    override fun onRequestPermissionsResult(r:Int,p:Array<out String>,g:IntArray){super.onRequestPermissionsResult(r,p,g);if(r==10)startPending()}
    private fun startPending(){val cmd=pending?:return;pending=null;stopCapture();capture=GlassCapture(this,cmd,::show).also {it.start()}}
    private fun stopCapture(){capture?.close();capture=null}
    override fun onStop(){stopCapture();super.onStop()}
    override fun onDestroy(){stopCapture();bridge?.setStatusListener(null);super.onDestroy()}
}

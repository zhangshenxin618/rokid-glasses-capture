package org.aixr.rokid.phone

import android.app.Activity
import android.content.Intent
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.net.wifi.WifiManager
import com.rokid.cxr.Caps
import com.rokid.cxr.link.CXRLink
import com.rokid.cxr.link.callbacks.*
import com.rokid.cxr.link.utils.CxrDefs
import com.rokid.cxr.link.utils.GlassInfo
import com.rokid.sprite.aiapp.externalapp.auth.*
import java.io.File

/** Official client-l 1.1.2 API, checked against published AAR and official sample. */
class RokidLink(private val context:Context,private val status:(String)->Unit,private val audio:(ByteArray)->Unit={}){
    private var link:CXRLink?=null
    private val main=Handler(Looper.getMainLooper())
    private var pendingInstall:File?=null
    private var installing=false
    private fun uploadAfterStop(){
        val file=synchronized(this){val f=pendingInstall?:return;pendingInstall=null;f}
        main.postDelayed({
            if(!connected){installing=false;status("安装未开始：官方连接已断开，请重新授权连接");return@postDelayed}
            status("旧眼镜程序已请求停止，正在上传新版安装包（${file.length()} 字节）")
            runCatching{link!!.appUploadAndInstall(file.path,cb)}.onFailure{installing=false;status("上传安装异常：${it.message}")}
        },800)
    }
    var connected=false;private set
    var installed=false;private set
    private var l=false;private var bt=false
    private val cb=object:IGlassAppCbk{
        override fun onInstallAppResult(v:Boolean){installing=false;installed=v;status(if(v)"眼镜采集程序安装成功，请打开眼镜程序" else "眼镜安装失败（官方服务返回 false，未提供错误码）。${permissions()}。请确认手机和眼镜的 Wi-Fi 均已开启、传输未被打断；新版尚未确认安装成功。")}
        override fun onUnInstallAppResult(v:Boolean){}
        override fun onOpenAppResult(v:Boolean){status(if(v)"眼镜程序已打开。请在眼镜上允许相机和录音权限" else "眼镜程序启动请求失败，不能据此判断未安装。请复制报告以检查启动或运行状态")}
        override fun onStopAppResult(v:Boolean){if(pendingInstall!=null){status(if(v)"旧眼镜程序已停止，准备更新" else "旧眼镜程序未运行或停止未确认，继续尝试更新");uploadAfterStop()}else status(if(v)"眼镜程序已停止" else "停止请求失败")}
        override fun onGlassAppResume(v:Boolean){}
        override fun onQueryAppResult(v:Boolean){installed=v;status(if(v)"眼镜程序已安装" else "眼镜程序尚未安装，请点安装")}
    }
    fun authorize(act:Activity){
        check(AuthorizationHelper.isRequiredRokidAppInstalled(act)){"未找到兼容的 Rokid 官方 App。请检查安装与版本"}
        val cached=AuthorizationHelper.requestAuthorization(act,arrayOf(GlassPermission.CAMERA,GlassPermission.MICROPHONE,GlassPermission.MEDIA,GlassPermission.DEVICE_MANAGE),100)
        if(cached!=null)result(cached.first,cached.second)
    }
    fun result(resultCode:Int,data:Intent?){
        val r=AuthorizationHelper.parseAuthorizationResult(resultCode,data)
        when(r){is AuthResult.AuthSuccess->{status(permissions());connect(r.token)};is AuthResult.AuthFail->status("官方授权失败，请重新授权");else->status("授权已取消或返回无效")}
    }
    private fun connect(token:String){
        link?.disconnect();l=false;bt=false;connected=false
        link=CXRLink(context.applicationContext).apply{
            configCXRSession(CxrDefs.CXRSession(CxrDefs.CXRSessionType.CUSTOMAPP,"org.aixr.rokid.glasses"))
            setCXRLinkCbk(object:ICXRLinkCbk{
                fun update(){connected=l&&bt;status("官方服务：${if(l)"已连接" else "未连接"}；眼镜蓝牙：${if(bt)"已连接" else "未连接"}")}
                override fun onCXRLConnected(v:Boolean){l=v;update()}
                override fun onGlassBtConnected(v:Boolean){bt=v;update()}
                override fun onGlassDeviceInfo(v:GlassInfo){status("眼镜状态：电量=${v.batteryLevel}；充电=${v.ischarging}；系统=${v.systemVersion}")}
                override fun onGlassWearingStatus(v:Boolean){}
                override fun onGlassAiAssistStart(){}
                override fun onGlassAiAssistStop(){}
                override fun onGlassAiInterrupt(v:Boolean){}
                override fun onGlassLauncherResume(){}
            })
            setCXRCustomCmdCbk(object:ICustomCmdCbk{override fun onCustomCmdResult(k:String?,b:ByteArray?) {}})
            setCXRAudioCbk(object:IAudioStreamCbk{
                override fun onAudioReceived(data:ByteArray?,offset:Int,length:Int){
                    if(data!=null&&offset>=0&&length>0&&length%2==0&&offset<=data.size-length)audio(data.copyOfRange(offset,offset+length))
                }
                override fun onAudioError(errorCode:Int,errorInfo:String?){status("官方眼镜音频错误：$errorCode / $errorInfo")}
                override fun onAudioStreamStateChanged(started:Boolean){status(if(started)"官方眼镜音频已启动，等待有效声音" else "官方眼镜音频已停止")}
            })
            check(connect(token)){"连接请求未被官方服务接受"}
        }
        status("授权成功，正在连接眼镜")
    }
    private fun permissions():String = listOf(GlassPermission.CAMERA to "相机",GlassPermission.MICROPHONE to "麦克风",GlassPermission.MEDIA to "媒体",GlassPermission.DEVICE_MANAGE to "设备管理").joinToString("；"){(p,n)->"$n=${if(AuthorizationHelper.hasGlassPermission(p))"已授权" else "未授权"}"}
    fun install(file:File){check(context.getSystemService(WifiManager::class.java).isWifiEnabled||Receiver.addresses().isNotEmpty()){"手机 Wi-Fi 未开启，请打开手机 Wi-Fi（或开启热点），再更新眼镜程序"};check(connected){"请先授权并等待官方服务、蓝牙均连接"};check(AuthorizationHelper.hasGlassPermission(GlassPermission.DEVICE_MANAGE)){"缺少设备管理授权，请重新点击第1步并在官方 App 中同意设备管理权限"};check(file.isFile&&file.length()>0){"眼镜安装包不存在或为空"};check(!installing){"眼镜更新正在进行，请等待返回结果"};installing=true;pendingInstall=file;link!!.getGlassDeviceInfo();status("更新准备：停止旧眼镜程序后上传。${permissions()}");runCatching{link!!.appStop(cb)}.onFailure{status("停止旧程序请求未完成：${it.message}");uploadAfterStop()};main.postDelayed({uploadAfterStop()},3000)}
    fun open(){check(connected){"请先连接"};link!!.appStart("org.aixr.rokid.glasses.MainActivity",cb)}
    fun startAudio(){check(connected){"官方音频控制连接未就绪"};check(link!!.startAudioStream(1)){"官方眼镜音频请求未被接受"}}
    fun stopAudio(){runCatching{link?.stopAudioStream()}}
    fun command(json:String){check(connected){"控制连接未就绪"};val code=link!!.sendCustomCmd("aixr_capture_control",Caps().apply{write("aixr_capture_status");write(json)});check(code==null||code>=0){"控制指令发送失败：$code"}}
    fun close(){stopAudio();link?.disconnect();connected=false}
}


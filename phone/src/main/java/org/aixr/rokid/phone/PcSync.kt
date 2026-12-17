package org.aixr.rokid.phone

import android.app.job.*
import android.content.*
import org.json.*
import java.io.*
import java.net.*
import java.security.MessageDigest
import java.util.concurrent.Executors

/** LAN-only paired transfer. Model credentials and preferences never enter the payload. */
object PcSync {
    private val worker=Executors.newSingleThreadExecutor()
    private val scheduled=mutableSetOf<String>()
    private val dirty=mutableSetOf<String>()
    @Volatile private var active:File?=null
    fun isBusy(dir:File)=active==dir.canonicalFile
    fun prefs(c:Context)=c.getSharedPreferences("pc_sync",Context.MODE_PRIVATE)
    fun endpoint(value:String):URL {
        val url=URL(value.trim());require(url.protocol=="http"&&url.userInfo==null&&url.query==null&&url.ref==null&&(url.path.isEmpty()||url.path=="/")){"请输入电脑显示的局域网地址"}
        val host=url.host;require(Regex("[0-9.]+").matches(host)){"请使用电脑的局域网 IPv4 地址"}
        val a=host.split('.').map{it.toIntOrNull()?:-1};require(a.size==4&&a.all{it in 0..255}){"IPv4 地址无效"}
        require(a[0]==10||(a[0]==192&&a[1]==168)||(a[0]==172&&a[1] in 16..31)||(a[0]==100&&a[1] in 64..127)||host=="127.0.0.1"){"仅允许局域网或运营商共享网段地址"}
        require(url.port==-1||url.port in 1..65535){"端口无效"};return url
    }
    fun configure(c:Context,code:String,enabled:Boolean){
        val parts=code.trim().split('|');require(parts.size==2&&parts[1].matches(Regex("[A-Za-z0-9_-]{32,128}"))){"请完整粘贴电脑显示的地址与配对码"}
        val url=endpoint(parts[0]).toString().trimEnd('/')
        prefs(c).edit().putString("url",url).putString("token",parts[1]).putBoolean("enabled",enabled).apply();schedule(c)
    }
    fun schedule(c:Context){
        val scheduler=c.getSystemService(JobScheduler::class.java)
        if(!prefs(c).getBoolean("enabled",false)){scheduler.cancel(761);return}
        scheduler.schedule(JobInfo.Builder(761,ComponentName(c,SyncJob::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(15*60*1000L).build())
    }
    private fun status(dir:File,value:JSONObject){if(dir.isDirectory)File(dir,"pc-sync.json").writeText(value.put("updated_at_ms",System.currentTimeMillis()).toString(2))}
    fun queue(c:Context,dir:File){
        val app=c.applicationContext;if(!prefs(app).getBoolean("enabled",false)||!dir.isDirectory)return
        status(dir,JSONObject().put("state","pending"));submit(app,dir)
    }
    private fun submit(c:Context,dir:File){
        val key=dir.canonicalPath;synchronized(scheduled){if(!scheduled.add(key)){dirty.add(key);return}}
        worker.execute{try{transfer(c,dir)}finally{val again=synchronized(scheduled){scheduled.remove(key);dirty.remove(key)};if(again)submit(c,dir)}}
    }
    fun retry(c:Context,all:Boolean=false,done:(()->Unit)?=null){
        val app=c.applicationContext
        if(prefs(app).getBoolean("enabled",false))File(app.filesDir,"captures").listFiles()?.filter{it.isDirectory}?.forEach{dir->
            val state=runCatching{JSONObject(File(dir,"pc-sync.json").readText()).optString("state")}.getOrDefault("")
            if(all)queue(app,dir) else if(state in listOf("pending","failed","syncing"))submit(app,dir)
        }
        if(done!=null)worker.execute{done()}
    }
    private fun request(c:Context,path:String,method:String,data:ByteArray?=null,file:File?=null,hash:String?=null):JSONObject {
        val p=prefs(c);val base=endpoint(p.getString("url","").orEmpty()).toString().trimEnd('/')
        val connection=URL(base+path).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects=false;connection.connectTimeout=5000;connection.readTimeout=120000;connection.requestMethod=method
        connection.setRequestProperty("Connection","close")
        connection.setRequestProperty("Authorization","Bearer "+p.getString("token",""))
        try{
            if(data!=null||file!=null){connection.doOutput=true;connection.setFixedLengthStreamingMode(file?.length()?:data!!.size.toLong());connection.setRequestProperty("Content-Type",if(file!=null)"application/octet-stream" else "application/json")
                if(hash!=null)connection.setRequestProperty("X-Content-SHA256",hash)
                connection.outputStream.use{out->if(file!=null)file.inputStream().use{it.copyTo(out)}else out.write(data!!)}
            }
            val code=connection.responseCode;require(code==200){if(code==401)"配对码不正确，请重新配对" else "电脑接收失败（HTTP $code）"}
            val result=connection.inputStream.bufferedReader().use{it.readText()};return JSONObject(result)
        }finally{connection.disconnect()}
    }
    fun ping(c:Context):String{require(request(c,"/ping","GET").optString("service")=="aixr-pc-sync"){"不是电脑接收程序"};return "电脑连接成功"}
    internal fun hash(file:File):String {val digest=MessageDigest.getInstance("SHA-256");file.inputStream().use{val b=ByteArray(65536);while(true){val n=it.read(b);if(n<0)break;digest.update(b,0,n)}};return digest.digest().joinToString(""){"%02x".format(it)}}
    private fun transfer(c:Context,dir:File){
        if(!dir.isDirectory||!prefs(c).getBoolean("enabled",false))return
        val state=JSONObject().put("state","syncing")
        var staging:File?=null
        try{
            val session=JSONObject(File(dir,"session.json").readText())
            if(session.optString("state")=="recording"||GptAnalysis.isBusy(dir)||CaptureEngine.get(c).saving||CaptureEngine.get(c).session?.dir==dir){status(dir,state.put("state","pending").put("note","等待采集、保存或分析完成"));return}
            active=dir.canonicalFile;status(dir,state)
            staging=File(c.cacheDir,"pc-sync-report").apply{mkdirs()}
            val report=ExperimentReport.load(dir)
            File(staging,"report.json").writeText(report.toString(2));File(staging,"report.html").writeText(ExperimentReport.html(report))
            val sources=linkedMapOf<String,File>()
            val root=dir.canonicalFile
            dir.walkTopDown().onEnter{it.canonicalFile==root||it.canonicalPath.startsWith(root.path+File.separator)}.filter{it.isFile&&it.name!="pc-sync.json"&&it.name!="stream.bin"&&!it.name.endsWith(".tmp")}.forEach{
                require(it.canonicalPath.startsWith(root.path+File.separator)){"素材路径无效"};sources[it.relativeTo(dir).invariantSeparatorsPath]=it
            }
            sources["report/report.json"]=File(staging,"report.json");sources["report/report.html"]=File(staging,"report.html")
            val files=JSONArray();sources.forEach{(path,file)->files.put(JSONObject().put("file",path).put("bytes",file.length()).put("sha256",hash(file)))}
            val manifest=JSONObject().put("record",dir.name).put("files",files).put("synced_at_ms",System.currentTimeMillis())
            val needed=request(c,"/plan","POST",manifest.toString().toByteArray()).getJSONArray("needed")
            for(i in 0 until needed.length()){
                check(prefs(c).getBoolean("enabled",false)){"已关闭自动同步"}
                val path=needed.getString(i);val file=sources[path]?:error("电脑请求了未知文件")
                val item=(0 until files.length()).map{files.getJSONObject(it)}.first{it.getString("file")==path}
                val encoded=path.split('/').joinToString("/"){URLEncoder.encode(it,"UTF-8").replace("+","%20")}
                request(c,"/file/${dir.name}/$encoded","PUT",file=file,hash=item.getString("sha256"))
            }
            request(c,"/complete","POST",manifest.toString().toByteArray())
            status(dir,state.put("state","synced").put("computer",prefs(c).getString("url","")).put("files",files.length()).put("uploaded_files",needed.length()).put("note","电脑已校验文件，手机原文件仍保留"))
        }catch(e:Exception){status(dir,state.put("state","failed").put("note","等待重试："+(e.message?:"网络不可用").take(180)))}
        finally{active=null;staging?.listFiles()?.forEach{it.delete()}}
    }
}

class SyncJob:JobService(){
    override fun onStartJob(params:JobParameters):Boolean {PcSync.retry(this,done={jobFinished(params,false)});return true}
    override fun onStopJob(params:JobParameters)=true
}

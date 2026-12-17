package org.aixr.rokid.phone

import android.app.*
import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.*
import android.view.*
import android.widget.*
import androidx.core.content.FileProvider
import org.aixr.rokid.common.*
import org.json.*
import java.io.*
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.*

class MainActivity:Activity(){
    private lateinit var layout:LinearLayout;private lateinit var status:TextView;private lateinit var data:TextView;private lateinit var image:ImageView
    private lateinit var record:Button;private lateinit var name:EditText;private lateinit var event:EditText;private lateinit var link:RokidLink
    private lateinit var rotationChoice:Spinner
    private lateinit var syncChoice:Spinner
    private lateinit var longButton:Button
    private lateinit var feedback:TextView
    private lateinit var stopAi:Button
    private lateinit var advancedBody:LinearLayout
    private lateinit var longStatus:TextView
    private var audioAdvanceMs=400
    private lateinit var connectButton:Button
    private lateinit var standby:TextView
    private lateinit var recordBadge:TextView
    private lateinit var eventBox:LinearLayout
    private lateinit var settingsStatus:TextView
    private lateinit var settingsBody:LinearLayout
    private lateinit var pageScroll:ScrollView
    private var connectRequested=false
    private var openingGlasses=false
    private var foreground=false
    private val recordingStarted get()=engine.recordingStarted
    private val ink=Color.rgb(23,43,39)
    private val accent=Color.rgb(15,112,90)
    private val muted=Color.rgb(103,121,114)
    private lateinit var engine:CaptureEngine
    private val sensorRotation get()=engine.sensorRotation
    @Volatile private var selectedRotation=-1
    private fun frameRotation()=session?.rotationDegrees ?: if(selectedRotation==-1)sensorRotation else selectedRotation
    private val main=Handler(Looper.getMainLooper());private val work=Executors.newSingleThreadExecutor()
    private val audioPeak get()=engine.audioPeak
    private val audioMode="glasses_unprocessed_4ch_ch2"
    private val videoLatencyMs get()=engine.videoLatencyMs
    private val previewQueued=AtomicBoolean(false)
    private val receiver get()=engine.receiver
    private val receiving get()=engine.receiving
    private var lastUi=0L;private var lastPreview=0L
    private val videos get()=engine.videos
    private val audio get()=engine.audio
    private val acc get()=engine.acc
    private val gyro get()=engine.gyro
    private val started get()=engine.started
    private val latestStatus get()=engine.latestStatus
    private val report get()=engine.report
    private val session get()=engine.session
    private val saving get()=engine.saving
    private val captureObserver=object:CaptureEngine.Observer{
        override fun info(text:String){this@MainActivity.info(text)}
        override fun packet(p:Packet){handlePacket(p)}
        override fun changed(){updateControls()}
    }
    private var exportDir:File?=null
    private var reportExportDir:File?=null
    private val captures get()=File(filesDir,"captures").apply{mkdirs()}
    private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
    private fun shape(color:Int,radius:Int=18,stroke:Int?=null)=GradientDrawable().apply{setColor(color);cornerRadius=dp(radius).toFloat();if(stroke!=null)setStroke(dp(1),stroke)}
    private fun label(s:String,size:Float=16f)=TextView(this).apply{text=s;textSize=size;setTextColor(ink);setPadding(0,dp(6),0,dp(6));setLineSpacing(dp(3).toFloat(),1f)}
    private fun action(s:String,primary:Boolean=false,fn:()->Unit)=Button(this).apply{
        text=s;isAllCaps=false;textSize=15f;setTextColor(if(primary)Color.WHITE else accent);typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
        background=shape(if(primary)accent else Color.rgb(233,243,238),14);minHeight=dp(48);minimumHeight=dp(48);stateListAnimator=null
        setOnClickListener{try{fn()}catch(e:Exception){info("操作失败：${e.message}")}}
    }
    private fun section(parent:LinearLayout,title:String):LinearLayout {
        val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(12),dp(18),dp(16));background=shape(Color.WHITE)}
        parent.addView(box,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(14)})
        if(title.isNotBlank())box.addView(label(title,18f).apply{typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)})
        return box
    }
    private fun field(hintText:String)=EditText(this).apply{hint=hintText;setSingleLine();textSize=16f;setTextColor(ink);setHintTextColor(muted);setPadding(dp(12),dp(8),dp(12),dp(8));background=shape(Color.rgb(244,247,245),12);minHeight=dp(48)}
    private fun info(s:String){main.post{
        status.text=when{
            s.contains("失败")||s.contains("错误")||s.contains("不可用")->s
            s.startsWith("已保存")->"已保存，可在记录中回放或导出"
            s.startsWith("录制中")->"录制中 · 视频、声音与动作数据"
            s.startsWith("眼镜数据连接已建立")->"眼镜已连接，可以开始录制"
            s.startsWith("事件已保存")->s
            s.startsWith("官方服务：")->if(receiving.get())"眼镜已连接" else if(connectRequested)"正在连接眼镜…" else if(link.connected)"官方服务已连接，可返回采集页连接眼镜" else "等待官方服务与眼镜蓝牙连接"
            s.startsWith("相机=")->"官方权限已更新"
            s.startsWith("官方眼镜音频")->"正在准备采集"
            else->s.substringBefore("；软件对时").take(130)
        }
        if(::settingsStatus.isInitialized)settingsStatus.text=status.text
        if(connectRequested&&link.connected&&!openingGlasses){openingGlasses=true;runCatching{link.open()}.onFailure{connectRequested=false;openingGlasses=false;info("打开眼镜失败：${it.message}")}}
        if(connectRequested&&s.startsWith("眼镜程序已打开")){connectRequested=false;openingGlasses=false;main.postDelayed({if(receiver==null)runCatching{startPreview()}.onFailure{info("连接失败：${it.message}")}},700)}
        if(s.contains("启动请求失败")||s.startsWith("官方授权失败")||s.startsWith("授权已取消")||s.startsWith("操作失败")){connectRequested=false;openingGlasses=false}
        updateControls()
    }}
    private fun updateControls(){
        val recording=session!=null
        if(::longButton.isInitialized){longButton.isEnabled=receiving.get()&&!recording&&!saving&&!engine.autoAnalyzing&&engine.glassesVersion=="0.4.0";longStatus.text=engine.longTask?.statusLine().orEmpty();longStatus.visibility=if(engine.longTask==null)View.GONE else View.VISIBLE}
        if(::feedback.isInitialized){val answer=engine.longTask?.latestAnswer?:engine.lastLongAnswer;feedback.text=if(answer.isBlank())"" else "最近一次AI反馈（点击展开）\n"+answer.take(650);feedback.visibility=if(answer.isBlank())View.GONE else View.VISIBLE;stopAi.visibility=if(engine.longTask!=null&&!engine.longTask!!.cancelled)View.VISIBLE else View.GONE}
        connectButton.text=when{receiver!=null->"断开连接";connectRequested->"正在连接…";else->"连接眼镜"}
        connectButton.isEnabled=!recording&&!saving&&!engine.autoAnalyzing&&!connectRequested
        record.isEnabled=receiving.get()&&!saving&&!engine.autoAnalyzing&&engine.glassesVersion=="0.4.0"
        record.text=when{engine.autoAnalyzing->"正在自动分析…";saving->"正在保存…";recording->"停止并保存";else->"开始录制"}
        record.background=shape(if(recording)Color.rgb(177,61,63) else if(record.isEnabled)accent else Color.rgb(168,188,177),16)
        name.isEnabled=!recording&&!saving;rotationChoice.isEnabled=!recording&&!saving;syncChoice.isEnabled=!recording&&!saving
        eventBox.visibility=if(recording)View.VISIBLE else View.GONE
        recordBadge.visibility=if(recording)View.VISIBLE else View.GONE
        if(recording){val seconds=(SystemClock.elapsedRealtime()-recordingStarted)/1000;recordBadge.text="● REC  %02d:%02d".format(seconds/60,seconds%60)}
        standby.visibility=if(receiving.get()&&videos>0)View.GONE else View.VISIBLE
        if(receiver==null){standby.text="连接眼镜后显示实时画面";image.setImageDrawable(null);data.text="画面 待连接     声音 待连接     IMU 待连接"}
    }
    override fun onCreate(b:Bundle?){super.onCreate(b);engine=CaptureEngine.get(this);window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor=Color.rgb(244,247,245);window.navigationBarColor=Color.WHITE;window.decorView.systemUiVisibility=View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(Color.rgb(244,247,245))};setContentView(root)
        root.setOnApplyWindowInsetsListener{v,insets->v.setPadding(0,insets.systemWindowInsetTop,0,insets.systemWindowInsetBottom);insets.consumeSystemWindowInsets()};root.requestApplyInsets()
        val header=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;setPadding(dp(22),dp(14),dp(22),dp(10))}
        val heading=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;addView(label("Rokid Capture",26f).apply{typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)});addView(label("留住第一视角",13f).apply{setTextColor(muted)})}
        header.addView(heading,LinearLayout.LayoutParams(0,-2,1f))
        root.addView(header)
        pageScroll=ScrollView(this).apply{isFillViewport=true;clipToPadding=false};layout=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(8),dp(18),dp(12))};pageScroll.addView(layout);root.addView(pageScroll,LinearLayout.LayoutParams(-1,0,1f))
        val device=section(layout,"");val deviceRow=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        deviceRow.addView(label("Rokid Glasses",18f).apply{typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)},LinearLayout.LayoutParams(0,-2,1f))
        connectButton=action("连接眼镜"){
            if(receiver!=null){connectRequested=false;openingGlasses=false;stopPreview();info("已断开连接")}
            else{connectRequested=true;openingGlasses=false;status.text="正在连接眼镜…";updateControls();if(link.connected){openingGlasses=true;link.open()}else link.authorize(this)
                main.postDelayed({if(connectRequested){connectRequested=false;openingGlasses=false;info("连接尚未完成，请检查官方 App；首次使用请在设置中安装眼镜程序")}},20000)}
        };deviceRow.addView(connectButton,LinearLayout.LayoutParams(dp(112),dp(46)));device.addView(deviceRow)
        status=label("首次使用请在设置中安装眼镜程序",13f).apply{setTextColor(muted)};device.addView(status)
        val preview=FrameLayout(this).apply{background=shape(Color.rgb(18,33,29));clipToOutline=true}
        image=ImageView(this).apply{scaleType=ImageView.ScaleType.FIT_CENTER;contentDescription="眼镜摄像头实时画面"};preview.addView(image,FrameLayout.LayoutParams(-1,-1))
        standby=label("连接眼镜后显示实时画面",14f).apply{gravity=Gravity.CENTER;setTextColor(Color.rgb(181,203,191))};preview.addView(standby,FrameLayout.LayoutParams(-1,-1))
        val previewTag=label("  实时预览  ",12f).apply{setTextColor(Color.WHITE);background=shape(Color.argb(155,20,35,29),10)};preview.addView(previewTag,FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.START).apply{setMargins(dp(12),dp(12),0,0)})
        recordBadge=label("● REC",12f).apply{setTextColor(Color.WHITE);background=shape(Color.rgb(177,61,63),10);setPadding(dp(10),dp(5),dp(10),dp(5));visibility=View.GONE};preview.addView(recordBadge,FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.END).apply{setMargins(0,dp(12),dp(12),0)})
        layout.addView(preview,LinearLayout.LayoutParams(-1,dp(200)))
        data=label("画面 待连接     声音 待连接     IMU 待连接",12f).apply{setTextColor(muted);gravity=Gravity.CENTER;setPadding(0,dp(12),0,dp(16))};layout.addView(data)
        val task=section(layout,"本次采集");name=field("任务名称（可选）");task.addView(name,LinearLayout.LayoutParams(-1,dp(48)).apply{topMargin=dp(6);bottomMargin=dp(12)})
        record=action("开始录制",true){
            if(saving)error("正在保存，请稍候")
            if(session!=null)finishRecording() else{
                check(receiving.get()){"请先连接眼镜"};check(name.text.length<=100){"任务名称请控制在100字以内"}
                engine.startRecording(name.text.toString(),false,frameRotation(),audioAdvanceMs)
            };updateControls()
        };task.addView(record,LinearLayout.LayoutParams(-1,dp(54)))
        longButton=action("录制并实时理解",true){evaluationSetup()};task.addView(longButton,LinearLayout.LayoutParams(-1,dp(50)).apply{topMargin=dp(10)})
        longStatus=label("",12f).apply{visibility=View.GONE};task.addView(longStatus)
        feedback=label("",14f).apply{setTextIsSelectable(true);setOnClickListener{showText("最近一次AI反馈",engine.longTask?.latestAnswer?:engine.lastLongAnswer)}};task.addView(feedback)
        stopAi=action("停止后续AI发送"){engine.longTask?.cancelSending()};task.addView(stopAi)
        task.addView(label("视频 · 眼镜麦克风 · IMU 同时保存",12f).apply{setTextColor(muted);gravity=Gravity.CENTER})
        eventBox=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;visibility=View.GONE};event=field("记录此刻发生的事");eventBox.addView(event,LinearLayout.LayoutParams(0,dp(48),1f))
        eventBox.addView(action("标记"){
            val s=session?:error("请先开始录制");val t=event.text.toString();val ns=SystemClock.elapsedRealtimeNanos();require(t.isNotBlank()&&t.length<=500){"请输入1–500字事件"}
            work.execute{try{s.event(t,ns);main.post{event.text.clear()};info("事件已保存：$t")}catch(e:Exception){info("事件未保存：${e.message}")}}
        },LinearLayout.LayoutParams(dp(72),dp(48)).apply{leftMargin=dp(8)});task.addView(eventBox)
        val nav=LinearLayout(this).apply{gravity=Gravity.CENTER;setPadding(dp(14),dp(8),dp(14),dp(8));setBackgroundColor(Color.WHITE)}
        listOf("采集" to {pageScroll.smoothScrollTo(0,0)},"记录" to {history()},"设置" to {settings()}).forEach{(title,fn)->nav.addView(action(title,fn=fn),LinearLayout.LayoutParams(0,dp(48),1f).apply{leftMargin=dp(4);rightMargin=dp(4)})};root.addView(nav)
        buildSettings();link=engine.link;updateControls()
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED&&!getPreferences(MODE_PRIVATE).getBoolean("notification_asked",false)){
            getPreferences(MODE_PRIVATE).edit().putBoolean("notification_asked",true).apply();requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),301)
        }
    }
    private fun showText(title:String,text:String){val view=label(text,14f).apply{setPadding(dp(16),dp(8),dp(16),dp(8));setTextIsSelectable(true)};AlertDialog.Builder(this).setTitle(title).setView(ScrollView(this).apply{addView(view)}).setPositiveButton("关闭",null).show()}
    private fun modelSettings(){
        check(engine.longTask==null){"请等长程任务的模型请求全部结束，再修改模型配置"}
        val prefs=getSharedPreferences("model_service",MODE_PRIVATE)
        val provider=prefs.getString("provider","qwen").orEmpty()
        val isQwen=provider=="qwen"
        val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(8),dp(18),dp(8));setBackgroundColor(Color.WHITE)}
        val help=label("千问：图片按顺序发送；视频直接上传MP4，有声视频同时分析成片声音。不再先做语音转写。",13f);box.addView(help)
        val protocol=Spinner(this).apply{adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,listOf("阿里云千问 Omni（北京）","OpenAI Responses","自定义 Chat Completions"));setSelection(if(isQwen)0 else if(prefs.getBoolean("responses",true))1 else 2)};box.addView(protocol)
        box.addView(label("服务基础地址",14f))
        val base=field("HTTPS Base URL").apply{setText(if(isQwen)if(prefs.contains("provider"))prefs.getString("base_url",QwenInputs.BASE)else QwenInputs.BASE else prefs.getString("base_url",GptAnalysis.BASE))};box.addView(base)
        box.addView(label("模型名称",14f))
        val model=field("模型名称").apply{setText(if(isQwen)QwenInputs.MODEL else prefs.getString("model",GptAnalysis.VISION))};box.addView(model)
        val speechLabel=label("语音转写模型（仅OpenAI／兼容模式使用）",13f);box.addView(speechLabel)
        val speech=field("语音转写模型").apply{setText(prefs.getString("transcribe_model",GptAnalysis.TRANSCRIBE))};box.addView(speech)
        box.addView(action("使用千问北京默认配置"){protocol.setSelection(0);base.setText(QwenInputs.BASE);model.setText(QwenInputs.MODEL)})
        val key=field("API Key（仅本次进程有效）").apply{inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD;setText(ModelGateway.apiKey);isSaveEnabled=false};box.addView(key)
        box.addView(label("填写北京地域的百炼Key，勿填阿里云AccessKey。Key仅保留在内存，进程退出后需重新输入；切换服务时重新填写。保存配置不请求模型。",12f))
        box.addView(label("请在百炼开启“免费额度用完即停”。这里只上传你主动选择的记录；App不能代替平台控制费用。",12f))
        var previous=protocol.selectedItemPosition
        fun refreshProvider(){val qwen=protocol.selectedItemPosition==0;speech.visibility=if(qwen)View.GONE else View.VISIBLE;speechLabel.visibility=speech.visibility;help.text=if(qwen)"千问：图片按顺序发送；视频直接上传MP4，有声视频同时分析成片声音。" else "OpenAI／兼容：视频抽帧，有声实验先转写语言，再与画面分析；服务需支持所选接口。"}
        refreshProvider()
        protocol.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
            override fun onNothingSelected(p:AdapterView<*>?){}
            override fun onItemSelected(p:AdapterView<*>?,v:View?,position:Int,id:Long){
                if(position!=previous){base.setText(if(position==0)QwenInputs.BASE else GptAnalysis.BASE);model.setText(if(position==0)QwenInputs.MODEL else GptAnalysis.VISION);key.text.clear();previous=position};refreshProvider()
            }
        }
        val dialog=AlertDialog.Builder(this).setTitle("模型服务").setView(ScrollView(this).apply{addView(box)}).setNegativeButton("取消",null).setNeutralButton("清除配置"){_,_->prefs.edit().clear().apply();ModelGateway.apiKey=""}.setPositiveButton("保存",null).create()
        dialog.setOnShowListener{dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{runCatching{
            val address=base.text.toString().trim();val selectedModel=model.text.toString().trim();val secret=key.text.toString().trim();val qwen=protocol.selectedItemPosition==0
            ModelGateway.validate(address,selectedModel);if(qwen)require(selectedModel==QwenInputs.MODEL){"请选择qwen3.8-omni-flash，不是realtime型号"}else ModelGateway.validate(address,speech.text.toString().trim())
            require(secret.none{it.isWhitespace()}){"Key不能包含空白字符"}
            prefs.edit().putString("provider",if(qwen)"qwen" else "other").putString("base_url",address).putString("model",selectedModel).putString("transcribe_model",speech.text.toString().trim()).putBoolean("responses",protocol.selectedItemPosition==1).apply()
            ModelGateway.apiKey=secret;Toast.makeText(this,"已保存，未发送请求",Toast.LENGTH_SHORT).show();dialog.dismiss()
        }.onFailure{Toast.makeText(this,it.message,Toast.LENGTH_LONG).show()}}};dialog.show()
    }
    private fun reportReady(dir:File){check(dir.isDirectory){"记录已删除"};check(session?.dir!=dir&&!saving&&!GptAnalysis.isBusy(dir)){"请等待录制、保存和分析完成"}}
    private fun multiline(hintText:String,value:String)=field(hintText).apply{setSingleLine(false);minLines=2;maxLines=8;gravity=Gravity.TOP;setText(value)}
    private fun experimentReport(dir:File,initialPage:String="overview"){
        reportReady(dir)
        val r=ExperimentReport.load(dir);val pages=ReportPages.groups(r)
        val root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),0)}
        val tabs=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
        val tabScroll=HorizontalScrollView(this).apply{isHorizontalScrollBarEnabled=false;addView(tabs)}
        root.addView(tabScroll)
        val body=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        val scroll=ScrollView(this).apply{isFillViewport=true;addView(body)}
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        val dialog=AlertDialog.Builder(this).setTitle("评估报告").setView(root).setPositiveButton("关闭",null).create()
        val choices=listOf("overview" to "总览")+pages.map{it.id to it.title}
        val buttons=mutableListOf<Button>()
        fun openPage(id:String){
            body.removeAllViews();scroll.scrollTo(0,0)
            choices.forEachIndexed{i,choice->buttons[i].apply{
                isSelected=choice.first==id
                setTextColor(if(isSelected)Color.WHITE else accent)
                background=GradientDrawable().apply{setColor(if(isSelected)accent else Color.rgb(235,244,240));cornerRadius=dp(18).toFloat()}
            }}
            if(id=="overview"){
                body.addView(label(ExperimentReport.summary(r),14f))
                body.addView(label("顶部横向切换评估组，每页只显示这一组的条件和回答。查看已有结果不消耗模型额度。",13f))
                body.addView(action("填写实际场景与步骤"){dialog.dismiss();editTruth(dir){experimentReport(dir,id)}})
                val truth=r.getJSONObject("ground_truth")
                if(truth.length()>0)body.addView(label("实际任务：${truth.optString("task")}\n实际步骤：${truth.optString("steps")}",14f))
                if(pages.isEmpty())body.addView(label("尚无评估结果，可在任务详情用源录像新建评估组。",14f))
                pages.forEach{page->body.addView(action("${page.title} · ${page.runs.count{it.getJSONObject("response").length()>0}}次回答"){buttons[choices.indexOfFirst{it.first==page.id}].performClick()})}
                body.addView(action("导出全部评估报告 ZIP",true){reportReady(dir);reportExportDir=dir;startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip").putExtra(Intent.EXTRA_TITLE,"${dir.name}-report.zip"),201)})
                body.addView(label("包含源录像、音频、IMU及全部评估组，不只导出当前页面。",12f))
                if(r.getJSONArray("warnings").length()>0)body.addView(action("查看证据提示"){showText("证据提示",r.getJSONArray("warnings").toString(2))})
            }else{
                val page=pages.first{it.id==id};val c=page.condition;val timeline=page.timeline
                body.addView(label(page.title,20f))
                if(c.length()>0){
                    val kind=LongInput.entries.find{it.name==c.optString("input")}?.label?:c.optString("input","未知模式")
                    val clip=if(c.optString("input")=="IMAGE")"" else " · 每段${c.optLong("clip_ms",timeline.optLong("clip_ms",6000))/1000}秒"
                    val gap=if(c.optString("interval_mode")=="GAP")" · 段间留空${c.optLong("interval_value_ms")/1000}秒" else ""
                    body.addView(label("$kind$clip · 起点间隔${c.optLong("period_ms")/1000}秒$gap · ${if(c.optBoolean("carry_history"))"携带历史" else "不携带历史"}",14f))
                    body.addView(label("任务目标：${c.optString("goal",timeline.optString("goal"))}",14f))
                    if(c.has("created_at_ms"))body.addView(label(java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",java.util.Locale.getDefault()).format(java.util.Date(c.optLong("created_at_ms"))),12f))
                }
                val segments=timeline.optJSONArray("segments")
                val count=segments?.length()?:page.runs.size
                body.addView(label("已保存 $count 个样本 · ${page.runs.count{it.getJSONObject("response").length()>0}} 次回答",13f))
                val group=if(page.id=="live")dir else File(dir,page.id)
                if(page.id!="legacy"&&LongTaskResume.available(group))body.addView(action("继续未完成评估",true){
                    AlertDialog.Builder(this).setTitle("继续本组评估？").setMessage("跳过已有成功回答，按原模式、间隔与目标处理失败或未发送的样本，结果保存在当前组。此前成功回答会按本组历史设置恢复。\n\n不会重新录制或自动修改采样条件。超时请求可能已在服务端处理，重发可能再次计费。素材缺失或不完整的窗口不发送；续评再次失败时停止，需手动继续。")
                        .setNegativeButton("取消",null).setPositiveButton("继续评估"){_,_->runCatching{reportReady(dir);engine.resumeEvaluation(dir,group);dialog.dismiss();updateControls();Toast.makeText(this,"已开始续评，完成后回本组查看",Toast.LENGTH_LONG).show()}.onFailure{Toast.makeText(this,"未能续评：${it.message}",Toast.LENGTH_LONG).show()}}.show()
                })
                if(segments!=null)body.addView(action("采样时间与发送状态"){showText("${page.title} · 时间线",(0 until segments.length()).joinToString("\n\n"){i->val e=segments.getJSONObject(i);"样本 ${e.optInt("index")} · %.3f秒".format(e.optLong("start_ms")/1000.0)+"\n状态：${e.optString("state")}\n${e.optString("note")}"})})
                if(page.runs.isEmpty())body.addView(label("本组尚无请求记录，请查看采样时间与发送状态。",14f))
                page.runs.forEachIndexed{i,run->
                    val response=run.getJSONObject("response");val attempt=run.getJSONObject("attempt")
                    val time=if(run.has("window_start_ms"))"%.1f–%.1f秒".format(run.optLong("window_start_ms")/1000.0,run.optLong("window_end_ms")/1000.0) else "第${i+1}次分析"
                    val card=section(body,"$time · ${if(response.length()>0)"已回答" else "未成功"}")
                    val answer=response.optString("answer",attempt.optString("error","本次没有成功回答"))
                    card.addView(label(answer.take(160)+(if(answer.length>160)"…" else ""),14f))
                    card.addView(action("查看完整${if(response.length()>0)"回答" else "错误"}"){showText("${page.title} · $time",answer)})
                    card.addView(label(TokenUsage.text(response.optJSONObject("usage")),12f))
                    val evaluation=run.getJSONObject("evaluation")
                    card.addView(label(if(evaluation.length()==0)"尚未填写人工评价" else "人工评价已保存：${evaluation.optString("notes")}",12f))
                    if(response.length()>0)card.addView(action("评价这次回答"){dialog.dismiss();editRunEvaluation(dir,run){experimentReport(dir,id)}})
                    card.addView(action("查看该次输入与请求"){showText("输入与请求",run.getJSONObject("input").toString(2)+"\n"+attempt.toString(2))})
                }
            }
        }
        choices.forEach{(id,title)->
            val button=action(title){openPage(id)}.apply{minWidth=dp(88);minimumHeight=dp(40);textSize=13f;contentDescription="切换到$title"}
            buttons.add(button);tabs.addView(button,LinearLayout.LayoutParams(-2,dp(44)).apply{setMargins(0,0,dp(8),0)})
        }
        val selected=initialPage.takeIf{id->choices.any{it.first==id}}?:"overview"
        openPage(selected);dialog.show()
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT)
        tabScroll.post{val selectedTab=buttons[choices.indexOfFirst{it.first==selected}];tabScroll.smoothScrollTo(selectedTab.left,0)}
    }
    private fun editTruth(dir:File,done:()->Unit){
        val old=ExperimentReport.load(dir).getJSONObject("ground_truth")
        val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(8))}
        box.addView(label("请根据原视频填写真实发生的事。未观察到的内容留空，不用猜测。步骤可标注秒数。",13f))
        val fields=listOf("scene" to "实际场景","task" to "实际任务","steps" to "实际动作步骤（按顺序，可写时间）","observed_next_step" to "片段后实际发生的下一步（若观察到）","notes" to "其他说明")
        val edits=fields.map{(key,title)->box.addView(label(title,14f));multiline(title,old.optString(key)).also{box.addView(it)}}
        AlertDialog.Builder(this).setTitle("实际情况（人工填写）").setView(ScrollView(this).apply{addView(box)}).setNegativeButton("取消",null).setPositiveButton("保存"){_,_->runCatching{
            reportReady(dir);val value=JSONObject();fields.forEachIndexed{i,(key,_)->require(edits[i].text.length<=10000){"单项最多10000字"};value.put(key,edits[i].text.toString())};ExperimentReport.saveTruth(dir,value);PcSync.queue(this,dir);done()
        }.onFailure{info("保存失败：${it.message}")}}.show()
    }
    private fun editRunEvaluation(dir:File,run:JSONObject,done:()->Unit){
        val old=run.getJSONObject("evaluation");val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(8))}
        box.addView(label("只评价这一次回答。预测是否合理，与后续实际是否发生分开判断；没有证据请选择无法判断。",13f))
        box.addView(label(run.getJSONObject("response").optString("answer"),13f))
        val choices=listOf("未评价","正确／合理","部分正确","错误／不合理","无法判断")
        val fields=listOf("scene_accuracy" to "场景识别","task_accuracy" to "任务识别","step_decomposition" to "步骤完整性与顺序","next_step_plausibility" to "下一步预测合理性","next_step_observed_accuracy" to "与实际下一步是否一致")
        val picks=fields.map{(key,title)->box.addView(label(title,14f));Spinner(this).also{it.adapter=ArrayAdapter(this,android.R.layout.simple_spinner_dropdown_item,choices);it.setSelection(choices.indexOf(old.optString(key)).coerceAtLeast(0));box.addView(it)}}
        val notes=multiline("遗漏、虚构内容、顺序错误及依据",old.optString("notes"));box.addView(notes)
        AlertDialog.Builder(this).setTitle("评价该次回答").setView(ScrollView(this).apply{addView(box)}).setNegativeButton("取消",null).setPositiveButton("保存"){_,_->runCatching{
            reportReady(dir);require(notes.text.length<=10000);val value=JSONObject().put("notes",notes.text.toString());fields.forEachIndexed{i,(key,_)->value.put(key,choices[picks[i].selectedItemPosition])};ExperimentReport.saveEvaluation(dir,run.getString("id"),value);PcSync.queue(this,dir);done()
        }.onFailure{info("保存失败：${it.message}")}}.show()
    }
    private fun pcSyncSettings(){
        val prefs=PcSync.prefs(this);val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(8))}
        box.addView(label(if(prefs.getString("url","").orEmpty().startsWith("http://127.0.0.1"))"当前使用USB同步。保持数据线连接、USB调试开启，并运行电脑同步程序；无需手机与电脑在同一Wi-Fi。" else "先在电脑运行 start-sync.cmd，复制配对码到这里。无线模式需手机和电脑在同一可信Wi-Fi；传输不经云端。",13f))
        val code=field("http://电脑IP:8766|配对码").apply{inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD;isSaveEnabled=false;val url=prefs.getString("url","").orEmpty();if(url.isNotBlank())setText(url+"|"+prefs.getString("token",""))};box.addView(code)
        val enabled=CheckBox(this).apply{text="开启自动同步新记录及后续回答、评价";isChecked=prefs.getBoolean("enabled",false)};box.addView(enabled)
        val message=label("电脑：${prefs.getString("url","未配对")}\n后台重试由系统安排，通常至少15分钟；回到 App 也会重试。强制停止后需重新打开 App。",13f);box.addView(message)
        fun save(){PcSync.configure(this,code.text.toString(),enabled.isChecked)}
        box.addView(action("保存并测试连接"){save();work.execute{val result=runCatching{PcSync.ping(this)}.getOrElse{"连接失败：${it.message}。请检查电脑接收程序、Wi-Fi和防火墙。"};main.post{if(!isDestroyed)message.text=result};PcSync.retry(this)}})
        box.addView(action("重试待同步记录"){save();PcSync.retry(this);message.text="已安排重试，可在各条记录中查看同步状态"})
        box.addView(action("同步已有的全部记录"){save();check(enabled.isChecked){"请先开启同步"};AlertDialog.Builder(this).setTitle("同步已有记录？").setMessage("将全部已保存记录的视频、声音、IMU、模型回答及人工评价上传到配对电脑。额外原始传输包不上传；手机文件不会删除。")
            .setNegativeButton("取消",null).setPositiveButton("同步"){_,_->PcSync.retry(this,true);message.text="已加入同步队列"}.show()})
        val dirs=captures.listFiles()?.filter{it.isDirectory}.orEmpty();val states=dirs.map{runCatching{JSONObject(File(it,"pc-sync.json").readText()).optString("state")}.getOrDefault("未同步")}.groupingBy{it}.eachCount()
        box.addView(label("记录状态：$states",12f))
        AlertDialog.Builder(this).setTitle("电脑同步").setView(ScrollView(this).apply{addView(box)}).setNegativeButton("关闭",null).setPositiveButton("保存"){_,_->runCatching{save();PcSync.retry(this)}.onFailure{info("配对未保存：${it.message}")}}.show()
    }
    private fun evaluationSetup(source:File?=null){
        check(session==null&&!saving&&!engine.autoAnalyzing){"请先结束当前录制或评估"}
        val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(8))}
        val oldGoal=if(source==null)name.text.toString()else runCatching{JSONObject(File(source,"long-task.json").readText()).optString("goal")}.getOrDefault("").ifBlank{JSONObject(File(source,"session.json").readText()).optString("title")}
        box.addView(label(if(source==null)"不设录制总时长，手动停止。采集过程中逐次显示AI回答。" else "从这条源录像重新采样，结果保存为独立评估组，不覆盖之前的回答。",13f))
        val goal=multiline("任务目标",oldGoal);box.addView(goal)
        box.addView(label("采样模式",14f))
        val input=Spinner(this).apply{adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,LongInput.entries.map{it.label})};box.addView(input)
        val videoSettings=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        videoSettings.addView(label("每段视频长度（秒，1–60）",14f))
        val length=field("例如：1、3、6、10").apply{contentDescription="每段视频长度";inputType=android.text.InputType.TYPE_CLASS_NUMBER;setText("6")};videoSettings.addView(length)
        videoSettings.addView(label("间隔如何计算",14f))
        val timing=Spinner(this).apply{adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,LongInterval.entries.map{it.label})};videoSettings.addView(timing);box.addView(videoSettings)
        val periodLabel=label("图片采样间隔（秒，1–3600）",14f);box.addView(periodLabel)
        val period=field("例如：1、5、6、12").apply{contentDescription="自定义采样间隔";inputType=android.text.InputType.TYPE_CLASS_NUMBER;setText("6")};box.addView(period)
        val memory=CheckBox(this).apply{text="携带此前回答摘录，跟踪同一任务进展";isChecked=true};box.addView(memory)
        val preview=label("",13f);box.addView(preview)
        fun makePlan():LongPlan {
            val kind=LongInput.entries[input.selectedItemPosition]
            val value=period.text.toString().toLongOrNull()?:error("请输入间隔秒数")
            val mode=if(kind==LongInput.IMAGE)LongInterval.START else LongInterval.entries[timing.selectedItemPosition]
            require(value in (if(mode==LongInterval.GAP)0L else 1L)..3600L){"间隔为${if(mode==LongInterval.GAP)"0" else "1"}–3600秒"}
            val clip=if(kind==LongInput.IMAGE)0L else (length.text.toString().toLongOrNull()?:error("请输入片段长度")).also{require(it in 1..60){"每段长度为1–60秒"}}*1000
            return LongPlan(0,value*1000+(if(mode==LongInterval.GAP)clip else 0),kind,memory.isChecked,clip,mode,value*1000)
        }
        fun refreshPreview(){
            val imageMode=input.selectedItemPosition==0;videoSettings.visibility=if(imageMode)View.GONE else View.VISIBLE
            periodLabel.text=if(imageMode)"图片采样间隔（秒，1–3600）" else if(timing.selectedItemPosition==1)"段间留空（秒，0–3600）" else "相邻片段起点间隔（秒，1–3600）"
            preview.text=runCatching{"采样示例：${makePlan().preview()}…"}.getOrElse{it.message?:"请检查时间设置"}
        }
        val listener=object:AdapterView.OnItemSelectedListener{override fun onNothingSelected(p:AdapterView<*>?){};override fun onItemSelected(p:AdapterView<*>?,v:View?,position:Int,id:Long){refreshPreview()}}
        input.onItemSelectedListener=listener;timing.onItemSelectedListener=listener
        val watcher=object:android.text.TextWatcher{override fun beforeTextChanged(s:CharSequence?,a:Int,c:Int,t:Int){};override fun onTextChanged(s:CharSequence?,a:Int,b:Int,c:Int){refreshPreview()};override fun afterTextChanged(e:android.text.Editable?){}}
        length.addTextChangedListener(watcher);period.addTextChangedListener(watcher);refreshPreview()
        box.addView(label("单段长度受文件大小限制；超限会保留素材并提示，不自动改成其他模态。先用1–10秒试验较方便。不完整末段不发送。",12f))
        box.addView(label(if(source==null)"模型慢时最多保留一个待发送窗口，其余标记跳过，完整源录像仍保留，录后可重新评估。眼镜到手机仍持续采集，不代表间歇省电。" else "每个窗口按顺序等候回答，不因响应慢跳过。视频窗口按10fps从源录像重建；有声模式使用同一源记录的眼镜录音。",12f))
        AlertDialog.Builder(this).setTitle(if(source==null)"录制并实时理解" else "同源录像新建评估组").setView(ScrollView(this).apply{addView(box)}).setNegativeButton("取消",null).setPositiveButton("下一步"){_,_->runCatching{
            val plan=makePlan();val kind=plan.input
            val title=goal.text.toString().trim();require(title.isNotEmpty()&&title.length<=500){"任务目标请填写1–500字"}
            val count=if(source==null)"每小时最多约${(3600000+plan.periodMs-1)/plan.periodMs}次请求，手动停止录制。" else "本组约${(VideoReplay.sourceDurationMs(source)+plan.periodMs-1)/plan.periodMs}个窗口，每次请求可能计费。"
            AlertDialog.Builder(this).setTitle("确认${if(source==null)"录制与AI发送" else "新建评估组"}").setMessage("目标：$title\n${kind.label}${if(kind==LongInput.IMAGE)"" else "，每段${plan.clipMs/1000}秒"}，起点间隔${plan.periodMs/1000}秒。\n采样：${plan.preview()}…\n$count\n${if(plan.history)"携带此前最多4次回答摘录。" else "不携带历史。"}可能消耗模型额度；可停止后续发送。完整录像不上传模型。")
                .setNegativeButton("取消",null).setPositiveButton("开始"){_,_->runCatching{if(source==null)engine.startLongTask(title,frameRotation(),audioAdvanceMs,plan)else engine.startReplay(source,plan,title);updateControls()}.onFailure{info("未能启动：${it.message}")}}.show()
        }.onFailure{info("设置有误：${it.message}")}}.show()
    }
    private fun installGlasses(){
        check(session==null&&!saving&&!engine.autoAnalyzing){"请先停止并保存录制"}
        work.execute{try{val f=File(filesDir,"rokid-glasses.apk");assets.open("rokid-glasses.apk").use{input->f.outputStream().use{input.copyTo(it)}};main.post{runCatching{link.install(f)}.onFailure{info("安装请求失败：${it.message}")}}}catch(e:Exception){info("无法读取眼镜安装包：${e.message}")}}
    }
    private fun buildSettings(){
        settingsBody=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(14),dp(6),dp(14),dp(8))}
        val connection=section(settingsBody,"眼镜连接")
        connection.addView(action("授权并连接官方服务"){check(session==null&&!saving&&!engine.autoAnalyzing){"请先结束任务"};link.authorize(this)})
        connection.addView(action("安装 / 更新眼镜程序"){installGlasses()});settingsStatus=label("首次使用先授权并安装，随后回采集页连接眼镜。",13f);connection.addView(settingsStatus)
        val services=section(settingsBody,"模型与电脑")
        services.addView(action("配置模型服务"){modelSettings()});services.addView(action("电脑同步 / 状态"){pcSyncSettings()})
        services.addView(label("当前电脑连接采用已配对地址；USB模式请保持数据线与电脑接收程序运行。",12f))
        advancedBody=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(8))}
        val prefs=getSharedPreferences("display",MODE_PRIVATE);selectedRotation=prefs.getInt("rotation",-1);val choices=listOf(-1,0,90,180,270)
        advancedBody.addView(label("画面方向",14f));rotationChoice=Spinner(this).apply{adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,listOf("自动","不旋转","顺时针90°","旋转180°","顺时针270°"));setSelection(choices.indexOf(selectedRotation).coerceAtLeast(0));onItemSelectedListener=object:AdapterView.OnItemSelectedListener{override fun onNothingSelected(p:AdapterView<*>?){};override fun onItemSelected(p:AdapterView<*>?,v:View?,position:Int,id:Long){selectedRotation=choices[position];prefs.edit().putInt("rotation",selectedRotation).apply()}}};advancedBody.addView(rotationChoice)
        advancedBody.addView(label("声音提前量",14f));audioAdvanceMs=prefs.getInt("audio_advance_ms",400).coerceIn(0,1000);syncChoice=Spinner(this).apply{adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,(0..20).map{"${it*50} 毫秒"});setSelection(audioAdvanceMs/50);onItemSelectedListener=object:AdapterView.OnItemSelectedListener{override fun onNothingSelected(p:AdapterView<*>?){};override fun onItemSelected(p:AdapterView<*>?,v:View?,position:Int,id:Long){audioAdvanceMs=position*50;prefs.edit().putInt("audio_advance_ms",audioAdvanceMs).apply()}}};advancedBody.addView(syncChoice)
        advancedBody.addView(label("当前音画已校准为400毫秒，通常无需修改。采集保持眼镜黑屏；手机后台或锁屏可继续录制。",12f))
        advancedBody.addView(action("复制诊断报告"){copyReport()})
        settingsBody.addView(action("高级设置"){(advancedBody.parent as? ViewGroup)?.removeView(advancedBody);val scroll=ScrollView(this).apply{addView(advancedBody)};AlertDialog.Builder(this).setTitle("高级设置").setView(scroll).setPositiveButton("完成",null).create().apply{setOnDismissListener{scroll.removeView(advancedBody)};show()}})
        settingsBody.addView(label("Rokid Capture 0.13.0",12f))
    }
    private fun settings(){
        (settingsBody.parent as? ViewGroup)?.removeView(settingsBody)
        val scroll=ScrollView(this).apply{addView(settingsBody)}
        val dialog=AlertDialog.Builder(this).setTitle("设置").setView(scroll).setPositiveButton("完成",null).create();dialog.setOnDismissListener{scroll.removeView(settingsBody)};dialog.show()
    }
    private fun copyReport(){
        val text="Rokid 采集 0.13.0\n手机：${Build.MODEL} / Android ${Build.VERSION.RELEASE}\n视频=$videos，音频字节=$audio，加速度=$acc，陀螺仪=$gyro\n音源=$audioMode；峰值=$audioPeak；声音提前=${audioAdvanceMs}ms；估计画面延迟=${videoLatencyMs}ms\n画面旋转=${frameRotation()}°\n$latestStatus\n$report"
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Rokid 检测报告",text));Toast.makeText(this,"已复制诊断报告",Toast.LENGTH_SHORT).show()
    }
    @Deprecated("SDK callback") override fun onActivityResult(requestCode:Int,resultCode:Int,intent:Intent?){super.onActivityResult(requestCode,resultCode,intent)
        if(requestCode==100)runCatching{link.result(resultCode,intent)}.onFailure{info("授权结果处理失败：${it.message}")}
        if(requestCode==201&&resultCode==RESULT_OK){val uri=intent?.data?:return;val dir=reportExportDir?:return;reportExportDir=null
            work.execute{try{check(!saving&&session?.dir!=dir){"正在采集或保存"};contentResolver.openOutputStream(uri,"w")!!.use{ExperimentReport.export(dir,it)};info("实验报告导出成功，未请求模型")}catch(e:Exception){info("报告导出失败：${e.message}")}}
        }
        if(requestCode==200&&resultCode==RESULT_OK){val uri=intent?.data?:return;val dir=exportDir?:return
            work.execute{try{contentResolver.openOutputStream(uri,"w")!!.use{output->ZipOutputStream(BufferedOutputStream(output)).use{zip->dir.walkTopDown().filter{it.isFile&&!it.name.endsWith(".tmp")}.forEach{file->zip.putNextEntry(ZipEntry(file.relativeTo(dir).invariantSeparatorsPath));file.inputStream().use{it.copyTo(zip)};zip.closeEntry()}}};info("导出成功，原文件仍保留")}catch(e:Exception){info("导出失败：${e.message}")}}
        }
    }
    private fun startPreview(){engine.startPreview();updateControls()}
    private fun handlePacket(p:Packet){
        val now=SystemClock.elapsedRealtime()
        if(p.kind==Wire.VIDEO&&now-lastPreview>=30&&previewQueued.compareAndSet(false,true)){lastPreview=now;val original=BitmapFactory.decodeByteArray(p.bytes,0,p.bytes.size);val b=original?.let{FrameOrientation.rotate(it,frameRotation())};if(original!=null&&b!==original)original.recycle();main.post{try{b?.let{image.setImageBitmap(it)}}finally{previewQueued.set(false)}}}
        if(now-lastUi>=250){lastUi=now
            val elapsed=((now-started)/1000).coerceAtLeast(1)
            val summary="画面 ${videos/elapsed} fps    声音 ${if(audio>0)"已接收" else "等待"}    IMU ${if(acc>0&&gyro>0)"已接收" else "等待"}"
            main.post{data.text=summary;updateControls()}
        }
    }
    private fun finishRecording(){engine.finishRecording();updateControls()}
    private fun stopPreview(){connectRequested=false;openingGlasses=false;engine.stopPreview();updateControls()}
    private fun history(){
        check(!saving){"正在保存，请稍候"}
        val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(14),dp(8),dp(14),dp(8))}
        val query=field("搜索任务名、事件或日期");box.addView(query)
        val selected=linkedSetOf<File>();val summary=label("",13f);box.addView(summary)
        val remove=action("删除选中记录"){};remove.setTextColor(Color.rgb(177,61,63));box.addView(remove)
        val rows=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL};val scroll=ScrollView(this);scroll.addView(rows);box.addView(scroll,LinearLayout.LayoutParams(-1,dp(350)))
        fun size(dir:File)=dir.walkTopDown().filter{it.isFile}.sumOf{it.length()}
        fun meter(){summary.text="已选 ${selected.size} 条 · %.1f MB".format(selected.sumOf{size(it)}/1048576.0);remove.isEnabled=selected.isNotEmpty()}
        fun load(){rows.removeAllViews();selected.clear();meter()
            captures.listFiles()?.filter{it.isDirectory&&it!=session?.dir}?.sortedByDescending{it.name}?.forEach{dir->
                runCatching{val m=JSONObject(File(dir,"session.json").readText());val date=java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",java.util.Locale.getDefault()).format(java.util.Date(m.getLong("created_at_ms")));val hay=m.optString("title")+m.optJSONArray("events")?.toString().orEmpty()+date
                    if(hay.contains(query.text.toString().trim(),true)){
                        val row=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
                        row.addView(CheckBox(this).apply{contentDescription="选择 ${m.optString("title")} $date";setOnCheckedChangeListener{_,checked->if(checked)selected.add(dir) else selected.remove(dir);meter()}})
                        row.addView(action(""){}.apply{text="${m.optString("title")}\n$date · %.1f MB".format(size(dir)/1048576.0);setOnClickListener{detail(dir,m){load()}}},LinearLayout.LayoutParams(0,-2,1f));rows.addView(row)
                    }
                }
            }
            if(rows.childCount==0)rows.addView(label("没有匹配记录"))
        }
        remove.setOnClickListener{
            val targets=selected.toList();if(targets.isEmpty())return@setOnClickListener
            if(targets.any{GptAnalysis.isBusy(it)||PcSync.isBusy(it)}){Toast.makeText(this,"选中记录正在分析或同步，请完成后再删除",Toast.LENGTH_LONG).show();return@setOnClickListener}
            AlertDialog.Builder(this).setTitle("删除 ${targets.size} 条记录？").setMessage("将删除所选记录的全部视频、音频、IMU 和事件，约 %.1f MB。删除后无法恢复，已导出或分享的副本不受影响。".format(targets.sumOf{size(it)}/1048576.0))
                .setNegativeButton("取消",null).setPositiveButton("删除"){_,_->
                    if(saving){Toast.makeText(this,"正在保存，请稍后再删除",Toast.LENGTH_SHORT).show();return@setPositiveButton}
                    remove.isEnabled=false
                    work.execute{var deleted=0;var failed=0
                        targets.forEach{dir->try{if(!GptAnalysis.isBusy(dir)&&!PcSync.isBusy(dir)&&CaptureRecords.delete(captures,dir,session?.dir))deleted++ else failed++}catch(e:Exception){failed++}}
                        main.post{Toast.makeText(this,"已删除 $deleted 条"+if(failed>0)"，$failed 条未删除" else "",Toast.LENGTH_LONG).show();load()}
                    }
                }.show()
        }
        query.addTextChangedListener(object:android.text.TextWatcher{override fun beforeTextChanged(s:CharSequence?,a:Int,c:Int,t:Int){};override fun onTextChanged(s:CharSequence?,a:Int,b:Int,c:Int){load()};override fun afterTextChanged(e:android.text.Editable?){}});load()
        AlertDialog.Builder(this).setTitle("任务记录").setView(box).setNegativeButton("关闭",null).show()
    }
    private fun detail(dir:File,m:JSONObject,afterChange:(()->Unit)?=null){
        val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(8))}
        lateinit var dialog:AlertDialog
        val errors=m.optJSONArray("errors");if(errors!=null&&errors.length()>0)box.addView(action("查看采集提示"){showText("采集提示",errors.toString(2))})
        box.addView(label("${m.optLong("duration_ms")/1000}秒 · 视频${m.optInt("video_frames")}帧 · IMU ${m.optInt("imu_samples")}条",14f))
        box.addView(action("修改任务名称"){val edit=field("任务名称").apply{setText(m.optString("title"))};AlertDialog.Builder(this).setTitle("修改任务名称").setView(edit).setNegativeButton("取消",null).setPositiveButton("保存"){_,_->runCatching{
            RecordNames.rename(captures,dir,edit.text.toString(),session?.dir);m.put("title",edit.text.toString().trim());PcSync.queue(this,dir);afterChange?.invoke();dialog.dismiss();detail(dir,m,afterChange)
        }.onFailure{info("改名失败：${it.message}")}}.show()})
        val video=File(dir,m.optString("video_file","missing"))
        if(video.isFile){box.addView(action("播放源录像"){play(video,0)});box.addView(action("用这条录像新建评估组"){evaluationSetup(dir)})}
        box.addView(action("评估报告与各组回答"){experimentReport(dir)})
        box.addView(label(TokenUsage.summary(dir),12f))
        box.addView(action("同步此任务到电脑"){check(PcSync.prefs(this).getBoolean("enabled",false)){"请先在设置配对并开启电脑同步"};PcSync.queue(this,dir);Toast.makeText(this,"已加入同步队列",Toast.LENGTH_SHORT).show()})
        val sync=File(dir,"pc-sync.json");if(sync.isFile)box.addView(action("电脑同步状态"){showText("同步状态",sync.readText())})
        box.addView(action("打包源录像与全部评估 ZIP"){reportReady(dir);reportExportDir=dir;startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip").putExtra(Intent.EXTRA_TITLE,"${dir.name}-report.zip"),201)})
        box.addView(label("包含同一源录像、全部结果组、原始回答、用量及人工评价。历史记录可在记录列表勾选删除。",12f))
        dialog=AlertDialog.Builder(this).setTitle(m.optString("title")).setView(ScrollView(this).apply{addView(box)}).setNegativeButton("关闭",null).create();dialog.show()
    }
    private fun play(file:File,seek:Long){val view=VideoView(this);val d=AlertDialog.Builder(this).setView(view).setNegativeButton("关闭",null).create();view.setVideoPath(file.path);view.setMediaController(MediaController(this));view.setOnPreparedListener{it.seekTo(seek.coerceIn(0,(it.duration-1).coerceAtLeast(0).toLong()).toInt());it.start()};view.setOnErrorListener{_,a,b->info("播放失败：$a / $b");true};d.setOnDismissListener{view.stopPlayback()};d.show()}
    override fun onStart(){super.onStart();LongTaskRun.recover(this);PcSync.schedule(this);PcSync.retry(this);foreground=true;engine.observer=captureObserver;status.text=engine.lastMessage;updateControls()}
    override fun onStop(){foreground=false;if(engine.observer===captureObserver)engine.observer=null;super.onStop()}
    override fun onDestroy(){if(engine.observer===captureObserver)engine.observer=null;work.shutdown();super.onDestroy()}
}

package org.aixr.rokid.phone

import android.graphics.Bitmap
import android.media.*
import android.opengl.*
import android.os.SystemClock
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Full recording and live windows share the default EGL display. */
private object EncoderDisplay {
    private var users=0
    private var display=EGL14.EGL_NO_DISPLAY
    @Synchronized fun acquire():EGLDisplay {
        if(users==0){display=EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);check(display!=EGL14.EGL_NO_DISPLAY);val version=IntArray(2);check(EGL14.eglInitialize(display,version,0,version,1))}
        users++;return display
    }
    @Synchronized fun release(value:EGLDisplay){check(users>0&&value==display);users--;if(users==0){EGL14.eglTerminate(display);display=EGL14.EGL_NO_DISPLAY}}
}

/** Upload RGB to an encoder surface. GPU conversion avoids per-pixel Kotlin YUV loops. */
class VideoWriter(val file:File,private val width:Int,private val height:Int):AutoCloseable {
    private val codec=MediaCodec.createEncoderByType("video/avc")
    private val mux=MediaMuxer(file.path,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private var track=-1;private var started=false;private var closed=false
    private var surface:Surface?=null
    private var display=EGL14.EGL_NO_DISPLAY
    private var context=EGL14.EGL_NO_CONTEXT
    private var window=EGL14.EGL_NO_SURFACE
    private var program=0;private var texture=0
    private val vertices=ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply{put(floatArrayOf(-1f,-1f,1f,-1f,-1f,1f,1f,1f));position(0)}
    private val uv=ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply{put(floatArrayOf(0f,1f,1f,1f,0f,0f,1f,0f));position(0)}
    var firstNs=0L;private set
    var lastUs=0L;private set
    var frames=0;private set
    init {
        require(width%2==0&&height%2==0)
        try{
            codec.configure(MediaFormat.createVideoFormat("video/avc",width,height).apply{
                setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE,2_500_000);setInteger(MediaFormat.KEY_FRAME_RATE,30);setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
            },null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface=codec.createInputSurface();codec.start();initGl();unbind()
        }catch(e:Exception){release();throw e}
    }
    private fun initGl(){
        display=EncoderDisplay.acquire()
        val configs=arrayOfNulls<EGLConfig>(1);val count=IntArray(1)
        check(EGL14.eglChooseConfig(display,intArrayOf(EGL14.EGL_RED_SIZE,8,EGL14.EGL_GREEN_SIZE,8,EGL14.EGL_BLUE_SIZE,8,EGL14.EGL_ALPHA_SIZE,8,EGL14.EGL_RENDERABLE_TYPE,EGL14.EGL_OPENGL_ES2_BIT,0x3142,1,EGL14.EGL_NONE),0,configs,0,1,count,0)&&count[0]>0){"没有可录制 EGL 配置"}
        context=EGL14.eglCreateContext(display,configs[0],EGL14.EGL_NO_CONTEXT,intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE),0)
        window=EGL14.eglCreateWindowSurface(display,configs[0],surface,intArrayOf(EGL14.EGL_NONE),0);bind()
        fun shader(type:Int,source:String):Int{val s=GLES20.glCreateShader(type);GLES20.glShaderSource(s,source);GLES20.glCompileShader(s);val ok=IntArray(1);GLES20.glGetShaderiv(s,GLES20.GL_COMPILE_STATUS,ok,0);check(ok[0]!=0){GLES20.glGetShaderInfoLog(s)};return s}
        val vs=shader(GLES20.GL_VERTEX_SHADER,"attribute vec2 aPosition; attribute vec2 aUv; varying vec2 vUv; void main(){gl_Position=vec4(aPosition,0.0,1.0);vUv=aUv;}")
        val fs=shader(GLES20.GL_FRAGMENT_SHADER,"precision mediump float; varying vec2 vUv; uniform sampler2D uTexture; void main(){gl_FragColor=texture2D(uTexture,vUv);}")
        program=GLES20.glCreateProgram();GLES20.glAttachShader(program,vs);GLES20.glAttachShader(program,fs);GLES20.glLinkProgram(program);GLES20.glDeleteShader(vs);GLES20.glDeleteShader(fs)
        val ok=IntArray(1);GLES20.glGetProgramiv(program,GLES20.GL_LINK_STATUS,ok,0);check(ok[0]!=0){GLES20.glGetProgramInfoLog(program)}
        val textures=IntArray(1);GLES20.glGenTextures(1,textures,0);texture=textures[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,texture);GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_LINEAR);GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_CLAMP_TO_EDGE);GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_T,GLES20.GL_CLAMP_TO_EDGE)
    }
    private fun bind(){check(EGL14.eglMakeCurrent(display,window,window,context)){"EGL 编码上下文不可用"}}
    private fun unbind(){EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT)}
    fun write(bitmap:Bitmap,t:Long){
        check(!closed&&bitmap.width==width&&bitmap.height==height);drain(false)
        if(frames==0)firstNs=t
        val pts=((t-firstNs)/1000).coerceAtLeast(if(frames==0)0 else lastUs+1)
        bind()
        try{
            GLES20.glViewport(0,0,width,height);GLES20.glUseProgram(program);GLES20.glActiveTexture(GLES20.GL_TEXTURE0);GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,texture)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D,0,bitmap,0)
            val pos=GLES20.glGetAttribLocation(program,"aPosition");val tex=GLES20.glGetAttribLocation(program,"aUv")
            GLES20.glEnableVertexAttribArray(pos);GLES20.glEnableVertexAttribArray(tex);vertices.position(0);uv.position(0)
            GLES20.glVertexAttribPointer(pos,2,GLES20.GL_FLOAT,false,0,vertices);GLES20.glVertexAttribPointer(tex,2,GLES20.GL_FLOAT,false,0,uv)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program,"uTexture"),0);GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4)
            check(GLES20.glGetError()==GLES20.GL_NO_ERROR){"GPU 视频绘制失败"}
            check(EGLExt.eglPresentationTimeANDROID(display,window,pts*1000));check(EGL14.eglSwapBuffers(display,window)){"视频编码表面提交失败"}
        }finally{unbind()}
        lastUs=pts;frames++;drain(false)
    }
    private fun drain(eos:Boolean){val info=MediaCodec.BufferInfo();val deadline=SystemClock.elapsedRealtime()+5000
        while(true){val ix=codec.dequeueOutputBuffer(info,if(eos)10000 else 0)
            if(ix==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){check(!started);track=mux.addTrack(codec.outputFormat);mux.start();started=true}
            else if(ix>=0){val b=codec.getOutputBuffer(ix)!!;if(info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG!=0)info.size=0
                if(info.size>0){check(started);b.position(info.offset);b.limit(info.offset+info.size);mux.writeSampleData(track,b,info)};codec.releaseOutputBuffer(ix,false);if(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0)return
            }else if(!eos)return
            check(!eos||SystemClock.elapsedRealtime()<deadline){"视频封装超时"}
        }
    }
    override fun close(){if(closed)return;closed=true;try{if(frames>0){codec.signalEndOfInputStream();drain(true)}}finally{release()}}
    private fun release(){
        if(display!=EGL14.EGL_NO_DISPLAY){runCatching{bind();if(texture!=0)GLES20.glDeleteTextures(1,intArrayOf(texture),0);if(program!=0)GLES20.glDeleteProgram(program);unbind()};if(window!=EGL14.EGL_NO_SURFACE)EGL14.eglDestroySurface(display,window);if(context!=EGL14.EGL_NO_CONTEXT)EGL14.eglDestroyContext(display,context);EGL14.eglReleaseThread();EncoderDisplay.release(display)}
        runCatching{surface?.release()};runCatching{codec.stop()};codec.release();try{if(started)mux.stop()}finally{mux.release()}
    }
}

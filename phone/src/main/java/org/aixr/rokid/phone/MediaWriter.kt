package org.aixr.rokid.phone

import android.graphics.Bitmap
import android.media.*
import android.os.SystemClock
import java.io.*
import java.nio.ByteBuffer

class WavWriter(val file:File):AutoCloseable{
    private val f=RandomAccessFile(file,"rw").apply{setLength(0);write(ByteArray(44))}
    var bytes=0L;private set
    var firstNs=0L;private set
    var insertedSilence=0L;private set
    fun write(data:ByteArray,t:Long){
        require(data.size%2==0)
        if(bytes==0L)firstNs=t
        val expected=(t-firstNs)*16000/1_000_000_000
        val gap=expected-bytes/2
        if(gap>320){check(gap<16000*5){"音频中断超过5秒，已保留已有数据"};val silence=ByteArray((gap*2).toInt());f.write(silence);bytes+=silence.size;insertedSilence+=gap}
        check(bytes+data.size<0xfffffff0L){"音频过长"};f.write(data);bytes+=data.size
    }
    override fun close(){f.seek(0);f.writeBytes("RIFF");le((bytes+36).toInt());f.writeBytes("WAVEfmt ");le(16);short(1);short(1);le(16000);le(32000);short(2);short(16);f.writeBytes("data");le(bytes.toInt());f.close()}
    private fun le(i:Int){f.writeInt(Integer.reverseBytes(i))};private fun short(i:Int){f.writeShort(java.lang.Short.reverseBytes(i.toShort()).toInt())}
}

object AudioVideo {
    fun applyGain(data:ByteArray,length:Int,gain:Double){
        require(length in 0..data.size && length%2==0 && gain in 1.0..4.0)
        for(i in 0 until length step 2){val v=((data[i].toInt() and 255) or (data[i+1].toInt() shl 8)).toShort().toInt();val y=(v*gain).toInt().coerceIn(-32768,32767);data[i]=y.toByte();data[i+1]=(y shr 8).toByte()}
    }
    fun encodeAudio(wav:File,out:File,gain:Double=1.0){
        require(gain in 1.0..4.0)
        val codec=MediaCodec.createEncoderByType("audio/mp4a-latm");val mux=MediaMuxer(out.path,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);var started=false;var track=-1
        try{codec.configure(MediaFormat.createAudioFormat("audio/mp4a-latm",16000,1).apply{setInteger(MediaFormat.KEY_AAC_PROFILE,MediaCodecInfo.CodecProfileLevel.AACObjectLC);setInteger(MediaFormat.KEY_BIT_RATE,64000)},null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);codec.start()
            FileInputStream(wav).use{input->check(input.skip(44)==44L);val data=ByteArray(2048);val info=MediaCodec.BufferInfo();var total=0L;var eos=false;var done=false;var progress=SystemClock.elapsedRealtime()
                while(!done){var changed=false
                    if(!eos){val ix=codec.dequeueInputBuffer(10000);if(ix>=0){val n=input.read(data);val b=codec.getInputBuffer(ix)!!;b.clear();if(n>0){applyGain(data,n,gain);b.put(data,0,n)};codec.queueInputBuffer(ix,0,if(n>0)n else 0,total*1_000_000/32000,if(n<0)MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0);if(n>0)total+=n else eos=true;changed=true}}
                    val ix=codec.dequeueOutputBuffer(info,10000)
                    if(ix==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){track=mux.addTrack(codec.outputFormat);mux.start();started=true;changed=true}
                    else if(ix>=0){val b=codec.getOutputBuffer(ix)!!;if(info.size>0&&info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0){check(started);b.position(info.offset);b.limit(info.offset+info.size);mux.writeSampleData(track,b,info)};done=info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0;codec.releaseOutputBuffer(ix,false);changed=true}
                    if(changed)progress=SystemClock.elapsedRealtime();check(SystemClock.elapsedRealtime()-progress<5000){"音频编码超时"}
                }
            }
        }finally{runCatching{codec.stop()};codec.release();try{if(started)mux.stop()}finally{mux.release()}}
    }
    fun combine(video:File,audio:File,out:File,offsetUs:Long,endUs:Long){
        val es=arrayOf(MediaExtractor(),MediaExtractor());val mux=MediaMuxer(out.path,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);var started=false
        try{
            val tracks=es.mapIndexed{i,e->e.setDataSource(if(i==0)video.path else audio.path);val ix=(0 until e.trackCount).first{e.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith(if(i==0)"video/" else "audio/")};e.selectTrack(ix);mux.addTrack(e.getTrackFormat(ix))};mux.start();started=true
            val b=ByteBuffer.allocate(4*1024*1024);val info=MediaCodec.BufferInfo();val counts=IntArray(2)
            fun time(i:Int)=if(es[i].sampleTime<0)Long.MAX_VALUE else es[i].sampleTime+if(i==1)offsetUs else 0L
            while(es[1].sampleTime>=0&&time(1)<0)es[1].advance()
            while(true){val i=if(time(0)<=time(1))0 else 1;val t=time(i);if(t==Long.MAX_VALUE||t>=endUs)break;b.clear();val n=es[i].readSampleData(b,0);check(n>0);info.set(0,n,t,if(es[i].sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC!=0)MediaCodec.BUFFER_FLAG_KEY_FRAME else 0);mux.writeSampleData(tracks[i],b,info);counts[i]++;es[i].advance()}
            check(counts.all{it>0}){"音视频没有重叠样本"}
        }finally{es.forEach{it.release()};try{if(started)mux.stop()}finally{mux.release()}}
    }
    fun inspect(file:File):Set<String>{val e=MediaExtractor();try{e.setDataSource(file.path);return (0 until e.trackCount).mapNotNull{e.getTrackFormat(it).getString(MediaFormat.KEY_MIME)}.toSet()}finally{e.release()}}
}


package org.aixr.rokid.phone

import android.os.SystemClock
import org.aixr.rokid.common.*
import java.io.*
import java.net.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class Receiver(private val state:(String)->Unit,private val ready:(Long,Long)->Unit,private val packet:(Packet)->Unit,private val ended:()->Unit):AutoCloseable{
    val token=UUID.randomUUID().toString()+UUID.randomUUID().toString()
    private val server=ServerSocket(0).apply{soTimeout=1000}
    val port=server.localPort
    private val active=AtomicBoolean(true)
    private var socket:Socket?=null
    fun start(){Thread({
        try{
            state("等待眼镜回连。请让眼镜与手机连接同一 Wi-Fi 或手机热点。")
            while(active.get()){
                val s=try{server.accept()}catch(e:SocketTimeoutException){continue}
                socket=s;s.soTimeout=5000;s.tcpNoDelay=true
                val input=DataInputStream(BufferedInputStream(s.getInputStream(),65536));val out=DataOutputStream(s.getOutputStream())
                if(input.readUTF()!=token){s.close();continue}
                val p0=SystemClock.elapsedRealtimeNanos();out.writeLong(p0);out.flush();val g1=input.readLong();val g2=input.readLong();val p3=SystemClock.elapsedRealtimeNanos()
                val offset=Wire.clockOffset(p0,g1,g2,p3);ready(offset,(p3-p0)-(g2-g1))
                while(active.get())packet(Wire.read(input))
                break
            }
        }catch(e:Exception){if(active.get())state("数据连接已断开：${e.message}")}
        finally{close();ended()}
    },"rokid-receiver").start()}
    override fun close(){active.set(false);runCatching{socket?.close()};runCatching{server.close()}}
    companion object{
        fun addresses():List<String> = NetworkInterface.getNetworkInterfaces().toList().filter{it.isUp&&!it.isLoopback&&!it.name.startsWith("rmnet")&&!it.name.startsWith("tun")}.flatMap{it.inetAddresses.toList()}.filter{it is Inet4Address&&!it.isLoopbackAddress&&(it.isSiteLocalAddress||isSharedNetwork(it.address))}.map{it.hostAddress!!}.distinct()
        // Campus Wi-Fi can assign RFC 6598 (100.64.0.0/10), not classified as site-local by Java.
        private fun isSharedNetwork(bytes:ByteArray)=bytes.size==4&&(bytes[0].toInt() and 255)==100&&(bytes[1].toInt() and 255) in 64..127
    }
}

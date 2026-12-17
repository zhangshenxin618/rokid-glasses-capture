package org.aixr.rokid.common;
import java.io.*;
/** Bounded packet protocol. Timestamps are glasses elapsedRealtimeNanos. */
public final class Wire {
    public static final int VIDEO=1,AUDIO=2,IMU=3,STATUS=4,MAGIC=0x524B4431,MAX_BYTES=2*1024*1024;
    public static void write(DataOutputStream out,Packet p)throws IOException {
        if(p.kind<1||p.kind>4||p.timeNs<0||p.bytes.length>MAX_BYTES)throw new IOException("无效数据包");
        out.writeInt(MAGIC);out.writeInt(p.kind);out.writeLong(p.timeNs);out.writeInt(p.bytes.length);out.write(p.bytes);
    }
    public static Packet read(DataInputStream in)throws IOException {
        if(in.readInt()!=MAGIC)throw new IOException("数据协议不匹配");
        int kind=in.readInt();long time=in.readLong();int size=in.readInt();
        if(kind<1||kind>4||time<0||size<0||size>MAX_BYTES)throw new IOException("无效数据包");
        byte[] b=new byte[size];in.readFully(b);return new Packet(kind,time,b);
    }
    public static long clockOffset(long p0,long g1,long g2,long p3){
        if(p3<p0||g2<g1||p3-p0<g2-g1)throw new IllegalArgumentException("无效对时响应");
        return ((p0-g1)+(p3-g2))/2;
    }
}

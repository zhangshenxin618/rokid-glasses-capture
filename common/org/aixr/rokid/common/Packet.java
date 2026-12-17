package org.aixr.rokid.common;
public final class Packet {
    public final int kind;
    public final long timeNs;
    public final byte[] bytes;
    public Packet(int kind,long timeNs,byte[] bytes){this.kind=kind;this.timeNs=timeNs;this.bytes=bytes;}
}

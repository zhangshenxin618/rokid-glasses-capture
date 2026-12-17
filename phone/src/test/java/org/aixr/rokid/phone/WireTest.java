package org.aixr.rokid.phone;
import org.junit.Test;
import static org.junit.Assert.*;
import java.io.*;
import org.aixr.rokid.common.*;
public class WireTest {
 @Test public void roundTripKeepsSourceTimestampAndBytes()throws Exception{ByteArrayOutputStream b=new ByteArrayOutputStream();Wire.write(new DataOutputStream(b),new Packet(Wire.IMU,123456789,new byte[]{1,2,3}));Packet p=Wire.read(new DataInputStream(new ByteArrayInputStream(b.toByteArray())));assertEquals(3,p.kind);assertEquals(123456789,p.timeNs);assertArrayEquals(new byte[]{1,2,3},p.bytes);}
 @Test(expected=IOException.class)public void rejectsOversizeBeforeAllocation()throws Exception{ByteArrayOutputStream b=new ByteArrayOutputStream();DataOutputStream o=new DataOutputStream(b);o.writeInt(Wire.MAGIC);o.writeInt(1);o.writeLong(5);o.writeInt(Wire.MAX_BYTES+1);Wire.read(new DataInputStream(new ByteArrayInputStream(b.toByteArray())));}
 @Test(expected=IOException.class)public void rejectsTruncatedPayload()throws Exception{ByteArrayOutputStream b=new ByteArrayOutputStream();DataOutputStream o=new DataOutputStream(b);o.writeInt(Wire.MAGIC);o.writeInt(1);o.writeLong(5);o.writeInt(100);o.write(new byte[3]);Wire.read(new DataInputStream(new ByteArrayInputStream(b.toByteArray())));}
 @Test public void clockEstimatePreservesClockDifference(){assertEquals(900L,Wire.clockOffset(1000,120,130,1050));}
}

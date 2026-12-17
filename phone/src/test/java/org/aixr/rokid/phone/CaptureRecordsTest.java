package org.aixr.rokid.phone;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import static org.junit.Assert.*;
public class CaptureRecordsTest {
 @Rule public TemporaryFolder temp=new TemporaryFolder();
 @Test public void deletesOnlySelectedAndRejectsActiveOrOutside() throws Exception {
  File root=temp.newFolder("records");File old=new File(root,"capture-123");assertTrue(old.mkdir());assertTrue(new File(old,"video.mp4").createNewFile());
  File active=new File(root,"capture-456");assertTrue(active.mkdir());File outside=temp.newFolder("capture-789");
  try{CaptureRecords.INSTANCE.delete(root,active,active);fail();}catch(IllegalArgumentException expected){}
  try{CaptureRecords.INSTANCE.delete(root,outside,null);fail();}catch(IllegalArgumentException expected){}
  try{CaptureRecords.INSTANCE.delete(root,root,null);fail();}catch(IllegalArgumentException expected){}
  assertTrue(CaptureRecords.INSTANCE.delete(root,old,active));assertFalse(old.exists());assertTrue(active.exists());assertTrue(outside.exists());
 }
}

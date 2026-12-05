package com.shaterguy.termuxwatchdog;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class NotificationTaskerParityTest {
    private static final class DateFile {
        final String name="notifications_26--12--5-.txt";
        final String document="primary:Documents/NotificationLog/"+name;
        final String remoteId="existing-id";
        final NotificationCopyTest.Fake drive;
        long modified=12345;
        byte[] bytes;
        String saved,sha,md5;
        int opens,driveCalls;
        DateFile(String original){
            bytes=original.getBytes(StandardCharsets.UTF_8);
            drive=new NotificationCopyTest.Fake(bytes.clone());
            remember();
        }
        void remember(){
            saved=NotificationSyncLogic.sourceStamp(document,modified,bytes.length);
            sha=remoteId+":"+NotificationSyncLogic.hash(bytes,"SHA-256");
            md5=remoteId+":"+NotificationSyncLogic.hash(bytes,"MD5");drive.last=md5;
        }
        NotificationSyncPolicy.Visit run()throws Exception{
            if(NotificationSyncLogic.sameSuccessfulSource(document,modified,bytes.length,saved,sha,md5))
                return NotificationSyncPolicy.Visit.UNCHANGED;
            opens++;driveCalls++;
            NotificationSyncLogic.Report outcome=drive.copy(bytes);
            assertEquals("existing-id",outcome.id);
            remember();
            return outcome.uploaded?NotificationSyncPolicy.Visit.UPLOADED:NotificationSyncPolicy.Visit.SAME;
        }
    }
    @Test public void sevenDev16CommittedFilesDoNotOpenOrContactDriveInDev17()throws Exception{
        for(int i=0;i<7;i++){
            DateFile f=new DateFile("log"+i);
            assertEquals(NotificationSyncPolicy.Visit.UNCHANGED,f.run());
            assertEquals(0,f.opens+f.driveCalls+f.drive.attempts.size()+f.drive.metaReads);
        }
    }
    @Test public void sizeOnlyOrTimeOnlyChangeOpensOnlyThatFileAndUsesTheExistingId()throws Exception{
        DateFile unchanged=new DateFile("alpha"),size=new DateFile("abc"),time=new DateFile("foo");
        size.bytes="longer".getBytes(StandardCharsets.UTF_8);
        time.modified++;time.bytes="bar".getBytes(StandardCharsets.UTF_8);
        assertEquals(NotificationSyncPolicy.Visit.UNCHANGED,unchanged.run());
        assertEquals(NotificationSyncPolicy.Visit.UPLOADED,size.run());
        assertEquals(NotificationSyncPolicy.Visit.UPLOADED,time.run());
        assertEquals(0,unchanged.opens+unchanged.driveCalls);
        assertEquals(1,size.opens);assertEquals(1,size.drive.attempts.size());
        assertEquals(1,time.opens);assertEquals(1,time.drive.attempts.size());
    }
    @Test public void identicalBytesWithNewTimeAreConfirmedOnceAndDoNotReopenNextTime()throws Exception{
        DateFile f=new DateFile("same");f.modified++;
        assertEquals(NotificationSyncPolicy.Visit.SAME,f.run());
        assertEquals(1,f.opens);assertEquals(0,f.drive.attempts.size());
        assertEquals(NotificationSyncPolicy.Visit.UNCHANGED,f.run());assertEquals(1,f.opens);
    }
    @Test public void failedChangedDateDoesNotAdvanceMarkerAndOtherDatesContinue()throws Exception{
        DateFile a=new DateFile("old"),b=new DateFile("old");
        a.modified++;a.bytes="new".getBytes(StandardCharsets.UTF_8);a.drive.code=401;
        b.modified++;b.bytes="new".getBytes(StandardCharsets.UTF_8);
        String before=a.saved;
        var work=new ArrayList<>(List.of(new NotificationSyncPolicy.Entry<>(a,"26-12-05",false,0,1),
                new NotificationSyncPolicy.Entry<>(b,"26-12-04",false,0,1)));
        var count=new NotificationSyncPolicy.Count();
        NotificationSyncPolicy.pass(work,"26-12-05","26-12-04",false,()->{},()->true,e->e.item.run(),count);
        assertEquals(1,count.uploaded);assertTrue(count.retry);assertEquals(before,a.saved);
        a.drive.code=0;assertEquals(NotificationSyncPolicy.Visit.UPLOADED,a.run());
        assertNotEquals(before,a.saved);assertEquals(NotificationSyncPolicy.Visit.UNCHANGED,a.run());
    }
}
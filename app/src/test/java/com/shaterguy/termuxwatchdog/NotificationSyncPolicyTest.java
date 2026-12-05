package com.shaterguy.termuxwatchdog;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class NotificationSyncPolicyTest {
    private static final String TODAY="26-12-05",YESTERDAY="26-12-04",OLDER="26-11-21";
    private static final long NOW=100*60_000L;
    static class Dispatch implements NotificationSyncPolicy.Dispatch {
        boolean periodic,canRun=true;int foregrounds,deferred,registrations;
        public boolean ensurePeriodic(){if(!periodic){periodic=true;registrations++;}return true;}
        public boolean foreground(){foregrounds++;return canRun;}
        public boolean defer(){deferred++;return true;}
    }
    @Test public void onlineOnDoesNotWaitForPeriodicSchedulerWithRecoveryOff(){
        NotificationSyncLogicTest.Flags f=new NotificationSyncLogicTest.Flags();f.recovery=false;
        Dispatch d=new Dispatch();
        assertTrue(NotificationSyncLogic.toggle(f,true));
        d.ensurePeriodic();assertTrue(NotificationSyncPolicy.activate(d,true));
        assertTrue(d.periodic);assertEquals(1,d.foregrounds);assertEquals(0,d.deferred);
        assertFalse(f.recovery);
        assertNull(f.last); // Never tell an online user that a network wait was observed.
    }
    @Test public void offlineOnAndNetworkRecoveryScheduleARealFallbackAndStartOnceVisible(){
        Dispatch d=new Dispatch();d.ensurePeriodic();
        assertTrue(NotificationSyncPolicy.activate(d,false));
        assertEquals(1,d.deferred);assertEquals(0,d.foregrounds);
        NotificationSyncPolicy.reenter(d,true,true,true,0,NOW);
        assertEquals(1,d.foregrounds);assertEquals(1,d.registrations);
    }
    @Test public void onReturnAfterOneIntervalReconcilesMissingJobButRecentReturnDoesNotRestart(){
        Dispatch d=new Dispatch();
        assertTrue(NotificationSyncPolicy.reenter(d,true,true,false,NOW-4000,NOW));
        assertEquals(0,d.foregrounds);assertEquals(1,d.registrations);
        assertTrue(NotificationSyncPolicy.reenter(d,true,true,false,NOW-NotificationSyncPolicy.INTERVAL_MS,NOW));
        assertEquals(1,d.foregrounds);assertEquals(1,d.registrations);
        assertTrue(NotificationSyncPolicy.recentlyFinished(NOW,NOW+2000));
        assertFalse(NotificationSyncPolicy.recentlyFinished(NOW,NOW+NotificationSyncPolicy.INTERVAL_MS));
    }
    @Test public void offHasNoDispatchAndAnOldTicketCannotResumeAfterOn(){
        Dispatch d=new Dispatch();
        assertFalse(NotificationSyncPolicy.reenter(d,false,true,true,0,NOW));
        assertEquals(0,d.foregrounds+d.deferred+d.registrations);
        assertFalse(NotificationSyncPolicy.current("old","new",true,false));
        assertFalse(NotificationSyncPolicy.current("old","old",false,false));
        assertFalse(NotificationSyncPolicy.current("old","old",true,true));
        assertTrue(NotificationSyncPolicy.current("new","new",true,false));
    }
    @Test public void currentAndYesterdayChangesRunBeforeOldFailuresAndAudits()throws Exception{
        var work=new ArrayList<>(List.of(
                new NotificationSyncPolicy.Entry<>("old-retry",OLDER,false,1,1),
                new NotificationSyncPolicy.Entry<>("audit",TODAY,true,0,6),
                new NotificationSyncPolicy.Entry<>("today",TODAY,false,0,7),
                new NotificationSyncPolicy.Entry<>("yesterday",YESTERDAY,false,0,2),
                new NotificationSyncPolicy.Entry<>("old-ok","26-10-01",false,2,2)));
        List<String> order=new ArrayList<>();
        var count=new NotificationSyncPolicy.Count();
        NotificationSyncPolicy.pass(work,TODAY,YESTERDAY,false,()->{},()->true,e->{
            order.add(e.item);
            if(e.item.equals("old-retry"))throw new IOException("file");
            return e.unchanged?NotificationSyncPolicy.Visit.SAME:NotificationSyncPolicy.Visit.UPLOADED;
        },count);
        assertEquals(List.of("today","audit","yesterday","old-retry","old-ok"),order);
        assertEquals(3,count.uploaded);assertEquals(4,count.checked);assertTrue(count.retry);
    }
    @Test public void writingCurrentFileDoesNotPreventYesterdayOrHistoricalWork()throws Exception{
        var work=new ArrayList<>(List.of(
                new NotificationSyncPolicy.Entry<>("today",TODAY,false,0,7),
                new NotificationSyncPolicy.Entry<>("yesterday",YESTERDAY,false,0,2),
                new NotificationSyncPolicy.Entry<>("old",OLDER,false,0,1)));
        var count=new NotificationSyncPolicy.Count();
        NotificationSyncPolicy.pass(work,TODAY,YESTERDAY,false,()->{},()->true,e->e.item.equals("today")
                ?NotificationSyncPolicy.Visit.HELD:NotificationSyncPolicy.Visit.UPLOADED,count);
        assertEquals(1,count.held);assertEquals(2,count.uploaded);
    }
    @Test public void allFilesAreConsideredEvenWhenTheirOldMetadataWasUnchanged()throws Exception{
        var work=new ArrayList<NotificationSyncPolicy.Entry<String>>();
        for(int i=4;i>=0;i--)work.add(new NotificationSyncPolicy.Entry<>("audit"+i,TODAY,true,i,1));
        var count=new NotificationSyncPolicy.Count();List<String> order=new ArrayList<>();
        NotificationSyncPolicy.pass(work,TODAY,YESTERDAY,false,()->{},()->true,e->{order.add(e.item);return NotificationSyncPolicy.Visit.SAME;},count);
        assertEquals(List.of("audit0","audit1","audit2","audit3","audit4"),order);assertEquals(5,count.checked);assertEquals(0,count.uploaded);
    }
    @Test public void shortPassRecordsRemainingFilesInsteadOfDroppingHistoricalFiles()throws Exception{
        var work=new ArrayList<NotificationSyncPolicy.Entry<String>>();
        for(int i=0;i<12;i++)work.add(new NotificationSyncPolicy.Entry<>("audit"+i,TODAY,true,i,1));
        var full=new NotificationSyncPolicy.Count();
        NotificationSyncPolicy.pass(work,TODAY,YESTERDAY,true,()->{},()->true,e->NotificationSyncPolicy.Visit.SAME,full);
        assertEquals(12,full.checked);assertFalse(full.remaining);
        var shortBudget=new NotificationSyncPolicy.Count();
        NotificationSyncPolicy.pass(work,TODAY,YESTERDAY,true,()->{},()->shortBudget.checked<2,e->NotificationSyncPolicy.Visit.SAME,shortBudget);
        assertEquals(2,shortBudget.checked);assertTrue(shortBudget.remaining);
    }
    @Test public void passResumesWithOldestUnseenFilesWhenTimeBudgetIsShort()throws Exception{
        long[] last=new long[30];int[] seen=new int[30];
        for(int round=1;round<=6;round++){
            final int age=round;
            var work=new ArrayList<NotificationSyncPolicy.Entry<Integer>>();
            for(int i=0;i<30;i++)work.add(new NotificationSyncPolicy.Entry<>(i,TODAY,true,last[i],i));
            var count=new NotificationSyncPolicy.Count();
            NotificationSyncPolicy.pass(work,TODAY,YESTERDAY,false,()->{},()->count.unchanged<5,e->{
                last[e.item]=age;seen[e.item]++;
                return NotificationSyncPolicy.Visit.UNCHANGED;
            },count);
            assertEquals(5,count.unchanged);assertTrue(count.remaining);
        }
        for(int read:seen)assertEquals(1,read);
    }
    @Test public void writeCountDoesNotIncludeBytesAlreadyInDrive()throws Exception{
        NotificationSyncLogicTest.X x=new NotificationSyncLogicTest.X();
        byte[] b=NotificationSyncLogicTest.bytes("abc");
        assertTrue(NotificationSyncLogic.syncReport(x,x,()->{},NotificationSyncLogicTest.P,NotificationSyncLogicTest.A,b,2).uploaded);
        assertFalse(NotificationSyncLogic.syncReport(x,x,()->{},NotificationSyncLogicTest.P,NotificationSyncLogicTest.A,b,2).uploaded);
        byte[] append=NotificationSyncLogicTest.bytes("abc\n새 줄");
        assertTrue(NotificationSyncLogic.syncReport(x,x,()->{},NotificationSyncLogicTest.P,NotificationSyncLogicTest.A,append,2).uploaded);
        assertEquals(1,x.creates);assertEquals(1,x.updates);
    }
    @Test public void expiredBudgetIsNotACompletedRun()throws Exception{
        var work=new ArrayList<>(List.of(new NotificationSyncPolicy.Entry<>("today",TODAY,false,0,7)));
        var count=new NotificationSyncPolicy.Count();
        NotificationSyncPolicy.pass(work,TODAY,YESTERDAY,false,()->{},()->false,e->{fail("time budget");return null;},count);
        assertTrue(count.remaining);assertEquals(0,count.checked);
    }
}
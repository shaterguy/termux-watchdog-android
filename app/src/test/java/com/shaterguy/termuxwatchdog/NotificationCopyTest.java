package com.shaterguy.termuxwatchdog;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class NotificationCopyTest {
    private static final String P="privatefolder",N="notifications_26--12--5-.txt",ID="existing-id";
    private static byte[] txt(String s){return s.getBytes(StandardCharsets.UTF_8);}
    private static byte[] synthetic(int length){
        byte[] b=new byte[length];for(int i=0;i<length;i++)b[i]=(byte)((71*i+13+(i>>>8))&255);return b;
    }
    static class Fake extends NotificationSyncLogicTest.X {
        byte[] remote;
        String tag="\"rev10\"",version="10",parent=P,name=N,identity=ID,last=ID+":deadbeef";
        boolean privateOwned=true,exists=true,duplicate=false,changeOnFirstConflict,changeOnMeta,interfereAfterWrite;
        int code,metaReads,sourceReads;boolean raceOnce;
        final List<String> attempts=new ArrayList<>();
        Fake(byte[] b){remote=b;}
        public List<String> find(String p,String n){return duplicate?List.of(ID,"other-id"):exists?List.of(ID):List.of();}
        public String last(String p,String n){return last;}
        public NotificationSyncLogic.Remote meta(String i) {
            metaReads++;
            if(changeOnMeta&&metaReads==2)version="11";
            return new NotificationSyncLogic.Remote(identity,name,NotificationSyncLogic.hash(remote,"MD5"),tag,parent,
                    remote.length,12000,privateOwned,version);
        }
        public void update(String i,String etag,byte[] bytes)throws IOException {
            assertEquals(ID,i);attempts.add(etag);
            if(code!=0 && (!raceOnce||attempts.size()==1)){
                if(changeOnFirstConflict){tag="\"rev11\"";version="11";remote=txt("background update");}
                throw new NotificationSyncLogic.HttpFault(code);
            }
            if(etag!=null)assertEquals(tag,etag);
            remote=interfereAfterWrite?txt("new remote after write"):bytes.clone();
        }
        public void verified(String p,String name,String id,String hash){super.verified(p,name,id,hash);last=id+":"+hash;}
        NotificationSyncLogic.Report copy(byte[] local)throws Exception{
            return NotificationSyncLogic.syncCopy(this,this,()->{},()->sourceReads++,P,N,local);
        }
        void held(byte[] b,String reason)throws Exception{
            try{copy(b);fail();}catch(NotificationSyncLogic.Hold e){assertEquals(reason,e.getMessage());}
            assertTrue(attempts.isEmpty());
        }
    }
    @Test public void exactSizeGapAndOlderLocalLedgerDoNotPreventReplacingTheSameCopy()throws Exception{
        Fake d=new Fake(synthetic(62561));d.last=ID+":"+NotificationSyncLogic.hash(synthetic(54821),"MD5");
        byte[] local=synthetic(73720);assertTrue(d.copy(local).uploaded);
        assertArrayEquals(local,d.remote);assertEquals(List.of("\"rev10\""),d.attempts);
        assertEquals(ID+":"+NotificationSyncLogic.hash(local,"MD5"),d.last);
        assertFalse(d.copy(local).uploaded);assertEquals(1,d.attempts.size());
    }
    @Test public void equalLengthEditShorterAndStableZeroAllReplaceWithoutCreatingAnotherFile()throws Exception{
        Fake d=new Fake(txt("one\nTWO\n"));
        assertTrue(d.copy(txt("ONE\ntwo\n")).uploaded);
        assertTrue(d.copy(txt("1")).uploaded);
        assertTrue(d.copy(new byte[0]).uploaded);
        assertArrayEquals(new byte[0],d.remote);assertEquals(3,d.attempts.size());
        assertEquals(List.of(ID),d.find(P,N));assertEquals(0,d.creates);
    }
    @Test public void existingCopyIsUntouchedWhenTheSourceChangesDuringVerification()throws Exception{
        Fake d=new Fake(txt("drive copy"));
        try{
            NotificationSyncLogic.syncCopy(d,d,()->{},()->{throw new IOException("source-writing");},P,N,txt("snapshot"));
            fail();
        }catch(IOException e){assertEquals("source-writing",e.getMessage());}
        assertEquals(0,d.attempts.size());assertArrayEquals(txt("drive copy"),d.remote);
        assertTrue(d.copy(txt("stable next")).uploaded);
    }
    @Test public void sameRejectedTagNeverRetriesAndNewlyReadStrongTagMayRetryOnce()throws Exception{
        Fake old=new Fake(txt("Drive"));old.code=412;
        try{old.copy(txt("phone"));fail();}catch(NotificationSyncLogic.HttpFault f){assertEquals(412,f.status);}
        assertEquals(List.of("\"rev10\""),old.attempts);assertArrayEquals(txt("Drive"),old.remote);
        Fake fresh=new Fake(txt("Drive"));fresh.code=412;fresh.raceOnce=true;fresh.changeOnFirstConflict=true;
        assertTrue(fresh.copy(txt("phone")).uploaded);assertEquals(List.of("\"rev10\"","\"rev11\""),fresh.attempts);
        Fake again=new Fake(txt("Drive"));again.code=412;again.changeOnFirstConflict=true;
        try{again.copy(txt("phone"));fail();}catch(NotificationSyncLogic.HttpFault f){assertEquals(412,f.status);}
        assertEquals(2,again.attempts.size());
    }
    @Test public void identityAndAccessFailuresNeverWriteAnUnexpectedFolderOrNewCopy()throws Exception{
        Fake f=new Fake(txt("Drive"));f.parent="other";f.held(txt("phone"),"unsafe");
        Fake g=new Fake(txt("Drive"));g.identity="different";g.held(txt("phone"),"unsafe");
        Fake h=new Fake(txt("Drive"));h.privateOwned=false;h.held(txt("phone"),"unsafe");
        Fake d=new Fake(txt("Drive"));d.duplicate=true;d.held(txt("phone"),"duplicate");
        Fake m=new Fake(txt("Drive"));m.exists=false;m.held(txt("phone"),"removed");assertEquals(0,m.creates);
        for(int code:new int[]{401,403,404}){
            Fake s=new Fake(txt("Drive"));s.code=code;
            try{s.copy(txt("phone"));fail();}catch(NotificationSyncLogic.HttpFault fault){assertEquals(code,fault.status);}
            assertEquals(1,s.attempts.size());assertFalse(s.confirmed.contains(N));
        }
    }
    @Test public void versionOnlyWorksWhenItsComparisonIsStableAndWithoutInventingAHeader()throws Exception{
        Fake d=new Fake(txt("Drive"));d.tag="W/\"weak\"";d.changeOnMeta=true;
        assertTrue(d.copy(txt("phone")).uploaded);assertEquals(1,d.attempts.size());assertNull(d.attempts.get(0));
        Fake none=new Fake(txt("Drive"));none.tag="*";none.version="";none.held(txt("phone"),"conditional");
        Fake v2=new Fake(txt("Drive"));v2.tag="v2:\"actual\"";assertTrue(v2.copy(txt("phone")).uploaded);
        NotificationSyncLogic.Conditional c=NotificationSyncLogic.strongCondition(v2.attempts.get(0));
        assertTrue(c.v2);assertEquals("\"actual\"",c.header);
        for(String x:new String[]{null,"", "*", "\"*\"", "W/\"weak\"","v2:W/\"weak\"","unquoted","\"a\",\"b\"","\"a\r\nb\""}){
            assertNull(NotificationSyncLogic.strongCondition(x));
        }
    }
    @Test public void readbackMustMatchTheFullBytesBeforeTheJournalMoves()throws Exception{
        Fake d=new Fake(txt("Drive"));d.interfereAfterWrite=true;String last=d.last;
        try{d.copy(txt("phone"));fail();}catch(IOException e){assertEquals("unconfirmed",e.getMessage());}
        assertEquals(1,d.attempts.size());assertEquals(last,d.last);assertFalse(d.confirmed.contains(N));
    }
    @Test public void firstDateCanCreateAnEmptyStableFileButAbsentLocalListHasNoRemoteAction()throws Exception {
        NotificationSyncLogicTest.X d=new NotificationSyncLogicTest.X();
        assertTrue(NotificationSyncLogic.syncCopy(d,d,()->{},()->{},P,N,new byte[0]).uploaded);
        assertArrayEquals(new byte[0],d.data.get("id1"));assertEquals(1,d.creates);
        NotificationSyncPolicy.Count n=new NotificationSyncPolicy.Count();
        NotificationSyncPolicy.pass(new ArrayList<>(),"26-12-05","26-12-04",true,()->{},()->true,e->{fail();return null;},n);
        assertEquals(0,n.uploaded);assertEquals(1,d.creates);assertTrue(d.data.containsKey("id1"));
    }
    @Test public void deviceAlreadySentExactFileUsesOnlyMatchingMetadataWithoutUploadingAgain()throws Exception {
        byte[] local=synthetic(73720);Fake d=new Fake(local.clone());
        d.last=ID+":"+NotificationSyncLogic.hash(synthetic(54821),"MD5");
        assertFalse(d.copy(local).uploaded);assertTrue(d.attempts.isEmpty());assertEquals(0,d.creates);
        assertEquals(ID+":"+NotificationSyncLogic.hash(local,"MD5"),d.last);assertTrue(d.metaReads>=3);
    }
    @Test public void unchangedMetadataRequiresExactDev16SourceIdentityAndConfirmedDriveIdentity() {
        String doc="primary:Documents/NotificationLog/"+N;
        String stamp=NotificationSyncLogic.sourceStamp(doc,12345,3);
        String md5=ID+":"+NotificationSyncLogic.hash(txt("one"),"MD5");
        String proof=ID+":"+NotificationSyncLogic.hash(txt("one"),"SHA-256");
        assertTrue(NotificationSyncLogic.sameSuccessfulSource(doc,12345,3,stamp,proof,md5));
        assertFalse(NotificationSyncLogic.sameSuccessfulSource(doc,12346,3,stamp,proof,md5));
        assertFalse(NotificationSyncLogic.sameSuccessfulSource(doc,12345,4,stamp,proof,md5));
        assertFalse(NotificationSyncLogic.sameSuccessfulSource(doc+"x",12345,3,stamp,proof,md5));
        assertFalse(NotificationSyncLogic.sameSuccessfulSource(doc,12345,3,stamp,proof,"another-file:"+NotificationSyncLogic.hash(txt("one"),"MD5")));
        assertFalse(NotificationSyncLogic.sameSuccessfulSource(doc,12345,3,stamp,"",md5));
        assertFalse(NotificationSyncLogic.sameSuccessfulSource(doc,12345,3,stamp,proof,ID+":invalid"));
        assertFalse(NotificationSyncLogic.sameSuccessfulSource(doc,0,3,NotificationSyncLogic.sourceStamp(doc,0,3),proof,md5));
        assertTrue(NotificationSyncLogic.sameSuccessfulSource(doc,12345,0,NotificationSyncLogic.sourceStamp(doc,12345,0),proof,md5));
    }
    @Test public void aFailedFileDoesNotPreventOtherDatesOrCauseTheFailedProofToAdvance()throws Exception{
        Fake a=new Fake(txt("old A")),b=new Fake(txt("old B"));a.code=401;
        var work=new ArrayList<>(List.of(new NotificationSyncPolicy.Entry<>(a,"26-12-05",true,0,1),
                new NotificationSyncPolicy.Entry<>(b,"26-12-04",true,0,1)));
        var count=new NotificationSyncPolicy.Count();
        NotificationSyncPolicy.pass(work,"26-12-05","26-12-04",false,()->{},()->true,
                e->e.item.copy(txt("new value")).uploaded?NotificationSyncPolicy.Visit.UPLOADED:NotificationSyncPolicy.Visit.SAME,count);
        assertTrue(count.retry);assertEquals(1,count.uploaded);
        assertFalse(a.confirmed.contains(N));assertTrue(b.confirmed.contains(N));
        a.code=0;assertTrue(a.copy(txt("new value")).uploaded);assertTrue(a.confirmed.contains(N));
    }
    @Test public void retainedDetailsContainDateFilenameAndCoarseCodeButNoContent() {
        NotificationSyncReasons out=new NotificationSyncReasons();
        out.add("notifications_26--12--4-.txt",NotificationSyncReasons.Code.BUSY);out.add(N,NotificationSyncReasons.http(412));
        out.add("a-token-file",NotificationSyncReasons.http(403));
        assertTrue(out.screen().startsWith("\n"+N));assertTrue(out.screen().contains("[HTTP_412]"));
        assertTrue(out.screen().contains("[BUSY]"));assertFalse(out.screen().contains("token"));
        assertEquals(NotificationSyncReasons.Code.HTTP_403,NotificationSyncReasons.http(403));
        assertEquals(NotificationSyncReasons.Code.HTTP_404,NotificationSyncReasons.http(404));
    }
}
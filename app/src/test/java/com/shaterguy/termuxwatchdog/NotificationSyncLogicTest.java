package com.shaterguy.termuxwatchdog;

import static org.junit.Assert.*;
import org.junit.Test;
import java.util.*;
import java.io.*;

public class NotificationSyncLogicTest {
 static final String P="privatefolder",A="notifications_26--12--5-.txt",B="notifications_26--12--4-.txt";
 static final NotificationSyncLogic.Gate OPEN=()->{};
 static byte[] bytes(String x){return x.getBytes(java.nio.charset.StandardCharsets.UTF_8);}
 static class X implements NotificationSyncLogic.Port,NotificationSyncLogic.Ledger {
     final Map<String,byte[]> data=new HashMap<>(); final Map<String,List<String>> names=new HashMap<>();final Map<String,String> pending=new HashMap<>();
     final Map<String,String> journal=new HashMap<>();public String last(String p,String n){return journal.getOrDefault(n,"");}
     final Set<String> confirmed=new HashSet<>();int generated,creates,updates,lookups;boolean safe=true,drop,failed,change,withoutTag,changedAfterUpdate;long m=1;
     public List<String> find(String p,String n){lookups++;return new ArrayList<>(names.getOrDefault(n,new ArrayList<>()));}
     public String reserve(){return "id"+(++generated);}
     public NotificationSyncLogic.Remote meta(String id){if(changedAfterUpdate){changedAfterUpdate=false;data.put(id,bytes("changed after upload"));}byte[] b=data.get(id);String name="";for(String n:names.keySet())if(names.get(n).contains(id))name=n;return new NotificationSyncLogic.Remote(id,name,NotificationSyncLogic.hash(b,"MD5"),withoutTag?null:"rev"+b.length,P,b.length,m,safe,Long.toString(b.length));}
     public void create(String id,String p,String n,byte[] b)throws IOException{if(!data.containsKey(id)){data.put(id,b.clone());names.computeIfAbsent(n,k->new ArrayList<>()).add(id);creates++;}if(drop){drop=false;throw new IOException("lost success");}}
     public void update(String id,String e,byte[] b)throws IOException{if(e!=null&&!Objects.equals(e,meta(id).etag))throw new IOException("412");updates++;data.put(id,b.clone());if(change)changedAfterUpdate=true;}
     public String pending(String p,String n){return pending.getOrDefault(n,"");}public void hold(String p,String n,String id){pending.put(n,id);}
     public void verified(String p,String n,String i,String h){confirmed.add(n);journal.put(n,i+":"+h);pending.remove(n);}
     void sync(String n,String in)throws Exception{NotificationSyncLogic.sync(this,this,OPEN,P,n,bytes(in),2);}
     void blocked(String n,String in)throws Exception{try{sync(n,in);fail();}catch(NotificationSyncLogic.Hold expected){}}
 }
 @Test public void auth401RefreshesOnlyOnce()throws Exception{List<Boolean> seen=new ArrayList<>();assertEquals("allowed",NotificationSyncLogic.retry401(rejected->{seen.add(rejected);if(!rejected)throw new NotificationSyncLogic.HttpFault(401);return "allowed";}));assertEquals(List.of(false,true),seen);seen.clear();try{NotificationSyncLogic.retry401(rejected->{seen.add(rejected);throw new NotificationSyncLogic.HttpFault(401);});fail();}catch(NotificationSyncLogic.HttpFault expected){assertEquals(401,expected.status);}assertEquals(List.of(false,true),seen);}
 @Test public void networkFailureNotMisidentifiedAsConsent()throws Exception{List<Boolean> seen=new ArrayList<>();try{NotificationSyncLogic.retry401(rejected->{seen.add(rejected);throw new IOException("offline");});fail();}catch(IOException expected){}assertEquals(List.of(false),seen);}
 static class Flags implements NotificationSyncLogic.SwitchPort { boolean recovery,active,scheduled,ready=true,scheduleOK=true; int cancelled; String last;public boolean ready(){return ready;}public boolean persist(boolean on){active=on;return true;}public boolean arm(){return scheduled=scheduleOK;}public void stop(){scheduled=false;cancelled++;}public void status(String s){last=s;} }
 @Test public void syncEnablesAndDisablesWithoutChangingRecovery(){for(boolean recovery:new boolean[]{false,true}){Flags f=new Flags();f.recovery=recovery;assertTrue(NotificationSyncLogic.toggle(f,true));assertTrue(f.scheduled);assertTrue(f.active);assertEquals(recovery,f.recovery);assertTrue(NotificationSyncLogic.toggle(f,false));assertFalse(f.active);assertFalse(f.scheduled);assertEquals(recovery,f.recovery);}}
 @Test public void missingGrantOrScheduleFailureStaysOff(){Flags f=new Flags();f.ready=false;assertFalse(NotificationSyncLogic.toggle(f,true));assertFalse(f.active);f.ready=true;f.scheduleOK=false;assertFalse(NotificationSyncLogic.toggle(f,true));assertFalse(f.active);assertFalse(f.scheduled);}
 @Test public void calendarWhitelist(){assertTrue(NotificationSyncLogic.eligible(A));assertTrue(NotificationSyncLogic.eligible(B));assertFalse(NotificationSyncLogic.eligible("../"+A));assertFalse(NotificationSyncLogic.eligible("notifications_26--02--30-.txt"));assertFalse(NotificationSyncLogic.eligible("notifications_snapshot.txt"));}
 @Test public void dayOneAppendSameIdNoExtraOrDuplicate()throws Exception{X x=new X();x.sync(A,"a");x.sync(A,"a");x.sync(A,"abcd");assertEquals(1,x.creates);assertEquals(1,x.updates);assertEquals(List.of("id1"),x.find(P,A));assertArrayEquals(bytes("abcd"),x.data.get("id1"));}
 @Test public void phoneWinsEvenIfTheCopyHasDifferentBytes()throws Exception{X x=new X();x.sync(A,"z");x.sync(A,"abcd");assertEquals(1,x.updates);assertArrayEquals(bytes("abcd"),x.data.get("id1"));}
 @Test public void copyTimestampDoesNotOverridePhoneContents()throws Exception{X x=new X();x.sync(A,"a");x.m=3;x.sync(A,"abc");assertEquals(1,x.updates);assertArrayEquals(bytes("abc"),x.data.get("id1"));}
 @Test public void duplicateAndSharedNoOverwrite()throws Exception{X x=new X();x.sync(A,"a");x.safe=false;x.blocked(A,"ab");x.safe=true;x.names.get(A).add("duplicate");x.blocked(A,"ab");assertEquals(0,x.updates);}
 @Test public void lostCreateResponseWithoutSecondFile()throws Exception{X x=new X();x.drop=true;try{x.sync(A,"ab");fail();}catch(IOException expected){}assertTrue(x.confirmed.isEmpty());String id=x.pending.get(A);assertNotNull(id);x.sync(A,"ab");assertEquals(1,x.creates);assertEquals(1,x.generated);assertTrue(x.confirmed.contains(A));assertTrue(x.pending.isEmpty());}
 @Test public void rolloverPreservesBothDays()throws Exception{X x=new X();x.sync(B,"y");x.sync(A,"t");x.sync(B,"yy");assertEquals(2,x.creates);assertEquals(Set.of(A,B),x.confirmed);}
 @Test public void remoteChangedDuringReadbackPreventsConfirmation()throws Exception{X x=new X();x.sync(A,"a");x.confirmed.clear();x.change=true;try{x.sync(A,"ab");fail();}catch(IOException expected){}assertEquals(1,x.updates);assertTrue(x.confirmed.isEmpty());}
 @Test public void versionOnlyUsesReadbackAndDoesNotClaimAConcurrentChange()throws Exception{X x=new X();x.withoutTag=true;x.sync(A,"a");x.sync(A,"ab");assertEquals(1,x.updates);x.confirmed.clear();x.change=true;try{x.sync(A,"abc");fail();}catch(IOException expected){}assertEquals(2,x.updates);assertTrue(x.confirmed.isEmpty());}
 @Test public void aKnownRemovedRemoteIsNotRecreatedButATruncatedCopyIsUpdated()throws Exception{X x=new X();x.sync(A,"abc");x.data.put("id1",bytes("a"));x.sync(A,"abcd");x.names.clear();x.blocked(A,"abcd");assertEquals(1,x.creates);assertEquals(1,x.updates);}
 @Test public void datePaddingNamesRepresentSameDay(){assertTrue(NotificationSyncLogic.aliases(A).contains("notifications_26--12--05-.txt"));assertEquals(NotificationSyncLogic.day(A),NotificationSyncLogic.day("notifications_26--12--05-.txt"));}
 @Test public void cancelledBeforeWriteHasNoEffect()throws Exception{X x=new X();final int[] i={0};try{NotificationSyncLogic.sync(x,x,()->{if(++i[0]>=2)throw new InterruptedException();},P,A,bytes("a"),2);fail();}catch(InterruptedException expected){}assertEquals(0,x.creates);assertTrue(x.confirmed.isEmpty());}
}
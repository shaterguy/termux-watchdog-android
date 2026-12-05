package com.shaterguy.termuxwatchdog;

import java.io.IOException;
import java.util.*;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.regex.*;

final class NotificationSyncLogic {
    interface SwitchPort{boolean ready();boolean persist(boolean value);boolean arm();void stop();void status(String state);}
    static boolean toggle(SwitchPort p,boolean on){if(on&&!p.ready())return false;if(!p.persist(on))return false;
        if(!on){p.stop();p.status("꺼짐");return true;}
        if(!p.arm()){p.persist(false);p.stop();p.status("예약하지 못했습니다. 다시 켜 주세요.");return false;}
        return true;}
    interface Attempt<T> { T run(boolean rejected)throws Exception; }
    static class HttpFault extends IOException { final int status;HttpFault(int s){super("http:"+s);status=s;} }
    static <T> T retry401(Attempt<T> attempt)throws Exception{try{return attempt.run(false);}catch(HttpFault e){if(e.status!=401)throw e;return attempt.run(true);}}
    static final int LIMIT = 16*1024*1024;
    private static final Pattern DAILY=Pattern.compile("notifications_(\\d{2})--(\\d{1,2})--(\\d{1,2})-\\.txt");
    static boolean eligible(String n){
        if(n==null)return false; Matcher m=DAILY.matcher(n); if(!m.matches())return false;
        try{LocalDate.of(2000+Integer.parseInt(m.group(1)),Integer.parseInt(m.group(2)),Integer.parseInt(m.group(3)));return true;}catch(RuntimeException ex){return false;}
    }
    static String day(String n){if(!eligible(n))return "";Matcher m=DAILY.matcher(n);m.matches();return String.format(Locale.ROOT,"%02d-%02d-%02d",Integer.parseInt(m.group(1)),Integer.parseInt(m.group(2)),Integer.parseInt(m.group(3)));}
    static Set<String> aliases(String n){String[] d=day(n).split("-");Set<String> a=new LinkedHashSet<>();for(String m:new String[]{d[1],Integer.toString(Integer.parseInt(d[1]))})for(String dd:new String[]{d[2],Integer.toString(Integer.parseInt(d[2]))})a.add("notifications_"+d[0]+"--"+m+"--"+dd+"-.txt");return a;}
    static String hash(byte[] b,String algo){
        try{byte[] h=MessageDigest.getInstance(algo).digest(b);StringBuilder s=new StringBuilder();for(byte x:h){s.append(Character.forDigit((x>>4)&15,16)).append(Character.forDigit(x&15,16));}return s.toString();}catch(Exception ex){throw new IllegalStateException(ex);}
    }
    static final class Remote{
        final String id,name,md5,etag,parent,version; final long size,modified; final boolean safe;
        Remote(String i,String n,String h,String e,String p,long s,long m,boolean ok,String v){version=v;id=i;name=n;md5=h;etag=e;parent=p;size=s;modified=m;safe=ok;}
    }
    interface Port {
        List<String> find(String parent,String name)throws Exception; Remote meta(String id)throws Exception; byte[] read(String id)throws Exception;
        String reserve()throws Exception; void create(String id,String p,String n,byte[] bytes)throws Exception;
        default boolean createWithResult(String id,String p,String n,byte[] bytes)throws Exception {
            create(id,p,n,bytes);return true;
        }
        void update(String id,String etag,byte[] bytes)throws Exception;
    }
    interface Ledger {String last(String p,String name);String pending(String parent,String name);void hold(String parent,String name,String id)throws Exception;void verified(String p,String n,String id,String hash)throws Exception;}
    interface Gate {void check()throws Exception;}
    static final class Hold extends IOException {Hold(String s){super(s);}}
    static boolean valid(Remote r,String p,String n){return r!=null&&r.safe&&p.equals(r.parent)&&n.equals(r.name);}
    static final class Report {
        final String id;final boolean uploaded;
        Report(String id,boolean uploaded){this.id=id;this.uploaded=uploaded;}
    }
    static String sync(Port d,Ledger ledger,Gate gate,String p,String n,byte[] b,long localTime)throws Exception {
        return syncReport(d,ledger,gate,p,n,b,localTime).id;
    }
    static Report syncReport(Port d,Ledger ledger,Gate gate,String p,String n,byte[] b,long localTime)throws Exception {
        boolean uploaded=false;
        if(!eligible(n)||b.length==0||b.length>LIMIT)throw new Hold("source");
        gate.check();String md=hash(b,"MD5");List<String> ids=d.find(p,n);String id;String last=ledger.last(p,n);
        if(ids.isEmpty()){
            if(!last.isEmpty())throw new Hold("removed");
            id=ledger.pending(p,n);
            if(id.isEmpty()){id=d.reserve();ledger.hold(p,n,id);}
            // Keep reserved ID across timeouts. A retry cannot create a second object.
            gate.check();uploaded=d.createWithResult(id,p,n,b);
        }else{
            if(ids.size()!=1)throw new Hold("duplicate");id=ids.get(0);Remote old=d.meta(id);
            if(!valid(old,p,n)||(!last.isEmpty()&&!last.startsWith(id+":")))throw new Hold("unsafe");
            if(old.size!=b.length||!md.equals(old.md5)){
                if((!last.isEmpty()&&!last.equals(id+":"+old.md5))||old.size<0||old.size>=b.length||old.modified<=0||localTime<=0||old.modified>localTime||((old.etag==null||old.etag.isEmpty())&&(old.version==null||old.version.isEmpty())))throw new Hold("remote");
                byte[] before=d.read(id);
                if(before.length!=old.size||!hash(before,"MD5").equals(old.md5))throw new Hold("changed");
                for(int i=0;i<before.length;i++)if(before[i]!=b[i])throw new Hold("remote");
                Remote now=d.meta(id);if(!valid(now,p,n)||!Objects.equals(old.etag,now.etag)||!Objects.equals(old.version,now.version)||old.size!=now.size||old.modified!=now.modified||!old.md5.equals(now.md5))throw new Hold("changed");
                gate.check();d.update(id,old.etag,b);uploaded=true;
            }
        }
        gate.check();List<String> after=d.find(p,n);
        if(after.size()!=1||!id.equals(after.get(0)))throw new IOException("unconfirmed");
        Remote end=d.meta(id);
        if(!valid(end,p,n)||end.size!=b.length||!md.equals(end.md5))throw new IOException("unconfirmed");
        gate.check();ledger.verified(p,n,id,md);return new Report(id,uploaded);
    }
}
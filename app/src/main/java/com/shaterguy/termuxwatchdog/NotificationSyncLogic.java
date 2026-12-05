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
    static final class Conditional {
        final boolean v2;final String header;
        Conditional(boolean v2,String header){this.v2=v2;this.header=header;}
    }
    static Conditional strongCondition(String tag){
        if(tag==null)return null;
        boolean v2=tag.startsWith("v2:");
        String opaque=v2?tag.substring(3):tag;
        int n=opaque.length();
        if(n<3||opaque.charAt(0)!='"'||opaque.charAt(n-1)!='"'||opaque.equals("\"*\""))return null;
        for(int i=1;i<n-1;i++){
            char c=opaque.charAt(i);
            if(!(c==0x21||(c>=0x23&&c<=0x7e)||(c>=0x80&&c<=0xff)))return null;
        }
        return new Conditional(v2,opaque);
    }
    static final class Remote{
        final String id,name,md5,sha256,etag,parent,version; final long size,modified; final boolean safe;
        Remote(String i,String n,String h,String e,String p,long s,long m,boolean ok,String v){this(i,n,h,e,p,s,m,ok,v,"");}
        Remote(String i,String n,String h,String e,String p,long s,long m,boolean ok,String v,String sha){
            version=v;id=i;name=n;md5=h;sha256=sha;etag=e;parent=p;size=s;modified=m;safe=ok;
        }
    }
    interface Port {
        List<String> find(String parent,String name)throws Exception; Remote meta(String id)throws Exception;
        String reserve()throws Exception; void create(String id,String p,String n,byte[] bytes)throws Exception;
        default boolean createWithResult(String id,String p,String n,byte[] bytes)throws Exception {
            create(id,p,n,bytes);return true;
        }
        void update(String id,String etag,byte[] bytes)throws Exception;
    }
    interface Ledger {
        String last(String p,String name);String pending(String parent,String name);void hold(String parent,String name,String id)throws Exception;
        void verified(String p,String n,String id,String hash)throws Exception;
        default void verifiedWithSha(String p,String n,String id,String md5,String sha)throws Exception{verified(p,n,id,md5);}
    }
    static String sourceStamp(String documentId,long modified,long size){return documentId+":"+modified+":"+size;}
    static boolean sameSuccessfulSource(String documentId,long modified,long size,String stamp,String proof,String recorded){
        // Dev16 committed these three values together after the confirmed copy. No stream is needed
        // to recognize the same SAF document, metadata and previously verified Drive file.
        if(documentId==null||documentId.isEmpty()||modified<=0||size<0||proof==null||recorded==null
                ||!sourceStamp(documentId,modified,size).equals(stamp))return false;
        int separator=recorded.indexOf(':');
        if(separator<=0)return false;
        String id=recorded.substring(0,separator);
        return id.matches("[A-Za-z0-9_-]{10,180}")&&recorded.substring(separator+1).matches("[0-9a-f]{32}")
                &&proof.startsWith(id+":")&&proof.substring(separator+1).matches("[0-9a-f]{64}");
    }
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
    interface SourceCheck {void check()throws Exception;default void stamp()throws Exception{}}
    static Report syncReport(Port d,Ledger ledger,Gate gate,String p,String n,byte[] b,long localTime)throws Exception {
        return syncCopy(d,ledger,gate,()->{},p,n,b);
    }
    private static boolean sameRevision(Remote a,Remote b){
        return Objects.equals(a.etag,b.etag)&&Objects.equals(a.version,b.version);
    }
    private static boolean sameId(Remote r,String p,String n,String id){return valid(r,p,n)&&id.equals(r.id);}
    private static boolean checksumMatches(Remote file,int size,String md5,String sha){
        if(file.size!=size)return false;
        if(file.sha256!=null&&!file.sha256.isEmpty())return sha.equals(file.sha256);
        return md5.equals(file.md5);
    }
    private static Remote confirm(Port d,Gate gate,String p,String n,String id,int size,String md,String sha)throws Exception{
        gate.check();List<String> found=d.find(p,n);
        if(found.size()!=1||!id.equals(found.get(0)))throw new IOException("unconfirmed");
        Remote first=d.meta(id);
        if(!sameId(first,p,n,id)||!checksumMatches(first,size,md,sha))throw new IOException("unconfirmed");
        gate.check();Remote end=d.meta(id);
        if(!sameId(end,p,n,id)||!sameRevision(first,end)||!checksumMatches(end,size,md,sha))throw new IOException("unconfirmed");
        return end;
    }
    static Report syncCopy(Port d,Ledger ledger,Gate gate,SourceCheck stable,String p,String n,byte[] b)throws Exception {
        if(!eligible(n)||b==null||b.length>LIMIT)throw new Hold("source");
        String md=hash(b,"MD5"),sha=hash(b,"SHA-256"),last=ledger.last(p,n),rejectedTag=null;
        String selected=null;
        for(int attempt=0;attempt<2;attempt++){
            gate.check();List<String> ids=d.find(p,n);
            if(ids.size()>1)throw new Hold("duplicate");
            if(ids.isEmpty()){
                if(!last.isEmpty()||selected!=null)throw new Hold("removed");
                String id=ledger.pending(p,n);
                if(id.isEmpty()){id=d.reserve();ledger.hold(p,n,id);}
                stable.check();gate.check();
                // A reserved ID is reused after a lost response; the source is never deleted.
                if(!d.find(p,n).isEmpty()){if(attempt==0)continue;throw new Hold("changed");}
                stable.check();gate.check();boolean written=d.createWithResult(id,p,n,b);
                confirm(d,gate,p,n,id,b.length,md,sha);
                stable.check();gate.check();ledger.verifiedWithSha(p,n,id,md,sha);
                return new Report(id,written);
            }
            String id=ids.get(0);
            if(selected!=null&&!selected.equals(id))throw new Hold("unsafe");
            selected=id;
            Remote old=d.meta(id);
            if(!sameId(old,p,n,id)||(!last.isEmpty()&&!last.startsWith(id+":")))throw new Hold("unsafe");
            // This can be a first check, a previous uncertain write, or a copy already at this revision.
            // A non-matching checksum never blocks replacing the existing private file.
            if(checksumMatches(old,b.length,md,sha)){
                confirm(d,gate,p,n,id,b.length,md,sha);
                stable.check();gate.check();ledger.verifiedWithSha(p,n,id,md,sha);
                return new Report(id,false);
            }
            Conditional validator=strongCondition(old.etag);
            if(rejectedTag!=null&&(validator==null||rejectedTag.equals(old.etag)))throw new HttpFault(412);
            if(validator==null&&(old.version==null||!old.version.matches("[0-9]+")))throw new Hold("conditional");
            stable.check();gate.check();
            List<String> again=d.find(p,n);
            if(again.size()>1)throw new Hold("duplicate");
            if(again.size()!=1||!id.equals(again.get(0)))throw new Hold("changed");
            Remote before=d.meta(id);
            if(!sameId(before,p,n,id))throw new Hold("unsafe");
            if(!sameRevision(old,before)){if(attempt==0)continue;throw new Hold("changed");}
            stable.stamp();gate.check();
            try{d.update(id,validator==null?null:old.etag,b);}
            catch(HttpFault fail){
                if(fail.status!=412||attempt!=0||validator==null)throw fail;
                rejectedTag=old.etag;
                continue;
            }
            confirm(d,gate,p,n,id,b.length,md,sha);
            stable.check();gate.check();ledger.verifiedWithSha(p,n,id,md,sha);
            return new Report(id,true);
        }
        throw new Hold("changed");
    }
}
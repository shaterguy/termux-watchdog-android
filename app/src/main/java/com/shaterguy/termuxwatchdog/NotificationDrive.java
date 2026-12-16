package com.shaterguy.termuxwatchdog;

import android.content.Context;
import android.net.Network;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.io.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.json.*;
import javax.net.ssl.HttpsURLConnection;

final class NotificationDrive implements NotificationSyncLogic.Port {
    // A reserved Drive ID survives timeouts, so a retry cannot create a second copy.
    void writableFolder(String folder) throws Exception {
        JSONObject f=rawMeta(folder).json();
        if(f.optBoolean("trashed") || !"application/vnd.google-apps.folder".equals(f.optString("mimeType"))
                || !f.getJSONObject("capabilities").optBoolean("canAddChildren")) throw new IOException("folder");
    }

    void uploadNew(String file,String parent,String name,String mime,android.net.Uri source,long size) throws Exception {
        String boundary="watchdog"+UUID.randomUUID();
        JSONObject meta=new JSONObject().put("id",id(file)).put("name",name)
                .put("parents",new JSONArray().put(id(parent))).put("mimeType",mime);
        byte[] prefix=("--"+boundary+"\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n"+meta+
                "\r\n--"+boundary+"\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] suffix=("\r\n--"+boundary+"--\r\n").getBytes(StandardCharsets.UTF_8);
        gate.check();
        if(token==null)token=access(null);
        URL url=new URL(UP+"files?uploadType=multipart&supportsAllDrives=true&fields=id");
        HttpsURLConnection c=(HttpsURLConnection)(network==null?url.openConnection():network.openConnection(url));
        try {
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(60000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Authorization","Bearer "+token);
            c.setRequestProperty("Content-Type","multipart/related; boundary="+boundary);
            if(size>=0)c.setFixedLengthStreamingMode(size+prefix.length+suffix.length);
            else c.setChunkedStreamingMode(65536);
            try(InputStream in=app.getContentResolver().openInputStream(source)){
                if(in==null)throw new IOException("source");
                try(OutputStream out=c.getOutputStream()){
                    out.write(prefix);
                    byte[] buffer=new byte[65536];
                    for(int n;(n=in.read(buffer))!=-1;){
                        gate.check();
                        out.write(buffer,0,n);
                    }
                    gate.check();
                    out.write(suffix);
                }
            }
            int code=c.getResponseCode();
            if(code==409){
                JSONObject existing=rawMeta(file).json();
                if(!existing.optBoolean("trashed") && name.equals(existing.optString("name"))
                        && parent.equals(existing.getJSONArray("parents").optString(0))) return;
            }
            if(code==401){token=access(token);throw new AuthNeeded();}
            if(code<200||code>=300)throw new Fault(code);
            try(InputStream in=c.getInputStream()){
                if(!file.equals(new Reply(readBound(in,8192),null).json().getString("id")))throw new IOException("id");
            }
        } finally { c.disconnect(); }
    }
    private static final String API="https://www.googleapis.com/drive/v3/", UP="https://www.googleapis.com/upload/drive/v3/";
    private static final String F="id,name,mimeType,parents,ownedByMe,shared,trashed,size,md5Checksum,sha256Checksum,version,modifiedTime,capabilities(canEdit,canAddChildren)";
    private final Context app; private final NotificationSyncLogic.Gate gate; private final Network network; private String token;
    NotificationDrive(Context ctx,NotificationSyncLogic.Gate gate){this(ctx,gate,null);}
    NotificationDrive(Context ctx,NotificationSyncLogic.Gate gate,Network network){app=ctx.getApplicationContext();this.gate=gate;this.network=network;}
    static final class Fault extends NotificationSyncLogic.HttpFault {Fault(int status){super(status);}}
    static final class AuthNeeded extends IOException {}
    static final class Reply {final byte[] bytes; final String etag;Reply(byte[] b,String e){bytes=b;etag=e;} JSONObject json()throws Exception{return new JSONObject(new String(bytes,StandardCharsets.UTF_8));}}
    private String access(String rejected)throws Exception{
        AuthCoordinator.Result r=NativeAuthRuntime.get(app).auth.request(rejected).get(8,TimeUnit.SECONDS);
        if(!r.ok()){if("AUTH_REAUTH_REQUIRED".equals(r.code))throw new AuthNeeded();throw new IOException("auth-unavailable");}return r.token;
    }
    private static String enc(String s)throws Exception{return URLEncoder.encode(s,"UTF-8").replace("+","%20");}
    static boolean legalId(String s){return s!=null&&s.matches("[A-Za-z0-9_-]{10,180}");}
    private static String id(String s)throws NotificationSyncLogic.Hold {if(!legalId(s))throw new NotificationSyncLogic.Hold("ID");return s;}
    private Reply request(String method,String url,byte[] b,String type,String match,int max)throws Exception {
        return request(method,url,b,type,match,max,true);
    }
    private Reply request(String method,String url,byte[] b,String type,String match,int max,boolean retryRejected)throws Exception {
        gate.check();if(token==null)token=access(null);
        NotificationSyncLogic.Attempt<Reply> attempt=rejected->{
            gate.check();if(rejected)token=access(token);
            gate.check();URL u=new URL(url);HttpsURLConnection c=(HttpsURLConnection)(network==null?u.openConnection():network.openConnection(u));
            try{
                c.setInstanceFollowRedirects(false);c.setConnectTimeout(10000);c.setReadTimeout(18000);c.setUseCaches(false);c.setRequestMethod(method);
                c.setRequestProperty("Authorization","Bearer "+token);c.setRequestProperty("Accept-Encoding","identity");
                if(match!=null)c.setRequestProperty("If-Match",match);
                if(b!=null){c.setDoOutput(true);c.setRequestProperty("Content-Type",type);c.setFixedLengthStreamingMode(b.length);
                    try(OutputStream out=c.getOutputStream()){for(int at=0;at<b.length;){gate.check();int k=Math.min(65536,b.length-at);out.write(b,at,k);at+=k;}}}
                int code=c.getResponseCode();
                if(code<200||code>=300){if(code==403){try(InputStream err=c.getErrorStream()){String reason=new String(readBound(err,65536),StandardCharsets.UTF_8);if(reason.contains("rateLimitExceeded")||reason.contains("userRateLimitExceeded")||reason.contains("Rate Limit Exceeded"))throw new Fault(429);}catch(Fault ex){throw ex;}catch(IOException ignore){}}throw new Fault(code);}
                try(InputStream in=c.getInputStream()){return new Reply(readBound(in,max),c.getHeaderField("ETag"));}
            }finally{c.disconnect();}
        };
        try{return retryRejected?NotificationSyncLogic.retry401(attempt):attempt.run(false);}
        catch(Fault ex){
            if(ex.status==401){
                if(retryRejected)throw new AuthNeeded();
                // Refresh the credential for a later pass without repeating the media request.
                gate.check();token=access(token);
            }
            throw ex;
        }
    }
    static byte[] readBound(InputStream in,int max)throws IOException{
        if(in==null)throw new IOException("missing-stream");ByteArrayOutputStream o=new ByteArrayOutputStream();byte[] buf=new byte[16384];
        for(int n;(n=in.read(buf))!=-1;){if(o.size()+n>max)throw new NotificationSyncLogic.Hold("limit");o.write(buf,0,n);}return o.toByteArray();
    }
    private Reply rawMeta(String i)throws Exception{return request("GET",API+"files/"+id(i)+"?fields="+enc(F),null,null,null,131072);}
    static boolean privateItem(JSONObject j){return j.optBoolean("ownedByMe",false)&&j.has("shared")&&!j.optBoolean("shared",true)&&j.has("trashed")&&!j.optBoolean("trashed",true);}
    void checkFolder(String i)throws Exception{JSONObject f=rawMeta(i).json();JSONObject cap=f.optJSONObject("capabilities");if(!privateItem(f)||!i.equals(f.optString("id"))||!"application/vnd.google-apps.folder".equals(f.optString("mimeType"))||cap==null||!cap.optBoolean("canAddChildren"))throw new NotificationSyncLogic.Hold("folder");}
    public List<String> find(String p,String n)throws Exception {
        if(!NotificationSyncLogic.eligible(n))throw new NotificationSyncLogic.Hold("name");
        List<String> conditions=new ArrayList<>();for(String alias:NotificationSyncLogic.aliases(n))conditions.add("name='"+alias+"'");
        String base=API+"files?spaces=drive&corpora=user&pageSize=100&fields="+enc("nextPageToken,incompleteSearch,files(id)")+"&q="+enc("'"+id(p)+"' in parents and trashed=false and ("+String.join(" or ",conditions)+")");
        String page="";List<String> ids=new ArrayList<>();Set<String> seen=new HashSet<>();do{if(!seen.add(page))throw new IOException("list");JSONObject x=request("GET",base+(page.isEmpty()?"":"&pageToken="+enc(page)),null,null,null,524288).json();if(x.optBoolean("incompleteSearch"))throw new IOException("list");JSONArray arr=x.getJSONArray("files");for(int i=0;i<arr.length();i++)ids.add(id(arr.getJSONObject(i).getString("id")));if(ids.size()>1)return ids;page=x.optString("nextPageToken");}while(!page.isEmpty());return ids;
    }
    public NotificationSyncLogic.Remote meta(String i)throws Exception{Reply r=rawMeta(i);JSONObject x=r.json();JSONArray parents=x.optJSONArray("parents");String p=parents!=null&&parents.length()==1?parents.getString(0):"";long when=0;try{when=java.time.Instant.parse(x.getString("modifiedTime")).toEpochMilli();}catch(Exception ignore){}
        JSONObject cap=x.optJSONObject("capabilities");boolean ok=privateItem(x)&&i.equals(x.optString("id"))&&cap!=null&&cap.optBoolean("canEdit")&&!x.optString("mimeType").startsWith("application/vnd.google-apps.");
        String tag=r.etag;
        if(ok&&(tag==null||tag.isEmpty())){
            // v2 still exposes the file ETag as a documented field; keep the conditional write on the same API version.
            try{JSONObject v2=request("GET","https://www.googleapis.com/drive/v2/files/"+id(i)+"?fields=id,etag,title,md5Checksum,fileSize",null,null,null,16384).json();
            if(i.equals(v2.optString("id"))&&x.optString("name").equals(v2.optString("title"))&&x.optString("md5Checksum").equals(v2.optString("md5Checksum"))&&x.optLong("size",-1)==v2.optLong("fileSize",-2)&&!v2.optString("etag").isEmpty())tag="v2:"+v2.getString("etag");}catch(Fault ex){if(ex.status!=400&&ex.status!=403&&ex.status!=404)throw ex;}
        }
        return new NotificationSyncLogic.Remote(i,x.optString("name"),x.optString("md5Checksum"),tag,p,x.optLong("size",-1),when,ok,x.optString("version"),x.optString("sha256Checksum"));}
    public String reserve()throws Exception{return id(request("GET",API+"files/generateIds?count=1&space=drive&type=files",null,null,null,8192).json().getJSONArray("ids").getString(0));}
    public void create(String i,String p,String n,byte[] bytes)throws Exception {createWithResult(i,p,n,bytes);}
    @Override public boolean createWithResult(String i,String p,String n,byte[] bytes)throws Exception {
        JSONObject j=new JSONObject().put("id",id(i)).put("name",n).put("mimeType","text/plain").put("parents",new JSONArray().put(id(p)));
        String b="wd"+UUID.randomUUID();ByteArrayOutputStream out=new ByteArrayOutputStream();
        out.write(("--"+b+"\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n"+j+"\r\n--"+b+"\r\nContent-Type: text/plain\r\n\r\n").getBytes(StandardCharsets.UTF_8));out.write(bytes);out.write(("\r\n--"+b+"--\r\n").getBytes(StandardCharsets.US_ASCII));
        try{request("POST",UP+"files?uploadType=multipart&fields=id",out.toByteArray(),"multipart/related; boundary="+b,null,16384);return true;}catch(Fault ex){if(ex.status!=409)throw ex;return false;} // same reserved ID may have already reached Drive; caller verifies its content.
    }
    public void update(String i,String etag,byte[] bytes)throws Exception{
        NotificationSyncLogic.Conditional check=NotificationSyncLogic.strongCondition(etag);
        if(etag!=null&&check==null)throw new NotificationSyncLogic.Hold("conditional");
        if(check!=null&&check.v2)request("PUT","https://www.googleapis.com/upload/drive/v2/files/"+id(i)+"?uploadType=media&fields=id",
                bytes,"text/plain",check.header,16384,false);
        else request("PATCH",UP+"files/"+id(i)+"?uploadType=media&fields=id",
                bytes,"text/plain",check==null?null:check.header,16384,false);
    }
}
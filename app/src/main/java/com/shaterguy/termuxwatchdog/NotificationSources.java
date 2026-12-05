package com.shaterguy.termuxwatchdog;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.*;
import java.util.*;

final class NotificationSources implements NotificationSyncLogic.Ledger {
    final Context app;final SharedPreferences pref;final ContentResolver res;
    NotificationSources(Context c){app=c.getApplicationContext();res=app.getContentResolver();pref=app.getSharedPreferences("notification_file_sync_v1",Context.MODE_PRIVATE);}
    String tree(){return pref.getString("tree","");}String dest(){return pref.getString("dest","");}boolean enabled(){return pref.getBoolean("enabled",false);}
    boolean grant(){String t=tree();for(android.content.UriPermission u:res.getPersistedUriPermissions())if(u.isReadPermission()&&u.getUri().toString().equals(t))return true;return false;}
    void grant(Uri u,int flags)throws IOException{
        if(u==null||!"content".equals(u.getScheme())||!"com.android.externalstorage.documents".equals(u.getAuthority())||!DocumentsContract.isTreeUri(u)||((flags&Intent.FLAG_GRANT_READ_URI_PERMISSION)==0))throw new IOException("tree");
        String name=DocumentsContract.getTreeDocumentId(u);if(!name.matches("^[^:]+:[^/]+/.+$"))throw new IOException("folder");
        String old=tree();res.takePersistableUriPermission(u,Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if(!pref.edit().putString("tree",u.toString()).commit())throw new IOException("prefs");
        if(!old.isEmpty()&&!old.equals(u.toString())){try{res.releasePersistableUriPermission(Uri.parse(old),Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(SecurityException ignore){}}
    }
    void status(String s){pref.edit().putString("status",s).apply();}
    String status(){return pref.getString("status","아직 실행하지 않았습니다.");}
    private String key(String p,String n){return p+":"+n;}
    public String last(String p,String n){return pref.getString("verified:"+key(p,n),"");}
    public String pending(String p,String n){return pref.getString("pending:"+key(p,n),"");}
    public void hold(String p,String n,String id)throws IOException{if(!pref.edit().putString("pending:"+key(p,n),id).commit())throw new IOException("prefs");}
    public void verified(String p,String n,String id,String md)throws IOException{if(!pref.edit().putString("verified:"+key(p,n),id+":"+md).remove("pending:"+key(p,n)).commit())throw new IOException("prefs");}
    private String scope(Item i){return "stamp:"+tree()+":"+key(dest(),i.name);}
    long auditAge(Item i){return pref.getLong("audit:"+scope(i),0L);}void audited(Item i){pref.edit().putLong("audit:"+scope(i),System.currentTimeMillis()).apply();}
    int duplicateCount;
    boolean unchanged(Item i){return i.time>0&&i.size>=0&&pref.getString(scope(i),"").equals(i.id+":"+i.time+":"+i.size);}
    void mark(Item i)throws IOException{if(!pref.edit().putString(scope(i),i.id+":"+i.time+":"+i.size).commit())throw new IOException("prefs");}
    static final class Item{final String name,id;final long size,time;Item(String n,String i,long s,long t){name=n;id=i;size=s;time=t;}}
    static final String[] COLS={DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_SIZE,DocumentsContract.Document.COLUMN_LAST_MODIFIED,DocumentsContract.Document.COLUMN_MIME_TYPE};
    private static Item from(Cursor c){return new Item(c.getString(0),c.getString(1),c.isNull(2)?-1:c.getLong(2),c.isNull(3)?0:c.getLong(3));}
    List<Item> items()throws IOException{
        Uri t=Uri.parse(tree());Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(t,DocumentsContract.getTreeDocumentId(t));
        List<Item> out=new ArrayList<>();Set<String> names=new HashSet<>();Set<String> dup=new HashSet<>();
        try(Cursor c=res.query(children,COLS,null,null,null)){if(c==null)throw new IOException("source");while(c.moveToNext()){
            Item i=from(c);if(NotificationSyncLogic.eligible(i.name)&&!DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(4))){String day=NotificationSyncLogic.day(i.name);if(!names.add(day))dup.add(day);out.add(i);}
        }if(c.getExtras().getBoolean(DocumentsContract.EXTRA_LOADING,false))throw new IOException("source-loading");}
        duplicateCount=dup.size();out.removeIf(i->dup.contains(NotificationSyncLogic.day(i.name)));
        out.sort((a,b)->Long.compare(b.time,a.time));return out;
    }
    private Item stat(Uri u)throws IOException{try(Cursor c=res.query(u,COLS,null,null,null)){if(c==null||!c.moveToFirst())throw new IOException("source");return from(c);}}
    private static boolean same(Item a,Item b){return a.name.equals(b.name)&&a.id.equals(b.id)&&a.time==b.time&&a.size==b.size;}
    static final class Busy extends IOException {Busy(){super("source-writing");}}
    byte[] snapshot(Item i)throws Exception{
        long now=System.currentTimeMillis();
        if(i.size<0||i.size>NotificationSyncLogic.LIMIT||i.time<=0||i.time>now+30_000L)throw new NotificationSyncLogic.Hold("source");
        if(i.time>now-3000)throw new Busy();
        if(i.size==0)throw new NotificationSyncLogic.Hold("empty");
        Uri u=DocumentsContract.buildDocumentUriUsingTree(Uri.parse(tree()),i.id);if(!same(i,stat(u)))throw new Busy();
        byte[] a,b;try(InputStream s=res.openInputStream(u)){a=NotificationDrive.readBound(s,NotificationSyncLogic.LIMIT);}
        try(InputStream s=res.openInputStream(u)){b=NotificationDrive.readBound(s,NotificationSyncLogic.LIMIT);}
        if(i.size!=a.length||!same(i,stat(u))||!Arrays.equals(a,b))throw new Busy();
        return a;
    }
}
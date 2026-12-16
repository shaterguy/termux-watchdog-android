package com.shaterguy.termuxwatchdog;

import android.app.job.*;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class NewFileJob extends JobService {
    private static final int JOB=0x574412;
    private static final ExecutorService IO=Executors.newSingleThreadExecutor();
    private final Map<JobParameters,AtomicBoolean> active=new IdentityHashMap<>();

    static SharedPreferences settings(Context c){
        return c.getSharedPreferences("new_folder",MODE_PRIVATE);
    }

    static void enable(Context c,boolean yes){
        JobScheduler jobs=c.getSystemService(JobScheduler.class);
        SharedPreferences p=settings(c);
        if(yes){
            JobInfo periodic=new JobInfo.Builder(JOB,new ComponentName(c,NewFileJob.class))
                    .setPeriodic(NotificationSyncPolicy.INTERVAL_MS).setPersisted(true)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build();
            if(jobs.schedule(periodic)!=JobScheduler.RESULT_SUCCESS){
                p.edit().putString("status","자동 동기화를 예약하지 못했습니다.").apply();
                return;
            }
        }
        p.edit().putBoolean("on",yes).putString("run",UUID.randomUUID().toString())
                .putString("status",yes?"폴더를 확인하고 있습니다.":"동기화를 중지했습니다.").apply();
        if(yes)now(c);
        else jobs.cancel(JOB);
    }

    static void now(Context c){
        Context app=c.getApplicationContext();
        Pass pass=new Pass(app,new AtomicBoolean());
        IO.execute(pass);
    }

    @Override public boolean onStartJob(JobParameters params){
        AtomicBoolean stop=new AtomicBoolean();
        active.put(params,stop);
        Pass pass=new Pass(getApplicationContext(),stop);
        Handler main=new Handler(Looper.getMainLooper());
        IO.execute(()->{
            pass.run();
            main.post(()->{if(active.remove(params)!=null)jobFinished(params,false);});
        });
        return true;
    }

    @Override public boolean onStopJob(JobParameters params){
        AtomicBoolean stop=active.remove(params);
        if(stop!=null)stop.set(true);
        return true;
    }

    private static final class Entry {
        final String name,mime;
        final long size;
        Entry(Cursor c){
            name=c.getString(1);
            mime=c.isNull(2)?"application/octet-stream":c.getString(2);
            size=c.isNull(3)?-1:c.getLong(3);
        }
    }

    private static final class Pass implements Runnable,NewFiles.Store {
        final SharedPreferences p;
        final Context app;
        final AtomicBoolean stop;
        final String generation;
        final Map<String,Entry> entries=new LinkedHashMap<>();
        SharedPreferences ledger,base;
        Set<String> initial;
        NotificationDrive drive;
        Uri tree;
        String dest;
        int sent;
        boolean authorized,folderReady;

        Pass(Context c,AtomicBoolean stop){
            app=c;
            p=settings(c);
            this.stop=stop;
            generation=p.getString("run","");
        }
        boolean current(){
            return !stop.get() && p.getBoolean("on",false) && generation.equals(p.getString("run",""));
        }
        void check() throws InterruptedException {
            if(!current())throw new InterruptedException();
        }
        void status(String msg){
            if(current())p.edit().putString("status",msg).apply();
        }
        @Override public void run(){
            try {
                check();
                tree=Uri.parse(p.getString("tree",""));
                dest=p.getString("dest","");
                String pair=tree.toString()+"\n"+dest;
                String scope=UUID.nameUUIDFromBytes(pair.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
                ledger=app.getSharedPreferences("new_files_"+scope,MODE_PRIVATE);
                base=app.getSharedPreferences("new_base_"+scope,MODE_PRIVATE);
                initial=base.getStringSet("initial",Collections.emptySet());
                drive=new NotificationDrive(app,this::check);
                status("폴더를 확인하고 있습니다.");
                Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
                String[] columns={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,
                        Document.COLUMN_MIME_TYPE,Document.COLUMN_SIZE};
                try(Cursor c=app.getContentResolver().query(children,columns,null,null,null)){
                    if(c==null || c.getExtras().getBoolean(DocumentsContract.EXTRA_LOADING)
                            || c.getExtras().containsKey(DocumentsContract.EXTRA_ERROR))throw new IOException("listing");
                    while(c.moveToNext()){
                        if(!Document.MIME_TYPE_DIR.equals(c.getString(2)))entries.put(c.getString(0),new Entry(c));
                    }
                }
                check();
                boolean first=!initialized();
                int failures=NewFiles.sync(entries.keySet(),this);
                String message=first?"첫 동기화 완료 · 기존 파일은 올리지 않았습니다.":
                        "업로드 "+sent+"개"+(failures==0?"":" · 다음에 다시 시도 "+failures+"개");
                if(authorized)message+="\nGoogle 인증을 다시 확인해 주세요.";
                else if(failures>0)message+="\n원본과 Drive 폴더, 네트워크를 확인해 주세요.";
                if(current())p.edit().putLong("first",base.getLong("first",0))
                        .putLong("last",System.currentTimeMillis()).putString("status",message).apply();
            } catch(InterruptedException stopped){
                // A disabled or superseded pass must not overwrite the new configuration.
            } catch(Exception error){status("원본 폴더를 읽거나 기록하지 못했습니다. 폴더 권한을 확인해 주세요.");}
        }
        public boolean initialized(){return base.contains("first");}
        public void baseline(Set<String> ids) throws Exception {
            check();
            if(!base.edit().putStringSet("initial",new HashSet<>(ids))
                    .putLong("first",System.currentTimeMillis()).commit())throw new IOException("baseline");
        }
        public boolean known(String id){return initial.contains(id)||ledger.contains("done:"+id);}
        public void upload(String id) throws Exception {
            check();
            try {
                if(!folderReady){drive.writableFolder(dest);folderReady=true;}
                String key="pending:"+id;
                String remote=ledger.getString(key,null);
                if(remote==null){
                    remote=drive.reserve();
                    if(!ledger.edit().putString(key,remote).commit())throw new IOException("reserve");
                }
                Entry e=entries.get(id);
                drive.uploadNew(remote,dest,e.name,e.mime,DocumentsContract.buildDocumentUriUsingTree(tree,id),e.size);
                if(!ledger.edit().remove(key).putBoolean("done:"+id,true).commit())throw new IOException("done");
                sent++;
            } catch(NotificationDrive.AuthNeeded e){authorized=true;throw e;}
        }
    }
}

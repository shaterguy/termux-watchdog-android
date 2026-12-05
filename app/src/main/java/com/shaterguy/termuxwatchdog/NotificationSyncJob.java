package com.shaterguy.termuxwatchdog;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.os.SystemClock;
import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Collections;
import java.util.Set;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class NotificationSyncJob extends JobService {
    static final int PERIOD=0x574410, ONCE=0x574411;
    private static final long BUDGET_MS=110_000L;
    private static final long BACKOFF_MS=60_000L;
    private static final Object LOCK=new Object();
    private static final ExecutorService QUEUE=Executors.newSingleThreadExecutor();
    private static Ticket running,visible;
    private static final Set<Ticket> QUEUED_JOBS=Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<JobParameters,Ticket> active=new IdentityHashMap<>();
    private final Handler main=new Handler(Looper.getMainLooper());

    private static final class Ticket {
        final String generation;
        final Object owner;
        final boolean full,force;
        final Network network;
        final AtomicBoolean stopped=new AtomicBoolean();
        Ticket(NotificationSources s,Object owner,boolean full,boolean force,Network network){
            generation=s.pref.getString("generation","");this.owner=owner;this.full=full;this.force=force;this.network=network;
        }
        boolean current(NotificationSources s){
            return NotificationSyncPolicy.current(generation,s.pref.getString("generation",""),s.enabled(),stopped.get());
        }
    }
    private static JobScheduler scheduler(Context c){return c.getSystemService(JobScheduler.class);}
    static ConnectivityManager connectivity(Context c){return c.getSystemService(ConnectivityManager.class);}
    static boolean verifiedNetwork(NetworkCapabilities caps){
        return caps!=null&&caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                &&caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }
    private static Network validated(Context c){
        ConnectivityManager m=connectivity(c);if(m==null)return null;
        Network n=m.getActiveNetwork();
        return n!=null&&verifiedNetwork(m.getNetworkCapabilities(n))?n:null;
    }
    private static boolean schedule(Context c,int id,String generation){
        JobScheduler s=scheduler(c);
        if(s==null)return false;
        try{
            JobInfo existing=s.getPendingJob(id);
            if(existing!=null&&generation.equals(existing.getExtras().getString("epoch","")))return true;
            // A dev14 job has no epoch. Replace it once; do not reset a current cadence or backoff.
            PersistableBundle data=new PersistableBundle();data.putString("epoch",generation);
            JobInfo.Builder b=new JobInfo.Builder(id,new ComponentName(c,NotificationSyncJob.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setExtras(data);
            if(id==PERIOD)b.setPeriodic(NotificationSyncPolicy.INTERVAL_MS).setPersisted(true);
            else b.setBackoffCriteria(BACKOFF_MS,JobInfo.BACKOFF_POLICY_EXPONENTIAL);
            return s.schedule(b.build())==JobScheduler.RESULT_SUCCESS;
        }catch(RuntimeException e){return false;}
    }
    private static boolean ensurePeriodic(Context c,NotificationSources s){
        boolean ok=schedule(c,PERIOD,s.pref.getString("generation",""));
        if(s.pref.getBoolean("period_error",false)==ok)s.pref.edit().putBoolean("period_error",!ok).apply();
        return ok;
    }
    private static void cancel(Context c){
        JobScheduler s=scheduler(c);
        if(s!=null){s.cancel(PERIOD);s.cancel(ONCE);}
    }
    static boolean setEnabled(Context c,Object owner,boolean on){
        Context app=c.getApplicationContext();NotificationSources s=new NotificationSources(app);
        synchronized(LOCK){
            boolean changed=NotificationSyncLogic.toggle(new NotificationSyncLogic.SwitchPort(){
                public boolean ready(){return s.grant()&&NotificationDrive.legalId(s.dest());}
                public boolean persist(boolean enabled){
                    return s.pref.edit().putBoolean("enabled",enabled).putString("generation",UUID.randomUUID().toString())
                            .putBoolean("launch_pending",enabled).remove("last_attempt").remove("last_finished").remove("outcome_v2").commit();
                }
                public boolean arm(){return ensurePeriodic(app,s);}
                public void stop(){
                    if(visible!=null){visible.stopped.set(true);visible=null;}
                    if(running!=null)running.stopped.set(true);
                    cancel(app);
                }
                public void status(String msg){s.status(msg);}
            },on);
            if(changed&&on)activate(app,s,owner,true);
            return changed;
        }
    }
    static void request(Context c,Object owner){
        Context app=c.getApplicationContext();NotificationSources s=new NotificationSources(app);
        synchronized(LOCK){
            if(!readyForRun(s))return;
            ensurePeriodic(app,s);activate(app,s,owner,true);
        }
    }
    static void foregroundEntered(Context c,Object owner){
        Context app=c.getApplicationContext();NotificationSources s=new NotificationSources(app);
        synchronized(LOCK){
            if(!s.enabled())return;
            if(!readyForRun(s)){ensurePeriodic(app,s);return;}
            Network n=validated(app);
            NotificationSyncPolicy.reenter(dispatch(app,s,owner,n,false),true,n!=null,
                    s.pref.getBoolean("launch_pending",false),s.pref.getLong("last_attempt",0),System.currentTimeMillis());
        }
    }
    static void foregroundExited(Context c,Object owner){
        Context app=c.getApplicationContext();NotificationSources s=new NotificationSources(app);
        synchronized(LOCK){
            Ticket t=visible;
            if(t==null||t.owner!=owner)return;
            boolean current=t.current(s);
            t.stopped.set(true);visible=null;
            if(current){s.pref.edit().putBoolean("launch_pending",true).apply();defer(app,s);}
        }
    }
    private static boolean readyForRun(NotificationSources s){
        if(!s.enabled())return false;
        if(!s.grant()||!NotificationDrive.legalId(s.dest())){
            s.pref.edit().putString("outcome_v2","원본 폴더와 Drive 연결을 다시 확인해 주세요.").apply();
            return false;
        }
        return true;
    }
    private static void activate(Context app,NotificationSources s,Object owner,boolean force){
        Network n=validated(app);
        NotificationSyncPolicy.activate(dispatch(app,s,owner,n,force),n!=null);
    }
    private static NotificationSyncPolicy.Dispatch dispatch(Context app,NotificationSources s,Object owner,Network n,boolean force){
        return new NotificationSyncPolicy.Dispatch(){
            public boolean ensurePeriodic(){return NotificationSyncJob.ensurePeriodic(app,s);}
            public boolean foreground(){return startVisible(app,s,owner,n,force);}
            public boolean defer(){return NotificationSyncJob.defer(app,s);}
        };
    }
    private static boolean defer(Context app,NotificationSources s){
        s.pref.edit().putBoolean("launch_pending",true).apply();
        boolean ok=schedule(app,ONCE,s.pref.getString("generation",""));
        if(!ok)s.pref.edit().putString("outcome_v2","바로 실행 예약을 접수하지 못했습니다.").apply();
        return ok;
    }
    private static boolean startVisible(Context app,NotificationSources s,Object owner,Network n,boolean force){
        if(visible!=null&&visible.current(s)||running!=null&&running.current(s))return true;
        for(Ticket queued:QUEUED_JOBS)if(queued.current(s))return true;
        Ticket t=new Ticket(s,owner,true,force,n);
        visible=t;
        s.pref.edit().putBoolean("launch_pending",true).apply();
        QUEUE.execute(()->{
            boolean retry=run(app,t);
            synchronized(LOCK){
                if(visible==t){
                    visible=null;
                    if(retry&&t.current(s))defer(app,s);
                }
            }
        });
        return true;
    }
    @Override public boolean onStartJob(JobParameters p){
        Context app=getApplicationContext();
        NotificationSources s=new NotificationSources(app);
        if(!s.enabled())return false;
        Network n=Build.VERSION.SDK_INT>=28?p.getNetwork():null;
        Ticket t=new Ticket(s,null,p.getJobId()==ONCE,false,n);
        if(!p.getExtras().containsKey("epoch")||!t.generation.equals(p.getExtras().getString("epoch","")))return false;
        synchronized(LOCK){if(!t.current(s))return false;QUEUED_JOBS.add(t);}
        active.put(p,t);
        QUEUE.execute(()->{
            boolean retry=run(app,t);
            main.post(()->{if(active.remove(p)==t&&!t.stopped.get())jobFinished(p,retry);});
        });
        return true;
    }
    @Override public boolean onStopJob(JobParameters p){
        Ticket t=active.remove(p);if(t==null)return false;
        NotificationSources s=new NotificationSources(this);
        boolean retry=t.current(s);t.stopped.set(true);
        synchronized(LOCK){QUEUED_JOBS.remove(t);}
        return retry;
    }
    @Override public void onDestroy(){
        synchronized(LOCK){for(Ticket t:active.values()){t.stopped.set(true);QUEUED_JOBS.remove(t);}}
        active.clear();super.onDestroy();
    }

    private static boolean run(Context c,Ticket t){
        NotificationSources s=new NotificationSources(c);
        synchronized(LOCK){
            QUEUED_JOBS.remove(t);
            if(!t.current(s))return false;
            if(!t.force&&NotificationSyncPolicy.recentlyFinished(s.pref.getLong("last_finished",0),System.currentTimeMillis()))return false;
            running=t;
            s.pref.edit().putLong("last_attempt",System.currentTimeMillis()).apply();
        }
        try{return process(c,s,t);}
        finally{synchronized(LOCK){if(running==t)running=null;}}
    }
    private static final class StopPass extends Exception {
        final boolean retry;
        StopPass(boolean retry,String message){super(message);this.retry=retry;}
    }
    private static StopPass driveError(NotificationDrive.Fault e){
        if(e.status==403||e.status==404)return new StopPass(false,"Drive 폴더에 접근할 수 없습니다. 폴더 연결을 확인해 주세요.");
        if(e.status==429)return new StopPass(true,"Drive 요청 한도에 도달했습니다. 다시 시도합니다.");
        return new StopPass(true,"Drive 응답을 확인하지 못했습니다. 다시 시도합니다.");
    }
    private static boolean process(Context c,NotificationSources s,Ticket t){
        NotificationSyncLogic.Gate gate=()->{if(!t.current(s)||Thread.currentThread().isInterrupted())throw new InterruptedException();};
        NotificationSyncPolicy.Count count=new NotificationSyncPolicy.Count();
        NotificationSyncReasons why=new NotificationSyncReasons();
        long deadline=SystemClock.elapsedRealtime()+BUDGET_MS;
        try{
            gate.check();
            if(!s.grant())throw new StopPass(false,"원본 폴더 읽기 권한을 다시 연결해 주세요.");
            Network n=t.network==null?validated(c):t.network;
            if(n==null)throw new StopPass(true,"Android가 인터넷 연결을 확인하지 못했습니다. 연결 후 다시 시도합니다.");
            String folder=s.dest();
            NotificationDrive drive=new NotificationDrive(c,gate,n);
            List<NotificationSyncPolicy.Entry<NotificationSources.Item>> entries=new ArrayList<>();
            for(NotificationSources.Item i:s.items()){
                gate.check();
                entries.add(new NotificationSyncPolicy.Entry<>(i,NotificationSyncLogic.day(i.name),false,s.auditAge(i),i.time));
            }
            count.held=s.duplicateCount;
            for(String name:s.duplicateNames)why.add(name,NotificationSyncReasons.Code.DUPLICATE);
            LocalDate today=LocalDate.now();DateTimeFormatter day=DateTimeFormatter.ofPattern("uu-MM-dd",Locale.ROOT);
            NotificationSyncPolicy.pass(entries,today.format(day),today.minusDays(1).format(day),t.full,gate,
                    ()->SystemClock.elapsedRealtime()<deadline,e->{
                NotificationSources.Item i=e.item;
                try{
                    gate.check();s.audited(i);
                    byte[] bytes=s.snapshot(i);
                    String sha=NotificationSyncLogic.hash(bytes,"SHA-256");
                    if(s.localUnchanged(i,folder,sha))return NotificationSyncPolicy.Visit.UNCHANGED;
                    drive.checkFolder(folder);
                    NotificationSyncLogic.Report report=NotificationSyncLogic.syncCopy(drive,s.fileLedger(i),gate,new NotificationSyncLogic.SourceCheck(){
                        public void check()throws Exception{s.reconfirm(i,bytes,gate);}
                        public void stamp()throws Exception{s.checkStamp(i);}
                    },folder,i.name,bytes);
                    return report.uploaded?NotificationSyncPolicy.Visit.UPLOADED:NotificationSyncPolicy.Visit.SAME;
                }catch(NotificationSyncLogic.Hold ex){
                    why.add(i.name,NotificationSyncReasons.hold(ex.getMessage()));
                    return NotificationSyncPolicy.Visit.HELD;
                }catch(NotificationSources.Busy ex){
                    why.add(i.name,NotificationSyncReasons.Code.BUSY);
                    throw ex;
                }catch(NotificationDrive.AuthNeeded ex){
                    why.add(i.name,NotificationSyncReasons.Code.AUTH);
                    throw new StopPass(false,"Google 인증이 필요합니다. 연결 화면에서 확인해 주세요.");
                }catch(NotificationDrive.Fault ex){
                    why.add(i.name,NotificationSyncReasons.http(ex.status));
                    if(ex.status==403||ex.status==404||ex.status==412)return NotificationSyncPolicy.Visit.HELD;
                    if(ex.status==429)throw driveError(ex);
                    throw ex;
                }catch(IOException ex){
                    why.add(i.name,NotificationSyncReasons.Code.IO);
                    throw ex;
                }
            },count);
            String result="업로드 "+count.uploaded+"개 · Drive 일치 "+(count.checked-count.uploaded)+"개 · 원본 변경 없음 "+count.unchanged+"개";
            if(count.held>0)result+=" · 보존 "+count.held+"개";
            if(count.retry||count.remaining)result+=" · 남은 파일 다시 확인";
            return finish(s,t,count.retry||count.remaining,result+why.screen(),!count.retry&&!count.remaining);
        }catch(InterruptedException e){return false;}
        catch(StopPass e){return finish(s,t,e.retry,e.getMessage()+why.screen(),false,count);}
        catch(NotificationDrive.AuthNeeded e){return finish(s,t,false,"Google 인증이 필요합니다. 연결 화면에서 확인해 주세요."+why.screen(),false,count);}
        catch(NotificationDrive.Fault e){StopPass failure=driveError(e);return finish(s,t,failure.retry,failure.getMessage()+why.screen(),false,count);}
        catch(NotificationSyncLogic.Hold e){return finish(s,t,false,"Drive 폴더가 비공개 동기화 조건을 충족하지 않습니다."+why.screen(),false,count);}
        catch(SecurityException e){return finish(s,t,false,"원본 폴더 읽기 권한을 확인해 주세요."+why.screen(),false,count);}
        catch(Exception e){return finish(s,t,true,"원본 또는 Drive 응답을 확인하지 못했습니다. 다시 시도합니다."+why.screen(),false,count);}
    }
    private static boolean finish(NotificationSources s,Ticket t,boolean retry,String message,boolean completed,NotificationSyncPolicy.Count count){
        return finish(s,t,retry,(count.checked>0?"업로드 "+count.uploaded+"개 · ":"")+message,completed);
    }
    private static boolean finish(NotificationSources s,Ticket t,boolean retry,String message,boolean completed){
        synchronized(LOCK){
            if(!t.current(s))return false;
            long time=System.currentTimeMillis();
            String when=new java.text.SimpleDateFormat("MM.dd HH:mm:ss",Locale.KOREA).format(new java.util.Date(time));
            android.content.SharedPreferences.Editor out=s.pref.edit().putBoolean("launch_pending",retry).putString("outcome_v2",when+" · "+message);
            if(completed)out.putLong("last_finished",time).putString("last_complete_v2",when+" · "+message);
            out.apply();
            if(!retry&&visible==t)visible=null; // A later Activity stop must not enqueue a finished request.
            return retry;
        }
    }

    private static String pendingReason(JobScheduler jobs,int id,boolean connected){
        if(Build.VERSION.SDK_INT>=34)try{
            int[] reasons=Build.VERSION.SDK_INT>=36?jobs.getPendingJobReasons(id):new int[]{jobs.getPendingJobReason(id)};
            boolean network=false;
            for(int reason:reasons)switch(reason){
                case JobScheduler.PENDING_JOB_REASON_BACKGROUND_RESTRICTION:
                    return "Android가 이 앱의 백그라운드 실행을 제한하고 있습니다.";
                case JobScheduler.PENDING_JOB_REASON_APP_STANDBY:
                case JobScheduler.PENDING_JOB_REASON_QUOTA:
                case JobScheduler.PENDING_JOB_REASON_CONSTRAINT_DEVICE_IDLE:
                    return "Android가 백그라운드 실행을 미루고 있습니다.";
                case JobScheduler.PENDING_JOB_REASON_CONSTRAINT_CONNECTIVITY:network=true;break;
                default:break;
            }
            if(network)return connected?"Android가 예약 실행에 쓸 네트워크를 기다립니다.":"인터넷 연결을 기다립니다.";
        }catch(RuntimeException ignored){}
        if(!connected)return "인터넷 연결을 기다립니다.";
        return id==ONCE?"바로 실행 예약됨 · Android 실행 대기":"자동 동기화 예약됨 · Android 실행 대기";
    }
    private static boolean isScheduled(JobScheduler jobs,int id,NotificationSources s){
        if(jobs==null)return false;
        try{
            JobInfo job=jobs.getPendingJob(id);
            return job!=null&&job.getExtras().containsKey("epoch")
                    &&s.pref.getString("generation","").equals(job.getExtras().getString("epoch",""));
        }catch(RuntimeException ignored){return false;}
    }
    static String status(Context c,NotificationSources s){
        if(!s.enabled())return s.status();
        List<String> lines=new ArrayList<>();
        synchronized(LOCK){
            if(running!=null&&running.current(s))lines.add("동기화 중");
            else if(visible!=null&&visible.current(s)||QUEUED_JOBS.stream().anyMatch(t->t.current(s)))lines.add("동기화 시작 대기");
        }
        if(lines.isEmpty()){
            JobScheduler jobs=scheduler(c);
            if(isScheduled(jobs,ONCE,s))lines.add(pendingReason(jobs,ONCE,validated(c)!=null));
            else if(isScheduled(jobs,PERIOD,s))lines.add(pendingReason(jobs,PERIOD,validated(c)!=null));
            else lines.add("자동 실행 예약을 확인하지 못했습니다.");
        }
        String outcome=s.pref.getString("outcome_v2","");
        String last=s.pref.getString("last_complete_v2","");
        if(!outcome.isEmpty())lines.add(outcome);
        if(!last.isEmpty()&&!last.equals(outcome))lines.add("마지막 완료 "+last);
        if(s.pref.getBoolean("period_error",false)&&!lines.get(0).startsWith("자동 실행 예약을"))lines.add("자동 실행 예약 실패 · 앱을 다시 열어 확인해 주세요.");
        return String.join("\n",lines);
    }
}
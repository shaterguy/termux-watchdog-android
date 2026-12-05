package com.shaterguy.termuxwatchdog;

import android.app.job.*;
import android.content.*;
import android.os.Handler;
import android.os.Looper;
import java.io.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class NotificationSyncJob extends JobService {
    static final int PERIOD=0x574410, ONCE=0x574411;
    static final Object GUARD=new Object();
    private static final ExecutorService queue=Executors.newSingleThreadExecutor();
    private final ConcurrentHashMap<Integer,AtomicBoolean> active=new ConcurrentHashMap<>();
    static JobScheduler sched(Context c){return (JobScheduler)c.getSystemService(Context.JOB_SCHEDULER_SERVICE);}
    static boolean arm(Context c,boolean immediate){JobScheduler s=sched(c);if(s==null)return false;ComponentName n=new ComponentName(c,NotificationSyncJob.class);
        if(s.getPendingJob(PERIOD)==null&&s.schedule(new JobInfo.Builder(PERIOD,n).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(15*60_000L).setPersisted(true).build())!=JobScheduler.RESULT_SUCCESS)return false;
        return !immediate||s.getPendingJob(ONCE)!=null||s.schedule(new JobInfo.Builder(ONCE,n).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setMinimumLatency(0).setBackoffCriteria(60000,JobInfo.BACKOFF_POLICY_EXPONENTIAL).build())==JobScheduler.RESULT_SUCCESS;}
    static boolean enabled(Context c,boolean yes){synchronized(GUARD){NotificationSources s=new NotificationSources(c);
        return NotificationSyncLogic.toggle(new NotificationSyncLogic.SwitchPort(){
            public boolean ready(){return s.grant()&&NotificationDrive.legalId(s.dest());}
            public boolean persist(boolean on){return s.pref.edit().putBoolean("enabled",on).putString("generation",java.util.UUID.randomUUID().toString()).commit();}
            public boolean arm(){return NotificationSyncJob.arm(c,true);}
            public void stop(){sched(c).cancel(PERIOD);sched(c).cancel(ONCE);}
            public void status(String msg){s.status(msg);}
        },yes);}}
    @Override public boolean onStartJob(JobParameters p){AtomicBoolean stop=new AtomicBoolean();active.put(p.getJobId(),stop);queue.execute(()->{
        boolean retry=work(stop,p.getJobId()==ONCE);new Handler(Looper.getMainLooper()).post(()->{if(active.remove(p.getJobId(),stop)&&!stop.get())jobFinished(p,retry);});
    });return true;}
    @Override public boolean onStopJob(JobParameters p){AtomicBoolean f=active.remove(p.getJobId());if(f!=null)f.set(true);return new NotificationSources(this).enabled();}
    @Override public void onDestroy(){for(AtomicBoolean f:active.values())f.set(true);active.clear();super.onDestroy();}
    private boolean work(AtomicBoolean stop,boolean fullAudit){NotificationSources s=new NotificationSources(this);if(!s.enabled())return false;String generation=s.pref.getString("generation","");
        java.util.function.BooleanSupplier current=()->!stop.get()&&s.enabled()&&generation.equals(s.pref.getString("generation",""));
        NotificationSyncLogic.Gate g=()->{if(!current.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedException();};
        try{g.check();if(!s.grant()){s.status("원본 폴더 읽기 권한을 다시 연결해 주세요.");return false;}
            String folder=s.dest();NotificationDrive d=new NotificationDrive(this,g);d.checkFolder(folder);int sent=0,held=0;boolean transientFailure=false;
            java.util.List<NotificationSources.Item> items=s.items();held+=s.duplicateCount;items.sort((a,b)->Long.compare(s.auditAge(a),s.auditAge(b)));int audits=0;
            for(NotificationSources.Item i:items){g.check();boolean audit=s.unchanged(i);if(audit&&!fullAudit&&audits>=3)continue;if(audit){audits++;s.audited(i);}
                try{byte[] bytes=s.snapshot(i);d.checkFolder(folder);NotificationSyncLogic.sync(d,s,g,folder,i.name,bytes,i.time);g.check();s.mark(i);s.audited(i);sent++;}
                catch(NotificationSyncLogic.Hold ex){held++;}
                catch(NotificationDrive.Fault ex){if(ex.status==403||ex.status==404||ex.status==412){held++;}else throw ex;}
                catch(NotificationDrive.AuthNeeded ex){throw ex;}
                catch(IOException ex){transientFailure=true;break;}
            }
            g.check();String time=new java.text.SimpleDateFormat("MM.dd HH:mm",java.util.Locale.KOREA).format(new java.util.Date());
            s.status(time+" 확인 완료 "+sent+"개"+(held==0?"":" · 충돌 또는 작성 중 "+held+"개 보존")+(transientFailure?" · 연결 재시도":""));return transientFailure;
        }catch(InterruptedException e){return false;}catch(NotificationDrive.Fault e){if(current.getAsBoolean())s.status(e.status==403||e.status==404?"Drive 폴더 접근이 거부됐습니다. 연결을 확인해 주세요.":"Drive 연결을 다시 시도합니다.");return e.status!=403&&e.status!=404;}
        catch(NotificationDrive.AuthNeeded e){if(current.getAsBoolean())s.status("Google 인증이 필요합니다. 연결 화면에서 확인해 주세요.");return false;}
        catch(NotificationSyncLogic.Hold e){if(current.getAsBoolean())s.status("폴더 또는 파일이 안전한 조건을 충족하지 않아 보존했습니다.");return false;}
        catch(SecurityException e){if(current.getAsBoolean())s.status("원본 폴더 읽기 권한을 확인해 주세요.");return false;}
        catch(Exception e){if(current.getAsBoolean())s.status("연결을 확인한 뒤 다시 시도합니다.");return true;}
    }
}
package com.shaterguy.termuxwatchdog;

import java.io.IOException;
import java.util.Comparator;
import java.util.List;

final class NotificationSyncPolicy {
    static final long INTERVAL_MS=15*60_000L;
    static final long REENTRY_MS=INTERVAL_MS;
    static final long RECENT_MS=30_000L;

    interface Dispatch {
        boolean ensurePeriodic();
        boolean foreground();
        boolean defer();
    }
    // Background scheduling and foreground execution are independent. A failed schedule is reported
    // separately and never mislabeled as lack of internet.
    static boolean activate(Dispatch d,boolean connected) {
        return connected&&d.foreground()||d.defer();
    }
    static boolean reenter(Dispatch d,boolean configured,boolean connected,boolean requestPending,long lastAttempt,long now) {
        if(!configured)return false;
        boolean scheduled=d.ensurePeriodic();
        if(requestPending||lastAttempt<=0||lastAttempt>now||now-lastAttempt>=REENTRY_MS) activate(d,connected);
        return scheduled;
    }
    static boolean recentlyFinished(long finished,long now){
        return finished>0&&now>=finished&&now-finished<RECENT_MS;
    }
    static boolean current(String expected,String current,boolean enabled,boolean stopped){
        return enabled&&!stopped&&expected.equals(current);
    }

    static final class Entry<T> {
        final T item;final String day;final boolean unchanged;final long lastConsidered,modified;
        Entry(T item,String day,boolean unchanged,long lastConsidered,long modified){
            this.item=item;this.day=day;this.unchanged=unchanged;this.lastConsidered=lastConsidered;this.modified=modified;
        }
        int priority(String today,String yesterday){
            if(!unchanged&&day.equals(today))return 0;
            if(!unchanged&&day.equals(yesterday))return 1;
            return unchanged?3:2;
        }
    }
    enum Visit { UPLOADED, SAME, HELD }
    interface Visitor<T> { Visit visit(Entry<T> entry)throws Exception; }
    interface TimeBudget { boolean hasTime(); }
    static final class Count {
        int uploaded,checked,held;
        boolean retry,remaining;
    }
    static <T> void pass(List<Entry<T>> entries,String today,String yesterday,boolean full,
                         NotificationSyncLogic.Gate gate,TimeBudget budget,Visitor<T> visitor,Count count)throws Exception {
        entries.sort(Comparator.<Entry<T>>comparingInt(x->x.priority(today,yesterday))
                .thenComparingLong(x->x.priority(today,yesterday)<2?0:x.lastConsidered)
                .thenComparing(Comparator.comparingLong((Entry<T> x)->x.modified).reversed())
                .thenComparing(x->x.day,Comparator.reverseOrder()));
        int audits=0;
        int auditLimit=full?6:3;
        for(Entry<T> e:entries){
            gate.check();
            if(e.unchanged&&audits>=auditLimit)continue;
            if(!budget.hasTime()){count.remaining=!e.unchanged;break;}
            if(e.unchanged)audits++;
            try{
                switch(visitor.visit(e)){
                    case UPLOADED: count.uploaded++;count.checked++;break;
                    case SAME: count.checked++;break;
                    case HELD: count.held++;break;
                }
            }catch(IOException e1){
                // Item-local read/transport problems do not block later dates. Explicitly global
                // failures are thrown by the adapter as non-IO errors and abort this pass.
                count.retry=true;
            }
        }
    }
}
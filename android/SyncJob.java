package cn.taodrive;

import android.app.job.*;
import android.content.SharedPreferences;

public class SyncJob extends JobService {
    static final java.util.concurrent.atomic.AtomicInteger active=new java.util.concurrent.atomic.AtomicInteger();
    volatile Thread task;
    public boolean onStartJob(JobParameters p) {
        active.incrementAndGet();
        task=new Thread(()->{
            try{
            boolean retry=false;
            SharedPreferences prefs=getSharedPreferences("vault",0);
            String message="";
            try {
                Link link=new Link(this,null);
                if(prefs.getBoolean("auto",false)){
                    int mask=prefs.getInt("scheduledScope",Groups.CUSTOM_BIT);
                    message=link.sync(mask,true,s->{});
                }
            } catch(InterruptedException cancelled){
                retry=prefs.getBoolean("auto",false)&&("手动任务优先".equals(cancelled.getMessage())||"等待非计费网络".equals(cancelled.getMessage()));
                message=retry?"已让出传输，等待下次调度":"上次定期备份已取消";
            } catch(Exception e){
                retry=true;message="未完成 · "+e.getMessage();
            }
            if(task==Thread.currentThread()){
                if(!message.isEmpty())prefs.edit().putString("periodicReport",message)
                    .putLong("periodicTime",System.currentTimeMillis()).apply();
                jobFinished(p,retry);
            }
            }finally{active.decrementAndGet();}
        },"TaoDrive-periodic");
        task.start();
        return true;
    }
    public boolean onStopJob(JobParameters p){
        Thread old=task;task=null;
        if(old!=null)old.interrupt();
        return true;
    }
}

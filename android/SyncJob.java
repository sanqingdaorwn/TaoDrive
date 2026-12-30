package cn.taodrive;
import android.app.job.*;
public class SyncJob extends JobService{
 Thread t;
 public boolean onStartJob(JobParameters p){
 t=new Thread(()->{boolean retry=false;try{Link l=new Link(this,null);if(l.prefs.getBoolean("auto",false))l.sync(s->{});}catch(Exception e){retry=true;}if(!Thread.currentThread().isInterrupted())jobFinished(p,retry);});t.start();return true;}
 public boolean onStopJob(JobParameters p){if(t!=null)t.interrupt();return true;}
}

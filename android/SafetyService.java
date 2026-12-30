package cn.taodrive;

import android.app.*;
import android.content.*;
import android.os.*;
import java.io.*;
import java.util.*;
import org.json.*;

/** A user-started read-only check. No Activity or deletion request is retained. */
public class SafetyService extends Service {
    static final String CHANNEL="safety";
    static final int NOTIFICATION=173;
    static final class Run {
        final String pin;
        final long start;
        volatile boolean running=true,cancelled;
        volatile String line="准备检查副本";
        final HashMap<String,String> known=new HashMap<>(),results=new HashMap<>();
        final HashMap<String,Integer> counts=new HashMap<>();
        final ArrayList<Library.Doc> ready=new ArrayList<>();
        long bytes;
        boolean complete;
        Run(String p,long t){pin=p;start=t;}
    }
    static volatile Run current;
    static SharedPreferences progress(Context c){return c.getSharedPreferences("safety-progress",0);}
    static long unfinished(Context c,String pin){
        long stamp=progress(c).getLong(pin,0),age=System.currentTimeMillis()-stamp;
        return age>=0&&age<86400000L?stamp:0;
    }
    static boolean busy(){Run r=current;return r!=null&&r.running;}
    static void begin(Main a,boolean resume){
        if(busy()){a.toast("正在检查副本");return;}
        String pin=a.link.pin;
        long t=resume?unfinished(a,pin):0;
        if(t==0)t=System.currentTimeMillis();
        Run r=new Run(pin,t);
        current=r;
        try{
            if(!progress(a).edit().putLong(pin,t).remove(pin+".note").commit())throw new IOException();
            a.startForegroundService(new Intent(a,SafetyService.class).putExtra("pin",pin).putExtra("start",t));
            if(Build.VERSION.SDK_INT>=33&&!Library.granted(a,android.Manifest.permission.POST_NOTIFICATIONS)){
                try{a.requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},82);}catch(Exception ignored){}
            }
        }catch(Exception e){
            r.line="系统未允许启动检查，请回到前台重试";
            r.running=false;
        }
        a.safety.watch();a.render(true);
    }
    public IBinder onBind(Intent intent){return null;}
    volatile Thread worker;
    volatile Run job;
    long last;
    Notification notification(String line){
        Intent open=new Intent(this,Main.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return new Notification.Builder(this,CHANNEL).setContentTitle("桃夭云盘 · 检查副本").setContentText(line)
            .setSmallIcon(android.R.drawable.stat_notify_sync).setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(this,173,open,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT)).build();
    }
    public int onStartCommand(Intent in,int flags,int id){
        if(worker!=null&&worker.isAlive())return START_REDELIVER_INTENT;
        String pin=in==null?null:in.getStringExtra("pin");
        long stamp=in==null?0:in.getLongExtra("start",0);
        if(pin==null||stamp<=0||unfinished(this,pin)!=stamp){
            Run stale=current;
            if(stale!=null&&stale.pin.equals(pin)&&stale.start==stamp){stale.line="检查已过期，请重新开始";stale.running=false;}
            stopSelf(id);return START_NOT_STICKY;
        }
        if(current==null||current.start!=stamp||!current.pin.equals(pin)||!current.running)current=new Run(pin,stamp);
        final Run r=job=current;
        try{
            NotificationManager nm=getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel(CHANNEL,"副本检查",NotificationManager.IMPORTANCE_LOW));
            startForeground(NOTIFICATION,notification(r.line));
        }catch(RuntimeException e){
            r.line="系统暂时不允许后台检查，请稍后重试";r.running=false;stopSelf(id);return START_NOT_STICKY;
        }
        worker=new Thread(()->execute(r,id),"TaoDrive-inspection");
        worker.start();
        return START_REDELIVER_INTENT;
    }
    void show(Run r,String line){
        r.line=line;
        long now=SystemClock.elapsedRealtime();
        if(now-last>1000){
            last=now;
            try{getSystemService(NotificationManager.class).notify(NOTIFICATION,notification(line));}catch(RuntimeException ignored){}
        }
    }
    static void guard(Run r,Link nas)throws Exception{
        Library.check();
        if(r.cancelled||current!=r||!nas.current()||!r.pin.equals(nas.pin))throw new InterruptedException();
    }
    Link connect()throws Exception{return new Link(this,null);}
    void execute(Run r,int id){
        PowerManager.WakeLock wake=null;
        try{
            Link nas=connect();
            guard(r,nas);
            wake=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"TaoDrive:Inspection");
            wake.acquire(6L*60*60*1000);
            inspect(r,nas);
            guard(r,nas);
            if(r.start!=unfinished(this,r.pin))throw new IOException("检查已过期，请重新开始");
            r.complete=true;
            progress(this).edit().remove(r.pin).remove(r.pin+".note").commit();
        }catch(InterruptedException e){
            r.line="检查已暂停 · 可继续检查，手机原件保留";
        }catch(Exception e){
            String reason=e.getMessage();
            if(e instanceof SecurityException)reason="请检查读取权限";
            else if(e instanceof android.database.sqlite.SQLiteException)reason="无法读写本机检查记录，请检查剩余空间";
            else if(e instanceof IOException&&e.getCause()!=null)reason="连接中断或超时，请检查网络和 NAS";
            else if(e instanceof JSONException)reason="NAS 返回的数据不完整";
            else if(reason==null||reason.length()>80)reason=e.getClass().getSimpleName();
            r.line=r.line+" · 未完成\n"+reason+"，可继续检查";
        }finally{
            if(!r.complete&&current==r)progress(this).edit().putString(r.pin+".note",r.line).commit();
            if(wake!=null&&wake.isHeld())try{wake.release();}catch(RuntimeException ignored){}
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf(id);
            r.running=false;
        }
    }
    void inspect(Run r,Link nas)throws Exception{
        show(r,"读取 NAS 文件列表");
        Catalog list=Offline.browse(nas,false);
        guard(r,nas);
        show(r,"读取手机媒体");
        Library lib=Library.scan(this,nas.prefs,~Groups.CUSTOM_BIT);
        int unreadable=0;
        boolean incomplete=false;
        for(int i=0;i<3;i++)incomplete|=lib.unavailable[i];
        try(Offline db=new Offline(nas)){
            db.prepareLocal(r.start);
            int n=0;
            for(Library.Doc f:lib.docs){
                guard(r,nas);
                show(r,"手机原件 "+(++n)+" / "+lib.docs.size());
                String key=db.localHash(f,r.start);
                if(key==null){
                    try{key=nas.sha(f);}
                    catch(IOException|SecurityException bad){unreadable++;continue;}
                    db.localHash(f,r.start,key);
                }
                r.known.put(f.uri.toString(),key);
                r.counts.put(key,r.counts.getOrDefault(key,0)+1);
            }
            Map<String,String> previous=new HashMap<>();
            db.checkpoints(previous,r.start);
            int i=0,total=list.items.length();
            while(i<total){
                guard(r,nas);
                ArrayList<String> batch=new ArrayList<>();
                long bytes=0;
                while(i<total&&batch.size()<24){
                    JSONObject row=list.items.getJSONObject(i);
                    String key=row.getString("ID");
                    long size=row.getLong("Size");
                    if(!batch.isEmpty()&&bytes+size>(64L<<20))break;
                    i++;
                    if(previous.containsKey(key)){r.results.put(key,previous.get(key));continue;}
                    batch.add(key);bytes+=size;
                }
                if(batch.isEmpty())continue;
                show(r,"NAS 副本 "+r.results.size()+" / "+total);
                JSONObject res=null;
                for(int attempt=0;attempt<3;attempt++){
                    guard(r,nas);
                    try{res=Safety.check(nas,batch,false);break;}
                    catch(IOException e){
                        if(attempt==2)throw e;
                        show(r,"NAS 副本 "+r.results.size()+" / "+total+" · 重试 "+(attempt+1)+"/2");
                        Thread.sleep(1800L*(attempt+1));
                    }
                }
                guard(r,nas);
                for(String key:batch){
                    String v=res.getString(key);
                    if(!Arrays.asList("safe","single","error","absent").contains(v))throw new IOException("未知的副本状态");
                    db.state(key,v);
                    r.results.put(key,v);
                }
            }
        }
        guard(r,nas);
        try(ArchiveIndex idx=new ArchiveIndex(this,nas.pin)){
            for(Library.Doc f:lib.docs){
                String id=r.known.get(f.uri.toString());
                if(id==null||f.type()==Groups.FOLDER)continue;
                String status=r.results.get(id);
                if(("safe".equals(status)||"single".equals(status))&&!id.equals(idx.known(f)))idx.remember(f,id);
                if(nas.member.isEmpty()&&"safe".equals(status)){
                    r.ready.add(f);r.bytes+=f.size;
                }
            }
        }
        int good=Collections.frequency(r.results.values(),"safe"),single=Collections.frequency(r.results.values(),"single");
        r.line="已验双份 "+good+" 个 · 待备份 "+single+" 个 · 异常 "+(r.results.size()-good-single)+" 个"+(nas.member.isEmpty()?"\n可释放 "+r.ready.size()+" 个 · "+Main.size(r.bytes):"\n个人库不支持清理手机原件")
            +(unreadable>0?" · 无法读取 "+unreadable+" 个":"")+(incomplete?" · 部分媒体库不可读":"");
    }
    public void onTimeout(int id,int type){interrupt();stopSelf();}
    void interrupt(){
        Run r=job;
        if(r!=null&&r.running){r.cancelled=true;if(worker!=null)worker.interrupt();}
    }
    public void onDestroy(){interrupt();super.onDestroy();}
}

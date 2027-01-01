package cn.taodrive;
import android.app.*;
import android.content.*;
import android.os.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;

public final class Transfers extends Service {
    static volatile boolean running;
    static volatile String line="";
    static volatile List<Library.Doc> queue=Collections.emptyList();
    static final Set<String> uploading=ConcurrentHashMap.newKeySet(),finished=ConcurrentHashMap.newKeySet();
    static final ThreadLocal<String> current=new ThreadLocal<>();
    static final class Deferred extends InterruptedException{}
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("vault",0);}
    static String rule(SharedPreferences p,String uri){return p.getString("job:"+uri,"");}
    static void guard(SharedPreferences p,boolean scheduled)throws InterruptedException{
        if(scheduled&&running)throw new InterruptedException("手动任务优先");
        if(!scheduled&&!p.getString("manual","").equals("running"))throw new InterruptedException();
        String key=current.get();
        if(key!=null&&!rule(p,key).isEmpty())throw new Deferred();
    }
    static void sort(List<Library.Doc> docs,SharedPreferences p){
        int order=p.getInt("order",0);String priority=p.getString("priority","");
        docs.sort((a,b)->{
            if(a.uri.equals(b.uri))return 0;
            if(priority.equals(a.uri.toString()))return -1;if(priority.equals(b.uri.toString()))return 1;
            if(order==1)return Long.compare(a.size,b.size);
            if(order==2)return Long.compare(b.size,a.size);
            return Long.compare(b.modified,a.modified);
        });
        finished.clear();queue=new ArrayList<>(docs);
    }
    static void resetSpace(){
        queue=Collections.emptyList();uploading.clear();finished.clear();line="";TransferRun.live=null;
    }
    static String itemKey(Library.Doc d){
        return d.uri+"|"+d.size+"|"+d.modified+"|"+d.generation+"|"+d.name;
    }
    static void selected(Main a,List<Library.Doc> items){
        if(running||a.link==null||items.isEmpty())return;
        int mask=0;Set<String> keys=new HashSet<>();
        for(Library.Doc f:items){mask|=1<<f.group;keys.add(itemKey(f));}
        a.prefs.edit().putStringSet("workItems",keys).putString("workPin",a.link.pin)
            .putInt("workScope",mask).putString("manual","running").apply();
        launch(a);
    }
    static void begin(Main a){
        if(running)return;
        SharedPreferences p=a.prefs;
        if(Library.mask(p)==0){a.toast("请先选择备份范围");return;}
        p.edit().remove("workItems").remove("workPin").putString("manual","running").putInt("workScope",Library.mask(p)).apply();
        launch(a);
    }
    static void launch(Main a){
        SharedPreferences p=a.prefs;
        try{
            if(Build.VERSION.SDK_INT>=33&&!Library.granted(a,android.Manifest.permission.POST_NOTIFICATIONS))
                a.requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},82);
            a.startForegroundService(new Intent(a,Transfers.class));
            a.page=2;a.render(false);a.watchTransfer();
        }catch(Exception e){p.edit().putString("manual","paused").apply();a.toast("系统未允许后台任务");}
    }
    Notification notification(String text){
        TransferRun run=TransferRun.live;
        if(Privacy.enabled(this))text=run==null?"正在准备":run.totals();
        return new Notification.Builder(this,"transfer").setContentTitle("桃夭云盘 · 正在同步")
          .setProgress(run==null?0:run.count,run==null?0:run.complete(),run==null)
          .setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PRIVATE)
          .setSmallIcon(android.R.drawable.stat_sys_upload).setContentText(text).setOngoing(true)
          .setContentIntent(PendingIntent.getActivity(this,0,new Intent(this,Main.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT)).build();
    }
    Thread worker;long last;
    public IBinder onBind(Intent i){return null;}
    public int onStartCommand(Intent in,int flags,int startId){
        if(running)return START_REDELIVER_INTENT;
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("transfer","后台同步",NotificationManager.IMPORTANCE_LOW));
        TransferRun.live=null;line="准备恢复任务";startForeground(171,notification(line));
        SharedPreferences p=prefs(this);
        if(!p.getString("manual","").equals("running")){stopSelf();return START_NOT_STICKY;}
        running=true;
        worker=new Thread(()->{
            String result="已暂停";
            try{
                for(int pass=0;pass<3;pass++){
                    try{
                        result=new Link(this,null).sync(p.getInt("workScope",0),false,s->{
                            line=s;long now=SystemClock.elapsedRealtime();
                            if(now-last>900){last=now;nm.notify(171,notification(s));}
                        });
                        if(p.getString("manual","").equals("running"))p.edit().putString("manual","done").remove("workItems").remove("workPin").apply();
                        break;
                    }catch(java.io.IOException e){
                        if(pass==2||TransferRun.live!=null)throw e;
                        line="连接中断，稍后重试 "+(pass+1)+"/2";
                        for(int j=0;j<4*(pass+1);j++){guard(p,false);Thread.sleep(1000);}
                    }
                }
            }catch(InterruptedException e){result=p.getString("manual","").equals("cancel")?"已取消，已接收的分块保留":
                "等待非计费网络".equals(e.getMessage())?"已暂停 · 请在非计费网络下继续":"已暂停，可继续";}
            catch(Exception e){result="未完成 · "+e.getMessage();}
            finally{
                if(p.getString("manual","").equals("running"))p.edit().putString("manual","paused").apply();
                line=result;SharedPreferences.Editor report=p.edit().putString("report",result).putLong("reportTime",System.currentTimeMillis());
                if("cancel".equals(p.getString("manual","")))report.remove("workPin").remove("workItems");
                report.apply();
                TransferRun.live=null;stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();running=false;
            }
        },"TaoDrive-foreground");worker.start();return START_REDELIVER_INTENT;
    }
    public void onTimeout(int id,int kind){prefs(this).edit().putString("manual","paused").apply();stopSelf();}
    public void onDestroy(){if(worker!=null)worker.interrupt();super.onDestroy();}
    static void controls(Main a,LinearLayout panel){
        SharedPreferences p=a.prefs;
        LinearLayout row=a.strip(panel);
        if(running){
            a.action(row,"暂停",v->p.edit().putString("manual","paused").apply()).setBackground(a.touch(DriveUi.MINT,14));
            a.action(row,"取消任务",v->new AlertDialog.Builder(a).setTitle("取消这次传输？")
                .setMessage("已归档的文件和已接收的分块会保留。").setNegativeButton("继续传输",null)
                .setPositiveButton("取消任务",(d,i)->{if(running)p.edit().putString("manual","cancel").apply();}).show()).setTextColor(DriveUi.RED);
        }else if(!a.busy&&Arrays.asList("paused","running").contains(p.getString("manual",""))){
            a.action(row,"继续 / 重试",v->{if(p.contains("workItems")){
                if(a.link==null||!a.link.pin.equals(p.getString("workPin",""))){a.toast("配对已变化，请重新选择文件");return;}
                p.edit().putString("manual","running").apply();launch(a);
            }else if(p.getInt("workScope",0)==Library.mask(p))begin(a);else a.toast("范围已变化，请重新发起同步");});
            a.action(row,"取消任务",v->new AlertDialog.Builder(a).setMessage("结束此队列？已归档的文件和已上传分块都会保留。")
                .setPositiveButton("结束任务",(d,k)->{if(!running){p.edit().putString("manual","cancel").remove("workItems").remove("workPin")
                  .putString("report","任务已取消，已接收的分块保留").putLong("reportTime",System.currentTimeMillis()).apply();a.render(true);}})
                .setNegativeButton("返回",null).show());
        }
        if(row.getChildCount()>1)row=a.row(panel);
        a.action(row,"任务队列",v->manage(a));
        a.action(row,"排序",v->new AlertDialog.Builder(a).setTitle("下次同步顺序").setItems(new String[]{"最新优先","小文件优先","大文件优先"},(d,i)->p.edit().putInt("order",i).apply()).show());
    }
    static void manage(Main a){
        List<Library.Doc> files=new ArrayList<>();List<String> labels=new ArrayList<>();
        List<Library.Doc> all=!running&&a.lib!=null?a.lib.docs:queue;
        Set<String> only=a.prefs.getStringSet("workItems",null);
        for(Library.Doc f:all){
            String uri=f.uri.toString();if((only!=null?!only.contains(itemKey(f)):!Groups.selected(Library.mask(a.prefs),f.group))||finished.contains(uri))continue;
            String state=rule(a.prefs,uri);
            labels.add((state.equals("hold")?"已暂停":state.equals("cancel")?"已取消":uploading.contains(uri)?"处理中":"待处理")+" · "+f.name);
            files.add(f);
        }
        if(files.isEmpty()){a.toast("没有待处理的文件");return;}
        new AlertDialog.Builder(a).setTitle("同步任务 · "+files.size()).setItems(labels.toArray(new String[0]),(d,i)->{
            Library.Doc f=files.get(i);String uri=f.uri.toString();
            new AlertDialog.Builder(a).setTitle(f.name).setItems(new String[]{"暂停此项","恢复 / 失败重试","取消此项（不再自动上传）","下次置顶"},(dlg,k)->{
                SharedPreferences.Editor ed=a.prefs.edit();
                if(k==3)ed.putString("priority",uri);
                ed.putString("job:"+uri,k==0?"hold":k==2?"cancel":"").apply();
                if(k==1&&!running&&!a.busy&&only==null&&!"paused".equals(a.prefs.getString("manual","")))selected(a,Collections.singletonList(f));
                else a.toast("已保存，正传输的内容将在下一检查点调整");
            }).show();
        }).show();
    }
}

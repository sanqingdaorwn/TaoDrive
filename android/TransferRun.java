package cn.taodrive;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.json.*;

// One batch owns both LAN workers. A completed item can be new, already
// present, deferred or unreadable. Bytes measure the payload actually sent.
final class TransferRun {
    static volatile TransferRun live;
    final int count,lanes;
    final boolean scheduled;
    final AtomicInteger added=new AtomicInteger(),existing=new AtomicInteger(),
        missed=new AtomicInteger(),skipped=new AtomicInteger(),retries=new AtomicInteger();
    final AtomicLong bytes=new AtomicLong();
    final Link owner;
    final SharedPreferences p;
    final Map<String,JSONObject> problems=new LinkedHashMap<>();
    final long start=SystemClock.elapsedRealtime();
    private long sample=start,previous=0,lastSave=start;
    private int dirty;
    private String rate="";
    TransferRun(Link link,int n,int lanes,boolean auto){
        owner=link;p=link.prefs;count=n;this.lanes=lanes;scheduled=auto;
        for(JSONObject f:read(p,owner.pin))problems.put(f.optString("key"),f);
        if(!auto)live=this;
    }
    int complete(){return added.get()+existing.get()+missed.get()+skipped.get();}
    String totals(){return "已处理 "+complete()+" / "+count+" · 新增 "+added.get()+" · 已有 "+existing.get()+
        (skipped.get()>0?" · 跳过 "+skipped.get():"")+(missed.get()>0?" · 未完成 "+missed.get():"");}
    synchronized String metrics(){
        long now=SystemClock.elapsedRealtime(),n=bytes.get(),dt=now-sample;
        if(dt>=1100){
            rate=n>previous?String.format(Locale.CHINA,"%.1f MB/s  ·  ",(n-previous)/1000d/dt):"";
            previous=n;sample=now;
        }
        return totals()+"\n"+rate+"已发送 "+DriveUi.size(n)+(lanes>1?"  ·  双路并行":"")+
            (retries.get()==0?"":"  ·  重试 "+retries.get()+" 次");
    }
    String summary(){
        long ms=SystemClock.elapsedRealtime()-start;
        return totals()+(bytes.get()>0&&ms>0?String.format(Locale.CHINA," · 整体均速 %.1f MB/s",bytes.get()/1000d/ms):"")+
            (missed.get()>0?" · 请在传输页查看原因":"");
    }
    static List<JSONObject> read(SharedPreferences p,String pin){
        List<JSONObject> out=new ArrayList<>();
        if(!pin.equals(p.getString("issuePin","")))return out;
        try{
            JSONArray rows=new JSONArray(p.getString("issueRows","[]"));
            for(int i=0;i<rows.length();i++)out.add(rows.getJSONObject(i));
        }catch(Exception ignored){out.clear();}
        return out;
    }
    synchronized void record(Library.Doc d,String reason)throws Exception{
        String key=Transfers.itemKey(d);
        if(reason==null){
            if(problems.isEmpty()||problems.remove(key)==null)return;
        }else{
            problems.put(key,new JSONObject().put("key",key).put("group",d.group).put("name",d.name).put("reason",reason));
            missed.incrementAndGet();
        }
        if(++dirty>=48||SystemClock.elapsedRealtime()-lastSave>3000)save();
    }
    synchronized void save()throws Exception{
        if(dirty==0||!owner.current())return;
        SharedPreferences.Editor ed=p.edit();
        if(problems.isEmpty())ed.remove("issuePin").remove("issueRows");
        else ed.putString("issuePin",owner.pin).putString("issueRows",new JSONArray(problems.values()).toString());
        ed.apply();lastSave=SystemClock.elapsedRealtime();dirty=0;
    }
    static void issues(Main a,LinearLayout box){
        if(a.link==null||Transfers.running||a.busy)return;
        Link link=a.link;
        List<JSONObject> rows=read(a.prefs,link.pin);
        if(rows.isEmpty())return;
        a.gap(box,6);
        a.action(box,"未完成 "+rows.size()+" 项 · 查看与重试",v->{
            String[] names=new String[rows.size()];
            for(int i=0;i<names.length;i++)names[i]=rows.get(i).optString("name")+"\n"+rows.get(i).optString("reason");
            new AlertDialog.Builder(a).setTitle("上传未完成 · "+rows.size()).setItems(names,(d,i)->retry(a,link,Collections.singletonList(rows.get(i))))
              .setPositiveButton("仅重试这些项",(d,i)->retry(a,link,rows)).setNegativeButton("关闭",null)
              .setNeutralButton("清空记录",(d,i)->new AlertDialog.Builder(a).setMessage("只清除这份失败清单，保留手机和 NAS 文件。")
                .setPositiveButton("清空",(x,k)->{if(a.link==link&&!Transfers.running&&SyncJob.active.get()==0){
                    a.prefs.edit().remove("issuePin").remove("issueRows").apply();a.render(true);
                }else a.toast("请等待传输结束");}).setNegativeButton("取消",null).show()).show();
        });
    }
    static void retry(Main a,Link link,List<JSONObject> rows){
        if(a.busy||Transfers.running||a.link!=link||!a.online){a.toast("请在 NAS 在线且传输空闲时重试");return;}
        if(Arrays.asList("running","paused").contains(a.prefs.getString("manual",""))){
            a.toast("请先继续或取消已暂停的任务");return;
        }
        int mask=0;Set<String> keys=new HashSet<>();
        for(JSONObject row:rows){int g=row.optInt("group",-1);if(g>=0&&g<Groups.LABELS.length){mask|=1<<g;keys.add(row.optString("key"));}}
        final int scope=mask;
        if(scope==0)return;
        a.scanner.execute(()->{
            try{
                Library scan=Library.scan(a,a.prefs,scope);
                scan.docs.removeIf(f->!keys.contains(Transfers.itemKey(f))||!Transfers.rule(a.prefs,f.uri.toString()).isEmpty());
                a.ui.post(()->{
                    if(!a.live()||!a.visible||a.link!=link||a.busy||Transfers.running)return;
                    if(scan.docs.isEmpty()){a.toast("未找到原版本，请检查权限、文件是否变动或任务是否已暂停");return;}
                    new AlertDialog.Builder(a).setTitle("重试 "+scan.docs.size()+" 个原文件？")
                      .setMessage("仅上传清单中仍可读取、信息一致的文件。已改变、无权限、暂停或取消的项目会保留在清单里。")
                      .setPositiveButton("重试",(d,i)->{if(a.link==link&&!a.busy&&!Transfers.running)Transfers.selected(a,scan.docs);})
                      .setNegativeButton("取消",null).show();
                });
            }catch(Exception e){a.ui.post(()->{if(a.live())a.toast("读取失败，请检查媒体或文件夹授权");});}
        });
    }
    static void draw(ProgressBar bar,TextView metrics,TextView percent){
        TransferRun r=live;
        if(r==null||!Transfers.running||bar==null||metrics==null)return;
        int done=r.complete();
        if(r.count>0){
            bar.setIndeterminate(false);bar.setMax(r.count);bar.setProgress(done,android.animation.ValueAnimator.areAnimatorsEnabled());
            int value=(int)Math.min(100,done*100L/r.count);
            if(percent!=null){percent.setText(value+"%");percent.setContentDescription("已处理 "+value+"% 的文件");}
        }
        metrics.setText(r.metrics());
    }
}

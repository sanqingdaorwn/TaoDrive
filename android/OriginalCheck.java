package cn.taodrive;

import android.app.AlertDialog;
import android.view.View;
import android.widget.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONObject;

// Explicit NAS original checks have a separate table and never authorize
// cleanup. Previous replica findings remain visible when this job runs.
final class OriginalCheck {
    final Safety s;
    final Main a;
    OriginalCheck(Safety safety){s=safety;a=s.a;}
    final Map<String,String> values=new ConcurrentHashMap<>();
    final Map<String,Long> times=new ConcurrentHashMap<>();
    JSONObject job;
    boolean busy,read,opening,supported;
    long fetched;
    String issue="",pending,expected="";
    TextView action,summary;
    LinearLayout box;
    final Runnable wake=()->fetch(null);
    boolean active(){return job!=null&&"running".equals(job.optString("Status"));}
    boolean available(){return supported&&s.health!=null&&s.health.optBoolean("OriginalAllowed")&&a.online;}
    String verdict(String id){return values.getOrDefault(id,"");}
    boolean fresh(String id){
        long age=System.currentTimeMillis()-times.getOrDefault(id,0L);
        return age>=0&&age<ReplicaClient.DAY;
    }
    boolean passed(String id){return "single".equals(verdict(id));}
    boolean failed(String id){return verdict(id).endsWith("original_error");}
    boolean newerError(String id){
        return failed(id)&&(!"safe".equals(s.verdict(id))||s.past(id)||times.getOrDefault(id,0L)>=s.checkedAt.getOrDefault(id,0L));
    }
    String result(String id){
        String val=verdict(id);
        if(val.isEmpty()||val.endsWith("absent"))return "未记录";
        String shown=val.endsWith("single")?"通过":val.endsWith("original_error")?"异常":"未确认";
        return (val.startsWith("past_")?"上次":"")+shown+" · "+DriveUi.date(times.getOrDefault(id,0L));
    }
    void panel(LinearLayout parent){
        box=a.col(parent);
        summary=a.txt(box,"",13,DriveUi.MUTED);
        LinearLayout row=a.row(box);
        action=a.action(row,"仅查原件",v->show());a.weight(action);
        a.weight(a.action(row,"原件明细",v->details()));
        draw();
    }
    String report(){
        if(!issue.isEmpty())return issue;
        if(job==null)return "原件核验 · 正在读取状态";
        String st=job.optString("Status");
        if(st.equals("idle"))return "原件核验 · 尚未单独检查";
        String what=active()?"核验中":st.equals("paused")?"已暂停":st.equals("done")?"已完成":st.equals("cancelled")?"已取消":"已中断";
        return "原件"+what+"  "+job.optInt("Done")+" / "+job.optInt("Total")+"  ·  通过 "+job.optInt("Single")+
            "  ·  异常 "+job.optInt("OriginalErrors")+(job.optInt("Skipped")>0?"  ·  跳过 "+job.optInt("Skipped"):"");
    }
    void draw(){
        if(box==null)return;
        box.setVisibility(supported?View.VISIBLE:View.GONE);
        summary.setText(report());
        summary.setTextColor(job!=null&&job.optInt("OriginalErrors")>0?DriveUi.RED:DriveUi.MUTED);
        action.setText(active()?"管理原件核验":"仅查原件");
    }
    void update(){
        supported=a.link!=null&&a.link.member.isEmpty()&&s.job!=null&&s.job.optBoolean("OriginalCheck");
        draw();
        if(supported&&!busy&&a.visible&&(job==null||android.os.SystemClock.elapsedRealtime()-fetched>=25000))fetch(null);
    }
    void fetch(String op){
        if(!supported||a.link==null||!a.live()||(!a.visible&&op==null)||s.client.io.isShutdown())return;
        String run=job==null?"":job.optString("Run");
        if(busy){if(op!=null){pending=op;expected=run;}return;}
        a.ui.removeCallbacks(wake);
        final Link nas=a.link;boolean cache=!read;busy=true;
        s.client.io.execute(()->{
            if(cache)try(Offline db=new Offline(nas)){
                Map<String,String> old=new HashMap<>();Map<String,Long> dates=new HashMap<>();
                ReplicaClient.readCache(db,old,dates,true);
                a.ui.post(()->{if(a.live()&&nas==a.link){values.putAll(old);times.putAll(dates);read=true;a.refreshBadges();}});
            }catch(Exception ignored){}
            try{
                ReplicaClient.Page p=ReplicaClient.fetch(nas,op,run,true);
                a.ui.post(()->finish(nas,p));
            }catch(Exception e){a.ui.post(()->finish(nas,null));}
        });
    }
    void finish(Link nas,ReplicaClient.Page p){
        busy=false;
        if(!a.live()||a.link!=nas)return;
        long next=0;fetched=android.os.SystemClock.elapsedRealtime();
        if(p==null){issue="原件状态暂不可用 · 点「仅查原件」刷新";next=15000;}
        else if(!p.warning.isEmpty()){a.toast(p.warning);next=400;}
        else{
            job=p.summary;issue="";
            if(p.clear){values.clear();times.clear();}
            values.putAll(p.states);times.putAll(p.times);
            if(job.optJSONObject("DiskHealth")!=null&&s.health!=null)s.health=job.optJSONObject("DiskHealth");
            if(p.more)next=65;else if(active())next=a.page==0?3200:6500;
            a.refreshBadges();s.refreshHealth();
            if(!p.more&&a.visible&&a.page==1&&a.cloudTab&&!a.selecting&&!a.inTrash&&a.extras.filter>=14&&(!p.states.isEmpty()||p.reset))a.render(true);
        }
        draw();
        if(opening){
            opening=false;
            if(a.visible&&p!=null&&job!=null&&!p.more)show();
            else if(p!=null&&p.more)opening=true;
            else if(a.visible)a.toast("请检查直连状态后重试");
        }
        if(pending!=null){
            String op=pending;pending=null;
            if(job!=null&&expected.equals(job.optString("Run"))){fetch(op);return;}
            a.toast("原件检查状态已变化，请重新选择");
        }
        if(next>0&&a.visible){a.ui.removeCallbacks(wake);a.ui.postDelayed(wake,next);}
    }
    void show(){
        if(job==null||!issue.isEmpty()){opening=true;fetch(null);return;}
        if(!active()&&"running".equals(s.status())){a.toast("请先暂停副本检查，或等待它完成");return;}
        String st=job.optString("Status");
        AlertDialog.Builder b=new AlertDialog.Builder(a).setTitle("只核验 NAS 原件")
            .setMessage(report()+"\n\n只读取当前主库内的原件，按内容逐个核对。跳过回收站，不核验或修复备份，也不会释放手机空间。原件通过不代表已有第二份。\n\n"+
              (available()?"大文件可能需要较长时间，NAS 在后台处理，可离开本页。":"主盘或扩展盘健康未确认，暂不能发起。")+
              (job.optLong("Finished")>0?"\n上次结束 · "+DriveUi.date(job.optLong("Finished")):"")+
              (st.equals("failed")?"\n"+job.optString("Note"):"")).setNegativeButton("关闭",null);
        if(active())b.setPositiveButton("暂停",(d,i)->fetch("pause"));
        else if(available())b.setPositiveButton(st.equals("paused")||st.equals("failed")?"继续核验":"开始核验",(d,i)->fetch(st.equals("paused")||st.equals("failed")?"resume":"full"));
        else b.setPositiveButton("刷新状态",(d,i)->{s.watch();fetch(null);});
        if(active()||st.equals("paused"))b.setNeutralButton("取消任务",(d,i)->new AlertDialog.Builder(a)
            .setMessage("停止本次原件核验并保留已查记录？").setPositiveButton("停止",(x,k)->fetch("cancel")).setNegativeButton("返回",null).show());
        else b.setNeutralButton("明细",(d,i)->details());
        b.show();
    }
    void details(){
        int ok=0,problem=0,past=0;
        for(Main.Cloud f:a.cloud){
            if(passed(f.id))ok++;else if(failed(f.id))problem++;else if(verdict(f.id).startsWith("past_"))past++;
        }
        if(a.cloud.isEmpty()){a.toast("请先加载 NAS 归档");a.refreshCloud(true);return;}
        new AlertDialog.Builder(a).setTitle("单独核对原件 · 在库文件")
          .setItems(new String[]{"本轮原件通过  ·  "+ok,"原件异常（含历史）  ·  "+problem,
           "本轮未查（含以前通过 "+past+"）  ·  "+(a.cloud.size()-ok-problem),"全部归档  ·  "+a.cloud.size()},(d,i)->{
              a.extras.filter=new int[]{14,15,16,0}[i];a.remote();
          }).setPositiveButton("刷新",(d,i)->{a.refreshCloud(true);fetch(null);}).setNegativeButton("关闭",null).show();
    }
}

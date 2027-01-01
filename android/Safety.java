package cn.taodrive;
import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

final class Safety {
    final Main a;
    final Map<String,String> state=new ConcurrentHashMap<>(),local=new ConcurrentHashMap<>();
    final Map<String,Integer> copies=new ConcurrentHashMap<>();
    final Map<String,Long> checkedAt=new ConcurrentHashMap<>();
    final ReplicaClient client=new ReplicaClient();
    String report="由 NAS 后台检查，手机可随时离开";
    final OriginalCheck originals;
    Safety(Main m){a=m;originals=new OriginalCheck(this);}
    void reset(){local.clear();copies.clear();}
    void index(Link nas,Library lib){
        if(nas==null)return;
        Map<String,String> known=new HashMap<>();
        Map<String,Integer> count=new HashMap<>();
        try(ArchiveIndex idx=new ArchiveIndex(a,nas.pin)){
            idx.prepare(lib.docs);
            for(Library.Doc f:lib.docs){
                if(Thread.currentThread().isInterrupted())return;
                String id=idx.known(f);
                if(id!=null){known.put(f.uri.toString(),id);count.put(id,count.getOrDefault(id,0)+1);}
            }
        }catch(Exception ignored){return;}
        if(a.link==nas){
            local.clear();local.putAll(known);copies.clear();copies.putAll(count);
        }
    }
    String recent(String id){
        if(id==null)return null;
        long age=System.currentTimeMillis()-checkedAt.getOrDefault(id,0L);
        return age>=0&&age<ReplicaClient.DAY?state.get(id):null;
    }
    JSONObject health;
    TextView diskText,release;
    boolean risk(){return health!=null&&health.optBoolean("Risk");}
    boolean held(){return risk()||health!=null&&health.optBoolean("Hold");}
    boolean changedScope(){return job!=null&&job.optBoolean("ScopeChanged");}
    boolean allowed(){return !changedScope()&&health!=null&&health.optBoolean("Allowed")&&!held()&&a.online&&!originals.active();}
    boolean past(String id){return state.getOrDefault(id,"").startsWith("past_");}
    String verdict(String id){String s=state.getOrDefault(id,"");return s.startsWith("past_")?s.substring(5):s;}
    boolean unreviewed(String id){return past(id)||!state.containsKey(id)||"absent".equals(state.get(id));}
    boolean reviewNeeded(String id){
        return !abnormal(id)&&("unavailable".equals(verdict(id))||"single".equals(verdict(id))||
          ("safe".equals(verdict(id))&&(recent(id)==null||past(id)||held()||health==null)));
    }
    boolean abnormal(String id){
        String v=verdict(id);return "error".equals(v)||"original_error".equals(v)||"backup_error".equals(v);
    }
    String code(Main.Cloud f,Library.Doc d){
        String id=f==null?local.get(d.uri.toString()):f.id;
        if(d!=null&&Transfers.uploading.contains(d.uri.toString()))return "上传中";
        if(id==null)return "本机待核对";
        if(f==null&&!a.liveIds.contains(id))return "本机";
        if(job!=null&&id.equals(job.optString("Repairing")))return "正在修复";
        if(job!=null&&id.equals(job.optString("Current")))return "正在核验";
        if(originals.active()&&id.equals(originals.job.optString("Current")))return "原件核验中";
        String s=verdict(id);
        if(originals.newerError(id))return originals.verdict(id).startsWith("past_")?"曾有原件异常":"原件异常";
        if(originals.passed(id)&&"original_error".equals(s)&&originals.times.getOrDefault(id,0L)>checkedAt.getOrDefault(id,0L))
            return originals.fresh(id)?"原件复查通过":"原件待复查";
        if(originals.passed(id)&&!abnormal(id)&&(!"safe".equals(s)||past(id)||held()||recent(id)==null||!a.online))
            return originals.fresh(id)?"原件已验":"原件待复查";
        if(past(id)){
            if("original_error".equals(s))return "曾有原件异常";
            if("backup_error".equals(s))return "曾有备份异常";
            if("error".equals(s))return "曾有异常";
            if("safe".equals(s))return "已验待复查";
            return "本轮未查";
        }
        if("original_error".equals(s))return "原件异常";
        if("backup_error".equals(s))return "备份异常";
        if("error".equals(s))return "核验异常";
        if("single".equals(s))return "仅主盘";
        if("unavailable".equals(s))return "备份待确认";
        if("safe".equals(s)){
            if(changedScope()||recent(id)==null||held()||!a.online||health==null||(a.link!=null&&a.link.member.isEmpty()&&!allowed()))return "已验待复查";
            return (f!=null&&!copies.containsKey(id)?"☁ ":"")+"双份已验";
        }
        return held()?"本轮未查":"running".equals(status())?"等待核验":"待核验";
    }
    void badge(TextView view,Main.Cloud f,Library.Doc doc,boolean grid){
        if(a.selecting||a.inTrash){view.setVisibility(View.GONE);return;}
        String code=code(f,doc);
        int color=code.endsWith("双份已验")?0xff08684d:code.contains("异常")?0xffbd3935:
            code.equals("原件已验")?0xff346e98:code.equals("原件核验中")?0xff1e6294:
            code.equals("本轮未查")?0xff6b6460:code.contains("修复")?0xff7240ac:
            code.equals("上传中")||code.equals("正在核验")?0xff1e6294:
            code.contains("复查")?0xff8c4508:code.contains("待核验")||code.contains("仅主盘")?0xff765301:0xff4c6366;
        String compact=code.equals("原件已验")?"原件通过":code.equals("原件核验中")?"核验中":code.startsWith("曾有")?"曾异常":code.endsWith("双份已验")?"双份":code.equals("仅主盘")?"单份":code.contains("待确认")?"离线":
            code.contains("复查")?"待复查":code.contains("待核验")?"待验":code.contains("本机")?"本机":code.equals("正在核验")?"核验中":code.equals("正在修复")?"修复中":code;
        String shortCode=code.contains("异常")?(code.startsWith("曾有")?"曾异常":"异常"):
            code.contains("复查")?"复查":code.endsWith("双份已验")?"双份":code.contains("待确认")?"待查":
            code.contains("单份")||code.equals("仅主盘")?"单份":code.equals("本轮未查")?"未查":compact;
        view.setText(grid&&a.columns()<=3&&!a.stacked()?code:shortCode);
        view.setEllipsize(android.text.TextUtils.TruncateAt.END);
        view.setContentDescription(code);view.setTextColor(android.graphics.Color.WHITE);view.setBackground(a.bg(color,6));view.setVisibility(View.VISIBLE);
    }
    void refreshHealth(){
        if(diskText==null)return;
        StringBuilder s=new StringBuilder();
        if(health!=null){
            for(String k:new String[]{"Warning"}){
                String v=health.optString(k);
                if(!v.isEmpty()){if(s.length()>0)s.append('\n');s.append(v);}
            }
        }
        if(s.length()>0){diskText.setBackground(a.bg(risk()?DriveUi.CAUTION:DriveUi.PALE,12));a.pad(diskText,11,10);}
        diskText.setText(s);diskText.setVisibility(s.length()>0?View.VISIBLE:View.GONE);
        diskText.setTextColor(risk()?DriveUi.RED:DriveUi.MUTED);
        if(release!=null){
            release.setEnabled(allowed());release.setAlpha(1f);release.setTextColor(allowed()?DriveUi.GREEN:DriveUi.MUTED);
            release.setText(allowed()?"释放空间":"暂不可清理");
        }
    }
    void panel(LinearLayout parent){
        LinearLayout box=a.card(parent);a.pad(box,14,10);
        boolean owner=a.link!=null&&a.link.member.isEmpty();
        LinearLayout title=a.row(box);
        a.glyph(title,DriveUi.SHIELD,DriveUi.GREEN,21);
        TextView name=a.bold(title,owner?"文件安全":"个人库 · 副本检查",18,DriveUi.INK);
        a.titleRole(name);a.weight(name);a.margins(name,8,0,0,0);
        a.action(title,"明细",v->details());a.gap(box,3);
        diskText=a.bold(box,"",13,DriveUi.MUTED);a.pad(diskText,0,5);
        line=a.txt(box,report,13,DriveUi.MUTED);if(a.busy)a.report=a.txt(box,a.status,12,DriveUi.GREEN);a.gap(box,4);
        LinearLayout line=a.row(box);
        button=a.action(line,caption(),v->inspect());a.weight(button);
        if(owner){release=a.action(line,"释放空间",v->choose());a.weight(release);}
        refreshHealth();
        a.line(box);a.gap(box,10);
        if(owner)originals.panel(box);
        a.action(box,"状态说明与清理规则",v->new AlertDialog.Builder(a).setTitle("文件安全状态")
            .setMessage("灰色 · 本机未确认归档\n蓝色 · 正在传输或原件核验\n原件已验 · 单独核对主库通过，备份另计\n黄色 · 仅主盘或尚未核验\n备份待确认 · 备份盘或索引不可读\n绿色 · 最近 24 小时内双份校验通过\n橙色 · 已验待复查，保留上轮结果\n紫色 · 正在修复备份\n红色 · 原件、备份或旧版核验异常\n曾有异常 · 来自往期报告，未证明当前仍损坏\n本轮未查 · 没有本次结论，磁盘保护时保留进度\n☁ · 没有匹配到可访问的手机原件\n\n状态是上次检查的记录。"+(owner?"释放前必须联网复查三份内容，只能经系统确认移入手机回收站。":"个人库可在 NAS 管理中心手动独立备份，手机端不支持清理原件。")).setPositiveButton("知道了",null).show());
    }
    static JSONObject check(Link nas,List<String> ids,boolean fresh)throws Exception{
        return new JSONObject(new String(nas.request("/safety"+(fresh?"?fresh=1":""),new JSONArray(ids).toString().getBytes("UTF-8"),0,0),"UTF-8"));
    }
    TextView line,button;
    JSONObject job;
    boolean fetching,cacheLoaded,openWhenReady;
    String queued,expected;
    final Runnable poll=this::watch;
    String status(){return job==null?"":job.optString("Status");}
    String caption(){return held()&&!"running".equals(status())?"保护状态":"running".equals(status())?"管理检查":"paused".equals(status())?"继续检查":"检查副本";}
    void watch(){sync(null,"");}
    void sync(String op,String run){
        a.ui.removeCallbacks(poll);
        if(!a.live()||a.link==null||a.registering||client.io.isShutdown()||(!a.visible&&op==null))return;
        if(fetching){if(op!=null){queued=op;expected=run;}return;}
        final Link nas=a.link;
        fetching=true;
        if(op!=null&&line!=null)line.setText("正在通知 NAS…");
        boolean read=!cacheLoaded;
        client.io.execute(()->{
            if(read){
                Map<String,String> old=new HashMap<>();Map<String,Long> stamps=new HashMap<>();
                try(Offline db=new Offline(nas)){
                    ReplicaClient.readCache(db,old,stamps);
                    a.ui.post(()->{if(a.live()&&a.link==nas){cacheLoaded=true;state.putAll(old);checkedAt.putAll(stamps);a.refreshBadges();}});
                }catch(Exception ignored){}
            }
            try{
                ReplicaClient.Page page=ReplicaClient.fetch(nas,op,run);
                a.ui.post(()->finish(nas,page,null));
            }catch(Exception e){
                String why=String.valueOf(e.getMessage());
                String message=why.contains("HTTP 404")||why.contains("HTTP 400")||why.contains("HTTP 405")?
                    "请先升级 NAS 服务端到 0.9.3":"暂时无法获取 NAS 进度，稍后自动重连";
                a.ui.post(()->finish(nas,null,message));
            }
        });
    }
    void finish(Link nas,ReplicaClient.Page p,String msg){
        fetching=false;
        if(!a.live()||a.link!=nas)return;
        long delay=30000;
        if(msg!=null){if(!risk())health=null;refreshHealth();a.refreshBadges();report=msg;delay=15000;}
        else if(!p.warning.isEmpty()){a.toast(p.warning);delay=200;}
        else{
            job=p.summary;
            health=job.optJSONObject("DiskHealth");
            originals.update();
            if(p.clear){state.clear();checkedAt.clear();}
            state.putAll(p.states);checkedAt.putAll(p.times);
            a.refreshBadges();refreshHealth();
            report=ReplicaClient.describe(job);
            if(changedScope())report+="\n旧记录与当前备份版本尚未核对，暂不可释放手机原件。";
            if(a.visible&&!p.more&&a.page==1&&a.cloudTab&&!a.inTrash&&!a.selecting&&(a.extras.filter==8||a.extras.filter>=10)&&(!p.states.isEmpty()||p.reset))a.render(true);
            if(p.more){report+="\n正在更新标识 "+job.optInt("Next")+" / "+job.optInt("Count",job.optInt("Done"));delay=60;}
            else if("running".equals(status()))delay=a.page==0?3000:6000;
        }
        if(line!=null)line.setText(report);
        if(button!=null)button.setText(caption());
        if(openWhenReady){
            openWhenReady=false;
            if(a.visible&&job!=null&&msg==null)inspect();
            else if(msg!=null&&a.visible)a.toast(msg);
        }
        if(queued!=null){String q=queued;queued=null;sync(q,expected);}
        else if(a.visible&&!a.registering)a.ui.postDelayed(poll,delay);
    }
    String fileDetail(String id){
        String hint=state.getOrDefault(id,"");
        String label;
        switch(verdict(id)){
          case "safe":label="双份通过";break;
          case "single":label="仅主盘";break;
          case "original_error":label="原件异常";break;
          case "backup_error":label="备份异常";break;
          case "unavailable":label="备份待确认";break;
          case "error":label="异常";break;
          default:label="本轮未查";
        }
        long at=checkedAt.getOrDefault(id,0L);
        return "\n\n副本核验 · "+(hint.startsWith("past_")||changedScope()?"以往记录 · ":"")+label+(at>0?" · "+DriveUi.date(at):"")+
            (originals.supported?"\n原件单独核验 · "+originals.result(id):"")+(held()?"\n磁盘保护中，请保留原件":"");
    }
    void details(){
        int current=0,prior=0,left=0,review=0,all=0;
        for(Main.Cloud f:a.cloud){
            all++;
            if(abnormal(f.id)){if(past(f.id))prior++;else current++;}
            if(unreviewed(f.id))left++;
            if(reviewNeeded(f.id))review++;
        }
        if(all==0){a.toast("请先等待 NAS 归档清单载入");a.refreshCloud(true);return;}
        String[] labels={"本轮异常  ·  "+current,"以往异常，尚未复查  ·  "+prior,
            "本轮未查（含以往记录）  ·  "+left,"仅主盘或待复查  ·  "+review,"查看全部归档  ·  "+all};
        new AlertDialog.Builder(a).setTitle(a.online?"在库文件 · 安全明细":"离线记录 · 安全明细")
            .setItems(labels,(d,i)->{a.extras.filter=new int[]{10,11,12,13,0}[i];a.remote();})
            .setNegativeButton("关闭",null).setPositiveButton("更新明细",(d,i)->{a.refreshCloud(true);watch();}).show();
    }
    void inspect(){
        if(a.link==null)return;
        if(held()&&!"running".equals(status())){
            new AlertDialog.Builder(a).setTitle("磁盘保护中").setMessage(health.optString("Warning")+"\n\n"+report+
                "\n\n检查中断不等于文件丢失。请保留手机与 NAS 原件。备份目标不会自动更换，已保存的进度会在保护解除后用于续查。")
                .setPositiveButton("查看明细",(d,i)->details()).setNeutralButton("刷新状态",(d,i)->watch()).setNegativeButton("关闭",null).show();return;
        }
        if(job==null){openWhenReady=true;watch();if(line!=null)line.setText("正在获取 NAS 检查状态…");return;}
        String run=job.optString("Run");
        boolean running="running".equals(status()),paused="paused".equals(status()),failed="failed".equals(status());
        AlertDialog.Builder b=new AlertDialog.Builder(a).setTitle("NAS 副本检查")
            .setMessage(report+"\n\n每日及备份后自动核验。仅在健康盘上用已验证原件重建异常备份，保留旧副本，跳过回收站。可关闭手机，传输和播放优先。增量检查复用 24 小时内未变动的结果，全量检查重新读取所有文件。")
            .setNegativeButton("关闭",null);
        if(running||paused){
            b.setPositiveButton(running?"暂停":"继续",(d,i)->sync(running?"pause":"resume",run))
             .setNeutralButton("取消任务",(d,i)->new AlertDialog.Builder(a).setTitle("取消这次检查？")
             .setMessage("已检查的记录保留，照片和备份都不会改变。").setNegativeButton("返回",null)
             .setPositiveButton("取消任务",(x,y)->sync("cancel",run)).show());
        }else{
            b.setPositiveButton(failed?"重试":"增量检查",(d,i)->sync(failed?"resume":"start",run))
             .setNeutralButton("全量检查",(d,i)->sync("full",run));
        }
        b.show();
    }
    // Name and length can only suggest a candidate. The hash gate below is mandatory.
    Map<String,String> matches(){
        Map<String,String> names=new HashMap<>(),result=new HashMap<>();
        for(Main.Cloud f:a.cloud){
            String key=f.name+"\n"+f.size;
            names.put(key,names.containsKey(key)?"":f.id);
        }
        if(a.lib!=null)for(Library.Doc f:a.lib.docs){
            if(f.type()==Groups.FOLDER)continue;
            String uri=f.uri.toString(),id=local.get(uri);
            if(id==null)id=names.get(f.name+"\n"+f.size);
            if(id!=null&&a.liveIds.contains(id)&&!originals.newerError(id)&&"safe".equals(recent(id)))result.put(uri,id);
        }
        return result;
    }
    void choose(){
        if(!allowed()){a.toast("硬盘状态未通过，已禁止清理");return;}
        if(a.link==null||!a.link.member.isEmpty()){a.toast("当前空间不能释放手机原件");return;}
        if(Build.VERSION.SDK_INT<30){a.toast("需 Android 11 或以上才能使用系统回收站");return;}
        if(a.busy||!a.online||a.lib==null){a.toast("请先连接 NAS，等待手机媒体读取完成");return;}
        Map<String,String> hints=matches();
        ArrayList<Library.Doc> files=new ArrayList<>();
        for(Library.Doc f:a.lib.docs)if(hints.containsKey(f.uri.toString()))files.add(f);
        if(files.isEmpty()){a.toast("没有与双份已验记录匹配的可访问手机原件");return;}
        String[] names=new String[files.size()];boolean[] checked=new boolean[names.length];
        for(int i=0;i<names.length;i++)names[i]=files.get(i).name+"  ·  "+Main.size(files.get(i).size);
        AlertDialog dlg=new AlertDialog.Builder(a).setTitle("选择要从手机移走的文件").setMultiChoiceItems(names,checked,(d,i,on)->checked[i]=on)
          .setNeutralButton("全选",null).setNegativeButton("取消",null).setPositiveButton("复核",null).show();
        dlg.getButton(-3).setOnClickListener(v->{boolean select=!checked[0];for(int i=0;i<names.length;i++){checked[i]=select;dlg.getListView().setItemChecked(i,select);}});
        dlg.getButton(-1).setOnClickListener(v->{
            List<Library.Doc> chosen=new ArrayList<>();for(int i=0;i<names.length;i++)if(checked[i])chosen.add(files.get(i));
            if(chosen.size()==0||chosen.size()>1000){a.toast("每次请选择 1 至 1000 个");return;}
            dlg.dismiss();recheck(chosen);
        });
    }
    void recheck(List<Library.Doc> files){
        if(!allowed()){a.toast("无法确认磁盘健康，已保留手机原件");return;}
        if(a.link==null||!a.link.member.isEmpty()){a.toast("当前不能释放手机原件");return;}
        Link nas=a.link;Map<String,String> known=matches();
        a.perform("重新校验手机及两盘原件…",()->{
            LinkedHashSet<Uri> uris=new LinkedHashSet<>();int i=0;
            while(i<files.size()){
                List<String> ids=new ArrayList<>();long len=0;
                while(i<files.size()&&ids.size()<64&&len<(256L<<20)){
                    Library.Doc f=files.get(i++);String id=nas.sha(f);
                    if(!id.equals(known.get(f.uri.toString()))||f.type()==Groups.FOLDER)throw new IOException("手机文件发生变化，已停止");
                    ids.add(id);uris.add(f.uri);len+=f.size;
                }
                a.message("重新核对双盘 "+i+" / "+files.size());
                JSONObject res=check(nas,ids,true);
                for(String id:ids)if(!"safe".equals(res.optString(id)))throw new IOException("双份副本未通过校验，保留全部手机原件");
            }
            if(!nas.current())throw new IOException("配对已变化，保留全部手机原件");
            PendingIntent confirm=MediaStore.createTrashRequest(a.getContentResolver(),uris,true);
            a.ui.post(()->{
                if(a.link!=nas||!a.visible||!a.live())return;
                new AlertDialog.Builder(a).setTitle("将 "+uris.size()+" 个文件移入手机回收站？")
                  .setMessage("三份内容均已核对。NAS 文件保留。若仍在使用其他双向同步应用，请先确认删除不会传播。")
                  .setNegativeButton("保留",null).setPositiveButton("继续系统确认",(d,w)->{
                    try{
                        if(!allowed()||a.link!=nas||!nas.current()||!nas.member.isEmpty()||!a.live()||!a.visible){a.toast("空间已变化，已停止清理");return;}
                        a.startIntentSenderForResult(confirm.getIntentSender(),4,null,0,0,0);}
                    catch(Exception e){a.toast("系统未允许操作");}
                  }).show();
            });
            return "";
        },false);
    }
}

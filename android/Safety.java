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
    final ArrayList<Library.Doc> candidates=new ArrayList<>();
    long bytes;
    String report="先检查主盘、备份盘和本机原件";
    Safety(Main m){a=m;}
    void reset(){if(!SafetyService.busy())SafetyService.current=null;consumed=SafetyService.current;state.clear();local.clear();copies.clear();candidates.clear();bytes=0;report="请重新检查";}
    void index(Link nas,Library lib){
        if(nas==null)return;
        Map<String,String> map=new HashMap<>(),known=new HashMap<>();
        Map<String,Integer> count=new HashMap<>();
        try(Offline db=new Offline(nas);ArchiveIndex idx=new ArchiveIndex(a,nas.pin)){
            db.statuses(map);
            for(Library.Doc f:lib.docs){
                if(Thread.currentThread().isInterrupted())return;
                String id=idx.known(f);
                if(id!=null){known.put(f.uri.toString(),id);count.put(id,count.getOrDefault(id,0)+1);}
            }
        }catch(Exception ignored){return;}
        if(a.link==nas){
            local.clear();local.putAll(known);copies.clear();copies.putAll(count);state.putAll(map);
        }
    }
    String code(Main.Cloud f,Library.Doc d){
        String id=f==null?local.get(d.uri.toString()):f.id;
        if(d!=null&&Transfers.uploading.contains(d.uri.toString()))return "上传中";
        if(id==null)return "本机待核对";
        String s=state.get(id);
        if("error".equals(s)||"absent".equals(s))return "异常";
        if(f==null&&!a.liveIds.contains(id))return "本机";
        String label="safe".equals(s)?"双份已验":"待备份核验";
        return (f!=null&&!copies.containsKey(id)?"☁ ":"")+label;
    }
    void badge(TextView view,Main.Cloud f,Library.Doc doc,boolean grid){
        if(a.selecting||a.inTrash){view.setVisibility(View.GONE);return;}
        String code=code(f,doc);int color=code.endsWith("双份已验")?0xff13805b:code.equals("异常")?0xffbd3935:
            code.equals("上传中")?0xff227cc3:code.contains("待备份")?0xffad6708:0xff607477;
        view.setText(grid?code:code.startsWith("☁")?"☁":code.equals("异常")?"!":"●");
        view.setContentDescription(code);view.setTextColor(android.graphics.Color.WHITE);view.setBackground(a.bg(color,6));view.setVisibility(View.VISIBLE);
    }
    void panel(LinearLayout parent){
        LinearLayout box=a.card(parent);a.pad(box,14,10);
        boolean owner=a.link!=null&&a.link.member.isEmpty();
        a.bold(box,owner?"文件安全 · 智能释放空间":"个人库 · 副本检查",16,DriveUi.INK);a.gap(box,6);
        line=a.txt(box,report,13,DriveUi.MUTED);if(a.busy)a.report=a.txt(box,a.status,12,DriveUi.GREEN);a.gap(box,4);
        LinearLayout line=a.row(box);
        a.weight(a.action(line,SafetyService.busy()?"暂停检查":"检查副本",v->inspect()));
        if(owner)a.weight(a.action(line,"释放空间",v->choose()));
        a.action(line,"说明",v->new AlertDialog.Builder(a).setTitle("文件安全状态")
            .setMessage("灰色 · 本机未确认归档\n蓝色 · 正在上传\n黄色 · NAS 有记录，双份尚未核验\n绿色 · 最近 24 小时内双份校验通过\n红色 · 文件异常\n☁ · 没有匹配到可访问的手机原件\n\n状态是上次检查的记录。"+(owner?"释放前必须联网复查三份内容，只能经系统确认移入手机回收站。":"个人库可在 NAS 管理中心手动独立备份，手机端不支持清理原件。")).setPositiveButton("知道了",null).show());
    }
    static JSONObject check(Link nas,List<String> ids,boolean fresh)throws Exception{
        return new JSONObject(new String(nas.request("/safety"+(fresh?"?fresh=1":""),new JSONArray(ids).toString().getBytes("UTF-8"),0,0),"UTF-8"));
    }
    TextView line;
    SafetyService.Run consumed;
    final Runnable poll=()->watch();
    void watch(){
        a.ui.removeCallbacks(poll);
        if(!a.live()||!a.visible||a.link==null)return;
        SafetyService.Run r=SafetyService.current;
        if(r!=null&&r.pin.equals(a.link.pin)&&r!=consumed){
            if(r.running){
                report=r.line;
                if(line!=null)line.setText(report);
                a.ui.postDelayed(poll,800);
                return;
            }
            consumed=r;
            candidates.clear();bytes=0;
            report=r.line;
            if(r.complete&&System.currentTimeMillis()-r.start<86400000L){
                state.clear();state.putAll(r.results);local.clear();local.putAll(r.known);
                copies.clear();copies.putAll(r.counts);
                candidates.addAll(r.ready);bytes=r.bytes;
            }
            a.render(true);
        }else if((r==null||!r.pin.equals(a.link.pin))&&SafetyService.unfinished(a,a.link.pin)>0){
            report=SafetyService.progress(a).getString(a.link.pin+".note","上次检查中断，点「检查副本」继续");
            if(line!=null)line.setText(report);
        }
    }
    void inspect(){
        SafetyService.Run r=SafetyService.current;
        if(r!=null&&r.running){
            if(a.link==null||!r.pin.equals(a.link.pin)){a.toast("其他空间正在检查副本");return;}
            r.cancelled=true;
            a.toast("将在本次读取结束后暂停");return;
        }
        if(a.busy||Transfers.running||!a.online||a.lib==null){a.toast("请等待扫描完成并连接 NAS");return;}
        boolean resume=SafetyService.unfinished(a,a.link.pin)>0;
        AlertDialog.Builder dialog=new AlertDialog.Builder(a).setTitle(resume?"继续未完成的检查？":"核对文件安全状态？")
          .setMessage((a.link.member.isEmpty()?"检查已授权的手机媒体、NAS 原件及独立备份，可在后台运行。":"个人库可在 NAS 管理中心手动独立备份。手机端仅检查副本，不支持清理原件。")+"只传输文件摘要，不删除原件。"
             +(resume?"继续时沿用这次检查中已完成的记录，释放前仍会重新核验。":""))
          .setNegativeButton("取消",null).setPositiveButton(resume?"继续检查":"开始检查",(d,w)->run(resume));
        if(resume)dialog.setNeutralButton("从头检查",(d,w)->run(false));
        dialog.show();
    }
    void run(boolean resume){
        candidates.clear();bytes=0;state.clear();report="正在检查…";
        SafetyService.begin(a,resume);
    }
    void choose(){
        if(a.link==null||!a.link.member.isEmpty()){a.toast("当前空间不能释放手机原件");return;}
        if(Build.VERSION.SDK_INT<30){a.toast("需 Android 11 或以上才能使用系统回收站");return;}
        if(SafetyService.busy()||a.busy||!a.online||candidates.isEmpty()){a.toast("请先联网检查副本，只有双份通过的文件可选");return;}
        ArrayList<Library.Doc> files=new ArrayList<>(candidates);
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
        if(SafetyService.busy()||a.link==null||!a.link.member.isEmpty()){a.toast("当前不能释放手机原件");return;}
        Link nas=a.link;Map<String,String> known=new HashMap<>(local);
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
                        if(a.link!=nas||!nas.current()||!nas.member.isEmpty()||!a.live()||!a.visible){a.toast("空间已变化，已停止清理");return;}
                        a.startIntentSenderForResult(confirm.getIntentSender(),4,null,0,0,0);}
                    catch(Exception e){a.toast("系统未允许操作");}
                  }).show();
            });
            return "";
        },false);
    }
}

package cn.taodrive;

import android.app.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import android.text.*;
import android.content.res.ColorStateList;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

public final class Storage extends DriveUi {
    final Handler ui=new Handler(Looper.getMainLooper());
    final ExecutorService work=Executors.newSingleThreadExecutor();
    Link nas;
    JSONObject state;
    LinearLayout body;
    ScrollView scroll;
    TextView refresh;
    boolean active,loading;
    final Runnable poll=()->request("",null,null);
    public void onCreate(Bundle saved){
        super.onCreate(saved);
        getWindow().getDecorView().setSystemUiVisibility(night?0:View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|
            (Build.VERSION.SDK_INT>=27?View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR:0));
        getWindow().setStatusBarColor(PAPER);getWindow().setNavigationBarColor(PAPER);
        LinearLayout root=col(null);root.setBackgroundColor(PAPER);
        root.setOnApplyWindowInsetsListener((v,i)->{v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());return i;});
        LinearLayout head=row(root);pad(head,12,7);
        View back=glyph(head,BACK,GREEN,48);pad(back,12,12);back.setContentDescription("返回");
        back.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);back.setBackground(touch(0,24));asButton(back);
        back.setOnClickListener(v->finish());
        TextView title=bold(head,"存储与备份",20,INK);weight(title);pad(title,4,10);titleRole(title);
        refresh=action(head,"刷新",v->request("?refresh=1",null,null));refresh.setMinWidth(Math.max(dp(66),(int)refresh.getPaint().measureText("读取中")+dp(14)));
        scroll=new ScrollView(this);scroll.setVerticalScrollBarEnabled(false);root.addView(scroll,params(MATCH,0));weight(scroll);
        body=col(null);pad(body,inset(),8);scroll.addView(body);
        setContentView(root);
        txt(body,"正在读取 NAS 硬盘信息…",14,MUTED);
        try{nas=new Link(this,null);}catch(Exception e){toast("请先配对 NAS");finish();}
    }
    protected void onResume(){super.onResume();active=true;if(nas!=null)request("?refresh=1",null,null);}
    protected void onPause(){active=false;ui.removeCallbacks(poll);super.onPause();}
    protected void onDestroy(){ui.removeCallbacksAndMessages(null);work.shutdownNow();super.onDestroy();}
    boolean running(){return state!=null&&state.optJSONObject("Task")!=null&&state.optJSONObject("Task").optBoolean("Running");}
    void request(String suffix,JSONObject command,Consumer<JSONObject> callback){
        if(loading||nas==null){if(command!=null||callback!=null)toast("正在刷新，请稍后再点");return;}
        loading=true;refresh.setText("读取中");ui.removeCallbacks(poll);
        work.execute(()->{
            try{
                byte[] data=command==null?null:command.toString().getBytes("UTF-8");
                JSONObject result=new JSONObject(new String(nas.request("/storage"+suffix,data,0,0),"UTF-8"));
                ui.post(()->{
                    if(isFinishing()||isDestroyed())return;
                    loading=false;refresh.setText("刷新");
                    if(result.has("Error")){if(active)alert("操作未完成",result.optString("Error"));}
                    else if(callback!=null){if(active)callback.accept(result);}
                    else{
                        boolean was=running();state=result;draw();
                        if(active&&command!=null)toast(running()?"NAS 已接收任务":"设置已保存");
                        if(active&&was&&!running())toast("任务状态已更新，请查看结果");
                    }
                    if(active)ui.postDelayed(poll,running()?1600:30000);
                });
            }catch(Exception e){
                String why=String.valueOf(e.getMessage());
                ui.post(()->{
                    if(isDestroyed()||isFinishing())return;
                    loading=false;refresh.setText("重试");state=null;body.removeAllViews();
                    boolean old=why.startsWith("NAS HTTP 400")||why.startsWith("NAS HTTP 404");
                    info(card(body),NAS,old?"NAS 服务端需要升级":"暂时无法读取 NAS",
                        old?"请升级 NAS 服务端，保留整个 TaoVault 目录。":why,null);
                    if(command!=null)txt(body,"未收到确认，请刷新查看结果，再决定是否重试。",14,RED);
                    if(active&&!old)ui.postDelayed(poll,30000);
                });
            }
        });
    }
    void submit(String action,JSONObject disk,String version,JSONArray ids,int hours,String clock){
        try{
            JSONObject q=new JSONObject().put("Action",action).put("Request",UUID.randomUUID().toString())
                .put("Letter",disk.optString("Letter")).put("Serial",disk.optString("Serial"))
                .put("Hours",hours).put("Clock",clock).put("Version",version).put("IDs",ids);
            request("",q,null);
        }catch(Exception e){toast("无法提交设置");}
    }
    void alert(String title,String msg){
        new AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton("知道了",null).show();
    }
    static String capacity(long n){
        return n>=(1L<<40)?String.format(Locale.CHINA,"%.2f TiB",n/(double)(1L<<40)):
            String.format(Locale.CHINA,"%.1f GiB",n/(double)(1L<<30));
    }
    static String label(JSONObject v){
        return v.optString("Letter")+":  "+v.optString("Label","").trim();
    }
    static String headline(JSONObject o){
        if(o==null)return "备份状态";
        switch(o.optString("State")){
            case "unset":return "尚未选择备份盘";
            case "offline":return "备份目标不可用";
            case "missing":return "原备份版本未找到";
            case "empty":return "当前盘暂无备份";
            case "incomplete":return "备份目录不完整";
            case "changed":return "备份版本已变化";
            case "found":return "已找到 "+count(o.optInt("Versions"))+" 个备份版本";
            default:return "暂时无法确认备份";
        }
    }
    static String summary(JSONObject j){
        JSONObject main=j.optJSONObject("Main"),bin=j.optJSONObject("Target"),task=j.optJSONObject("Task"),
            o=j.optJSONObject("Overview"),log=j.optJSONObject("Log");
        String space=main==null?"":"主盘可用 "+capacity(main.optLong("Free"))+
            (bin==null?"":"  ·  备份盘可用 "+capacity(bin.optLong("Free")));
        String state;
        if(task!=null&&task.optBoolean("Running")){
            boolean scan="scan".equals(task.optString("Phase"));
            int total=task.optInt(scan?"Count":"Pending");
            state=task.optString("Stage")+(total>0?"  "+count(task.optInt(scan?"Scanned":"Done"))+" / "+count(total):"");
        }else if(o!=null){
            state=headline(o);
            if("blocked".equals(o.optString("Plan")))state+=o.optBoolean("Due")?" · 计划已到期，保护暂停":" · 自动备份暂停";
            else if(o.optBoolean("Blocked")&&!"unset".equals(o.optString("State")))state+=" · 保护暂停";
            else if(j.optJSONObject("DiskHealth")!=null&&j.optJSONObject("DiskHealth").optBoolean("BackupException")){
                state+=" · 风险盘允许备份";
                JSONArray records=log==null?null:log.optJSONArray("Records");
                if(records!=null&&records.optJSONObject(0)!=null&&!records.optJSONObject(0).optBoolean("OK"))state+=" · 上次未完成";
            }
            else if(o.optBoolean("Due"))state+=" · 等待执行";
            else if(log!=null&&log.optJSONArray("Records")!=null&&log.optJSONArray("Records").optJSONObject(0)!=null&&
                !log.optJSONArray("Records").optJSONObject(0).optBoolean("OK"))state+=" · 上次任务未完成";
        }else if(!j.optString("Warning").isEmpty())state=j.optString("Warning");
        else state=bin==null?"选择备份盘":"查看备份与历史版本";
        return state+(space.isEmpty()?"":"\n"+space);
    }
    static String snapshotTime(String name){
        if(!name.matches("[0-9]{8}-[0-9]{6}"))return "";
        return name.substring(0,4)+"."+name.substring(4,6)+"."+name.substring(6,8)+"  "+name.substring(9,11)+":"+name.substring(11,13);
    }
    static String breakdown(JSONObject t){
        if(t==null||t.optInt("Scanned")==0)return "";
        return "在库 "+count(t.optInt("Archive"))+" 个  ·  回收站 "+count(t.optInt("Trash"))+
            " 个\n复用 "+count(t.optInt("Reused"))+" 个  ·  新写入 "+count(t.optInt("Done"))+" 个"+
            (t.optInt("ReadBack")>0?"  ·  已回读 "+count(t.optInt("ReadBack"))+" 个":"");
    }
    static String recordInfo(JSONObject e){
        String hint=e.optString("Hint"),counts=breakdown(e.optJSONObject("Summary"));
        return e.optString("Text")+(counts.isEmpty()?"":"\n"+counts)+(hint.isEmpty()?"":"\n"+hint);
    }
    void overview(JSONObject o,JSONObject h,JSONObject t){
        if(o==null)return;
        boolean found="found".equals(o.optString("State"));
        boolean unset="unset".equals(o.optString("State"));
        boolean warn=!unset&&(!found||o.optBoolean("Blocked")||h!=null&&h.optBoolean("TargetRisk"));
        int color=warn?RED:unset?MUTED:INK;
        LinearLayout c=card(body);pad(c,17,16);
        LinearLayout head=row(c);
        glyph(head,NAS,color,22);
        TextView title=bold(head,running()?t.optString("Kind")+"进行中":headline(o),19,running()?INK:color);
        titleRole(title);weight(title);margins(title,9,0,0,0);
        gap(c,9);
        if(running())txt(c,headline(o),14,color);
        String latest=snapshotTime(o.optString("Latest"));
        if(!latest.isEmpty())pair(c,"最新版本 · NAS 时间",latest);
        if(!found)txt(c,o.optString("Hint"),14,MUTED);
        else txt(c,"版本索引已找到。文件是否完整，需查看副本核验结果。",14,MUTED);
        if(!"manual".equals(o.optString("Plan"))){
            gap(c,11);line(c);gap(c,10);
            bold(c,o.optString("PlanHint"),14,o.optBoolean("Blocked")?RED:GREEN);
        }
        if(h!=null&&(h.optBoolean("Hold")||!h.optString("Warning").isEmpty())){
            gap(c,8);
            String reason=h.optString("Warning");
            if(reason.isEmpty())reason="磁盘状态待确认，请保留原件。";
            TextView why=txt(c,reason,14,h.optBoolean("Hold")?RED:MUTED);
            pad(why,12,10);why.setBackground(bg(h.optBoolean("Hold")?CAUTION:PALE,12));
        }
        gap(body,14);
    }
    void activeTask(JSONObject t){
        LinearLayout c=card(body);pad(c,16,15);
        String phase=t.optString("Phase");
        boolean scan="scan".equals(phase);
        long total=t.optLong("Total"),n=t.optLong("Bytes"),speed=t.optLong("Speed");
        TextView title=bold(c,t.optString("Stage"),17,INK);titleRole(title);
        if(scan&&t.optInt("Count")>0){
            int scanned=t.optInt("Scanned"),all=t.optInt("Count");
            gap(c,9);bar(c,scanned,all,GREEN);pair(c,"已盘点",count(scanned)+" / "+count(all)+" 个");
        }else if(total>0){
            gap(c,8);bar(c,n,total,GREEN);
            pair(c,"已写入",size(n)+" / "+size(total));
            pair(c,"已完成",count(t.optInt("Done"))+" / "+count(t.optInt("Pending"))+" 个");
            if(speed>0&&n<total&&!"readback".equals(phase)){
                long secs=Math.max(1,(total-n+speed-1)/speed);
                pair(c,"平均写入速度",size(speed)+"/s");
                if(!t.optBoolean("ReadBackRequired")&&!t.optString("Kind").contains("风险"))pair(c,"预计写入剩余",secs<60?secs+" 秒":(secs+59)/60+" 分钟");
            }
        }
        if(!scan&&!breakdown(t).isEmpty()){gap(c,6);txt(c,breakdown(t),14,MUTED);}
        gap(c,8);txt(c,"任务在 NAS 上运行，离开此页不会中断。",13,MUTED);
        gap(body,14);
    }
    void bar(LinearLayout p,long used,long total,int color){
        ProgressBar b=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        b.setProgressTintList(ColorStateList.valueOf(color));b.setProgressBackgroundTintList(ColorStateList.valueOf(PALE));
        b.setMax(1000);b.setProgress(total>0?(int)Math.min(1000,1000d*used/total):0);
        p.addView(b,params(MATCH,14));
    }
    void diskCard(LinearLayout parent,String name,JSONObject v,boolean target){
        LinearLayout c=card(parent);pad(c,16,14);
        if(parent.getOrientation()==LinearLayout.HORIZONTAL){
            weight(c);margins(c,target?6:0,0,target?0:6,0);
        }
        LinearLayout row=row(c);weight(bold(row,name,16,INK));
        if(v!=null){
            long total=v.optLong("Size"),free=v.optLong("Free"),used=Math.max(0,total-free);
            int color=total>0&&free<total*0.05?RED:target?BLUE:GREEN;
            bold(row,total>0?Math.round(100d*used/total)+"% 已用":"容量未知",12,color);
            gap(c,6);txt(c,label(v)+(v.optInt("Disk")<0?"":"  ·  磁盘 "+v.optInt("Disk"))+"  ·  "+v.optString("Format"),13,MUTED);
            gap(c,8);bold(c,capacity(free)+" 可用",20,color);gap(c,2);bar(c,used,total,color);
            txt(c,"已用 "+capacity(used)+"  /  总计 "+capacity(total),13,MUTED);
            if(color==RED)txt(c,"剩余空间低于 5%",13,RED);
        }else{
            gap(c,8);txt(c,target?(state.optString("Letter").isEmpty()?"请选择另一块本地硬盘":state.optString("Letter")+":  离线或身份不匹配"):"暂时无法读取主盘",14,MUTED);
        }
        JSONObject h=state.optJSONObject("DiskHealth");
        if(h!=null){
            String text=h.optString(target?"Target":"Main");
            if(!text.isEmpty()){
                gap(c,5);
                txt(c,text,13,h.optBoolean(target?"TargetRisk":"MainRisk")?RED:MUTED);
            }
        }
        if(target&&!running()){
            gap(c,8);line(c);
            action(c,v==null?"选择备份硬盘":"更换备份硬盘",x->chooseDisk());
        }
        if(parent.getOrientation()==LinearLayout.VERTICAL)gap(parent,12);
    }
    void pair(LinearLayout c,String key,String value){
        boolean vertical=stacked()||value.length()>23;
        LinearLayout r=vertical?col(c):row(c);pad(r,0,6);
        TextView label=txt(r,key,14,MUTED);if(!vertical)weight(label);
        TextView metric=txt(r,value,14,INK);metric.setFontFeatureSettings("tnum");
        if(vertical)margins(metric,0,4,0,0);
    }
    static String time(long t){return t>0?date(t):"暂无";}
    void draw(){
        int y=scroll.getScrollY();body.removeAllViews();
        JSONObject main=state.optJSONObject("Main"),dst=state.optJSONObject("Target");
        JSONObject log=state.optJSONObject("Log"),t=state.optJSONObject("Task");
        String warning=state.optString("Warning").trim();
        JSONObject health=state.optJSONObject("DiskHealth"),o=state.optJSONObject("Overview");
        overview(o,health,t);
        if(o!=null&&health!=null&&!health.optString("Warning").isEmpty())
            warning=warning.replace(health.optString("Warning"),"").trim();
        if(!warning.isEmpty()){TextView error=txt(body,warning,14,RED);pad(error,4,9);}
        if(running())activeTask(t);
        LinearLayout disks=wide()?row(body):col(body);
        diskCard(disks,"主存储硬盘",main,false);diskCard(disks,"备份硬盘",dst,true);
        if(wide())gap(body,12);
        if(log==null||t==null)return;
        JSONArray logs=log.optJSONArray("Records");
        final JSONObject current=state;
        boolean set=!state.optString("Letter").isEmpty();
        if(set){
            LinearLayout c=card(body);pad(c,16,12);
            int hours=state.optInt("Hours");
            String frequency=hours==24?"每天 "+state.optString("Clock"):hours==6?"每 6 小时":hours==1?"每小时":"手动";
            LinearLayout line=row(c);weight(bold(line,"自动备份",16,INK));
            toggle(line,hours>0,"自动备份",(btn,on)->{
                if(on){btn.setChecked(false);chooseFrequency();return;}
                if(hours>0){btn.setChecked(true);submit("schedule",current,null,null,0,"");}
                else chooseFrequency();
            }).setEnabled(!running());
            info(c,SYNC,"备份频率",frequency+" · 按 NAS 时间",running()?null:v->chooseFrequency());
            if(current.has("IgnoreBackupRisk")){
                line(c);
                boolean ignore=current.optBoolean("IgnoreBackupRisk");
                info(c,KEY,"忽略备份盘风险",ignore?"已开启 · 仍会回读校验":"已关闭 · 告警时暂停备份",running()||dst==null&&!ignore?null:v->{
                    String disk=current.optString("Letter")+" 盘";
                    String message=ignore?"恢复默认保护。如果备份盘仍有告警，新的备份将暂停。":
                        "只对当前 "+disk+" 生效。已有到期计划可能立即执行。受损硬盘仍可能丢失数据，读写或校验失败会停止本次任务。请保留原件。";
                    new AlertDialog.Builder(this).setTitle(ignore?"恢复备份盘保护？":"允许向风险盘备份？")
                        .setMessage(message).setNegativeButton("取消",null)
                        .setPositiveButton(ignore?"恢复保护":"允许备份",(d,i)->submit(ignore?"risk-off":"risk-on",current,null,null,0,"")).show();
                });
            }
            line(c);
            pair(c,"上次成功记录",time(log.optLong("Last")));
            long next=log.optLong("Next");
            boolean due=o==null?next>0&&next<=System.currentTimeMillis():o.optBoolean("Due");
            pair(c,hours==0?"下次计划":due?"已到期计划":"下次计划",hours==0?"已关闭":time(next));
            if(o!=null&&o.optBoolean("Blocked")&&hours>0)txt(c,"时间设置已保存，保护期间不会自动写入。",13,MUTED);
            if(log.optLong("Last")>0)pair(c,"上次备份文件",count(log.optInt("LastCount"))+" 个");
            gap(body,11);
        }
        if(!running()){
            boolean hold=(health!=null&&health.optBoolean("Hold")&&!health.optBoolean("BackupException"))||(o!=null&&o.optBoolean("Blocked"));
            if(dst!=null&&hold){
                LinearLayout paused=card(body);pad(paused,16,12);
                bold(paused,"手机发起备份已暂停",16,RED);
                gap(paused,5);
                txt(paused,health!=null&&health.optBoolean("TargetRisk")&&!health.optBoolean("MainRisk")?
                    "请保留原件。可在 NAS 管理中心确认单次备份，或在上方调整风险设置。":"请先检查磁盘状态，恢复后再点刷新。",14,MUTED);
            }
            if(dst!=null&&!hold)button(body,"立即备份",v->new AlertDialog.Builder(this).setTitle("立即备份到 "+label(dst)+"？")
                .setMessage(health!=null&&health.optBoolean("BackupException")?"当前备份盘有风险，写入后会再次读回核对，请保留原件。":"复制 NAS 归档和回收站中的新增内容，已有历史版本会保留。").setNegativeButton("取消",null)
                .setPositiveButton("开始备份",(d,w)->submit("backup",dst,null,null,0,"")).show());
            if(logs!=null&&logs.length()>0){
                JSONObject e=logs.optJSONObject(0);boolean ok=e.optBoolean("OK");gap(body,11);
                LinearLayout result=card(body);pad(result,14,12);
                bold(result,e.optString("Kind")+(ok?"已完成":"未完成")+"  ·  "+time(e.optLong("At")),14,ok?GREEN:RED);
                gap(result,6);txt(result,recordInfo(e),14,ok?MUTED:RED);
            }
        }
        gap(body,11);LinearLayout more=card(body);
        info(more,LIB,"历史备份与恢复","按版本取回文件或恢复整库副本",v->{
            if(running()){toast("请等待当前任务完成");return;}
            if(dst==null){toast("请先连接备份硬盘");return;}
            request("?versions=1",null,r->versions(dst,r.optJSONArray("Versions")));
        });
        line(more);info(more,REFRESH,"备份任务记录","最近 50 次备份与恢复",v->records(logs));
        gap(body,12);txt(body,"容量包含整块分区上的所有文件。备份由 NAS 本机执行，历史版本不会自动清理。",12,MUTED);gap(body,22);
        Main.keepScroll(scroll,y);
    }
    void chooseDisk(){
        JSONArray options=state.optJSONArray("Choices");
        ArrayList<JSONObject> disks=new ArrayList<>();
        if(options!=null)for(int i=0;i<options.length();i++){
            JSONObject v=options.optJSONObject(i);
            if(!v.optString("Serial").equals(state.optString("Serial"))||!v.optString("Letter").equals(state.optString("Letter")))disks.add(v);
        }
        if(disks.isEmpty()){alert("没有其他可选硬盘","请确认 NAS 上已连接第二块本地硬盘并分配盘符，然后点刷新。主盘的其他分区和当前备份盘不会列出。");return;}
        String[] labels=new String[disks.size()];
        for(int i=0;i<disks.size();i++){
            JSONObject v=disks.get(i);
            labels[i]=label(v)+" · 磁盘 "+v.optInt("Disk")+"\n可用 "+capacity(v.optLong("Free"))+" / "+capacity(v.optLong("Size"));
        }
        new AlertDialog.Builder(this).setTitle("选择 NAS 备份盘").setItems(labels,(d,i)->{
            JSONObject v=disks.get(i);
            new AlertDialog.Builder(this).setTitle("使用 "+label(v)+" 备份？")
                .setMessage(labels[i]+"\n\n备份目录为 "+v.optString("Letter")+":\\TaoDriveBackup。包含原件、回收站及配对密钥，请只选自己的私有硬盘。\n\n保留旧盘内容，不会格式化。切换后自动备份关闭，请先点「立即备份」。")
                .setNegativeButton("取消",null).setPositiveButton("确认选盘",(b,w)->submit("choose",v,null,null,0,"")).show();
        }).show();
    }
    void chooseFrequency(){
        JSONObject current=state;
        new AlertDialog.Builder(this).setTitle("按 NAS 本地时间执行").setItems(new String[]{"每小时","每 6 小时","每天指定时间…","关闭自动备份"},(d,i)->{
            if(i==2){
                new TimePickerDialog(this,(picker,h,m)->submit("schedule",current,null,null,24,String.format(Locale.US,"%02d:%02d",h,m)),2,0,true).show();
            }else submit("schedule",current,null,null,i==0?1:i==1?6:0,"");
        }).show();
    }
    void records(JSONArray a){
        if(a==null||a.length()==0){toast("还没有任务记录");return;}
        String[] list=new String[a.length()];
        for(int i=0;i<a.length();i++){
            JSONObject e=a.optJSONObject(i);
            list[i]=time(e.optLong("At"))+" · "+e.optString("Kind")+(e.optBoolean("OK")?"成功":"未完成")+"\n"+recordInfo(e);
        }
        new AlertDialog.Builder(this).setTitle("任务记录").setItems(list,(d,i)->alert("任务详情",list[i])).setNegativeButton("返回",null).show();
    }
    void versions(JSONObject target,JSONArray a){
        if(a==null||a.length()==0){toast("还没有备份版本");return;}
        String[] titles=new String[a.length()];
        for(int i=0;i<a.length();i++){
            String s=a.optString(i);
            if(s.length()<15){toast("版本信息不完整");return;}
            titles[i]=s.substring(0,4)+"."+s.substring(4,6)+"."+s.substring(6,8)+"    "+s.substring(9,11)+":"+s.substring(11,13)+":"+s.substring(13,15);
        }
        new AlertDialog.Builder(this).setTitle("历史版本 · NAS 时间").setItems(titles,(dlg,i)->{
            String version=a.optString(i);
            new AlertDialog.Builder(this).setTitle(titles[i]).setItems(new String[]{"选择文件取回到 NAS","整库恢复到新目录"},(d,w)->{
                if(w==0)request("?versions=1&name="+version,null,r->pickFiles(target,version,r.optJSONObject("Items")));
                else confirm(target,version,null);
            }).show();
        }).setNegativeButton("返回",null).show();
    }
    void confirm(JSONObject target,String version,JSONArray ids){
        String text=ids==null?"恢复完整归档和配对信息。恢复副本内的回收站沿用原到期时间。":"取回选中的 "+count(ids.length())+" 个文件，以编号加原名保存。";
        new AlertDialog.Builder(this).setTitle("在 NAS 上创建恢复副本？")
            .setMessage(text+"\n\n副本保存到 TaoDrive.exe 旁的新 Recovered 目录，占用主盘空间。现有归档保持不变。")
            .setNegativeButton("取消",null).setPositiveButton("恢复副本",(d,w)->submit("restore",target,version,ids,0,"")).show();
    }
    void pickFiles(JSONObject target,String version,JSONObject rows){
        if(rows==null||rows.length()==0){toast("版本中没有可取回的文件");return;}
        ArrayList<JSONObject> all=new ArrayList<>();
        Iterator<String> keys=rows.keys();
        while(keys.hasNext())all.add(rows.optJSONObject(keys.next()));
        all.sort((a,b)->a.optString("Name").compareToIgnoreCase(b.optString("Name")));
        ArrayList<JSONObject> matches=new ArrayList<>(all);
        LinkedHashSet<String> chosen=new LinkedHashSet<>();
        LinearLayout pane=col(null);pad(pane,18,6);
        EditText search=new EditText(this);search.setHint("搜索文件名");search.setSingleLine();pane.addView(search,params(MATCH,WRAP));
        TextView countLabel=txt(pane,"共 "+count(all.size())+" 个 · 已选 0",13,MUTED);
        ListView list=new ListView(this);
        pane.addView(list,params(MATCH,Math.max(110,Math.min(380,getResources().getConfiguration().screenHeightDp-280))));
        BaseAdapter adapter=new BaseAdapter(){
            public int getCount(){return matches.size();}
            public Object getItem(int i){return matches.get(i);}
            public long getItemId(int i){return i;}
            public View getView(int i,View convert,ViewGroup parent){
                JSONObject f=matches.get(i);
                CheckedTextView v=convert==null?new CheckedTextView(Storage.this):(CheckedTextView)convert;
                v.setText(f.optString("Name")+"\n"+size(f.optLong("Size")));
                v.setMaxLines(3);v.setEllipsize(TextUtils.TruncateAt.END);
                boolean selected=chosen.contains(f.optString("ID"));
                v.setCheckMarkDrawable(selected?android.R.drawable.checkbox_on_background:android.R.drawable.checkbox_off_background);
                v.setTextColor(selected?GREEN:INK);v.setTextSize(14);v.setChecked(selected);pad(v,4,10);
                return v;
            }
        };
        list.setAdapter(adapter);
        Runnable update=()->{countLabel.setText("显示 "+count(matches.size())+" 个 · 已选 "+count(chosen.size()));adapter.notifyDataSetChanged();};
        list.setOnItemClickListener((p,v,i,id)->{
            String key=matches.get(i).optString("ID");
            if(!chosen.add(key))chosen.remove(key);
            update.run();
        });
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(Editable s){
                String q=s.toString().toLowerCase(Locale.ROOT);matches.clear();
                for(JSONObject f:all)if(f.optString("Name").toLowerCase(Locale.ROOT).contains(q))matches.add(f);
                update.run();
            }
        });
        AlertDialog dlg=new AlertDialog.Builder(this).setTitle("取回文件").setView(pane).setNegativeButton("取消",null).setPositiveButton("下一步",null).show();
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(chosen.isEmpty()){toast("请先选择文件");return;}
            dlg.dismiss();confirm(target,version,new JSONArray(chosen));
        });
    }
}

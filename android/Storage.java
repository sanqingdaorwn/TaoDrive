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
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|
            (Build.VERSION.SDK_INT>=27?View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR:0));
        getWindow().setStatusBarColor(PAPER);getWindow().setNavigationBarColor(PAPER);
        LinearLayout root=col(null);root.setBackgroundColor(PAPER);
        root.setOnApplyWindowInsetsListener((v,i)->{v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());return i;});
        LinearLayout head=row(root);pad(head,12,7);
        View back=glyph(head,BACK,GREEN,24);back.setContentDescription("返回");
        back.setOnClickListener(v->finish());
        TextView title=bold(head,"存储与备份",20,INK);weight(title);pad(title,9,10);title.setOnClickListener(v->finish());
        refresh=action(head,"刷新",v->request("?refresh=1",null,null));
        scroll=new ScrollView(this);scroll.setVerticalScrollBarEnabled(false);root.addView(scroll,params(MATCH,0));weight(scroll);
        body=col(null);pad(body,16,5);scroll.addView(body);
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
                        old?"请将原服务端换成 TaoDrive 0.6，保留整个 TaoVault。":why,null);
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
    static String summary(JSONObject j){
        JSONObject main=j.optJSONObject("Main"),bin=j.optJSONObject("Target"),task=j.optJSONObject("Task");
        if(!j.optString("Warning").isEmpty())return j.optString("Warning");
        if(task!=null&&task.optBoolean("Running"))return task.optString("Kind")+" · "+task.optString("Stage");
        JSONObject log=j.optJSONObject("Log");
        JSONArray a=log==null?null:log.optJSONArray("Records");
        if(a!=null&&a.length()>0&&!a.optJSONObject(0).optBoolean("OK"))return "上次任务未完成 · 点击查看原因";
        if(main==null)return "查看硬盘容量、备份和历史版本";
        return "主盘可用 "+capacity(main.optLong("Free"))+"  ·  "+(bin==null?"选择备份盘":"备份盘可用 "+capacity(bin.optLong("Free")));
    }
    void bar(LinearLayout p,long used,long total,int color){
        ProgressBar b=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        b.setProgressTintList(ColorStateList.valueOf(color));b.setProgressBackgroundTintList(ColorStateList.valueOf(PALE));
        b.setMax(1000);b.setProgress(total>0?(int)Math.min(1000,1000d*used/total):0);
        p.addView(b,params(MATCH,14));
    }
    void diskCard(String name,JSONObject v,boolean target){
        LinearLayout c=card(body);pad(c,16,13);
        LinearLayout row=row(c);weight(bold(row,name,16,INK));
        if(v!=null){
            long total=v.optLong("Size"),free=v.optLong("Free"),used=Math.max(0,total-free);
            int color=total>0&&free<total*0.05?RED:target?0xff427696:GREEN;
            bold(row,total>0?Math.round(100d*used/total)+"% 已用":"容量未知",12,color);
            gap(c,6);txt(c,label(v)+(v.optInt("Disk")<0?"":"  ·  磁盘 "+v.optInt("Disk"))+"  ·  "+v.optString("Format"),13,MUTED);
            gap(c,8);bold(c,capacity(free)+" 可用",20,color);gap(c,2);bar(c,used,total,color);
            txt(c,"已用 "+capacity(used)+"  /  总计 "+capacity(total),13,MUTED);
            if(color==RED)txt(c,"剩余空间低于 5%",13,RED);
        }else{
            gap(c,8);txt(c,target?(state.optString("Letter").isEmpty()?"请选择另一块本地硬盘":state.optString("Letter")+":  离线或身份不匹配"):"暂时无法读取主盘",14,MUTED);
        }
        if(target&&!running()){
            gap(c,6);line(c);
            action(c,v==null?"选择备份硬盘":"更换备份硬盘",x->chooseDisk());
        }
        gap(body,11);
    }
    void pair(LinearLayout c,String key,String value){
        LinearLayout r=row(c);pad(r,0,6);weight(txt(r,key,13,MUTED));txt(r,value,13,INK);
    }
    static String time(long t){return t>0?date(t):"暂无";}
    void draw(){
        int y=scroll.getScrollY();body.removeAllViews();
        JSONObject main=state.optJSONObject("Main"),dst=state.optJSONObject("Target");
        JSONObject log=state.optJSONObject("Log"),t=state.optJSONObject("Task");
        String warning=state.optString("Warning");
        if(!warning.isEmpty()){TextView error=txt(body,warning,14,RED);pad(error,4,9);}
        JSONObject health=state.optJSONObject("DiskHealth");
        if(health!=null){
            TextView label=bold(body,health.optString("Main")+"\n"+health.optString("Target"),13,health.optBoolean("Risk")?RED:MUTED);
            pad(label,4,8);
        }
        diskCard("主存储硬盘",main,false);diskCard("备份硬盘",dst,true);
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
            line(c);
            pair(c,"上次成功",time(log.optLong("Last")));
            pair(c,"下次计划",hours==0?"已关闭":time(log.optLong("Next")));
            if(log.optLong("Last")>0)pair(c,"上次备份文件",count(log.optInt("LastCount"))+" 个");
            gap(body,11);
        }
        if(running()){
            LinearLayout c=card(body);pad(c,16,14);
            bold(c,t.optString("Kind")+"  ·  "+t.optString("Stage"),15,GREEN);
            long total=t.optLong("Total"),n=t.optLong("Bytes"),speed=t.optLong("Speed");
            if(total>0){
                gap(c,9);bar(c,n,total,GREEN);
                pair(c,"进度",size(n)+" / "+size(total));
                pair(c,"文件","已完成 "+count(t.optInt("Done"))+" 个 · 剩余 "+count(Math.max(0,t.optInt("Pending")-t.optInt("Done")))+" 个");
                if(speed>0){
                    long secs=Math.max(0,(total-n)/speed);
                    pair(c,"平均速度",size(speed)+"/s");
                    pair(c,"预计剩余",secs<60?secs+" 秒":(secs+59)/60+" 分钟");
                }
            }
            gap(c,6);txt(c,"任务在 NAS 上运行，可以离开此页面。",12,MUTED);
        }else{
            if(dst!=null)button(body,"立即备份",v->new AlertDialog.Builder(this).setTitle("立即备份到 "+label(dst)+"？")
                .setMessage("复制 NAS 归档和回收站中的新增内容，已有历史版本会保留。").setNegativeButton("取消",null)
                .setPositiveButton("开始备份",(d,w)->submit("backup",dst,null,null,0,"")).show());
            if(logs!=null&&logs.length()>0){
                JSONObject e=logs.optJSONObject(0);boolean ok=e.optBoolean("OK");gap(body,11);
                LinearLayout result=card(body);pad(result,14,12);
                bold(result,e.optString("Kind")+(ok?"已完成":"未完成")+"  ·  "+time(e.optLong("At")),14,ok?GREEN:RED);
                gap(result,6);txt(result,e.optString("Text"),13,ok?MUTED:RED);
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
        scroll.post(()->scroll.scrollTo(0,y));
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
            list[i]=time(e.optLong("At"))+" · "+e.optString("Kind")+(e.optBoolean("OK")?"成功":"未完成")+"\n"+e.optString("Text");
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

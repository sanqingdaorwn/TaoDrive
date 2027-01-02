package cn.taodrive;

import android.app.AlertDialog;
import android.content.*;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.view.*;
import android.webkit.MimeTypeMap;
import android.widget.*;
import java.util.*;

final class AlbumTools {
    final Main a;
    String query="";
    boolean stars;
    int period=2;
    Pending download;
    AlbumTools(Main a){this.a=a;}
    SharedPreferences favorites(){return a.getSharedPreferences("stars-"+a.link.pin,0);}
    boolean matches(Main.Cloud f,Set<String> saved){
        if(stars&&!saved.contains(f.id))return false;
        if(query.isEmpty()||f.name.toLowerCase(Locale.ROOT).contains(query))return true;
        for(String dir:f.folders)if(dir.toLowerCase(Locale.ROOT).contains(query))return true;
        return false;
    }
    void mark(List<Main.Cloud> files){
        if(files.isEmpty()){a.toast("请先选择文件");return;}
        SharedPreferences prefs=favorites();
        boolean add=false;
        for(Main.Cloud f:files)if(!prefs.contains(f.id)){add=true;break;}
        SharedPreferences.Editor e=prefs.edit();
        for(Main.Cloud f:files)if(add)e.putBoolean(f.id,true);else e.remove(f.id);
        e.apply();a.endPicking();a.render(true);
        a.toast((add?"已收藏 ":"已取消收藏 ")+files.size()+" 个文件");
    }
    void search(){
        EditText field=new EditText(a);field.setSingleLine();field.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);field.setHint("输入文件名或目录名");field.setText(query);field.setSelectAllOnFocus(true);
        LinearLayout pane=a.col(null);a.pad(pane,20,6);pane.addView(field);
        AlertDialog dialog=new AlertDialog.Builder(a).setTitle("搜索当前范围").setView(pane).setNegativeButton("取消",null)
            .setNeutralButton("清空",(d,i)->{query="";a.endPicking();a.render(false);})
            .setPositiveButton("搜索",(d,i)->{query=field.getText().toString().trim().toLowerCase(Locale.ROOT);a.endPicking();a.render(false);}).show();
        field.setOnEditorActionListener((v,action,event)->{
            if(action!=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)return false;
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();return true;
        });
        field.requestFocus();dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
    }
    void clear(){
        query="";stars=false;a.album=a.geoFilter="";a.extras.filter=0;a.filter=-1;
        a.endPicking();a.render(false);
    }
    void toolbar(LinearLayout head,Map<String,Integer> dirs,Map<String,Integer> places,int order){
        LinearLayout r=a.row(head);r.setMinimumHeight(a.dp(48));
        List<String> filters=new ArrayList<>();
        if(!a.album.isEmpty())filters.add(a.album);
        if(!a.geoFilter.isEmpty())filters.add(a.geoFilter);
        if(stars)filters.add("收藏");
        if(a.extras.filter>0)filters.add(a.extras.filters[a.extras.filter]);
        String caption=!query.isEmpty()?query:filters.isEmpty()?"搜索名称或目录":android.text.TextUtils.join(" · ",filters);
        LinearLayout field=a.row(r);a.weight(field);field.setMinimumHeight(a.dp(48));
        field.setBackground(new android.graphics.drawable.InsetDrawable(a.touch(DriveUi.WHITE,13),0,a.dp(4),0,a.dp(4)));
        a.pad(field,12,4);a.asButton(field);field.setOnClickListener(v->search());
        a.glyph(field,DriveUi.FIND,DriveUi.MUTED,18);
        TextView search=a.shortText(a.txt(field,caption,15,query.isEmpty()&&filters.isEmpty()?DriveUi.MUTED:DriveUi.INK));
        a.weight(search);a.margins(search,7,0,0,0);
        field.setContentDescription("搜索名称或目录，当前 "+caption);
        if(a.filter==Groups.VIDEO){
            View recent=a.iconAction(r,DriveUi.TIME,"继续观看",false,v->PlaybackHistory.show(a));
            recent.setEnabled(a.online);recent.setAlpha(a.online?1:.5f);
        }
        if(!query.isEmpty())a.action(r,"清除",v->{query="";a.render(false);});
        a.iconAction(r,DriveUi.SORT,"排序，当前"+Main.ORDER[order],order!=0,v->sort(order));
        boolean active=stars||a.extras.filter>0||!a.album.isEmpty()||!a.geoFilter.isEmpty();
        a.iconAction(r,DriveUi.FILTER,"筛选",active,v->{
            ArrayList<String> entries=new ArrayList<>();
            entries.add("来源目录 · "+(a.album.isEmpty()?"全部":a.album));
            entries.add(stars?"取消仅看收藏":"只看收藏");
            entries.add("智能相册"+(a.extras.filter>0?" · "+a.extras.filters[a.extras.filter]:""));
            entries.add("按日期跳转");
            entries.add("按地点查看"+(a.geoFilter.isEmpty()?"":" · "+a.geoFilter));
            entries.add("清除所有筛选");
            if(!a.geoFilter.isEmpty())entries.add("取消地点筛选");
            if(a.extras.filter>0)entries.add("取消智能相册筛选");
            new AlertDialog.Builder(a).setTitle("浏览归档").setItems(entries.toArray(new String[0]),(d,i)->{
                switch(i){
                    case 0:a.pickGroup(dirs,false);break;
                    case 1:stars=!stars;a.endPicking();a.render(false);break;
                    case 2:a.extras.smart();break;
                    case 3:timeline();break;
                    case 4:
                        if(order!=2){
                            a.prefs.edit().putInt("cloudOrder",2).apply();a.geoFilter="";a.render(false);
                        }
                        a.pickGroup(places,true);break;
                    case 5:clear();break;
                    default:
                        if(entries.get(i).startsWith("取消地点"))a.geoFilter="";else a.extras.filter=0;
                        a.render(false);
                }
            }).setNegativeButton("取消",null).show();
        });
    }
    void sort(int order){
        a.choices("归档排序",new String[]{
            "拍摄时间 · 最新在前","拍摄时间 · 最早在前","按地点分组，组内最新在前","上传时间 · 最新在前","文件名 · A 到 Z","大小 · 从大到小","大小 · 从小到大"},order,false,i->{
            a.endPicking();a.prefs.edit().putInt("cloudOrder",i).apply();a.geoFilter="";a.render(false);
        });
    }
    void timeline(){
            String[] labels={"按年","按月","按日"};
            new AlertDialog.Builder(a).setTitle("时间轴 · 最新在前").setSingleChoiceItems(labels,period,(d,i)->{
                d.dismiss();period=i;a.prefs.edit().putInt("cloudOrder",0).putInt("period",i).apply();
                a.geoFilter="";a.endPicking();a.render(false);
                if(a.listView.getAdapter() instanceof Main.FilesAdapter){
                    Main.FilesAdapter ad=(Main.FilesAdapter)a.listView.getAdapter();
                    if(ad.dates.labels.length==0)return;
                    new AlertDialog.Builder(a).setTitle("跳转到日期").setItems(ad.dates.labels,(b,n)->{
                        int at=ad.dates.starts[n];a.listView.setSelectionFromTop(at-at%a.columns(),0);
                    }).show();
                }
            }).show();
    }
    static final class Dates {
        String[] labels=new String[0];int[] starts=new int[0];int[] groups=new int[0];
        Dates(List<Object> rows,int order,int period,boolean enabled){
            if(!enabled||rows.isEmpty()||(order!=0&&order!=1&&order!=3))return;
            ArrayList<String> dates=new ArrayList<>();ArrayList<Integer> points=new ArrayList<>();
            java.text.SimpleDateFormat fmt=new java.text.SimpleDateFormat(new String[]{"yyyy 年","yyyy 年 MM 月","yyyy.MM.dd"}[period],Locale.CHINA);
            groups=new int[rows.size()];
            String last="";long rangeStart=-1,rangeEnd=-1;
            Calendar calendar=Calendar.getInstance();
            for(int i=0;i<rows.size();i++){
                Object value=rows.get(i);
                long at;
                if(value instanceof Main.Cloud){
                    Main.Cloud f=(Main.Cloud)value;
                    at=order==3?f.uploaded:f.time;
                }else{
                    Library.Doc d=(Library.Doc)value;at=d.captured>0?d.captured:d.modified;
                }
                String date="时间未知";
                if(at>0){
                    if(at>=rangeStart&&at<rangeEnd)date=last;
                    else{
                        calendar.setTimeInMillis(at);
                        date=fmt.format(calendar.getTime());
                        calendar.set(Calendar.HOUR_OF_DAY,0);calendar.set(Calendar.MINUTE,0);
                        calendar.set(Calendar.SECOND,0);calendar.set(Calendar.MILLISECOND,0);
                        if(period<2)calendar.set(Calendar.DAY_OF_MONTH,1);
                        if(period==0)calendar.set(Calendar.MONTH,Calendar.JANUARY);
                        rangeStart=calendar.getTimeInMillis();
                        calendar.add(period==0?Calendar.YEAR:period==1?Calendar.MONTH:Calendar.DAY_OF_MONTH,1);
                        rangeEnd=calendar.getTimeInMillis();
                    }
                }else rangeStart=rangeEnd=-1;
                if(!date.equals(last)){dates.add(date);points.add(i);last=date;}
                groups[i]=dates.size()-1;
            }
            labels=dates.toArray(new String[0]);starts=new int[labels.length];
            for(int i=0;i<starts.length;i++)starts[i]=points.get(i);
        }
    }
    static final class Pending {
        final List<Main.Cloud> files;
        final String pin,album;
        final boolean preserve;
        Pending(List<Main.Cloud> selected,String account,String group,boolean folders){
            files=new ArrayList<>(selected);pin=account;album=group;preserve=folders;
        }
    }
    volatile Pending retry;
    void retryButton(LinearLayout box){
        Pending item=retry;
        if(item==null||a.link==null||!item.pin.equals(a.link.pin)||a.busy||Transfers.running)return;
        a.action(box,"仅重试未完成的 "+item.files.size()+" 个下载",v->choose(item.files,item.album,item.preserve));
    }
    void choose(List<Main.Cloud> files){
        choose(files,a.album,a.prefs.getBoolean("downloadFolders",true));
    }
    private void choose(List<Main.Cloud> files,String album,boolean previous){
        if(files.isEmpty()){a.toast("请先多选文件");return;}
        if(a.busy||a.link==null){a.toast("请等待当前任务完成并连接 NAS");return;}
        final String account=a.link.pin;
        long bytes=0;for(Main.Cloud f:files)bytes+=f.size;
        LinearLayout pane=a.col(null);a.pad(pane,21,8);
        a.txt(pane,files.size()+" 个文件 · "+DriveUi.size(bytes)+"\n在所选位置新建文件夹，逐个下载并校验。使用流量时请注意费用。",15,DriveUi.INK);
        CheckBox keep=new CheckBox(a);keep.setText("保留 NAS 来源目录");keep.setChecked(previous);
        pane.addView(keep);
        a.txt(pane,"属于多个目录的文件只下载一次。优先使用当前选中的目录，否则使用第一个来源目录。同名文件自动编号。",13,DriveUi.MUTED);
        new AlertDialog.Builder(a).setTitle("批量下载到手机").setView(pane)
            .setNegativeButton("取消",null).setPositiveButton("选择位置",(d,i)->{
                if(a.link==null||!account.equals(a.link.pin)||a.busy){a.toast("当前空间或任务已变化，请重新选择");return;}
                download=new Pending(files,account,album,keep.isChecked());
                a.prefs.edit().putBoolean("downloadFolders",keep.isChecked()).apply();
                try{a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(3),62);}
                catch(ActivityNotFoundException e){download=null;a.toast("本机无法打开系统文件夹选择器");}
            }).show();
    }
    void receive(Uri tree){
        final Pending item=download;download=null;
        final Link nas=a.link;
        if(item==null||tree==null||nas==null||!item.pin.equals(nas.pin)||a.busy){a.toast("请重新选择需要下载的文件");return;}
        a.endPicking();a.page=2;
        a.perform("准备批量下载…",()->{
            final List<Main.Cloud> files=item.files;
            ArrayList<Main.Cloud> failed=new ArrayList<>();
            int next=0,ok=0,consecutive=0;
            String reason="";
            try{
                if(!nas.current())throw new InterruptedException("空间已改变");
                BatchFolders batch=new BatchFolders(a.getContentResolver(),tree);
                for(;next<files.size();next++){
                    Library.check();
                    if(!nas.current())throw new InterruptedException("空间已改变");
                    Main.Cloud f=files.get(next);
                    String stage=(next+1)+"/"+files.size()+" · ";
                    try{
                        Uri dir=batch.directory(f,item.album,item.preserve);
                        String mime=MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.name.substring(f.name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT));
                        Uri dst=batch.file(dir,mime,f.name);
                        try{nas.receive(f.id,f.size,dst,s->a.message(stage+s));}
                        catch(Exception e){batch.incomplete(dst,f.id);throw e;}
                        ok++;consecutive=0;
                    }catch(InterruptedException e){throw e;}
                    catch(Exception e){
                        failed.add(f);
                        if(reason.isEmpty())reason=a.reason(e);
                        if(++consecutive>=3){next++;break;}
                    }
                }
                return "下载并校验 "+ok+" 个 · 未完成 "+(files.size()-ok)+" 个\n"+batch.title+
                    (reason.isEmpty()?"":"\n"+reason+(consecutive>=3?" · 连续失败已暂停":""));
            }finally{
                failed.addAll(files.subList(next,files.size()));
                retry=failed.isEmpty()?null:new Pending(failed,item.pin,item.album,item.preserve);
            }
        },true);
    }
}

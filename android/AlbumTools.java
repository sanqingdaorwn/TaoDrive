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
    List<Main.Cloud> download;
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
        EditText field=new EditText(a);field.setSingleLine();field.setHint("输入文件名或目录名");field.setText(query);field.setSelectAllOnFocus(true);
        LinearLayout pane=a.col(null);a.pad(pane,20,6);pane.addView(field);
        new AlertDialog.Builder(a).setTitle("搜索当前范围").setView(pane).setNegativeButton("取消",null)
            .setNeutralButton("清空",(d,i)->{query="";a.endPicking();a.render(false);})
            .setPositiveButton("搜索",(d,i)->{query=field.getText().toString().trim().toLowerCase(Locale.ROOT);a.endPicking();a.render(false);}).show();
    }
    void toolbar(LinearLayout head){
        LinearLayout r=a.row(head);
        TextView text=a.shortText(a.action(r,query.isEmpty()?"搜索文件或目录":query,v->search()));
        text.setGravity(Gravity.CENTER_VERTICAL);a.weight(text);text.setBackground(a.touch(DriveUi.WHITE,12));a.pad(text,10,4);
        a.action(r,stars?"★ 已收藏":"☆ 收藏",v->{stars=!stars;a.endPicking();a.render(false);});
        a.action(r,"智能",v->a.extras.smart());
        a.action(r,"时间轴",v->{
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
        });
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
                Main.Cloud f=(Main.Cloud)rows.get(i);
                long at=order==3?f.uploaded:f.time;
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
    void choose(List<Main.Cloud> files){
        if(files.isEmpty()){a.toast("请先多选文件");return;}
        if(a.busy){a.toast("请等待当前任务完成");return;}
        long bytes=0;for(Main.Cloud f:files)bytes+=f.size;
        new AlertDialog.Builder(a).setTitle("批量下载到手机？").setMessage(files.size()+" 个文件 · "+DriveUi.size(bytes)+
            "\n在所选位置创建独立文件夹，逐个下载并校验。使用流量时请注意费用。")
            .setNegativeButton("取消",null).setPositiveButton("选择位置",(d,i)->{
                download=files;
                a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(3),62);
            }).show();
    }
    void receive(Uri tree){
        List<Main.Cloud> files=download;download=null;
        if(files==null||tree==null){a.toast("请重新选择需要下载的文件");return;}
        a.endPicking();a.page=2;
        a.perform("准备批量下载…",()->{
            ContentResolver resolver=a.getContentResolver();
            Uri root=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
            String name="桃夭下载-"+new java.text.SimpleDateFormat("yyyyMMdd-HHmmss",Locale.US).format(new Date());
            Uri dir=DocumentsContract.createDocument(resolver,root,DocumentsContract.Document.MIME_TYPE_DIR,name);
            if(dir==null)throw new java.io.IOException("目录不可写");
            int ok=0,failed=0;
            for(Main.Cloud f:files){
                Library.check();
                String file=f.name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]","_");
                if(file.isEmpty()||file.equals(".")||file.equals(".."))file=f.id;
                String stage=(ok+failed+1)+"/"+files.size()+" · ";
                try{
                    String mime=MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.substring(file.lastIndexOf('.')+1).toLowerCase(Locale.ROOT));
                    Uri dst=DocumentsContract.createDocument(resolver,dir,mime==null?"application/octet-stream":mime,file);
                    if(dst==null)throw new java.io.IOException();
                    try{a.link.receive(f.id,f.size,dst,s->a.message(stage+s));}
                    catch(Exception e){
                        try{DocumentsContract.renameDocument(resolver,dst,file+".incomplete");}catch(Exception ignored){}
                        throw e;
                    }
                    ok++;
                }catch(InterruptedException e){throw e;}
                catch(Exception e){failed++;if(failed>=3&&ok==0)break;}
            }
            return "下载并校验 "+ok+" 个 · 未完成 "+(files.size()-ok)+" 个 · "+name;
        },true);
    }
}

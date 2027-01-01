package cn.taodrive;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.media.FaceDetector;
import android.widget.*;
import org.json.*;
import java.util.*;
import java.io.*;

final class Extras {
    final Main a;
    final SafeBox box;
    int filter;
    String person="";
    Set<String> faces=new HashSet<>(),similar=new HashSet<>();
    Extras(Main a){this.a=a;box=new SafeBox(a);}
    void reset(){filter=0;faces.clear();similar.clear();}
    boolean result(int n,int r,Intent data){
        if(n!=71&&n!=72)return false;
        if(r==Activity.RESULT_OK&&data!=null&&data.getData()!=null)box.password(data.getData(),n==71);
        return true;
    }
    void cacheSettings(){
        final Link source=a.link;
        a.toast("正在统计本空间缩略图…");
        a.tasks.execute(()->{
            long bytes=CloudThumbs.used(a,source.pin);
            a.ui.post(()->{
                if(!a.live()||!a.visible||a.link!=source)return;
                new AlertDialog.Builder(a).setTitle("缩略图缓存 · "+Main.size(bytes))
                    .setMessage("这里仅统计当前空间的照片缩略图和视频封面。所有空间共用约 96 MiB 的缓存，超出后会逐步清理旧图。清除后离线预览可能不可用，联网浏览会按需重新加载。手机相册、NAS 文件、其他空间的缩略图和传输进度均保留。")
                    .setNegativeButton("保留",null).setPositiveButton("清除当前空间缓存",(d,i)->{
                        a.tasks.execute(()->{
                            int count=CloudThumbs.clear(a,source.pin);
                            a.ui.post(()->{if(a.live()&&a.link==source){
                                a.cache.evictAll();VideoCovers.rendered.evictAll();
                                a.toast("已清除 "+count+" 张缩略图");
                            }});
                        });
                    }).show();
            });
        });
    }
    void settings(LinearLayout p){
        a.heading(p,"设备与隐私");LinearLayout group=a.card(p);
        a.info(group,DriveUi.CLOUD,"设备与独立空间","添加和切换连接",v->Spaces.choose(a));a.separator(group);
        a.info(group,DriveUi.SYNC,"IPv6 动态域名",Spaces.db(a).getString("ddns."+a.link.pin,"直连时自动记住新地址"),v->Spaces.domain(a));a.separator(group);
        a.info(group,DriveUi.KEY,"应用锁",Privacy.enabled(a)?"已启用":"系统密码、指纹或人脸",v->Privacy.configure(a));a.separator(group);
        a.info(group,DriveUi.SHIELD,"加密保险箱","独立密码 · 副本保存在 NAS",v->{if(!a.busy)box.menu();});
        a.heading(p,"显示与播放");LinearLayout local=a.card(p);
        String[] looks={"跟随系统","浅色","深色"};
        int theme=Math.max(0,Math.min(2,Privacy.prefs(a).getInt("theme",0)));
        a.info(local,DriveUi.PALETTE,"外观",looks[theme],v->a.choices("选择外观",looks,theme,false,i->{
            if(theme!=i){Privacy.prefs(a).edit().putInt("theme",i).apply();a.recreate();}
        }));a.separator(local);
        a.info(local,DriveUi.TIME,"继续观看","从上次播放的位置继续",v->PlaybackHistory.show(a));a.separator(local);
        a.info(local,DriveUi.LIB,"缩略图缓存","查看占用或清除当前空间缓存",v->cacheSettings());
    }
    void updates(LinearLayout p){
        int version=Spaces.db(a).getInt("new."+a.link.pin,0);
        boolean fresh=version>MobileUpdate.RELEASE;
        a.info(p,DriveUi.UPDATE,"检查更新",MobileUpdate.branch(a.link)+" "+MobileUpdate.installed(a.link)+(fresh?" · 新构建 "+version:""),v->Spaces.update(a));
    }
    boolean matches(Main.Cloud f){
        if(filter==0)return true;
        String name=(filter==4||filter==5)?(f.name+" "+f.folder()).toLowerCase(Locale.ROOT):"";
        switch(filter){
        case 1:return faces.contains(f.id);
        case 2:return similar.contains(f.id);
        case 3:return a.safety.copies.getOrDefault(f.id,0)>1;
        case 4:return name.contains("screenshot")||name.contains("截图")||name.contains("截屏");
        case 5:return f.kind==Groups.PHOTO&&(name.contains("camera")||name.contains("相机")||name.contains("dcim"));
        case 6:return !f.place.isEmpty();
        case 7:return f.size>=100L*1024*1024;
        case 8:return a.safety.abnormal(f.id);
        case 10:return a.safety.abnormal(f.id)&&!a.safety.past(f.id);
        case 11:return a.safety.abnormal(f.id)&&a.safety.past(f.id);
        case 12:return a.safety.unreviewed(f.id);
        case 13:return a.safety.reviewNeeded(f.id);
        case 14:return a.safety.originals.passed(f.id);
        case 15:return a.safety.originals.failed(f.id);
        case 16:return !a.safety.originals.passed(f.id)&&!a.safety.originals.failed(f.id);
        case 9:return people().getStringSet(person,Collections.emptySet()).contains(f.id);
        }
        return true;
    }
    final String[] filters={"全部","人像","相似照片","本机重复","截图","相机照片","地点","大文件","异常文件","人物相册","本轮异常","以往异常待复查","本轮未查","仅主盘或待复查","原件核验通过","原件核验异常","原件尚未核验"};
    void smart(){
        new AlertDialog.Builder(a).setTitle("智能相册 · "+filters[filter]).setItems(new String[]{
            "全部 · 取消智能筛选","人像 · 本机检测","相似照片 · 仅供人工判断","本机重复 · 按已上传的文件记录","截图","相机照片","地点 · 按坐标分组","大文件 · 100 MiB 以上","异常文件","按年份查看","扫描人像和相似照片","人物相册 · 本机标记"},(d,i)->{
            if(i==11){
                String[] entries=people().getAll().keySet().toArray(new String[0]);
                if(entries.length==0){a.toast("先多选照片 → 整理 → 添加人物标记");return;}
                new AlertDialog.Builder(a).setTitle("按人物查看").setItems(entries,(dlg,k)->{
                    person=entries[k];filter=9;a.tools.stars=false;a.tools.query=a.album=a.geoFilter="";a.filter=-1;a.endPicking();a.render(false);
                }).show();return;
            }
            if(i==10){
                new AlertDialog.Builder(a).setTitle("分析 NAS 照片缩略图？").setMessage("手机会下载尚未缓存的缩略图，建议连接 Wi-Fi。仅在本机检测人脸和相似构图，不会标注身份或删除文件。")
                 .setNegativeButton("取消",null).setPositiveButton("开始", (dlg,n)->scan()).show();return;
            }
            filter=i==9?0:i;
            if(i==6||i==9)a.prefs.edit().putInt("cloudOrder",i==6?2:0).apply();
            if(i==9){a.tools.period=0;a.prefs.edit().putInt("period",0).apply();}
            a.album=a.geoFilter=a.tools.query="";a.filter=-1;a.tools.stars=false;
            a.endPicking();a.render(false);
            if(i==1||i==2)load();
        }).show();
    }
    void load(){
        Link nas=a.link;
        a.network.execute(()->{
            HashSet<String> human=new HashSet<>(),like=new HashSet<>();
            ArrayList<Long> hashes=new ArrayList<>();ArrayList<String> ids=new ArrayList<>();
            Map<Integer,List<Integer>> buckets=new HashMap<>();
            try(Offline db=new Offline(nas);android.database.Cursor c=db.getReadableDatabase().rawQuery("SELECT * FROM vision",null)){
                while(c.moveToNext()){
                    String id=c.getString(0);long code=c.getLong(1);int pos=ids.size();
                    if(c.getInt(2)>0)human.add(id);
                    for(int k=0;k<4;k++){
                        int part=(k<<16)|(int)((code>>>(k*16))&65535);
                        List<Integer> bin=buckets.computeIfAbsent(part,x->new ArrayList<>());
                        for(int i=bin.size()-1;i>=Math.max(0,bin.size()-128);i--){
                            int j=bin.get(i);if(Long.bitCount(code^hashes.get(j))<=6){like.add(id);like.add(ids.get(j));break;}
                        }
                        bin.add(pos);
                    }
                    hashes.add(code);ids.add(id);
                }
            }
            a.ui.post(()->{if(a.live()&&a.link==nas){faces=human;similar=like;a.render(true);if(ids.isEmpty())a.toast("请在智能相册中选择扫描");}});
        });
    }
    void scan(){
        List<Main.Cloud> all=a.cloud;Link nas=a.link;
        a.perform("读取照片索引…",()->{
            int ok=0,skipped=0;
            try(Offline db=new Offline(nas)){
                Set<String> known=new HashSet<>();
                try(android.database.Cursor c=db.getReadableDatabase().rawQuery("SELECT id FROM vision",null)){while(c.moveToNext())known.add(c.getString(0));}
                for(Main.Cloud f:all){
                    Library.check();if(f.kind!=Groups.PHOTO||known.contains(f.id))continue;
                    try{
                        Bitmap image=CloudThumbs.load(a,nas,f.id,false);if(image==null){skipped++;continue;}
                        Bitmap small=Bitmap.createScaledBitmap(image,9,8,true);
                        long code=0;
                        for(int y=0;y<8;y++)for(int x=0;x<8;x++)code=(code<<1)|(Color.green(small.getPixel(x,y))>Color.green(small.getPixel(x+1,y))?1:0);
                        int w=image.getWidth()&~1,h=image.getHeight(),found=0;
                        if(w>=40&&h>=40){
                            Bitmap rgb=Bitmap.createScaledBitmap(image,w,h,true).copy(Bitmap.Config.RGB_565,false);
                            found=new FaceDetector(w,h,4).findFaces(rgb,new FaceDetector.Face[4]);rgb.recycle();
                        }
                        db.getWritableDatabase().execSQL("INSERT OR REPLACE INTO vision VALUES(?,?,?)",new Object[]{f.id,code,found});
                        if(++ok%10==0)a.message("已分析 "+ok+" 张照片");
                    }catch(Exception e){skipped++;}
                }
            }
            a.ui.post(this::load);
            return "已分析 "+ok+" 张 · 跳过 "+skipped+" 张";
        },false);
    }
    void cached(Main.Cloud f){
        Bitmap hit=a.cache.get(a.link.pin+"-"+f.id);
        if(hit==null){a.toast("离线状态，只能查看已缓存的缩略图");return;}
        ImageView view=new ImageView(a);view.setAdjustViewBounds(true);view.setImageBitmap(hit);
        new AlertDialog.Builder(a).setTitle(f.name).setView(view).setMessage("离线缩略图 · "+f.stamp()).setPositiveButton("关闭",null).show();
    }
    SharedPreferences people(){return a.getSharedPreferences("people-"+a.link.pin,0);}
    void organize(List<Main.Cloud> files){
        if(!a.online||files.isEmpty()||a.busy){a.toast("请连接 NAS 并选中文件");return;}
        new AlertDialog.Builder(a).setTitle("整理 "+files.size()+" 个文件").setItems(new String[]{"新建目录并移入","移到已有目录","复制到目录（共用原件）","重命名一个文件","添加或移除人物标记"},(d,i)->{
            if(i==4){
                EditText who=new EditText(a);who.setSingleLine();who.setHint("输入人物称呼");
                new AlertDialog.Builder(a).setTitle("本机人物相册 · 全部已标记时移除").setView(who).setPositiveButton("确定",(z,k)->{
                    String name=who.getText().toString().trim();if(name.isEmpty())return;
                    Set<String> group=new HashSet<>(people().getStringSet(name,Collections.emptySet()));
                    boolean add=false;for(Main.Cloud f:files)if(!group.contains(f.id))add=true;
                    for(Main.Cloud f:files){if(add)group.add(f.id);else group.remove(f.id);}
                    SharedPreferences.Editor e=people().edit();if(group.isEmpty())e.remove(name);else e.putStringSet(name,group);e.apply();
                    a.endPicking();a.render(true);a.toast(add?"标记已保存":"标记已移除");
                }).setNegativeButton("取消",null).show();return;
            }
            if(i==3&&files.size()!=1){a.toast("重命名时请选择一个文件");return;}
            if(i==1){
                TreeSet<String> dirs=new TreeSet<>();
                for(Main.Cloud f:a.cloud)dirs.addAll(f.folders);
                dirs.remove(Main.UNKNOWN_DIR);
                String[] names=dirs.toArray(new String[0]);
                if(names.length==0){a.toast("请先新建目录并移入");return;}
                new AlertDialog.Builder(a).setTitle("目标目录").setItems(names,(b,k)->apply(files,"move",names[k])).show();return;
            }
            EditText name=new EditText(a);name.setSingleLine();
            if(i==3)name.setText(files.get(0).name);
            new AlertDialog.Builder(a).setTitle(i==3?"新文件名":"目标目录名").setView(name)
             .setPositiveButton("下一步",(b,n)->apply(files,i==3?"rename":i==2?"copy":"move",name.getText().toString().trim())).setNegativeButton("取消",null).show();
        }).show();
    }
    void apply(List<Main.Cloud> files,String action,String name){
        String from=a.album;
        String warning=action.equals("move")?(from.isEmpty()?"将替换所选文件的全部目录标签。":"将从当前目录移到目标目录。"):
          action.equals("copy")?"同一份原件增加一个目录标签，移入回收站会影响所有标签。":"名称会在关联的所有目录生效。";
        new AlertDialog.Builder(a).setTitle(name).setMessage(warning).setNegativeButton("取消",null).setPositiveButton("确定",(d,i)->{
            a.endPicking();
            a.perform("正在整理…",()->{
                JSONArray ids=new JSONArray();for(Main.Cloud f:files)ids.put(f.id);
                JSONObject cmd=new JSONObject().put("Action",action).put("IDs",ids).put("Name",name).put("From",from);
                a.link.request("/organize",cmd.toString().getBytes("UTF-8"),0,0);
                return "已整理 "+files.size()+" 个文件";
            },true);
        }).show();
    }
}

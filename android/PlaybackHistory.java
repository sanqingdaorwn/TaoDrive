package cn.taodrive;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import java.util.*;
import org.json.*;

/** Keep 64 positions per space. Names come from the current archive, never from a different account. */
final class PlaybackHistory {
    static final class Mark {
        final int at,total;
        final long seen;
        Mark(int at,int total,long seen){this.at=at;this.total=total;this.seen=seen;}
        String label(){return VideoCovers.time(at)+(total>0?" / "+VideoCovers.time(total):"");}
        int fraction(){return total>0?(int)Math.min(1000L,1000L*at/total):0;}
    }
    private static SharedPreferences store(Context c,Link link){
        return c.getSharedPreferences("playback-v2-"+link.pin,0);
    }
    static LinkedHashMap<String,Mark> load(Context c,Link link){
        LinkedHashMap<String,Mark> out=new LinkedHashMap<>();
        if(link==null)return out;
        SharedPreferences data=store(c,link);
        boolean legacy=!data.contains("recent");
        if(legacy)data=c.getSharedPreferences(link.member.isEmpty()?"player-resume":"player-resume-"+link.pin,0);
        try{
            JSONArray rows=new JSONArray(data.getString("recent","[]"));
            for(int i=0;i<rows.length()&&out.size()<64;i++){
                JSONObject entry=rows.optJSONObject(i);if(entry==null)continue;
                String key=entry.optString("key","");
                if(!key.startsWith(link.pin+"-"))continue;
                String id=key.substring(link.pin.length()+1);
                int ms=entry.optInt("ms"),duration=entry.optInt("duration");
                if(ms>0&&id.matches("[0-9a-f]{64}")&&!out.containsKey(id))
                    out.put(id,new Mark(ms,duration,entry.optLong("seen")));
            }
        }catch(Exception ignored){}
        return out;
    }
    static void save(Context c,Link link,String id,int at,int total,boolean completed){
        if(total<=0)return;
        try{
            LinkedHashMap<String,Mark> rows=load(c,link);
            rows.remove(id);
            JSONArray out=new JSONArray();
            if(!completed&&at>5000&&total-at>4000)out.put(row(link.pin,id,new Mark(at,total,System.currentTimeMillis())));
            for(Map.Entry<String,Mark> e:rows.entrySet()){
                if(out.length()>=64)break;
                out.put(row(link.pin,e.getKey(),e.getValue()));
            }
            store(c,link).edit().putString("recent",out.toString()).apply();
        }catch(Exception ignored){}
    }
    private static JSONObject row(String pin,String id,Mark m)throws JSONException{
        return new JSONObject().put("key",pin+"-"+id).put("ms",m.at).put("duration",m.total).put("seen",m.seen);
    }
    static void show(Main a){
        if(a.link==null)return;
        Link source=a.link;
        if(!a.online){a.refreshCloud(true);a.toast("请连上 NAS 后查看");return;}
        Map<String,Main.Cloud> index=new HashMap<>();
        List<Object> list=new ArrayList<>();
        for(Main.Cloud f:a.cloud)if(f.kind==Groups.VIDEO&&f.expiresAt==0){list.add(f);index.put(f.id,f);}
        List<Main.Cloud> choices=new ArrayList<>();
        List<String> text=new ArrayList<>();
        for(Map.Entry<String,Mark> e:load(a,source).entrySet()){
            Main.Cloud item=index.get(e.getKey());
            if(item==null)continue;
            Mark m=e.getValue();choices.add(item);
            text.add(item.name+"\n"+m.label()+(m.seen>0?"   ·   "+Main.date(m.seen):""));
        }
        if(choices.isEmpty()){a.toast("没有未看完的在库视频");return;}
        list.sort((x,y)->Main.Cloud.compare((Main.Cloud)x,(Main.Cloud)y,a.prefs.getInt("cloudOrder",0)));
        new AlertDialog.Builder(a).setTitle("继续观看 · "+choices.size()+" 个")
            .setItems(text.toArray(new String[0]),(d,i)->{
                if(a.link!=source||!a.online||!a.live())return;
                Main.Cloud f=choices.get(i);
                if(!a.liveIds.contains(f.id)){a.toast("文件已变动，请刷新");return;}
                a.extras.filter=0;a.tools.query="";a.tools.stars=false;a.cloudTab=true;a.filter=Groups.VIDEO;
                a.album=a.geoFilter="";a.go(1);
                a.reveal=f.id;a.showPlayed();
                Player.open(a,list,f,Main.PLAY);
            }).setNegativeButton("关闭",null)
            .setNeutralButton("清空进度",(d,i)->new AlertDialog.Builder(a).setTitle("清空此空间的播放进度？")
                .setMessage("只清除本机保存的播放位置，NAS 上的视频和其他空间保持不变。")
                .setNegativeButton("取消",null).setPositiveButton("清空",(z,k)->{
                    if(a.link!=source)return;
                    store(a,source).edit().putString("recent","[]").apply();
                    try{
                        SharedPreferences legacy=a.getSharedPreferences(source.member.isEmpty()?"player-resume":"player-resume-"+source.pin,0);
                        JSONArray old=new JSONArray(legacy.getString("recent","[]")),keep=new JSONArray();
                        for(int n=0;n<old.length();n++){
                            JSONObject row=old.optJSONObject(n);
                            if(row!=null&&!row.optString("key").startsWith(source.pin+"-"))keep.put(row);
                        }
                        legacy.edit().putString("recent",keep.toString()).apply();
                    }catch(Exception ignored){}
                    a.lastVideo="";a.render(true);
                }).show()).show();
    }
}

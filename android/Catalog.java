package cn.taodrive;

import android.net.Uri;
import android.provider.MediaStore;
import android.media.ExifInterface;
import android.os.Build;
import org.json.*;
import java.io.*;
import java.util.*;

final class Catalog {
    String revision="";
    static final String PERMISSION="android.permission.ACCESS_MEDIA_LOCATION";
    static final String[] KINDS={"photo","video","audio","file"};
    final boolean supported,posters;
    final int pending;
    final JSONArray items, trash;
    final boolean hasTrash;
    private final Set<String> recycled=new HashSet<>(), expired=new HashSet<>();
    boolean skip(String id,boolean scheduled){
        return recycled.contains(id)||(scheduled&&expired.contains(id));
    }
    private final Map<String,JSONObject> archived=new HashMap<>();
    private final Set<String> queued=new HashSet<>();
    private JSONArray batch=new JSONArray();
    private long savedAt=android.os.SystemClock.elapsedRealtime();

    Catalog(String data)throws Exception{
        this(new JSONTokener(data).nextValue());}
    Catalog(Object raw)throws Exception{
        supported=raw instanceof JSONObject;
        items=supported?((JSONObject)raw).getJSONArray("Items"):(JSONArray)raw;
        pending=supported?((JSONObject)raw).optInt("Pending"):0;
        JSONObject table=supported?(JSONObject)raw:new JSONObject();
        posters=table.optBoolean("VideoPosters");
        hasTrash=table.optInt("RetentionDays")==30&&table.optJSONArray("Trash")!=null;
        trash=hasTrash?table.getJSONArray("Trash"):new JSONArray();
        for(int i=0;i<trash.length();i++)recycled.add(trash.getJSONObject(i).getString("ID"));
        JSONArray excluded=table.optJSONArray("Excluded");
        if(excluded!=null)for(int i=0;i<excluded.length();i++)expired.add(excluded.getString(i));
        for(int i=0;i<items.length();i++){
            JSONObject f=items.getJSONObject(i);archived.put(f.getString("ID"),f);
        }
    }
    static boolean hasFolder(JSONObject f,String folder){
        if(f==null)return false;
        if(folder.isEmpty()||f.optBoolean("Organized"))return true;
        JSONArray dirs=f.optJSONArray("Folders");
        if(dirs!=null)for(int i=0;i<dirs.length();i++)if(folder.equals(dirs.optString(i)))return true;
        return false;
    }
    static JSONArray gps(Link link,Library.Doc d){
        if(Build.VERSION.SDK_INT<29||d.type()!=Groups.PHOTO||!Library.granted(link.ctx,PERMISSION))return null;
        try{
            Uri u=MediaStore.setRequireOriginal(d.uri);
            try(InputStream in=link.ctx.getContentResolver().openInputStream(u)){
                if(in==null)return null;
                float[] loc=new float[2];
                if(!new ExifInterface(in).getLatLong(loc))return null;
                return new JSONArray().put(Math.round(loc[0]*100d)/100d).put(Math.round(loc[1]*100d)/100d);
            }
        }catch(Exception ignored){return null;}
    }
    synchronized void remember(Link link,Library.Doc d,String id)throws Exception {
        if(!supported || !queued.add(id+"\n"+d.folder))return;
        JSONObject old=archived.get(id);
        boolean position=link.prefs.getBoolean("photoGeo",false)&&d.type()==Groups.PHOTO
                && Library.granted(link.ctx,PERMISSION)
                &&(old==null||(old.optJSONArray("Place")==null&&old.optJSONArray("GPS")==null))
                &&!link.prefs.contains("geoTried."+id);
        JSONArray gps=position?gps(link,d):null;
        if(hasFolder(old,d.folder)&&!old.optString("Media").isEmpty()
           &&(d.captured<=0||old.optLong("Captured")>0)&&gps==null){
            if(position)link.prefs.edit().putBoolean("geoTried."+id,true).apply();
            return;
        }
        int type=d.type()==Groups.FOLDER?Groups.typeOf(d.name):d.type();
        String label=d.folder.replace('\n',' ').replace('\r',' ').replace((char)0,' ');
        if(label.getBytes("UTF-8").length>2048)label=label.substring(0,Math.min(640,label.length()));
        JSONObject row=new JSONObject().put("ID",id).put("Folder",label).put("Media",KINDS[type])
            .put("Captured",d.captured).put("Modified",d.modified);
        if(gps!=null)row.put("GPS",gps);
        batch.put(row);
        if(batch.length()>=64||android.os.SystemClock.elapsedRealtime()-savedAt>=6500)flush(link);
    }
    synchronized void flush(Link link)throws Exception{
        if(batch.length()==0)return;
        byte[] raw=link.request("/sources",batch.toString().getBytes("UTF-8"),0,0);
        if(new JSONObject(new String(raw,"UTF-8")).getInt("stored")!=batch.length())
            throw new IOException("目录信息未保存，请再次同步");
        batch=new JSONArray();savedAt=android.os.SystemClock.elapsedRealtime();
    }
}

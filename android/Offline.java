package cn.taodrive;
import android.content.*;
import android.database.*;
import android.database.sqlite.*;
import org.json.*;
import java.util.*;
import java.io.*;
import java.security.MessageDigest;

/** Pages are keyed by digest; the published manifest changes in the same transaction. */
final class Offline extends SQLiteOpenHelper {
    final String device;
    Offline(Link l){super(l.ctx,"media-"+l.pin+".db",null,1);device=l.pin;}
    public void onCreate(SQLiteDatabase d){
        d.execSQL("CREATE TABLE data(k TEXT PRIMARY KEY,v BLOB)");
        d.execSQL("CREATE TABLE safety(id TEXT PRIMARY KEY,state TEXT,stamp INTEGER)");
        d.execSQL("CREATE TABLE vision(id TEXT PRIMARY KEY,fingerprint INTEGER,faces INTEGER)");
    }
    public void onUpgrade(SQLiteDatabase d,int old,int next){}
    byte[] read(String key){
        try(Cursor c=getReadableDatabase().rawQuery("SELECT v FROM data WHERE k=?",new String[]{key})){return c.moveToFirst()?c.getBlob(0):null;}
    }
    void write(String key,byte[] data){getWritableDatabase().execSQL("INSERT OR REPLACE INTO data VALUES (?,?)",new Object[]{key,data});}
    static String fingerprint(byte[] data)throws Exception{
        return Link.hex(MessageDigest.getInstance("SHA-256").digest(data));
    }
    static Catalog browse(Link link,boolean offline)throws Exception{return browse(link,offline,"");}
    // A null result online means a positively confirmed, unchanged manifest.
    // A forced refresh can omit the revision and rebuild from cached pages.
    static Catalog browse(Link l,boolean offline,String revision)throws Exception{
        if(offline)return assemble(l,true,null);
        for(int attempt=0;;attempt++){
            Library.check();
            byte[] header;
            try{header=l.manifest(attempt==0?revision:"");}
            catch(IllegalStateException old){
                String detail=String.valueOf(old.getMessage());
                if(detail.startsWith("NAS HTTP 400")||detail.startsWith("NAS HTTP 404"))
                    return new Catalog(l.get("/list?catalog=1"));
                throw old;
            }
            if(header==null||(!revision.isEmpty()&&revision.equals(fingerprint(header))))return null;
            try{return assemble(l,false,header);}
            catch(IllegalStateException changed){
                // New uploads can invalidate an outstanding part. Retry once
                // against the newest manifest, reusing already verified pages.
                if(attempt>0||!String.valueOf(changed.getMessage()).startsWith("NAS HTTP 409"))throw changed;
            }
        }
    }
    private static JSONArray pages(Offline db,Link l,JSONArray keys,Set<String> used,boolean offline)throws Exception{
        JSONArray rows=new JSONArray();
        for(int i=0;i<keys.length();i++){
            Library.check();
            String key=keys.getString(i);
            if(!key.matches("[a-f0-9]{64}"))throw new IOException("归档页标识无效");
            used.add(key);
            byte[] data=db.read(key);
            if(data!=null&&!key.equals(fingerprint(data)))data=null;
            if(data==null&&!offline){
                data=l.request("/manifest?part="+key,null,0,0);
                if(!key.equals(fingerprint(data)))throw new IOException("相册页内容不完整，请刷新");
                if(data.length<=512*1024)db.write(key,data);
            }
            if(data==null)throw new IOException("缓存页已过期");
            JSONArray page=new JSONArray(new String(data,"UTF-8"));
            for(int j=0;j<page.length();j++)rows.put(page.get(j));
        }
        return rows;
    }
    private static synchronized Catalog assemble(Link l,boolean offline,byte[] header)throws Exception{
        try(Offline db=new Offline(l)){
            if(offline)header=db.read("active");
            if(header==null)return null;
            JSONObject info=new JSONObject(new String(header,"UTF-8"));
            Set<String> used=new HashSet<>();used.add("active");
            info.put("Items",pages(db,l,info.getJSONArray("Pages"),used,offline));
            if(info.optInt("Format")==2){
                info.put("Trash",pages(db,l,info.getJSONArray("TrashPages"),used,offline));
                info.put("Excluded",pages(db,l,info.getJSONArray("ExcludedPages"),used,offline));
            }
            Catalog result=new Catalog(info);
            result.revision=fingerprint(header);
            if(!offline&&header.length<=512*1024){
                SQLiteDatabase d=db.getWritableDatabase();
                d.beginTransaction();
                try{
                    db.write("active",header);
                    ArrayList<String> stale=new ArrayList<>();
                    try(Cursor c=d.rawQuery("SELECT k FROM data",null)){
                        while(c.moveToNext())if(!used.contains(c.getString(0)))stale.add(c.getString(0));
                    }
                    for(String key:stale)d.delete("data","k=?",new String[]{key});
                    d.setTransactionSuccessful();
                }finally{d.endTransaction();}
            }
            return result;
        }
    }
    // Cached labels never authorize a phone cleanup.
    void state(String id,String state){
        getWritableDatabase().execSQL("INSERT OR REPLACE INTO safety VALUES(?,?,?)",new Object[]{id,state,System.currentTimeMillis()});
    }
    void statuses(Map<String,String> map){
        try(Cursor c=getReadableDatabase().rawQuery("SELECT id,state FROM safety WHERE stamp>?",new String[]{String.valueOf(System.currentTimeMillis()-86400000L)})){
            while(c.moveToNext())map.put(c.getString(0),c.getString(1));
        }
    }
}

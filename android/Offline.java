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
    static synchronized Catalog browse(Link l,boolean offline)throws Exception{
        try(Offline db=new Offline(l)){
            byte[] header;
            if(offline)header=db.read("active");
            else try{header=l.request("/manifest",null,0,0);}
            catch(IllegalStateException old){
                if(old.getMessage().contains("400")||old.getMessage().contains("404"))return new Catalog(l.get("/list?catalog=1"));
                throw old;
            }
            if(header==null)return null;
            JSONObject info=new JSONObject(new String(header,"UTF-8"));
            JSONArray pages=info.getJSONArray("Pages"),rows=new JSONArray();
            Set<String> used=new HashSet<>();used.add("active");
            for(int i=0;i<pages.length();i++){
                Library.check();
                String key=pages.getString(i);used.add(key);
                byte[] data=db.read(key);
                if(data==null&&!offline){
                    data=l.request("/manifest?part="+key,null,0,0);
                    if(!key.equals(Link.hex(MessageDigest.getInstance("SHA-256").digest(data))))throw new IOException("相册页内容不完整，请刷新");
                    db.write(key,data);
                }
                if(data==null)throw new IOException("缓存页已过期");
                JSONArray page=new JSONArray(new String(data,"UTF-8"));
                for(int j=0;j<page.length();j++)rows.put(page.get(j));
            }
            if(!offline){
                SQLiteDatabase d=db.getWritableDatabase();
                d.beginTransaction();
                try{
                    db.write("active",header);
                    try(Cursor c=d.rawQuery("SELECT k FROM data",null)){
                        while(c.moveToNext())if(!used.contains(c.getString(0)))d.delete("data","k=?",new String[]{c.getString(0)});
                    }
                    d.setTransactionSuccessful();
                }finally{d.endTransaction();}
            }
            info.put("Items",rows);return new Catalog(info);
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

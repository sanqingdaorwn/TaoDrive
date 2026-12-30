package cn.taodrive;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import org.json.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** The phone sends commands and caches small, authenticated report pages only. */
final class ReplicaClient {
    final ExecutorService io=Executors.newSingleThreadExecutor();
    static final long DAY=86400000L;
    static final class Page {
        JSONObject summary;
        final Map<String,String> states=new HashMap<>();
        final Map<String,Long> times=new HashMap<>();
        boolean reset,more,clear;
        String warning="";
    }
    static Page fetch(Link nas,String op,String expected)throws Exception{
        return fetch(nas,op,expected,false);
    }
    static Page fetch(Link nas,String op,String expected,boolean originals)throws Exception{
        Page result=new Page();
        String table=originals?"original_results":"safety";
        String cursor=originals?"original_cursor_v1":"replica_cursor_v3";
        try(Offline db=new Offline(nas)){
            SQLiteDatabase sql=db.getWritableDatabase();
            sql.execSQL("CREATE TABLE IF NOT EXISTS "+cursor+"(one INTEGER PRIMARY KEY,run TEXT,pos INTEGER,epoch TEXT)");
            if(originals)sql.execSQL("CREATE TABLE IF NOT EXISTS original_results(id TEXT PRIMARY KEY,state TEXT,stamp INTEGER)");
            String run="",epoch="";int pos=0;
            try(Cursor c=sql.rawQuery("SELECT run,pos,epoch FROM "+cursor+" WHERE one=1",null)){
                if(c.moveToFirst()){run=c.getString(0);pos=c.getInt(1);epoch=c.getString(2);}
            }
            if(!nas.current())throw new InterruptedException();
            if(!epoch.matches("[a-f0-9]{64}|")||!run.matches("[a-f0-9]{64}|")||pos<0){run=epoch="";pos=0;}
            String path=(originals?"/safety/originals":"/safety/job")+"?view=timeline&epoch="+epoch+"&run="+run+"&offset="+pos;
            byte[] body=op==null?null:new JSONObject().put("Op",op).put("Run",expected).toString().getBytes("UTF-8");
            JSONObject info=new JSONObject(new String(nas.request(path,body,0,0),"UTF-8"));
            if(info.has("Error")){result.warning=info.getString("Error");return result;}
            if(!nas.current())throw new InterruptedException();
            if(info.optBoolean("OriginalOnly")!=originals)throw new IOException("任务类型不匹配");
            String nextRun=info.getString("Run"),nextEpoch=info.optString("Epoch");
            int start=info.getInt("Offset"),end=info.getInt("Next");
            long server=info.getLong("Now"),now=System.currentTimeMillis();
            JSONArray rows=info.getJSONArray("Rows");
            int count=info.optInt("Count",info.getInt("Done"));
            if(!nextEpoch.matches("[a-f0-9]{64}|")||count<info.getInt("Done")||!(nextRun.isEmpty()||nextRun.matches("[a-f0-9]{64}"))||start<0||start+rows.length()!=end||end>count||rows.length()>384||end<start||(end==start&&end<count)||
                (start!=0&&(start!=pos||!run.equals(nextRun)||!epoch.equals(nextEpoch))))throw new IOException("进度页无效");
            result.reset=!run.equals(nextRun)||start<pos||!epoch.equals(nextEpoch);
            result.clear=result.reset&&(!nextEpoch.isEmpty()||nextRun.isEmpty());
            result.more=end<count;
            result.summary=info;info.remove("Rows");
            if(!result.reset&&end==pos)return result;
            sql.beginTransaction();
            try{
                // Keep the last known verdict until its replacement page arrives.
                if(result.clear)sql.delete(table,null,null);
                for(int i=0;i<rows.length();i++){
                    JSONObject row=rows.getJSONObject(i);
                    String id=row.getString("ID"),value=row.getString("State");
                    long age=server-row.getLong("At");
                    if(!id.matches("[a-f0-9]{64}")||age<0)continue;
                    if(originals&&!value.matches("(past_)?(single|original_error|absent)"))throw new IOException("原件状态无效");
                    sql.execSQL("INSERT OR REPLACE INTO "+table+" VALUES(?,?,?)",new Object[]{id,value,now-age});
                    result.states.put(id,value);result.times.put(id,now-age);
                }
                sql.execSQL("INSERT OR REPLACE INTO "+cursor+" VALUES(1,?,?,?)",new Object[]{nextRun,end,nextEpoch});
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}
        }
        return result;
    }
    static void readCache(Offline db,Map<String,String> map,Map<String,Long> stamps){
        readCache(db,map,stamps,false);
    }
    static void readCache(Offline db,Map<String,String> map,Map<String,Long> stamps,boolean originals){
        long now=System.currentTimeMillis();
        String table=originals?"original_results":"safety";
        if(originals)db.getWritableDatabase().execSQL("CREATE TABLE IF NOT EXISTS original_results(id TEXT PRIMARY KEY,state TEXT,stamp INTEGER)");
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT id,state,stamp FROM "+table+" WHERE stamp>=? AND stamp<=?",
                new String[]{"0",Long.toString(now)})){
            while(c.moveToNext()){map.put(c.getString(0),c.getString(1));stamps.put(c.getString(0),c.getLong(2));}
        }
    }
    static String describe(JSONObject s){
        String status=s.optString("Status");
        if(status.equals("idle"))return s.optString("Note").isEmpty()?"由 NAS 后台检查，手机可随时离开":s.optString("Note");
        String text=status.equals("running")?"NAS 正在检查":status.equals("done")?"NAS 已检查":status.equals("paused")?"已暂停":
            status.equals("cancelled")?"已取消":"检查中断";
        if(s.optBoolean("Protected"))text=s.optJSONObject("DiskHealth")!=null&&s.optJSONObject("DiskHealth").optBoolean("Hold")?"磁盘保护中，已保存进度":"已保存进度，等待续查";
        text+="  "+s.optInt("Done")+" / "+s.optInt("Total")+"  ·  双份已验 "+s.optInt("Safe");
        int left=s.optInt("Total")-s.optInt("Done");
        if(left>0)text+="  ·  本轮未查 "+left;
        if(s.optInt("Single")>0)text+="  ·  仅主盘 "+s.optInt("Single");
        if(s.optInt("Unavailable")>0)text+="  ·  未核实 "+s.optInt("Unavailable");
        if(s.optInt("Failed")>0)text+="  ·  异常 "+s.optInt("Failed");
        if(s.optInt("OriginalErrors")>0||s.optInt("BackupErrors")>0)text+="（原件 "+s.optInt("OriginalErrors")+"，备份 "+s.optInt("BackupErrors")+"）";
        if(s.optInt("Skipped")>0)text+="  ·  跳过 "+s.optInt("Skipped");
        if(s.optInt("Reused")>0)text+="  ·  复用 "+s.optInt("Reused");
        if(s.optInt("Repaired")>0)text+="  ·  已修复 "+s.optInt("Repaired");
        if(!s.optString("Repairing").isEmpty())text+="  ·  正在修复";
        if(s.optLong("Finished")>0)text+="\n上轮结束  "+new java.text.SimpleDateFormat("MM-dd HH:mm",Locale.CHINA).format(new Date(s.optLong("Finished")));
        if(!s.optString("Note").isEmpty())text+="\n"+s.optString("Note");
        return text;
    }
}

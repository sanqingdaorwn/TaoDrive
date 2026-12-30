package cn.taodrive;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;

/** Stores only revision identifiers for files acknowledged by a paired NAS. */
final class ArchiveIndex extends SQLiteOpenHelper {
    final String device;
    private volatile java.util.Map<String,String> snapshot;
    // One read per scan instead of one SQL transaction per picture. Only
    // stable revisions present in this scan become deduplication candidates.
    void prepare(java.util.List<Library.Doc> files)throws InterruptedException{
        snapshot=null;
        if(files.size()<48)return;
        java.util.Map<String,Library.Doc> docs=new java.util.HashMap<>();
        for(Library.Doc f:files){
            Library.check();
            if(f.generation>0&&f.group!=Groups.CUSTOM)docs.put(f.uri.toString(),f);
        }
        java.util.Map<String,String> known=new java.util.HashMap<>();
        try(Cursor c=getReadableDatabase().rawQuery("SELECT uri,rev,id FROM seen WHERE device=?",new String[]{device})){
            while(c.moveToNext()){
                Library.check();
                String uri=c.getString(0);
                Library.Doc doc=docs.get(uri);
                if(doc==null||!doc.revision().equals(c.getString(1)))continue;
                String id=c.getString(2);
                if(id!=null&&id.length()==64)known.put(Transfers.itemKey(doc),id);
            }
        }
        snapshot=java.util.Collections.unmodifiableMap(known);
    }
    ArchiveIndex(Context ctx,String pin){super(ctx,"archive-index.db",null,1);device=pin;}
    public void onCreate(SQLiteDatabase db){
        db.execSQL("CREATE TABLE seen(device TEXT,uri TEXT,rev TEXT,id TEXT,PRIMARY KEY(device,uri))");
    }
    public void onUpgrade(SQLiteDatabase db,int oldVersion,int version){}
    void remember(Library.Doc f,String hash){
        if(f.revision().isEmpty())return;
        getWritableDatabase().execSQL("INSERT OR REPLACE INTO seen VALUES (?,?,?,?)",
            new Object[]{device,f.uri.toString(),f.revision(),hash});
    }
    String known(Library.Doc f){
        if(f.revision().isEmpty())return null;
        java.util.Map<String,String> known=snapshot;
        if(known!=null)return known.get(Transfers.itemKey(f));
        try(Cursor c=getReadableDatabase().rawQuery("SELECT id FROM seen WHERE device=? AND uri=? AND rev=?",
            new String[]{device,f.uri.toString(),f.revision()})){
            return c.moveToFirst()?c.getString(0):null;
        }
    }
}

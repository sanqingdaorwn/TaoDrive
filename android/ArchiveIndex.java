package cn.taodrive;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;

/** Stores only revision identifiers for files acknowledged by a paired NAS. */
final class ArchiveIndex extends SQLiteOpenHelper {
    final String device;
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
        try(Cursor c=getReadableDatabase().rawQuery("SELECT id FROM seen WHERE device=? AND uri=? AND rev=?",
            new String[]{device,f.uri.toString(),f.revision()})){
            return c.moveToFirst()?c.getString(0):null;
        }
    }
}

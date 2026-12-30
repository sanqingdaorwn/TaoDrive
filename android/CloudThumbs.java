package cn.taodrive;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.*;
import java.util.Arrays;

/** App-private thumbnails scoped to one paired NAS. Originals never enter this cache. */
final class CloudThumbs {
    private static final long BUDGET=96L*1024*1024;
    private static final int MAX_BYTES=1024*1024;
    private static final Object disk=new Object();
    private static int writes;
    static Bitmap load(Context context, Link source, String id, boolean bin)throws Exception{
        if(!id.matches("[0-9a-f]{64}")||!source.pin.matches("[0-9a-f]{64}"))return null;
        File dir=new File(context.getCacheDir(),"cloud-thumbnails-v1");
        File entry=new File(dir,source.pin+"-"+id+".jpg");
        synchronized(disk){
            if(entry.isFile()&&entry.length()<=MAX_BYTES){
                Bitmap hit=BitmapFactory.decodeFile(entry.getPath());
                if(hit!=null){
                    entry.setLastModified(System.currentTimeMillis());
                    return hit;
                }
                entry.delete();
            }
        }
        Library.check();
        byte[] data=source.request("/thumb?id="+id+(bin?"&bin=1":""),null,0,0);
        if(data.length>MAX_BYTES)return null;
        BitmapFactory.Options bounds=new BitmapFactory.Options();
        bounds.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(data,0,data.length,bounds);
        if(bounds.outHeight<=0||bounds.outWidth<=0||bounds.outHeight>448||bounds.outWidth>448)return null;
        Bitmap result=BitmapFactory.decodeByteArray(data,0,data.length);
        if(result==null)return null;
        synchronized(disk){
            try {
                if(dir.isDirectory()||dir.mkdirs()){
                    try(FileOutputStream out=new FileOutputStream(entry)){out.write(data);}
                    if(writes++%24==0)trim(dir);
                }
            }catch(IOException ignored){entry.delete();}
        }
        return result;
    }
    private static void trim(File dir){
        File[] entries=dir.listFiles();
        if(entries==null)return;
        long size=0;for(File f:entries)size+=f.length();
        if(size<=BUDGET)return;
        Arrays.sort(entries,(a,b)->Long.compare(a.lastModified(),b.lastModified()));
        for(File f:entries){
            if(size<=BUDGET*9/10)break;
            long n=f.length();if(f.delete())size-=n;
        }
    }
}

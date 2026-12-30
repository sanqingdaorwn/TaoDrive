package cn.taodrive;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** A shared 96 MiB soft budget. Decode and network work never wait on a directory scan. */
final class CloudThumbs {
    private static final long BUDGET=96L<<20;
    private static final int MAX_BYTES=1<<20;
    private static final Object publish=new Object();
    private static final AtomicInteger writes=new AtomicInteger();
    private static final AtomicBoolean trimming=new AtomicBoolean();
    private static final ExecutorService cleanup=Executors.newSingleThreadExecutor(r->{
        Thread t=new Thread(r,"TaoDrive-thumb-trim");t.setDaemon(true);return t;
    });
    private static File directory(Context c){return new File(c.getCacheDir(),"cloud-thumbnails-v1");}
    private static boolean valid(String key){return key.matches("[a-f0-9]{64}-[a-f0-9]{64}");}
    static Bitmap decode(byte[] data,int maxEdge){
        if(data==null||data.length>MAX_BYTES||data.length==0)return null;
        BitmapFactory.Options bounds=new BitmapFactory.Options();
        bounds.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(data,0,data.length,bounds);
        if(bounds.outHeight<=0||bounds.outWidth<=0||bounds.outHeight>maxEdge||bounds.outWidth>maxEdge)return null;
        return BitmapFactory.decodeByteArray(data,0,data.length);
    }
    static Bitmap load(Context c,Link source,String id,boolean bin)throws Exception{
        String key=source.pin+"-"+id;
        if(!valid(key))return null;
        Library.check();
        Bitmap hit=read(c,key,false);
        if(hit!=null)return hit;
        Library.check();
        byte[] data=source.request("/thumb?id="+id+(bin?"&bin=1":""),null,0,0);
        Library.check();
        Bitmap bm=decode(data,448);
        if(bm!=null)store(c,key,false,data,0);
        return bm;
    }
    static Bitmap readPhoto(Context c,String key){return valid(key)?read(c,key,false):null;}
    static Bitmap readVideo(Context c,String key){return valid(key)?read(c,key,true):null;}
    private static Bitmap read(Context c,String key,boolean video){
        File file=new File(directory(c),key+(video?".v1":".jpg"));
        long size=file.length()-(video?8:0);
        if(size<1||size>MAX_BYTES)return null;
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(file)))){
            long duration=video?in.readLong():0;
            byte[] data=new byte[(int)size];in.readFully(data);
            Bitmap bm=decode(data,448);
            if(bm!=null){
                long now=System.currentTimeMillis();
                if(now-file.lastModified()>3600000L)file.setLastModified(now);
                if(video)VideoCovers.remember(key,duration);
            }
            return bm;
        }catch(IOException ignored){return null;}
    }
    static void storeVideo(Context c,String key,Bitmap image,long ms){
        if(!valid(key)||image==null||image.isRecycled())return;
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        if(image.compress(Bitmap.CompressFormat.JPEG,82,out)&&out.size()<=MAX_BYTES)
            store(c,key,true,out.toByteArray(),ms);
    }
    static void storePoster(Context c,String key,byte[] data,long ms){
        if(valid(key)&&data.length<=MAX_BYTES)store(c,key,true,data,ms);
    }
    private static void store(Context c,String key,boolean video,byte[] data,long ms){
        File dir=directory(c),tmp=null;
        if(!(dir.isDirectory()||dir.mkdirs()||dir.isDirectory()))return;
        try{
            tmp=File.createTempFile("staging-",".tmp",dir);
            try(DataOutputStream out=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp)))){
                if(video)out.writeLong(ms);
                out.write(data);
            }
            if(Thread.currentThread().isInterrupted())return;
            synchronized(publish){
                if(!tmp.renameTo(new File(dir,key+(video?".v1":".jpg"))))return;
                tmp=null;
            }
            if(writes.getAndIncrement()%64==0&&trimming.compareAndSet(false,true)){
                cleanup.execute(()->{try{trim(dir);}finally{trimming.set(false);}});
            }
        }catch(IOException ignored){}finally{if(tmp!=null)tmp.delete();}
    }
    static final class Entry {
        final File f;
        final long at,bytes;
        Entry(File x){f=x;at=x.lastModified();bytes=x.length();}
    }
    static boolean owned(File f,String prefix){
        String name=f.getName();
        return name.startsWith(prefix)&&(name.endsWith(".jpg")||name.endsWith(".v1"));
    }
    static long used(Context c,String pin){
        File[] files=directory(c).listFiles();long bytes=0;
        if(files!=null)for(File f:files)if(owned(f,pin+"-"))bytes+=f.length();
        return bytes;
    }
    static int clear(Context c,String pin){
        if(!pin.matches("[a-f0-9]{64}"))return 0;
        File[] files=directory(c).listFiles();int count=0;
        if(files!=null)for(File f:files)if(owned(f,pin+"-")){
            synchronized(publish){if(f.delete())count++;}
        }
        return count;
    }
    private static void trim(File dir){
        File[] entries=dir.listFiles();if(entries==null)return;
        List<Entry> ranked=new ArrayList<>(entries.length);long total=0;
        for(File f:entries){
            if(!owned(f,"")){
                if(f.getName().startsWith("staging-")&&f.getName().endsWith(".tmp")&&
                   System.currentTimeMillis()-f.lastModified()>86400000L)f.delete();
                continue;
            }
            Entry item=new Entry(f);ranked.add(item);total+=item.bytes;
        }
        if(total<=BUDGET)return;
        ranked.sort((a,b)->Long.compare(a.at,b.at));
        for(Entry item:ranked){
            if(total<=BUDGET*9/10)break;
            synchronized(publish){
                if(item.at==item.f.lastModified()&&item.bytes==item.f.length()&&item.f.delete())total-=item.bytes;
            }
        }
    }
}

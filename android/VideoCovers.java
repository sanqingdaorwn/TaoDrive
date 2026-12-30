package cn.taodrive;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.os.Build;
import android.os.SystemClock;
import android.util.LruCache;
import java.io.*;
import java.util.Locale;

final class VideoCovers {
    private static final LruCache<String,Long> lengths=new LruCache<>(4096);
    private static final LruCache<String,Long> failed=new LruCache<>(512);
    private static final int EDGE=352;
    static void retry(){failed.evictAll();}
    static String time(long ms){
        long sec=Math.max(0,ms/1000);
        return sec>=3600?String.format(Locale.US,"%d:%02d:%02d",sec/3600,sec/60%60,sec%60):
            String.format(Locale.US,"%02d:%02d",sec/60,sec%60);
    }
    static String duration(String key){
        Long ms=lengths.get(key);return ms!=null&&ms>0?time(ms):"";
    }
    static void remember(String key,long ms){if(ms>0)lengths.put(key,ms);}
    // Supply the visible cell immediately if a decoder only works during actual playback.
    static final LruCache<String,Bitmap> rendered=new LruCache<>(4);
    static void cachePoster(Context c,String key,Bitmap image){
        Long ms=lengths.get(key);
        rendered.put(key,image);
        CloudThumbs.storeVideo(c,key,image,ms==null?0:ms);
    }
    static void fromPlayback(Context context,String key,Bitmap frame,long ms){
        rendered.put(key,frame);failed.remove(key);remember(key,ms);
        CloudThumbs.storeVideo(context,key,frame,ms);
    }
    static Bitmap load(Context context,Link link,Main.Cloud f)throws Exception{
        String key=link.pin+"-"+f.id;
        Bitmap hit=rendered.get(key);
        if(hit==null)hit=CloudThumbs.readVideo(context,key);
        if(hit!=null)return hit;
        if(link.offline)return null;
        Long last=failed.get(key);
        if(last!=null&&SystemClock.elapsedRealtime()-last<90000)return null;
        Library.check();
        if(link.posters){
            try{
                byte[] data=link.request("/thumb?id="+f.id+"&poster=1",null,0,0);
                Library.check();
                Bitmap frame=CloudThumbs.decode(data,448);
                if(frame!=null){
                    Long duration=lengths.get(key);
                    CloudThumbs.storePoster(context,key,data,duration==null?0:duration);
                    return frame;
                }
            }catch(InterruptedException cancel){throw cancel;}catch(Exception ignored){}
            Library.check();
        }
        try(RemoteMedia source=new RemoteMedia(link,f.id,f.size,true)){
            MediaMetadataRetriever decoder=new MediaMetadataRetriever();
            try{
                decoder.setDataSource(source);
                Library.check();
                long ms=number(decoder,MediaMetadataRetriever.METADATA_KEY_DURATION);
                remember(key,ms);
                long w=number(decoder,MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
                long h=number(decoder,MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                if(w<=0||h<=0){w=16;h=9;}
                float factor=EDGE/(float)Math.max(w,h);
                int width=Math.max(1,Math.round(w*factor)),height=Math.max(1,Math.round(h*factor));
                // Prefer a nearby keyframe. The reader caps total bytes even on long clips.
                long at=ms>0?Math.min(1500,ms/5)*1000:0;
                Bitmap frame=frame(decoder,at,width,height);
                if(frame==null&&at!=0)frame=frame(decoder,0,width,height);
                if(frame==null)throw new IOException("没有可用封面");
                Library.check();
                int edge=Math.max(frame.getWidth(),frame.getHeight());
                if(edge>EDGE){
                    float ratio=EDGE/(float)edge;
                    Bitmap small=Bitmap.createScaledBitmap(frame,Math.max(1,Math.round(frame.getWidth()*ratio)),
                        Math.max(1,Math.round(frame.getHeight()*ratio)),true);
                    if(small!=frame)frame.recycle();
                    frame=small;
                }
                CloudThumbs.storeVideo(context,key,frame,ms);
                failed.remove(key);
                return frame;
            }finally{try{decoder.release();}catch(Exception ignored){}}
        }catch(InterruptedException stopped){throw stopped;}
        catch(Exception|OutOfMemoryError err){
            if(!Thread.currentThread().isInterrupted())failed.put(key,SystemClock.elapsedRealtime());
            return null;
        }
    }
    private static long number(MediaMetadataRetriever d,int k){
        try{return Long.parseLong(d.extractMetadata(k));}catch(Exception ignored){return 0;}
    }
    private static Bitmap frame(MediaMetadataRetriever d,long at,int w,int h){
        if(Build.VERSION.SDK_INT>=27)return d.getScaledFrameAtTime(at,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,w,h);
        return d.getFrameAtTime(at,MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
    }
}

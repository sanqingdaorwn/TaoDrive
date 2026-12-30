package cn.taodrive;

import android.media.MediaDataSource;
import java.io.*;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.*;
import javax.net.ssl.HttpsURLConnection;

/** Seekable subranges of one authenticated object, shared by the player and frame reader. */
final class RemoteMedia extends MediaDataSource implements Link.ContentRead {
    private final Link link;
    private String path;
    private final long length;
    final boolean preview;
    private final int chunk;
    private final Thread owner;
    private int budget=3<<20;
    private volatile boolean cancelled;
    private volatile HttpsURLConnection active;
    private final ExecutorService ahead=Executors.newSingleThreadExecutor(r->{
        Thread t=new Thread(r,"TaoDrive-read-ahead");t.setDaemon(true);return t;
    });
    private volatile Pending pending;
    private static final class Pending {
        final long base;
        final MediaRead reader;
        volatile Future<byte[]> work;
        Pending(long off,long size){base=off;reader=new MediaRead(size,5500,true);}
        void stop(){reader.cancel();Future<byte[]> f=work;if(f!=null)f.cancel(true);}
    }
    private final LinkedHashMap<Long,byte[]> blocks=new LinkedHashMap<Long,byte[]>(8,.75f,true){
        protected boolean removeEldestEntry(Map.Entry<Long,byte[]> e){return size()>(preview?6:3);}
    };
    RemoteMedia(Link link,String id,long size,boolean preview)throws IOException{
        if(size<=0||!id.matches("[a-f0-9]{64}"))throw new IOException("文件信息不完整");
        this.link=link;this.preview=preview;length=size;path="/file?id="+id;
        chunk=preview?128<<10:1024<<10;
        owner=Thread.currentThread();
    }
    RemoteMedia variant(String id,int height){
        if(height!=0)path="/stream?id="+id+"&h="+height;
        return this;
    }
    public void checkOpen()throws InterruptedIOException{
        if(cancelled||(preview&&owner.isInterrupted()))throw new InterruptedIOException();
    }
    public void bind(HttpsURLConnection u)throws IOException{
        active=u;checkOpen();
        u.setReadTimeout(preview?6500:20000);
    }
    public void unbind(){active=null;}
    public long getSize(){return length;}
    private void prime(long off){
        if(preview||off>=length||cancelled||pending!=null||blocks.containsKey(off)||!link.localPlayback())return;
        Pending item=new Pending(off,length);
        pending=item;
        if(cancelled){item.stop();return;}
        int amount=(int)Math.min(length-off,chunk);
        try{
            item.work=ahead.submit(()->{
                item.reader.checkOpen();
                return link.request(path,null,off,amount,item.reader);
            });
        }catch(RejectedExecutionException ignored){pending=null;}
    }
    private byte[] take(long off)throws IOException{
        Pending p=pending;
        if(p==null)return null;
        try{
            if(p.base!=off||p.work==null){p.stop();return null;}
            try{return p.work.get(1400,TimeUnit.MILLISECONDS);}
            catch(InterruptedException e){Thread.currentThread().interrupt();p.stop();throw new InterruptedIOException();}
            catch(TimeoutException|ExecutionException|CancellationException e){p.stop();checkOpen();return null;}
        }finally{if(pending==p)pending=null;}
    }
    public synchronized int readAt(long pos,byte[] dst,int offset,int count)throws IOException{
        checkOpen();
        if(count==0)return 0;
        if(pos<0||pos>=length)return -1;
        long base=pos-pos%chunk;
        byte[] block=blocks.get(base);
        if(block==null){
            int want=(int)Math.min(length-base,chunk);
            if(preview&&(budget-=want)<0)throw new IOException("视频封面读取已达上限");
            try{
                block=take(base);
                if(block==null)block=link.request(path,null,base,want,this);
            }catch(Exception e){throw new IOException(e);}
            checkOpen();
            if(block.length!=want)throw new EOFException();
            blocks.put(base,block);
        }
        int start=(int)(pos-base),n=Math.min(count,block.length-start);
        System.arraycopy(block,start,dst,offset,n);
        // One extra block only for sequential playback on the paired unmetered LAN.
        if(!preview&&start<chunk/2&&start+n>=chunk/2)prime(base+chunk);
        return n;
    }
    void cancel(){
        if(cancelled)return;
        cancelled=true;
        Pending item=pending;if(item!=null)item.stop();
        ahead.shutdownNow();
        HttpsURLConnection u=active;if(u!=null)MediaRead.detach(u);
    }
    public void close(){cancel();}
}

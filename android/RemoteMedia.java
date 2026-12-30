package cn.taodrive;

import android.media.MediaDataSource;
import java.io.*;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.net.ssl.HttpsURLConnection;

/** Seekable subranges of one authenticated object, shared by the player and frame reader. */
final class RemoteMedia extends MediaDataSource {
    private final Link link;
    private String path;
    private final long length;
    final boolean preview;
    private final int chunk;
    private final Thread owner;
    private int budget=3<<20;
    private volatile boolean cancelled;
    private volatile HttpsURLConnection active;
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
    void checkOpen()throws InterruptedIOException{
        if(cancelled||(preview&&owner.isInterrupted()))throw new InterruptedIOException();
    }
    void bind(HttpsURLConnection u)throws IOException{
        active=u;checkOpen();
        u.setReadTimeout(preview?6500:20000);
    }
    void unbind(){active=null;}
    public long getSize(){return length;}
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
                block=link.request(path,null,base,want,this);
            }catch(Exception e){throw new IOException(e);}
            checkOpen();
            if(block.length!=want)throw new EOFException();
            blocks.put(base,block);
        }
        int start=(int)(pos-base),n=Math.min(count,block.length-start);
        System.arraycopy(block,start,dst,offset,n);
        return n;
    }
    void cancel(){cancelled=true;}
    public void close(){
        cancelled=true;
        HttpsURLConnection u=active;
        if(u!=null)u.disconnect();
    }
}

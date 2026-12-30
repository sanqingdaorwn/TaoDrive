package cn.taodrive;

import java.io.*;
import java.util.concurrent.*;
import javax.net.ssl.HttpsURLConnection;

/** Per-request cancellation. Disconnect may block on TLS and must not run in a gesture handler. */
final class MediaRead implements Link.ContentRead {
    final long length;
    final int timeout;
    final boolean wifiOnly;
    volatile boolean stopped;
    volatile HttpsURLConnection connection;
    private static final ExecutorService stops=Executors.newFixedThreadPool(2,r->{
        Thread t=new Thread(r,"TaoDrive-stream-close");t.setDaemon(true);return t;
    });
    MediaRead(long n,int ms,boolean only){length=n;timeout=ms;wifiOnly=only;}
    public void checkOpen()throws IOException{
        if(stopped||Thread.currentThread().isInterrupted())throw new InterruptedIOException();
    }
    public void bind(HttpsURLConnection conn)throws IOException{
        connection=conn;checkOpen();conn.setReadTimeout(timeout);
    }
    public void unbind(){connection=null;}
    public long getSize(){return length;}
    static void detach(HttpsURLConnection u){
        stops.execute(()->{try{u.disconnect();}catch(RuntimeException ignored){}});
    }
    void cancel(){
        stopped=true;
        HttpsURLConnection u=connection;
        if(u!=null)detach(u);
    }
}

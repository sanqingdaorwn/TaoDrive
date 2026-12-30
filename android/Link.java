package cn.taodrive;
import java.io.*;
import java.net.*;
import javax.net.ssl.*;
import java.security.*;
import java.security.cert.X509Certificate;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import android.content.*;
import android.net.Uri;
import android.provider.DocumentsContract;
import cn.taodrive.Library.Doc;
import org.json.*;

class Link {
 final Context ctx;
 final SharedPreferences prefs;
 final JSONObject cfg;
 final SSLSocketFactory factory;
 // The original vault keeps its cache key. Other libraries on the same
 // certificate must not share an offline album, task state or safety results.
 final String pin,certificate,member;
 static String scope(JSONObject config)throws Exception{
    String cert=config.getString("pin");
    if(!cert.matches("[a-f0-9]{64}"))throw new IOException("配对证书无效");
    String key=config.optString("key",config.optString("pair",""));
    if(key.matches("[a-f0-9]{64}"))return cert;
    if(!key.matches("[a-f0-9]{32}[.][a-f0-9]{64}"))throw new IOException("请使用管理中心生成的新配对码");
    return hex(MessageDigest.getInstance("SHA-256").digest((cert+"."+key.substring(0,32)).getBytes("UTF-8")));
 }
 boolean current()throws Exception{
    JSONObject active=new JSONObject(prefs.getString("config","{}"));
    return cfg.getString("key").equals(active.optString("key"))&&pin.equals(scope(active));
 }
 volatile String host;
 volatile boolean posters,offline;
 Link(Context c,String config)throws Exception{
 ctx=c.getApplicationContext();prefs=ctx.getSharedPreferences("vault",0);
 cfg=new JSONObject(config==null?prefs.getString("config","{}"):config);
 certificate=cfg.getString("pin");pin=scope(cfg);
 member=pin.equals(certificate)?"":cfg.optString("key",cfg.optString("pair","")).substring(0,32);
 SSLContext ssl=SSLContext.getInstance("TLS");
 ssl.init(null,new TrustManager[]{new X509TrustManager(){
 public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
 public void checkClientTrusted(X509Certificate[] a,String t)throws java.security.cert.CertificateException{throw new java.security.cert.CertificateException();}
 public void checkServerTrusted(X509Certificate[] a,String t)throws java.security.cert.CertificateException{try{a[0].checkValidity();if(!certificate.equals(hex(MessageDigest.getInstance("SHA-256").digest(a[0].getEncoded()))))throw new SecurityException();}catch(Exception e){throw new java.security.cert.CertificateException(e);}}
 }},null);factory=ssl.getSocketFactory();host=cfg.optString("last","");
 }
 private static final String DIGITS="0123456789abcdef";
 static String hex(byte[] b){
    char[] out=new char[2*b.length];int i=0;
    for(byte value:b){int v=value&255;out[i++]=DIGITS.charAt(v>>>4);out[i++]=DIGITS.charAt(v&15);}
    return new String(out);
 }
 static byte[] read(InputStream in)throws IOException{try(InputStream i=in;ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] b=new byte[65536];int n;while((n=i.read(b))!=-1)out.write(b,0,n);return out.toByteArray();}}
 final HostnameVerifier verifier=this::sameCertificate;
 private boolean sameCertificate(String name,SSLSession session){
    try {return certificate.equals(hex(MessageDigest.getInstance("SHA-256").digest(session.getPeerCertificates()[0].getEncoded())));}
    catch(Exception e){return false;}
 }
 private android.net.Network network;
 private String lan="";
 private volatile long retryLan;
 static boolean sharesSubnet(byte[] a,byte[] b,int bits){
    if(a.length!=4||b.length!=4||bits<=0||bits>32)return false;
    for(int i=0;bits>0;i++,bits-=8){
        int mask=255<<(8-Math.min(8,bits));
        if(((a[i]^b[i])&255&mask)!=0)return false;
    }
    return true;
 }
 // Prioritise only paired addresses on the active connection's own LAN.
 synchronized String localFirst(){
    try{
        android.net.ConnectivityManager cm=ctx.getSystemService(android.net.ConnectivityManager.class);
        android.net.Network now=cm.getActiveNetwork();
        if(Objects.equals(now,network))return android.os.SystemClock.elapsedRealtime()<retryLan?"":lan;
        network=now;lan="";retryLan=0;
        if(now==null)return "";
        android.net.NetworkCapabilities caps=cm.getNetworkCapabilities(now);
        if(caps==null||!(caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
             ||caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)))return "";
        android.net.LinkProperties lp=cm.getLinkProperties(now);
        if(lp==null)return "";
        JSONArray addresses=cfg.getJSONArray("hosts");
        for(int i=0;i<addresses.length();i++){
            String addr=addresses.getString(i);
            if(!addr.matches("[0-9.]+:(24483|245[0-9]{2})"))continue;
            InetAddress ip=InetAddress.getByName(addr.substring(0,addr.indexOf(':')));
            if(!ip.isSiteLocalAddress())continue;
            for(android.net.LinkAddress x:lp.getLinkAddresses())
                if(sharesSubnet(ip.getAddress(),x.getAddress().getAddress(),x.getPrefixLength()))return lan=addr;
        }
    }catch(Exception ignored){}
    return "";
 }
 boolean localPlayback(){
    try{
        return !host.isEmpty()&&host.equals(localFirst())&&!Transfers.running&&
            !ctx.getSystemService(android.net.ConnectivityManager.class).isActiveNetworkMetered();
    }catch(Exception ignored){return false;}
 }
 String route(){return host.isEmpty()?"正在选择线路":host.startsWith("[")?"IPv6 直连":"局域网 IPv4";}
 HttpsURLConnection connect(String h,String path)throws Exception{
    if(!h.matches("(\\[[a-fA-F0-9:]+\\]|[0-9.]+):(24483|245[0-9]{2})"))throw new IOException("地址无效");
    InetAddress ip=InetAddress.getByName(h.substring(0,h.lastIndexOf(':')));
    if(!(ip instanceof Inet4Address?ip.isSiteLocalAddress():(ip.getAddress()[0]&0xe0)==0x20))throw new IOException("地址不可用");
    HttpsURLConnection u=(HttpsURLConnection)new URL("https://"+h+path).openConnection(Proxy.NO_PROXY);
    u.setSSLSocketFactory(factory);u.setHostnameVerifier(verifier);
    u.setInstanceFollowRedirects(false);u.setConnectTimeout(2500);u.setReadTimeout(path.startsWith("/thumb?")?15000:path.startsWith("/safety/job")?12000:path.startsWith("/safety")?600000:180000);
    if(!member.isEmpty()&&path.startsWith("/pair"))u.setRequestProperty("X-Tao-Account",member);
    u.setRequestProperty("Authorization","Bearer "+cfg.getString(path.startsWith("/pair")?"pair":"key"));
    u.setRequestProperty("Accept-Encoding","identity");return u;
 }
 static void expect(HttpsURLConnection u,int wanted)throws IOException{
    int status=u.getResponseCode();
    if(status!=wanted)throw new IllegalStateException("NAS HTTP "+status+(status==401||status==403?" · 请重新配对":status==409?" · 请重新同步以续传":""));
 }
 LinkedHashSet<String> routes()throws Exception{
    JSONArray a=cfg.getJSONArray("hosts");LinkedHashSet<String> all=new LinkedHashSet<>();
    String preferred=localFirst();
    if(!preferred.isEmpty())all.add(preferred);
    if(!host.isEmpty())all.add(host);
    String domain=Spaces.db(ctx).getString("ddns."+pin,"");
    if(!domain.isEmpty()&&(host.isEmpty()||!host.equals(preferred))){
        try{
            String endpoint=a.getString(0);
            String port=endpoint.substring(endpoint.lastIndexOf(':'));
            for(InetAddress ip:InetAddress.getAllByName(domain))if(ip instanceof Inet6Address&&(ip.getAddress()[0]&0xe0)==0x20)
                all.add("["+ip.getHostAddress()+"]"+port);
        }catch(Exception ignored){}
    }
    for(int i=0;i<a.length();i++)all.add(a.getString(i));
    return all;
 }
 byte[] request(String path,byte[] body,long start,int count)throws Exception{
    return request(path,body,start,count,null);
 }
 interface ContentRead {
    void checkOpen()throws IOException;
    void bind(HttpsURLConnection u)throws IOException;
    void unbind();
    long getSize();
 }
 byte[] manifest(String revision)throws Exception{
    return request("/manifest?format=2",null,0,0,null,revision);
 }
 byte[] request(String path,byte[] body,long start,int count,ContentRead source)throws Exception{
    return request(path,body,start,count,source,"");
 }
 private byte[] request(String path,byte[] body,long start,int count,ContentRead source,String revision)throws Exception{
    if(offline&&path.startsWith("/thumb?"))throw new IOException("离线缓存");
    String preferred=localFirst();
    LinkedHashSet<String> all=routes();
    Exception last=null;
    for(String h:all){
        HttpsURLConnection u=null;
        boolean complete=false;
        try{
            Library.check();
            if(source!=null)source.checkOpen();
            if(source instanceof MediaRead&&((MediaRead)source).wifiOnly&&
               (!h.equals(preferred)||!localPlayback()))throw new InterruptedIOException();
            u=connect(h,path);
            if(source!=null)source.bind(u);
            boolean conditional=!revision.isEmpty()&&revision.matches("[0-9a-f]{64}");
            if(conditional)u.setRequestProperty("If-None-Match","\""+revision+"\"");
            if(path.startsWith("/manifest"))u.setReadTimeout(30000);
            if(path.startsWith("/stream?")&&path.endsWith("&prepare=1"))u.setReadTimeout(7500);
            if(count>0)u.setRequestProperty("Range","bytes="+start+"-"+(start+count-1));
            if(body!=null){
                u.setDoOutput(true);u.setRequestMethod((path.startsWith("/pair")||path.startsWith("/safety")||path.equals("/organize")||path.equals("/sources")||path.equals("/trash")||path.equals("/restore")||path.equals("/storage"))?"POST":"PUT");
                u.setFixedLengthStreamingMode(body.length);
                try(OutputStream o=u.getOutputStream()){o.write(body);}
            }
            if(conditional&&u.getResponseCode()==304){
                if(!("\""+revision+"\"").equals(u.getHeaderField("ETag")))throw new IOException("归档版本未确认");
                host=h;complete=true;return null;
            }
            expect(u,count>0?206:200);
            host=h;
            if(source!=null&&count>0){
                String expected="bytes "+start+"-"+(start+count-1)+"/"+source.getSize();
                if(!expected.equalsIgnoreCase(u.getHeaderField("Content-Range"))||
                   (u.getContentLengthLong()>=0&&u.getContentLengthLong()!=count))
                   throw new IOException("媒体分段不匹配");
                byte[] result=new byte[count];
                try(InputStream in=u.getInputStream()){
                    for(int offset=0;offset<count;){
                        source.checkOpen();
                        int n=in.read(result,offset,count-offset);
                        if(n<0)throw new EOFException();
                        offset+=n;
                    }
                }
                complete=true;
                return result;
            }
            if(path.startsWith("/preview?")){
                long n=u.getContentLengthLong();
                if(n<1||n>(8L<<20))throw new IOException("预览图尺寸异常");
                byte[] result=new byte[(int)n];
                try(DataInputStream in=new DataInputStream(u.getInputStream())){
                    for(int off=0;off<result.length;){
                        if(source!=null)source.checkOpen();
                        Library.check();
                        int got=in.read(result,off,Math.min(65536,result.length-off));
                        if(got<0)throw new EOFException();
                        off+=got;
                    }
                }
                complete=true;
                return result;
            }
            if(path.startsWith("/thumb?")){
                if(path.endsWith("&poster=1")){
                    try{VideoCovers.remember(pin+"-"+Uri.parse(path).getQueryParameter("id"),Long.parseLong(u.getHeaderField("X-Tao-Duration")));}catch(Exception ignored){}
                }
                try(InputStream in=u.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                    byte[] buf=new byte[16384];int n;
                    while((n=in.read(buf))!=-1){
                        Library.check();
                        if(out.size()+n>1048576)throw new IllegalStateException("缩略图太大");
                        out.write(buf,0,n);
                    }
                    complete=true;return out.toByteArray();
                }
            }
            byte[] result=read(u.getInputStream());complete=true;return result;
        }catch(IOException x){
            if(source!=null)source.checkOpen();
            Library.check();
            last=x;
            if(h.equals(preferred))retryLan=android.os.SystemClock.elapsedRealtime()+20000;
        }finally{if(source!=null)source.unbind();if(!complete&&u!=null)u.disconnect();}
    }
    throw new IOException("直连失败 · 请检查网络与 NAS 后重试，已上传分块保留",last);
 }

 static class Meter {
    long since=System.nanoTime(),bytes,elapsed,all;
    final Progress output;
    String last="";
    Meter(Progress p){output=p;}
    void start(){since=System.nanoTime();bytes=0;}
    void update(int n,long pos,long total,String stage){
        bytes+=n;
        long now=System.nanoTime(),ns=now-since;
        if(ns>=400000000L||pos>=total){
            all+=bytes;elapsed+=ns;
            if(ns>0&&bytes>0)last=String.format(Locale.US,"%.1f MB/s",bytes*1000d/ns);
            output.show(stage+" · "+(pos*100/total)+"%  "+last);
            since=now;bytes=0;
        }
    }
    String average(){return elapsed>0?String.format(Locale.CHINA," · 传输均速 %.1f MB/s",all*1000d/elapsed):"";}
 }
 JSONObject putSegment(String url, InputStream in,byte[] buf,int len,long offset,long total,int mask,
                       boolean scheduled,String title,Meter meter)throws Exception{
    HttpsURLConnection u=connect(host,url+"&offset="+offset);boolean done=false;
    try {
        u.setDoOutput(true);u.setRequestMethod("PUT");u.setFixedLengthStreamingMode(len);
        try(OutputStream out=u.getOutputStream()){
            int left=len;
            while(left>0){
                Library.check();Transfers.guard(prefs,scheduled);
                if((left & ((4<<20)-1))==0)checkTask(mask,scheduled);
                int n=in.read(buf,0,Math.min(buf.length,left));
                if(n<0)throw new EOFException("文件已变化，请重试");
                out.write(buf,0,n);left-=n;
                meter.update(n,offset+len-left,total,title);
            }
        }
        if(offset+len==total)meter.output.show("NAS 正在确认归档 · "+title);
        expect(u,200);
        byte[] reply=read(u.getInputStream());done=true;
        return new JSONObject(new String(reply,"UTF-8"));
    }finally{if(!done)u.disconnect();}
 }
 String receive(String id,long size,Uri destination,Progress progress)throws Exception{
    HttpsURLConnection u=connect(host,"/file?id="+id);boolean done=false;
    try{
        expect(u,200);
        if(u.getContentLengthLong()>=0 && u.getContentLengthLong()!=size)throw new IOException("NAS 文件大小变化");
        MessageDigest md=MessageDigest.getInstance("SHA-256");
        Meter meter=new Meter(progress);
        try(InputStream input=u.getInputStream();OutputStream out=ctx.getContentResolver().openOutputStream(destination,"wt")){
            if(out==null)throw new IOException("下载目录不可用");
            byte[] buf=new byte[512<<10];
            String label="下载 · "+route();long pos=0;int n;
            while((n=input.read(buf))!=-1){
                Library.check();
                if(pos+n>size)throw new IOException("下载长度异常");
                out.write(buf,0,n);md.update(buf,0,n);pos+=n;meter.update(n,pos,size,label);
            }
            if(pos!=size||!id.equals(hex(md.digest())))throw new IOException("下载校验未通过，请重新下载");
        }
        done=true;return "下载完成，校验通过"+meter.average();
    }finally{if(!done)u.disconnect();}
 }

 String get(String p)throws Exception{return new String(request(p,null,0,0),"UTF-8");}
 void pair()throws Exception{
 JSONObject r=new JSONObject(new String(request("/pair?name="+Uri.encode(android.os.Build.MODEL),new byte[0],0,0),"UTF-8"));
 cfg.remove("pair");cfg.put("key",r.getString("key"));cfg.put("last",host);
 if(!pin.equals(scope(cfg)))throw new IOException("用户身份不匹配");
 synchronized(spaceGuard){
    Spaces.store(ctx,cfg);
    if(!prefs.edit().clear().putString("config",cfg.toString()).commit())throw new IOException("保存失败");
 }
 }
 interface Progress{void show(String s);}

 static final Object lock=new Object(),spaceGuard=new Object();

 String sha(Doc f)throws Exception {
    MessageDigest m=MessageDigest.getInstance("SHA-256");
    long total=0;
    try(InputStream in=ctx.getContentResolver().openInputStream(f.uri)){
        if(in==null)throw new FileNotFoundException(f.name);
        byte[] b=new byte[262144];
        int n;
        while((n=in.read(b))!=-1){
            Library.check();
            m.update(b,0,n);
            total+=n;
        }
    }
    if(total!=f.size)throw new IOException("文件大小变化，请重试");
    return hex(m.digest());
 }

 // New media permissions never imply permission to back up more categories.
 void checkTask(int mask, boolean scheduled)throws Exception {
    Library.check();
    Transfers.guard(prefs,scheduled);
    boolean limited=!scheduled&&prefs.contains("workItems");
    if(!current()||(limited?(!pin.equals(prefs.getString("workPin",""))||mask!=prefs.getInt("workScope",0)):mask!=Library.mask(prefs)))
        throw new InterruptedException("备份来源已改变");
    if(scheduled&&(!prefs.getBoolean("auto",false)||prefs.getInt("scheduledScope",Groups.CUSTOM_BIT)!=mask))
        throw new InterruptedException("定期任务已更新");
 }
 String sync(int mask,boolean scheduled,Progress progress)throws Exception {
    synchronized(lock){
        checkTask(mask,scheduled);
        if(mask==0)throw new IOException("请先选择备份范围");
        progress.show("读取所选媒体…");
        Library snap=Library.scan(ctx,prefs,mask);
        int missing=snap.missing(mask);
        if(missing!=-1)throw new IOException("请检查"+Groups.TYPES[missing]+"权限或调整备份范围");
        if(!scheduled&&prefs.contains("workItems")){
            Set<String> keys=prefs.getStringSet("workItems",Collections.emptySet());
            snap.docs.removeIf(f->!keys.contains(Transfers.itemKey(f)));
            if(keys.isEmpty()||snap.docs.size()!=keys.size())throw new IllegalStateException("所选文件或媒体权限已改变，请重新选择");
        }
        if(snap.docs.isEmpty())return "所选范围暂时没有可上传的文件";
        progress.show("核对 NAS 归档…");
        Set<String> stored=ConcurrentHashMap.newKeySet();
        Catalog library=Offline.browse(this,false);
        Transfers.sort(snap.docs,prefs);
        JSONArray remote=library.items;
        for(int i=0;i<remote.length();i++)stored.add(remote.getJSONObject(i).getString("ID"));
        final int lanes=localFirst().isEmpty()?1:2;
        final AtomicInteger cursor=new AtomicInteger(),added=new AtomicInteger(),existing=new AtomicInteger(),
            missed=new AtomicInteger(),skipped=new AtomicInteger();
        final AtomicLong sent=new AtomicLong();
        final long started=System.nanoTime();
        final Object[] guards=new Object[64];for(int i=0;i<guards.length;i++)guards[i]=new Object();
        ExecutorService pool=Executors.newFixedThreadPool(lanes);
        CompletionService<Void> results=new ExecutorCompletionService<>(pool);
        try(ArchiveIndex index=new ArchiveIndex(ctx,pin)){
            try{
                for(int k=0;k<lanes;k++)results.submit(()->{
                    Link channel=new Link(ctx,null);channel.host=host;
                    if(!pin.equals(channel.pin))throw new InterruptedException();
                    byte[] window=new byte[512<<10];
                    Meter meter=new Meter(progress);
                    for(;;){
                        checkTask(mask,scheduled);
                        int i=cursor.getAndIncrement();if(i>=snap.docs.size())break;
                        Doc f=snap.docs.get(i);
                        String title=(i+1)+"/"+snap.docs.size()+" · "+f.name;
                        String uri=f.uri.toString();
                        if(!Transfers.rule(prefs,uri).isEmpty()){skipped.incrementAndGet();continue;}
                        String id=index.known(f);
                        if(id!=null&&library.skip(id,scheduled)){skipped.incrementAndGet();continue;}
                        if(id!=null&&stored.contains(id)){library.remember(channel,f,id);Transfers.finished.add(uri);existing.incrementAndGet();continue;}
                        try{
                            Transfers.current.set(uri);Transfers.uploading.add(uri);
                            progress.show("校验 "+title);
                            id=channel.sha(f);
                            if(library.skip(id,scheduled)){index.remember(f,id);skipped.incrementAndGet();continue;}
                            synchronized(guards[id.hashCode()&63]){
                                checkTask(mask,scheduled);
                                if(!stored.contains(id)&&channel.sendFile(f,id,mask,scheduled,title,progress,meter,window))
                                    added.incrementAndGet();
                                else existing.incrementAndGet();
                                stored.add(id);
                            }
                            index.remember(f,id);library.remember(channel,f,id);Transfers.finished.add(uri);
                        }catch(Transfers.Deferred later){skipped.incrementAndGet();}
                        catch(FileNotFoundException|SecurityException gone){missed.incrementAndGet();}
                        finally{Transfers.uploading.remove(uri);Transfers.current.remove();}
                    }
                    sent.addAndGet(meter.all);
                    return null;
                });
                for(int k=0;k<lanes;k++)results.take().get();
            }catch(ExecutionException e){
                Throwable t=e.getCause();if(t instanceof Exception)throw (Exception)t;
                throw new IOException("上传任务中断",t);
            }finally{
                pool.shutdownNow();
                boolean interrupted=false;
                while(!pool.isTerminated())try{pool.awaitTermination(1,TimeUnit.SECONDS);}catch(InterruptedException e){interrupted=true;}
                if(interrupted)Thread.currentThread().interrupt();
            }
        }
        library.flush(this);
        String rate=sent.get()>0?String.format(Locale.CHINA," · 整体均速 %.1f MB/s",sent.get()*1000d/(System.nanoTime()-started)):"";
        return (library.supported?"":"升级 NAS 才能保存目录 · ")+"新增 "+added+" 个 · 已有 "+existing+" 个"+(skipped.get()==0?"":" · 跳过 "+skipped+" 个")+(missed.get()==0?"":" · 无法读取 "+missed+" 个")+rate;
    }
 }
 boolean sendFile(Doc f,String id,int mask,boolean scheduled,String title,Progress progress,Meter meter,byte[] window)throws Exception {
    String url="/upload?id="+id+"&size="+f.size+"&name="+Uri.encode(f.name)+(scheduled?"&scheduled=1":"");
    JSONObject r=new JSONObject(get(url));
    long off=r.getLong("offset");
    if(r.getBoolean("done"))return false;
    if(off<0||off>=f.size)throw new IOException("NAS 续传位置无效");
    try(InputStream in=ctx.getContentResolver().openInputStream(f.uri)){
        if(in==null)throw new FileNotFoundException(f.name);
        long skip=off;
        while(skip>0){
            Library.check();
            long k=in.skip(skip);
            if(k<=0){if(in.read()<0)throw new EOFException();k=1;}
            skip-=k;
        }
        int maxLen=Math.min(r.optInt("streamMax",0),host.startsWith("[")?16<<20:128<<20);
        if(maxLen>0){
            String line=route()+" · "+title;
            meter.start();
            while(off<f.size){
                checkTask(mask,scheduled);
                int len=(int)Math.min(maxLen,f.size-off);
                r=putSegment(url,in,window,len,off,f.size,mask,scheduled,line,meter);
                if(r.getLong("offset")!=off+len)throw new IOException("续传位置不符");
                off+=len;
            }
            if(!r.getBoolean("done"))throw new IOException("归档未确认");
            return true;
        }
        DataInputStream data=new DataInputStream(in);
        while(off<f.size){
            checkTask(mask,scheduled);
            progress.show("上传 "+(off*100/f.size)+"% · "+title);
            byte[] b=new byte[(int)Math.min(2097152,f.size-off)];
            data.readFully(b);
            r=new JSONObject(new String(request(url+"&offset="+off,b,0,0),"UTF-8"));
            if(r.getLong("offset")!=off+b.length)throw new IOException("进度不一致，请重试");
            off+=b.length;
        }
        if(!r.getBoolean("done"))throw new IOException("归档未确认");
        return true;
    }
 }
 void verify(Doc doc,String id)throws Exception {
    synchronized(lock){
        if(!id.equals(new JSONObject(get("/verify?id="+id)).getString("verified"))||!id.equals(sha(doc)))
            throw new IOException("校验不符，保留原件");
    }
 }
 void releaseFolder(Doc doc,String id)throws Exception {
    synchronized(lock){
        if(!member.isEmpty()||!current())throw new IOException("当前空间不能清理手机原件");
        if(doc.group!=Groups.CUSTOM)throw new IOException("请选择自定义目录中的文件");
        verify(doc,id);
        if(!DocumentsContract.deleteDocument(ctx.getContentResolver(),doc.uri))
            throw new IOException("系统未允许清理");
    }
 }
}


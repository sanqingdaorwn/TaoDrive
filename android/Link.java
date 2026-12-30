package cn.taodrive;
import java.io.*;
import java.net.*;
import javax.net.ssl.*;
import java.security.*;
import java.security.cert.X509Certificate;
import java.util.*;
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
 final String pin;
 volatile String host;
 Link(Context c,String config)throws Exception{
 ctx=c.getApplicationContext();prefs=ctx.getSharedPreferences("vault",0);
 cfg=new JSONObject(config==null?prefs.getString("config","{}"):config);
 pin=cfg.getString("pin");
 SSLContext ssl=SSLContext.getInstance("TLS");
 ssl.init(null,new TrustManager[]{new X509TrustManager(){
 public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
 public void checkClientTrusted(X509Certificate[] a,String t)throws java.security.cert.CertificateException{throw new java.security.cert.CertificateException();}
 public void checkServerTrusted(X509Certificate[] a,String t)throws java.security.cert.CertificateException{try{a[0].checkValidity();if(!pin.equals(hex(MessageDigest.getInstance("SHA-256").digest(a[0].getEncoded()))))throw new SecurityException();}catch(Exception e){throw new java.security.cert.CertificateException(e);}}
 }},null);factory=ssl.getSocketFactory();host=cfg.optString("last","");
 }
 static String hex(byte[] b){StringBuilder s=new StringBuilder();for(byte x:b)s.append(String.format(Locale.US,"%02x",x&255));return s.toString();}
 static byte[] read(InputStream in)throws IOException{try(InputStream i=in;ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] b=new byte[65536];int n;while((n=i.read(b))!=-1)out.write(b,0,n);return out.toByteArray();}}
 final HostnameVerifier verifier=this::sameCertificate;
 private boolean sameCertificate(String name,SSLSession session){
    try {return pin.equals(hex(MessageDigest.getInstance("SHA-256").digest(session.getPeerCertificates()[0].getEncoded())));}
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
            if(!addr.matches("[0-9.]+:24483"))continue;
            InetAddress ip=InetAddress.getByName(addr.substring(0,addr.indexOf(':')));
            if(!ip.isSiteLocalAddress())continue;
            for(android.net.LinkAddress x:lp.getLinkAddresses())
                if(sharesSubnet(ip.getAddress(),x.getAddress().getAddress(),x.getPrefixLength()))return lan=addr;
        }
    }catch(Exception ignored){}
    return "";
 }
 String route(){return host.isEmpty()?"正在选择线路":host.startsWith("[")?"IPv6 直连":"局域网 IPv4";}
 HttpsURLConnection connect(String h,String path)throws Exception{
    if(!h.matches("(\\[[a-fA-F0-9:]+\\]|[0-9.]+):24483"))throw new IOException("地址无效");
    InetAddress ip=InetAddress.getByName(h.substring(0,h.lastIndexOf(':')));
    if(!(ip instanceof Inet4Address?ip.isSiteLocalAddress():(ip.getAddress()[0]&0xe0)==0x20))throw new IOException("地址不可用");
    HttpsURLConnection u=(HttpsURLConnection)new URL("https://"+h+path).openConnection(Proxy.NO_PROXY);
    u.setSSLSocketFactory(factory);u.setHostnameVerifier(verifier);
    u.setInstanceFollowRedirects(false);u.setConnectTimeout(2500);u.setReadTimeout(path.startsWith("/thumb?")?15000:180000);
    u.setRequestProperty("Authorization","Bearer "+cfg.getString(path.equals("/pair")?"pair":"key"));
    u.setRequestProperty("Accept-Encoding","identity");return u;
 }
 static void expect(HttpsURLConnection u,int wanted)throws IOException{
    int status=u.getResponseCode();
    if(status!=wanted)throw new IllegalStateException("NAS HTTP "+status+(status==401||status==403?" · 请重新配对":status==409?" · 请重新同步以续传":""));
 }
 byte[] request(String path,byte[] body,long start,int count)throws Exception{
    return request(path,body,start,count,null);
 }
 byte[] request(String path,byte[] body,long start,int count,RemoteMedia source)throws Exception{
    JSONArray a=cfg.getJSONArray("hosts");LinkedHashSet<String> all=new LinkedHashSet<>();
    String preferred=localFirst();
    if(!preferred.isEmpty())all.add(preferred);
    if(!host.isEmpty())all.add(host);
    for(int i=0;i<a.length();i++)all.add(a.getString(i));
    Exception last=null;
    for(String h:all){
        HttpsURLConnection u=null;
        boolean complete=false;
        try{
            if(source!=null)source.checkOpen();
            u=connect(h,path);
            if(source!=null)source.bind(u);
            if(count>0)u.setRequestProperty("Range","bytes="+start+"-"+(start+count-1));
            if(body!=null){
                u.setDoOutput(true);u.setRequestMethod((path.equals("/pair")||path.equals("/sources")||path.equals("/trash")||path.equals("/restore")||path.equals("/storage"))?"POST":"PUT");
                u.setFixedLengthStreamingMode(body.length);
                try(OutputStream o=u.getOutputStream()){o.write(body);}
            }
            expect(u,count>0?206:200);
            host=h;
            if(source!=null){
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
            if(path.startsWith("/thumb?")){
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
                Library.check();
                if((left & ((4<<20)-1))==0)checkTask(mask,scheduled);
                int n=in.read(buf,0,Math.min(buf.length,left));
                if(n<0)throw new EOFException("文件已变化，请重试");
                out.write(buf,0,n);left-=n;
                meter.update(n,offset+len-left,total,title);
            }
        }
        if(offset+len==total)meter.output.show("NAS 正在回读校验 · "+title);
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
 JSONObject r=new JSONObject(new String(request("/pair",new byte[0],0,0),"UTF-8"));
 cfg.remove("pair");cfg.put("key",r.getString("key"));cfg.put("last",host);
 if(!prefs.edit().clear().putString("config",cfg.toString()).commit())throw new IOException("保存失败");
 }
 interface Progress{void show(String s);}

 static final Object lock=new Object();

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
    if(mask!=Library.mask(prefs)||!cfg.getString("pin").equals(new JSONObject(prefs.getString("config","{}")).optString("pin")))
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
        if(snap.docs.isEmpty())return "所选范围暂时没有可上传的文件";
        progress.show("核对 NAS 归档…");
        Set<String> stored=new HashSet<>();
        Catalog library=new Catalog(get("/list?catalog=1"));
        JSONArray remote=library.items;
        for(int i=0;i<remote.length();i++)stored.add(remote.getJSONObject(i).getString("ID"));
        int idx=0,added=0,existing=0,missed=0,skipped=0;
        Meter meter=new Meter(progress);byte[] window=new byte[512<<10];
        try(ArchiveIndex index=new ArchiveIndex(ctx,pin)) {
            for(Doc f:snap.docs){
                checkTask(mask,scheduled);
                String title=(++idx)+"/"+snap.docs.size()+" · "+f.name;
                String id=index.known(f);
                if(id!=null&&library.skip(id,scheduled)){skipped++;continue;}
                if(id!=null&&stored.contains(id)){library.remember(this,f,id);existing++;continue;}
                progress.show("校验 "+title);
                try {
                    id=sha(f);
                    checkTask(mask,scheduled);
                    if(library.skip(id,scheduled)){index.remember(f,id);skipped++;continue;}
                    if(stored.contains(id)){existing++;}
                    else {
                        if(sendFile(f,id,mask,scheduled,title,progress,meter,window))added++;
                        else existing++;
                        stored.add(id);
                    }
                    index.remember(f,id);library.remember(this,f,id);
                } catch(FileNotFoundException|SecurityException fileGone){missed++;}
            }
        }
        library.flush(this);
        return (library.supported?"":"升级 NAS 才能保存目录 · ")+"新增 "+added+" 个 · 已有 "+existing+" 个"+(skipped==0?"":" · 跳过已删除 "+skipped+" 个")+(missed==0?"":" · 无法读取 "+missed+" 个")+meter.average();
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
        if(doc.group!=Groups.CUSTOM)throw new IOException("请选择自定义目录中的文件");
        verify(doc,id);
        if(!DocumentsContract.deleteDocument(ctx.getContentResolver(),doc.uri))
            throw new IOException("系统未允许清理");
    }
 }
}


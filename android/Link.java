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
 byte[] request(String path,byte[] body,long start,int count)throws Exception{
 JSONArray a=cfg.getJSONArray("hosts");LinkedHashSet<String> all=new LinkedHashSet<>();if(host.length()>0)all.add(host);for(int i=0;i<a.length();i++)all.add(a.getString(i));
 Exception last=null;
 for(String h:all){
 if(!h.matches("(\\[[a-fA-F0-9:]+\\]|[0-9.]+):24483"))continue;
 InetAddress ip=InetAddress.getByName(h.substring(0,h.lastIndexOf(':')));if(!(ip instanceof Inet4Address ? ip.isSiteLocalAddress() : (ip.getAddress()[0] & 0xe0)==0x20))continue;
 HttpsURLConnection u=(HttpsURLConnection)new URL("https://"+h+path).openConnection(Proxy.NO_PROXY);
 try{
 u.setSSLSocketFactory(factory);u.setHostnameVerifier((name,s)->{try{return pin.equals(hex(MessageDigest.getInstance("SHA-256").digest(s.getPeerCertificates()[0].getEncoded())));}catch(Exception e){return false;}});
 u.setInstanceFollowRedirects(false);u.setConnectTimeout(2500);u.setReadTimeout(path.startsWith("/thumb?")?15000:180000);
 u.setRequestProperty("Authorization","Bearer "+cfg.getString(path.equals("/pair")?"pair":"key"));
 u.setRequestProperty("Accept-Encoding","identity");
 if(count>0)u.setRequestProperty("Range","bytes="+start+"-"+(start+count-1));
 if(body!=null){u.setDoOutput(true);u.setRequestMethod(path.equals("/pair")?"POST":"PUT");u.setFixedLengthStreamingMode(body.length);try(OutputStream o=u.getOutputStream()){o.write(body);}}
 int status=u.getResponseCode();if(status!=(count>0?206:200))throw new IllegalStateException("NAS HTTP "+status+(status==401||status==403?" · 请重新配对":""));
 host=h;
 if(path.startsWith("/thumb?")){
  try(InputStream in=u.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
    byte[] buf=new byte[16384];int n;
    while((n=in.read(buf))!=-1){
        Library.check();
        if(out.size()+n>1048576)throw new IllegalStateException("缩略图太大");
        out.write(buf,0,n);
    }
    return out.toByteArray();
  }
 }
 return read(u.getInputStream());
 }catch(IOException x){last=x;}finally{u.disconnect();}
 }
 throw new IOException("直连失败 · 请检查网络与 NAS 后重试，已上传分块保留",last);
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
        JSONArray remote=new JSONArray(get("/list"));
        for(int i=0;i<remote.length();i++)stored.add(remote.getJSONObject(i).getString("ID"));
        int idx=0,added=0,existing=0,missed=0;
        try(ArchiveIndex index=new ArchiveIndex(ctx,pin)) {
            for(Doc f:snap.docs){
                checkTask(mask,scheduled);
                String title=(++idx)+"/"+snap.docs.size()+" · "+f.name;
                String id=index.known(f);
                if(id!=null&&stored.contains(id)){existing++;continue;}
                progress.show("校验 "+title);
                try {
                    id=sha(f);
                    checkTask(mask,scheduled);
                    if(stored.contains(id)){existing++;}
                    else {
                        if(sendFile(f,id,mask,scheduled,title,progress))added++;
                        else existing++;
                        stored.add(id);
                    }
                    index.remember(f,id);
                } catch(FileNotFoundException|SecurityException fileGone){missed++;}
            }
        }
        return "新增 "+added+" 个 · 已有 "+existing+" 个"+(missed==0?"":" · 无法读取 "+missed+" 个");
    }
 }
 boolean sendFile(Doc f,String id,int mask,boolean scheduled,String title,Progress progress)throws Exception {
    String url="/upload?id="+id+"&size="+f.size+"&name="+Uri.encode(f.name);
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


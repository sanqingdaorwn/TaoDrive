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
import android.database.Cursor;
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
 u.setInstanceFollowRedirects(false);u.setConnectTimeout(2500);u.setReadTimeout(180000);
 u.setRequestProperty("Authorization","Bearer "+cfg.getString(path.equals("/pair")?"pair":"key"));
 u.setRequestProperty("Accept-Encoding","identity");
 if(count>0)u.setRequestProperty("Range","bytes="+start+"-"+(start+count-1));
 if(body!=null){u.setDoOutput(true);u.setRequestMethod(path.equals("/pair")?"POST":"PUT");u.setFixedLengthStreamingMode(body.length);try(OutputStream o=u.getOutputStream()){o.write(body);}}
 int status=u.getResponseCode();if(status!=(count>0?206:200))throw new IllegalStateException("NAS HTTP "+status+(status==401||status==403?" · 请重新配对":""));
 host=h;return read(u.getInputStream());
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
 static class Doc{Uri uri;String name;long size;Doc(Uri u,String n,long s){uri=u;name=n;size=s;}}
 List<Doc> files(Uri root)throws Exception{
 ArrayList<Doc> out=new ArrayList<>();String id=DocumentsContract.getTreeDocumentId(root);
 Uri kids=DocumentsContract.buildChildDocumentsUriUsingTree(root,id);
 try(Cursor c=ctx.getContentResolver().query(kids,new String[]{"document_id","_display_name","_size","mime_type"},null,null,null)){
 if(c==null)throw new IOException("目录不可用");
 while(c.moveToNext()){if(!DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(3))&&c.getLong(2)>0)
 out.add(new Doc(DocumentsContract.buildDocumentUriUsingTree(root,c.getString(0)),c.getString(1),c.getLong(2)));}
 }return out;
 }
 String sha(Doc f)throws Exception{
 MessageDigest m=MessageDigest.getInstance("SHA-256");long total=0;
 try(InputStream in=ctx.getContentResolver().openInputStream(f.uri)){byte[] b=new byte[262144];int n;while((n=in.read(b))!=-1){if(Thread.currentThread().isInterrupted())throw new InterruptedException();m.update(b,0,n);total+=n;}}
 if(total!=f.size)throw new IOException("文件大小变化，请重试");return hex(m.digest());
 }
 static final Object lock=new Object();
 void sync(Progress progress)throws Exception{
 synchronized(lock){
 List<Doc> l=files(Uri.parse(prefs.getString("folder","")));int idx=0;
 for(Doc f:l){
 String title=(++idx)+"/"+l.size()+" · "+f.name;
 progress.show("校验 "+title);String id=sha(f);
 String url="/upload?id="+id+"&size="+f.size+"&name="+Uri.encode(f.name);
 JSONObject r=new JSONObject(get(url));long off=r.getLong("offset");
 if(r.getBoolean("done"))continue;
 try(InputStream in=ctx.getContentResolver().openInputStream(f.uri)){
 long skip=off;while(skip>0){long k=in.skip(skip);if(k<=0){if(in.read()<0)throw new EOFException();k=1;}skip-=k;}
 while(off<f.size){
 if(Thread.currentThread().isInterrupted())throw new InterruptedException();
 progress.show("上传 "+(off*100/f.size)+"% · "+title);
 byte[] b=new byte[(int)Math.min(2097152,f.size-off)];new DataInputStream(in).readFully(b);
 r=new JSONObject(new String(request(url+"&offset="+off,b,0,0),"UTF-8"));if(r.getLong("offset")!=off+b.length)throw new IOException("进度不一致，请重试");off+=b.length;
 }
 if(!r.getBoolean("done"))throw new IOException("归档未确认");
 }
 }
 progress.show("本次检查完成 · "+idx+" 个文件");
 }}
 void release(String id,String name,long size)throws Exception{
 synchronized(lock){
 for(Doc f:files(Uri.parse(prefs.getString("folder","")))){
 if(f.name.equals(name)&&f.size==size){
 if(!id.equals(new JSONObject(get("/verify?id="+id)).getString("verified"))||!id.equals(sha(f)))throw new IOException("校验不符，保留原件");
 if(!DocumentsContract.deleteDocument(ctx.getContentResolver(),f.uri))throw new IOException("系统未允许清理");
 return;
 }}
 throw new IOException("所选目录中没有同名同大小的原件");
 }}
}


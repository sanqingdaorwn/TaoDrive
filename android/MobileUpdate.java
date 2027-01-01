package cn.taodrive;

import android.app.AlertDialog;
import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.widget.*;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

/** One authenticated, resumable APK at a time per installed application. */
final class MobileUpdate {
    static final int RELEASE=22;
    static final Object lock=new Object();
    final Main a;
    final Link link;
    final String sha,name,notes,channel;
    final int code;
    final long length;
    volatile boolean paused;
    volatile HttpsURLConnection connection;
    AlertDialog dialog;
    TextView amount;
    ProgressBar bar;
    long since,base;
    static String channel(Link link){
        return link.ctx.getPackageName().equals("cn.taodrive")?"stable":"preview";
    }
    static String installed(Link link){
        try{return link.ctx.getPackageManager().getPackageInfo(link.ctx.getPackageName(),0).versionName;}
        catch(Exception e){return "构建 "+RELEASE;}
    }
    static String branch(Link link){return channel(link).equals("stable")?"正式版":"预览版";}
    static JSONObject query(Link link)throws Exception{
        try{return new JSONObject(link.get("/updates?channel="+channel(link)));}
        catch(IllegalStateException e){
            if(String.valueOf(e.getMessage()).startsWith("NAS HTTP 503"))throw new IOException("NAS 上的"+branch(link)+"安装包或发布记录不完整，请在管理中心重新发布");
            throw e;
        }
    }
    MobileUpdate(Main owner,Link source,JSONObject info)throws Exception{
        a=owner;link=source;channel=channel(link);code=info.getInt("Version");
        if(!a.getPackageName().equals(info.optString("Package")))throw new IOException("请先升级 NAS，并在客户端更新管理中发布同一版本类型的 APK");
        sha=info.getString("SHA256");name=info.getString("Name");notes=info.getString("Notes");length=info.getLong("Size");
        if(!sha.matches("[0-9a-f]{64}")||length<=0||length>512L*1024*1024||code<=RELEASE)throw new IOException("更新信息无效");
    }
    static void check(Main a){
        Link nas=a.link;
        if(nas==null)return;
        a.perform("正在检查更新…",()->{
            JSONObject v=query(nas);
            int ver=v.getInt("Version");
            Spaces.db(a).edit().putInt("new."+nas.pin,ver).apply();
            String current=branch(nas)+" "+installed(nas);
            if(ver==0)return current+" · 这台 NAS 暂未发布该渠道的安装包";
            if(!a.getPackageName().equals(v.optString("Package")))throw new IOException("NAS 发布渠道不匹配，请检查更新管理");
            if(ver<RELEASE)return current+" · NAS 提供的版本更早，保留现有版本";
            if(ver==RELEASE)return current+" · 已是此 NAS 上的最新版本";
            MobileUpdate update=new MobileUpdate(a,nas,v);
            a.ui.post(()->{if(a.live()&&a.visible&&a.link==nas)update.offer();});
            return "";
        },false);
    }
    File dir(){return new File(a.getNoBackupFilesDir(),"mobile-"+link.pin+"-"+channel);}
    File part(){return new File(dir(),code+"-"+sha+".apk");}
    String title(){return (channel.equals("stable")?"正式版 ":"预览版 ")+name+"  ·  "+code;}
    void offer(){
        long found=part().length();
        String text="当前 "+installed(link)+"    →    "+name+"\n安装包 "+Main.size(length)+(found>0&&found<=length?"    已下载 "+Main.size(found):"")+
          "\n\n更新说明\n"+notes+"\n\n从当前 NAS 直连下载，核对安装包后由安卓系统确认安装。";
        AlertDialog.Builder offer=new AlertDialog.Builder(a).setTitle(title()).setMessage(text).setNegativeButton("稍后",null)
            .setPositiveButton(found==length?"校验并安装":found>0&&found<length?"继续下载":"下载更新",(d,i)->begin(false));
        if(Build.VERSION.SDK_INT>=29)offer.setNeutralButton("仅保存 APK",(d,i)->begin(true));
        offer.show();
    }
    static boolean transferring(){return Transfers.running||SyncJob.active.get()>0;}
    void install(Uri uri){
        if(!a.live()||!a.visible||link!=a.link||paused)return;
        if(transferring()){a.toast("安装包已校验，请等上传结束后再次检查更新");return;}
        try{
            if(!a.getPackageManager().canRequestPackageInstalls()){
                new AlertDialog.Builder(a).setTitle("安装包已校验")
                    .setMessage("安卓需要你允许此应用发起安装。返回后再次点「检查更新」，已下载的安装包可以复用。也可取消并保留当前版本。")
                    .setNegativeButton("暂不安装",null)
                    .setPositiveButton("查看系统设置",(d,i)->{
                        try{a.startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+a.getPackageName())));}
                        catch(Exception denied){a.toast("请在系统设置中管理安装应用的权限");}
                    }).show();
                return;
            }
            Intent intent=new Intent(Intent.ACTION_VIEW).setDataAndType(uri,VerifiedApk.MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            intent.setClipData(ClipData.newRawUri("TaoDrive",uri));
            a.startActivity(intent);
        }catch(Exception e){a.toast(Build.VERSION.SDK_INT>=29?"无法启动安装器，可选「仅保存 APK」后手动安装":"系统未允许安装，请使用对应版本的安装包");}
    }
    void begin(boolean save){
        if(a.busy||!a.live()||link!=a.link)return;
        if(!save&&transferring()){a.toast("请等当前传输结束后再安装更新");return;}
        LinearLayout box=a.col(null);a.pad(box,23,12);
        amount=a.txt(box,"准备下载…",14,DriveUi.INK);
        bar=new ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal);bar.setMax(1000);
        box.addView(bar,a.params(-1,18));
        a.txt(box,"可随时暂停，再点「检查更新」继续。",12,DriveUi.MUTED);
        dialog=new AlertDialog.Builder(a).setTitle(title()).setView(box).setCancelable(false)
            .setNegativeButton("暂停",(d,i)->{
                paused=true;
                HttpsURLConnection u=connection;
                if(u!=null)new Thread(u::disconnect).start();
            }).show();
        a.perform("下载更新…",()->{
            try{
                synchronized(lock){
                    File f=download();
                    guard();verify(f);guard();
                    if(save){guard();saveApk(f);}
                    else{
                        Uri uri=VerifiedApk.uri(a,f);
                        guard();a.ui.post(()->install(uri));
                    }
                }
                return save?"已保存到下载目录":"";
            }catch(InterruptedIOException stopped){return "更新已暂停，重新检查可继续";}
            finally{a.ui.post(()->{if(dialog.isShowing()&&a.live())dialog.dismiss();});}
        },false);
    }
    void guard()throws Exception{
        if(paused||Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        if(!link.current())throw new IOException("配对已改变，更新已停止");
    }
    void paint(long pos,String status){
        long now=SystemClock.elapsedRealtime(),ms=now-since;
        if(status==null&&ms<240&&pos<length)return;
        double pct=100d*pos/length;
        String speed=status==null?Main.size((pos-base)*1000/Math.max(1L,ms))+"/s":status;
        String line=String.format(Locale.CHINA,"%.1f%%   ·   %s / %s\n%s",pct,Main.size(pos),Main.size(length),speed);
        base=pos;since=now;
        a.ui.post(()->{if(a.live()&&dialog.isShowing()){bar.setProgress((int)(pos*1000/length));amount.setText(line);}});
    }
    File download()throws Exception{
        guard();
        File folder=dir(),f=part();
        if(!folder.isDirectory()&&!folder.mkdirs())throw new IOException("无法建立更新缓存");
        File[] files=folder.listFiles();
        if(files!=null)for(File old:files)
            if(!old.equals(f)&&old.getName().matches("[0-9]+-[a-f0-9]{64}\\.apk"))old.delete();
        if(f.length()>length&&!f.delete())throw new IOException("无法清理过期安装包");
        paint(f.length(),"正在连接 NAS…");
        if(f.length()==length)return f;
        String path="/updates?channel="+channel+"&get="+code+"&sha="+sha;
        String etag="\""+sha+"\"";
        for(String host:link.routes()){
            guard();
            long offset=f.length();
            HttpsURLConnection u=null;
            try{
                u=link.connect(host,path);connection=u;u.setReadTimeout(20000);
                if(offset>0){u.setRequestProperty("Range","bytes="+offset+"-");u.setRequestProperty("If-Range",etag);}
                int response=u.getResponseCode();
                if(response==412||response==404)throw new IllegalStateException("NAS 更新包已变化，请重新检查");
                if(response==401||response==403)throw new IllegalStateException("连接授权已失效，请检查配对");
                if(response==503)throw new IllegalStateException("NAS 暂时无法提供安装包，已保留下载进度");
                if(!etag.equals(u.getHeaderField("ETag")))throw new IllegalStateException("包标识不匹配，请重新检查更新");
                if(response==200)offset=0;
                else if(response!=206||!("bytes "+offset+"-"+(length-1)+"/"+length).equals(u.getHeaderField("Content-Range")))
                    throw new IOException("续传范围不匹配");
                if(u.getContentLengthLong()!=length-offset)throw new IOException("安装包长度不匹配");
                try(InputStream in=u.getInputStream();RandomAccessFile out=new RandomAccessFile(f,"rw")){
                    if(out.length()!=offset)out.setLength(offset);
                    out.seek(offset);long pos=offset;byte[] buf=new byte[65536];paint(pos,"正在接收…");
                    while(pos<length){
                        guard();
                        int n=in.read(buf,0,(int)Math.min(length-pos,buf.length));
                        if(n<0)throw new EOFException();
                        out.write(buf,0,n);pos+=n;paint(pos,null);
                    }
                    out.getFD().sync();link.host=host;return f;
                }
            }catch(IOException failure){
                guard();
                if(f.length()==length)return f;
                paint(f.length(),"连接中断，尝试其他直连地址…");
            }finally{connection=null;if(u!=null)u.disconnect();}
        }
        throw new IOException("下载中断，已保留进度。检查网络和可用空间后再点「检查更新」");
    }
    void verify(File f)throws Exception{
        paint(length,"正在核对文件完整性和签名…");
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        try(InputStream in=new FileInputStream(f)){
            byte[] buf=new byte[65536];int n;while((n=in.read(buf))!=-1){guard();digest.update(buf,0,n);}
        }
        if(f.length()!=length||!Link.hex(digest.digest()).equals(sha)){f.delete();throw new IOException("文件校验失败，请重新下载");}
        PackageManager pm=a.getPackageManager();
        boolean modern=Build.VERSION.SDK_INT>=28;
        int flags=modern?PackageManager.GET_SIGNING_CERTIFICATES:PackageManager.GET_SIGNATURES;
        PackageInfo next=pm.getPackageArchiveInfo(f.getAbsolutePath(),flags),cur=pm.getPackageInfo(a.getPackageName(),flags);
        Signature[] previous=modern?(cur.signingInfo==null?null:cur.signingInfo.getApkContentsSigners()):cur.signatures;
        Signature[] incoming=next==null?null:modern?(next.signingInfo==null?null:next.signingInfo.getApkContentsSigners()):next.signatures;
        if(next==null||!a.getPackageName().equals(next.packageName)||!name.equals(next.versionName)||
           (modern?next.getLongVersionCode():next.versionCode)!=code||(modern?cur.getLongVersionCode():cur.versionCode)>=code||
           incoming==null||incoming.length==0||!Arrays.equals(incoming,previous)){
            f.delete();throw new IOException("应用签名、包名或版本不匹配，已拒绝安装");
        }
    }
    Uri saveApk(File f)throws Exception{
        ContentResolver cr=a.getContentResolver();
        ContentValues v=new ContentValues();
        v.put("_display_name","TaoDrive-"+channel+"-"+code+".apk");v.put("mime_type","application/vnd.android.package-archive");v.put("is_pending",1);
        Uri uri=cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,v);
        if(uri==null)throw new IOException("无法保存到下载目录");
        boolean complete=false;
        try{
            try(OutputStream out=cr.openOutputStream(uri);InputStream in=new FileInputStream(f)){
                if(out==null)throw new IOException("无法打开下载目录");
                byte[] buf=new byte[65536];int n;
                while((n=in.read(buf))!=-1){guard();out.write(buf,0,n);}
            }
            guard();v.clear();v.put("is_pending",0);
            if(cr.update(uri,v,null,null)!=1)throw new IOException("无法写入下载目录");
            complete=true;return uri;
        }finally{if(!complete)cr.delete(uri,null,null);}
    }
}

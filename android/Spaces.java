package cn.taodrive;
import android.app.*;
import android.content.*;
import android.net.*;
import android.os.*;
import android.widget.*;
import java.util.*;
import java.io.*;
import org.json.*;

final class Spaces {
    static SharedPreferences db(Context c){return c.getSharedPreferences("spaces",0);}
    static void store(Context c,JSONObject cfg)throws Exception{
        String pin=Link.scope(cfg);
        SharedPreferences p=db(c);
        SharedPreferences.Editor e=p.edit().putString("space."+pin,cfg.toString());
        if(!p.contains("name."+pin)&&!cfg.optString("name").isEmpty())e.putString("name."+pin,cfg.optString("name"));
        e.apply();
    }
    static void refresh(Link l){
        try{
            JSONObject data=new JSONObject(l.get("/addresses"));
            JSONArray fresh=data.optJSONArray("hosts");
            if(fresh!=null&&fresh.length()>0&&l.current()){
                JSONObject copy=new JSONObject(l.cfg.toString());
                copy.put("hosts",fresh).put("last",l.host);
                synchronized(Link.lock){
                    if(l.current()){
                        l.prefs.edit().putString("config",copy.toString()).apply();store(l.ctx,copy);
                    }
                }
            }
            JSONObject version=new JSONObject(l.get("/updates"));
            db(l.ctx).edit().putInt("new."+l.pin,version.optInt("Version")).apply();
        }catch(Exception ignored){}
    }
    static void choose(Main a){
        try{store(a,a.link.cfg);}catch(Exception ignored){}
        SharedPreferences p=db(a);
        ArrayList<String> pins=new ArrayList<>(),names=new ArrayList<>();
        for(String k:p.getAll().keySet())if(k.startsWith("space.")){
            String pin=k.substring(6);pins.add(pin);
            names.add((pin.equals(a.link.pin)?"当前 · ":"")+p.getString("name."+pin,"空间 "+pin.substring(0,8)));
        }
        new AlertDialog.Builder(a).setTitle("独立空间").setItems(names.toArray(new String[0]),(d,i)->{
            String pin=pins.get(i);
            new AlertDialog.Builder(a).setItems(new String[]{"切换到此空间","修改此手机显示名称","移除此手机上的连接"},(dlg,n)->{
                if(n==1){EditText f=new EditText(a);f.setHint("例如 家庭相册");
                    new AlertDialog.Builder(a).setTitle("空间名称").setView(f).setPositiveButton("保存",(b,j)->p.edit().putString("name."+pin,f.getText().toString()).apply()).show();return;}
                if(pin.equals(a.link.pin)){a.toast("当前空间正在使用");return;}
                if(n==2){p.edit().remove("space."+pin).apply();return;}
                if(a.busy||Transfers.running){a.toast("请先结束传输");return;}
                new AlertDialog.Builder(a).setTitle("切换空间？").setMessage("将暂停手机的定期备份并重置上传范围，NAS 原件保持不变。")
                    .setPositiveButton("切换",(b,j)->{
                        if(a.busy||Transfers.running||SyncJob.active.get()>0){a.toast("请等待当前任务结束再切换");return;}
                        String config=p.getString("space."+pin,"");
                        try{if(!pin.equals(new Link(a,config).pin))throw new IOException();}
                        catch(Exception invalid){a.toast("配对信息不可用，请重新扫码");return;}
                        a.schedule(false);a.prefs.edit().clear().putString("config",config).putBoolean("intro2",true).commit();
                        Transfers.resetSpace();a.recreate();
                    }).setNegativeButton("取消",null).show();
            }).show();
        }).setPositiveButton("扫描新空间", (d,i)->{if(!Transfers.running)a.scanQR();}).setNegativeButton("关闭",null).show();
    }
    static void domain(Main a){
        String k="ddns."+a.link.pin;
        EditText input=new EditText(a);input.setHint("nas.example.com");input.setSingleLine();input.setText(db(a).getString(k,""));
        new AlertDialog.Builder(a).setTitle("IPv6 动态域名").setMessage("填写已配置 AAAA 记录的域名。清空可停用。仍须通过原 NAS 证书验证。")
        .setView(input).setPositiveButton("保存",(d,i)->{
            String s=input.getText().toString().trim();
            if(!s.isEmpty()&&!s.matches("(?i)[a-z0-9-]+(\\.[a-z0-9-]+)+")){a.toast("仅填写域名");return;}
            db(a).edit().putString(k,s).apply();a.refreshCloud(true);
        }).setNegativeButton("取消",null).show();
    }
    static void update(Main a){
        a.perform("检查 NAS 更新目录…",()->{
            int code=new JSONObject(a.link.get("/updates")).getInt("Version");
            if(code<=12)return "NAS 未提供更新版本";
            a.ui.post(()->new AlertDialog.Builder(a).setTitle("有新版客户端 · "+code)
             .setMessage("从当前 NAS 下载更新包并交给系统确认安装。").setNegativeButton("取消",null).setPositiveButton("下载",(d,i)->install(a,code)).show());
            return "";
        },false);
    }
    static void install(Main a,int code){
        if(Build.VERSION.SDK_INT<29){a.toast("请从 NAS 的 Updates 文件夹手动安装");return;}
        a.perform("下载更新中…",()->{
            byte[] bytes=a.link.request("/updates?get="+code,null,0,0);
            File tmp=File.createTempFile("td-",".apk",a.getCacheDir());
            try{
                try(FileOutputStream out=new FileOutputStream(tmp)){out.write(bytes);}
                android.content.pm.PackageManager pm=a.getPackageManager();
                int flags=android.content.pm.PackageManager.GET_SIGNATURES;
                android.content.pm.PackageInfo next=pm.getPackageArchiveInfo(tmp.getPath(),flags);
                if(next==null||!a.getPackageName().equals(next.packageName)||next.getLongVersionCode()!=code||
                   !Arrays.equals(next.signatures,pm.getPackageInfo(a.getPackageName(),flags).signatures))throw new IOException("安装包签名或版本不正确");
                ContentValues v=new ContentValues();String mime="application/vnd.android.package-archive";
                v.put("_display_name","TaoDrive-"+code+".apk");v.put("mime_type",mime);
                ContentResolver cr=a.getContentResolver();Uri u=cr.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,v);
                try(OutputStream out=cr.openOutputStream(u)){out.write(bytes);}
                a.ui.post(()->{try{a.startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(u,mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));}
                catch(Exception ex){a.toast("请打开下载目录确认安装");}});
                return "已保存到下载目录";
            }finally{tmp.delete();}
        },false);
    }
}

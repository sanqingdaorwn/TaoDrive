package cn.taodrive;
import android.app.*;
import android.content.*;
import android.net.Uri;
import android.text.InputType;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.security.SecureRandom;
import java.security.GeneralSecurityException;
import javax.crypto.*;
import javax.crypto.spec.*;
import org.json.*;

final class SafeBox {
    final Main a;Main.Cloud chosen;
    final int limit=32*1024*1024;
    SafeBox(Main a){this.a=a;}
    void menu(){
        new AlertDialog.Builder(a).setTitle("加密保险箱").setItems(new String[]{"导入文件并加密上传","解密并另存到手机"},(d,n)->{
            if(n==0){
                new AlertDialog.Builder(a).setTitle("仅加密本次导入的副本").setMessage("文件上限 32 MiB。文件名可见。手机原件和此前上传的明文仍保留，请检查普通同步范围。忘记密码无法恢复。")
                    .setPositiveButton("选择文件",(b,j)->a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE),71)).setNegativeButton("取消",null).show();
            }else{
                List<Main.Cloud> items=new ArrayList<>();List<String> names=new ArrayList<>();
                for(Main.Cloud f:a.cloud)if(f.name.endsWith(".tdsafe")){items.add(f);names.add(f.name);}
                if(items.isEmpty()){a.toast("尚无保险箱文件");return;}
                new AlertDialog.Builder(a).setTitle("选择要解密的副本").setItems(names.toArray(new String[0]),(b,i)->{
                    chosen=items.get(i);
                    a.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream")
                      .putExtra(Intent.EXTRA_TITLE,chosen.name.substring(0,chosen.name.length()-7)),72);
                }).show();
            }
        }).show();
    }
    void password(Uri u,boolean encrypt){
        Main.Cloud f=chosen;
        if(!encrypt&&f==null){a.toast("请重新选择文件");return;}
        LinearLayout l=a.col(null);a.pad(l,20,8);
        EditText first=new EditText(a),second=new EditText(a);
        for(EditText field:new EditText[]{first,second}){field.setSingleLine();field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);}
        first.setHint("密码（至少 12 位）");l.addView(first);
        if(encrypt){second.setHint("再次输入密码");l.addView(second);}
        new AlertDialog.Builder(a).setTitle(encrypt?"设置保险箱文件密码":"输入文件密码").setView(l)
         .setPositiveButton("确认",(d,i)->{
            String password=first.getText().toString();
            if(password.length()<12||(encrypt&&!second.getText().toString().equals(password))){a.toast("密码过短或两次输入不一致");return;}
            char[] key=password.toCharArray();
            a.perform("处理保险箱文件…",()->{try{return operate(u,f,key,encrypt);}finally{Arrays.fill(key,'\0');}},true);
         }).setNegativeButton("取消",null).show();
    }
    String operate(Uri uri,Main.Cloud f,char[] pass,boolean seal)throws Exception{
        byte[] salt=new byte[16],iv=new byte[12],data;
        if(seal){
            SecureRandom random=new SecureRandom();random.nextBytes(salt);random.nextBytes(iv);
            try(InputStream in=a.getContentResolver().openInputStream(uri);ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] buf=new byte[65536];int n;
                while((n=in.read(buf))!=-1){if(n+out.size()>limit)throw new IOException("文件超过 32 MiB");out.write(buf,0,n);}
                data=out.toByteArray();
            }
        }else{
            if(f.size>limit+48||f.size<48)throw new IOException("文件长度异常");
            data=a.link.request("/file?id="+f.id,null,0,0);
            if(data.length!=f.size||!new String(data,0,4,"US-ASCII").equals("TDS1"))throw new IOException("不支持的保险箱格式");
            System.arraycopy(data,4,salt,0,16);System.arraycopy(data,20,iv,0,12);
        }
        PBEKeySpec spec=new PBEKeySpec(pass,salt,600000,256);
        byte[] key=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        spec.clearPassword();
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(seal?Cipher.ENCRYPT_MODE:Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,iv));
        Arrays.fill(key,(byte)0);
        if(!seal){
            byte[] content;
            try{content=cipher.doFinal(data,32,data.length-32);}catch(GeneralSecurityException e){throw new IOException("密码错误或文件损坏");}
            try(OutputStream out=a.getContentResolver().openOutputStream(uri,"wt")){out.write(content);}
            return "已解密另存";
        }
        byte[] bytes=new byte[48+data.length];
        System.arraycopy("TDS1".getBytes("US-ASCII"),0,bytes,0,4);System.arraycopy(salt,0,bytes,4,16);System.arraycopy(iv,0,bytes,20,12);
        cipher.doFinal(data,0,data.length,bytes,32);
        String id=Link.hex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        String name="private";
        try(android.database.Cursor c=a.getContentResolver().query(uri,new String[]{"_display_name"},null,null,null)){if(c!=null&&c.moveToFirst())name=c.getString(0);}
        String url="/upload?id="+id+"&size="+bytes.length+"&name="+Uri.encode(name+".tdsafe");
        JSONObject reply=new JSONObject(new String(a.link.request(url+"&offset=0",bytes,0,0),"UTF-8"));
        if(!reply.optBoolean("done"))throw new IOException("NAS 未确认归档");
        return "已加密上传，手机原件仍保留";
    }
}

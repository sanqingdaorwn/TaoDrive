package cn.taodrive;
import android.app.*;
import android.app.job.*;
import android.content.*;
import android.content.pm.*;
import android.os.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;
import android.net.Uri;
import android.media.*;
import java.io.*;import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

public class Main extends Activity{
 LinearLayout root,items; TextView state,space;SharedPreferences prefs;Link link;
 ExecutorService worker=Executors.newSingleThreadExecutor();
 static final int INK=0xff163d39,GREEN=0xff087966,PAPER=0xfff0f5f2;
 int dp(int d){return Math.round(d*getResources().getDisplayMetrics().density);}
 GradientDrawable bg(int color,int radius){GradientDrawable g=new GradientDrawable();g.setColor(color);g.setCornerRadius(dp(radius));return g;}
 LinearLayout box(LinearLayout parent,int dir){LinearLayout l=new LinearLayout(this);l.setOrientation(dir);if(parent!=null)parent.addView(l,new LinearLayout.LayoutParams(-1,-2));return l;}
 TextView txt(LinearLayout l,String s,int size,int color){TextView v=new TextView(this);v.setText(s);v.setTextSize(size);v.setTextColor(color);v.setPadding(0,dp(5),0,dp(5));l.addView(v);return v;}
 TextView btn(LinearLayout l,String s,View.OnClickListener action){TextView v=txt(l,s,15,Color.WHITE);v.setGravity(Gravity.CENTER);v.setBackground(bg(GREEN,13));v.setOnClickListener(action);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(l.getOrientation()==0?0:-1,dp(49),l.getOrientation()==0?1:0);p.setMargins(0,dp(6),dp(5),dp(6));v.setLayoutParams(p);return v;}
 void msg(String s){runOnUiThread(()->{if(state!=null)state.setText(s);});}
 interface Work{void run()throws Exception;}
 void async(Work w){worker.execute(()->{try{w.run();}catch(Exception e){msg("未完成 · "+e.getMessage());}});}
 public void onCreate(Bundle b){super.onCreate(b);prefs=getSharedPreferences("vault",0);home();}
 void home(){
 ScrollView sc=new ScrollView(this);sc.setBackgroundColor(PAPER);sc.setOnApplyWindowInsetsListener((v,i)->{v.setPadding(0,i.getSystemWindowInsetTop(),0,i.getSystemWindowInsetBottom());return i;});
 root=box(null,1);root.setPadding(dp(20),dp(20),dp(20),dp(35));sc.addView(root);setContentView(sc);
 txt(root,"TAO   /   P2P 直连",13,GREEN);
 txt(root,"桃夭云盘",30,INK).setTypeface(Typeface.DEFAULT_BOLD);
 LinearLayout card=box(root,1);card.setBackground(bg(INK,22));card.setPadding(dp(20),dp(16),dp(20),dp(18));
 space=txt(card,"我的归档",23,Color.WHITE);state=txt(card,"等待连接",14,0xffbfe5d7);
 if(!prefs.contains("config")){
 state.setText("在 NAS 上运行 TaoDrive.exe，打开 TaoVault 中的 Pair.html。");
 txt(root,"连接你的 NAS",21,INK);txt(root,"扫描电脑屏幕上的一次性二维码。文件传输使用加密连接，归档后保留手机原件。",16,INK);
 btn(root,"扫码配对",v->scan());return;
 }
 try{link=new Link(this,null);}catch(Exception e){msg("请重新配对");}
 LinearLayout row=box(root,0);btn(row,"选择目录",v->choose());btn(row,"立即归档",v->sync());btn(row,"刷新",v->refresh());
 String folder=prefs.getString("folder",null);
 txt(root,folder==null?"尚未选择上传目录":"来源 · "+android.provider.DocumentsContract.getTreeDocumentId(Uri.parse(folder)),14,INK);
 Switch auto=new Switch(this);auto.setText("定期归档 · 仅非计费网络");auto.setTextColor(INK);auto.setChecked(prefs.getBoolean("auto",false));auto.setEnabled(folder!=null);root.addView(auto);
 auto.setOnCheckedChangeListener((v,on)->schedule(on));
 txt(root,"仅处理所选目录第一层。手动归档可用流量。",13,GREEN);
 txt(root,"云端文件",21,INK).setTypeface(Typeface.DEFAULT_BOLD);items=box(root,1);
 btn(root,"重新扫码配对",v->new AlertDialog.Builder(this).setMessage("重新配对将重置本机的目录选择和定期任务。").setPositiveButton("扫码",(d,i)->scan()).setNegativeButton("取消",null).show());
 refresh();
 }
 void schedule(boolean on){JobScheduler j=getSystemService(JobScheduler.class);j.cancel(28);
 if(on){int res=j.schedule(new JobInfo.Builder(28,new ComponentName(this,SyncJob.class)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).setPeriodic(3600000L).setPersisted(true).build());if(res!=JobScheduler.RESULT_SUCCESS){msg("系统未允许后台任务");on=false;}}
 prefs.edit().putBoolean("auto",on).apply();}
 void scan(){if(checkSelfPermission("android.permission.CAMERA")!=0)requestPermissions(new String[]{"android.permission.CAMERA"},7);else startActivityForResult(new Intent(this,Scan.class),1);}
 public void onRequestPermissionsResult(int i,String[] p,int[] r){if(i==7&&r.length>0&&r[0]==0)scan();}
 void choose(){startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(195),2);}
 protected void onActivityResult(int n,int result,Intent data){super.onActivityResult(n,result,data);if(result!=-1||data==null)return;
 if(n==3&&pending!=null){String id=pending;Uri dst=data.getData();async(()->{MessageDigest md=MessageDigest.getInstance("SHA-256");long len=0;JSONArray files=new JSONArray(link.get("/list"));for(int j=0;j<files.length();j++){JSONObject f=files.getJSONObject(j);if(id.equals(f.getString("ID")))len=f.getLong("Size");}if(len==0)throw new IOException("归档不可用");try(OutputStream out=getContentResolver().openOutputStream(dst,"wt")){for(long pos=0;pos<len;){byte[] b=link.request("/file?id="+id,null,pos,(int)Math.min(2097152,len-pos));if(b.length==0)throw new EOFException();out.write(b);md.update(b);pos+=b.length;msg("正在下载 "+pos*100/len+"%");}}if(!id.equals(Link.hex(md.digest())))throw new IOException("下载校验未通过，请重新下载");msg("下载完成，校验通过");});}
 if(n==1){msg("正在验证服务器证书…");async(()->{Link x=new Link(this,data.getStringExtra("qr"));x.pair();runOnUiThread(()->{schedule(false);home();});});}
 if(n==2){try{Uri uri=data.getData();getContentResolver().takePersistableUriPermission(uri,data.getFlags()&3);schedule(false);prefs.edit().putString("folder",uri.toString()).apply();home();}catch(Exception e){msg("无法获得目录权限");}}
 }
 void sync(){if(!prefs.contains("folder")){choose();return;}
 new AlertDialog.Builder(this).setTitle("归档当前目录？").setMessage("会读取第一层所有非空文件，包括视频。可能产生移动流量。请保持应用在前台，中断后可再次归档续传。").setPositiveButton("开始",(d,i)->async(()->{link.sync(this::msg);refresh();})).setNegativeButton("取消",null).show();}
 static String size(long n){return n>=1073741824?String.format(Locale.US,"%.2f GB",n/1073741824d):String.format(Locale.US,"%.1f MB",n/1048576d);}
 void refresh(){msg("正在连接 NAS…");async(()->{JSONArray a=new JSONArray(link.get("/list"));runOnUiThread(()->{
 try{items.removeAllViews();long total=0;for(int i=0;i<a.length();i++){
 JSONObject x=a.getJSONObject(i);String name=x.getString("Name"),id=x.getString("ID");long bytes=x.getLong("Size");total+=bytes;
 LinearLayout l=box(items,1);l.setBackground(bg(Color.WHITE,15));l.setPadding(dp(14),dp(9),dp(9),dp(8));((LinearLayout.LayoutParams)l.getLayoutParams()).bottomMargin=dp(10);
 txt(l,name,16,INK).setTypeface(Typeface.DEFAULT_BOLD);txt(l,size(bytes)+"   ·   "+new java.text.SimpleDateFormat("yyyy.MM.dd HH:mm",Locale.CHINA).format(new Date(x.getLong("When"))),13,GREEN);
 LinearLayout actions=box(l,0);btn(actions,"在线查看",v->preview(id,name,bytes));btn(actions,"另存到手机",v->save(id,name));if(prefs.contains("folder"))btn(actions,"清理本地",v->clean(id,name,bytes)).setBackground(bg(0xff945040,12));
 }
 if(a.length()==0)txt(items,"还没有文件。选好手机目录后，点击「立即归档」。",15,INK);
 space.setText(a.length()+" 个文件   ·   "+size(total));msg("直连中  ·  "+link.host);
 }catch(Exception e){msg(e.toString());}
 });});}
 void clean(String id,String name,long n){new AlertDialog.Builder(this).setTitle("永久删除手机原件？").setMessage(name+"\n\n仅在 NAS 与手机 SHA-256 均匹配时删除。云盘归档保留。若目录仍在 Syncthing 双向同步中，删除可能传播到其他设备。请先退出旧同步并另留备份。").setNegativeButton("保留",null).setPositiveButton("校验并删除",(d,i)->{msg("正在复核两端原件…");async(()->{link.release(id,name,n);msg("已清理手机原件 · 云端保留");});}).show();}
 String pending;
 void save(String id,String name){pending=id;startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE,name),3);}
 void preview(String id,String name,long bytes){
 if(name.toLowerCase(Locale.ROOT).matches(".*\\.(jpg|jpeg|png|webp|heic|gif|bmp)$")){
 if(bytes>32*1024*1024){msg("图片超过 32 MB，请另存查看");return;}
 async(()->{byte[] b=link.request("/file?id="+id,null,0,0);BitmapFactory.Options op=new BitmapFactory.Options();op.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(b,0,b.length,op);op.inJustDecodeBounds=false;op.inSampleSize=1;while(Math.max(op.outWidth,op.outHeight)/op.inSampleSize>2400)op.inSampleSize*=2;
 Bitmap bm=BitmapFactory.decodeByteArray(b,0,b.length,op);if(bm==null)throw new IOException("图片格式不支持");runOnUiThread(()->{ImageView v=new ImageView(this);v.setImageBitmap(bm);v.setAdjustViewBounds(true);new AlertDialog.Builder(this).setView(v).show();});});return;}
 if(!name.toLowerCase(Locale.ROOT).matches(".*\\.(mp4|mov|webm|mkv|m4v|3gp|mp3|m4a|aac|wav|ogg|flac)$")){msg("请另存到手机后打开");return;}
 startActivity(new Intent(this,Player.class).putExtra("id",id).putExtra("size",bytes));}
 protected void onDestroy(){worker.shutdownNow();super.onDestroy();}
}



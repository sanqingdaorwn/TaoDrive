package cn.taodrive;
import android.app.*;
import android.view.*;
import android.widget.*;
import android.media.*;
import android.os.*;
import java.io.*;
public class Player extends Activity implements SurfaceHolder.Callback{
 MediaPlayer p; SeekBar seek;Button toggle;Handler timer=new Handler(Looper.getMainLooper());boolean ready;SurfaceView screen;
 public void onCreate(Bundle b){super.onCreate(b);LinearLayout l=new LinearLayout(this);l.setBackgroundColor(0xff111919);l.setOrientation(1);l.setOnApplyWindowInsetsListener((v,i)->{v.setPadding(0,i.getSystemWindowInsetTop(),0,i.getSystemWindowInsetBottom());return i;});
 FrameLayout area=new FrameLayout(this);screen=new SurfaceView(this);screen.getHolder().addCallback(this);area.addView(screen,new FrameLayout.LayoutParams(-1,-1,17));l.addView(area,new LinearLayout.LayoutParams(-1,0,1));
 seek=new SeekBar(this);l.addView(seek);toggle=new Button(this);toggle.setText("正在缓冲…");l.addView(toggle);setContentView(l);
 toggle.setOnClickListener(v->{if(ready){if(p.isPlaying()){p.pause();toggle.setText("播放");}else{p.start();toggle.setText("暂停");}}});
 seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onProgressChanged(SeekBar s,int i,boolean from){if(from&&ready)p.seekTo(i);}public void onStartTrackingTouch(SeekBar s){}public void onStopTrackingTouch(SeekBar s){}});
 }
 public void surfaceCreated(SurfaceHolder holder){
 try{Link l=new Link(this,null);String path="/file?id="+getIntent().getStringExtra("id");long n=getIntent().getLongExtra("size",0);
 p=new MediaPlayer();p.setDisplay(holder);p.setOnErrorListener((mp,a,b)->{ready=false;toggle.setText("网络异常或格式不支持，请返回重试");return true;});
 p.setDataSource(new MediaDataSource(){long base=-1;byte[] cache=new byte[0];
 public synchronized int readAt(long pos,byte[] out,int offset,int count)throws IOException{if(pos>=n)return -1;if(count==0)return 0;
 if(base<0||pos<base||pos>=base+cache.length){try{cache=l.request(path,null,pos,(int)Math.min(n-pos,1048576));base=pos;}catch(Exception e){throw new IOException(e);}}
 int x=(int)(pos-base),k=Math.min(count,cache.length-x);System.arraycopy(cache,x,out,offset,k);return k;}
 public long getSize(){return n;}public void close(){}});
 p.setOnPreparedListener(mp->{ready=true;seek.setMax(mp.getDuration());toggle.setText("暂停");mp.start();
 int w=mp.getVideoWidth(),h=mp.getVideoHeight();View area=(View)screen.getParent();if(w>0&&h>0){float r=Math.min((float)area.getWidth()/w,(float)area.getHeight()/h);screen.setLayoutParams(new FrameLayout.LayoutParams((int)(w*r),(int)(h*r),17));}
 timer.post(new Runnable(){public void run(){if(ready){if(!seek.isPressed())seek.setProgress(p.getCurrentPosition());timer.postDelayed(this,600);}}});});
 p.setOnCompletionListener(mp->toggle.setText("重新播放"));p.prepareAsync();
 }catch(Exception e){toggle.setText("无法打开，请返回重试");}}
 public void surfaceChanged(SurfaceHolder h,int f,int w,int y){}
 public void surfaceDestroyed(SurfaceHolder h){ready=false;timer.removeCallbacksAndMessages(null);if(p!=null){p.release();p=null;}}
}

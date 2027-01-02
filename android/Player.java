package cn.taodrive;

import android.app.Activity;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import java.io.IOException;
import android.content.*;
import android.graphics.*;
import android.media.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** The queue contains only the current filtered view, never media bytes or an oversized Intent. */
public final class Player extends DriveUi implements TextureView.SurfaceTextureListener {
    static final class Clip {
        final String id,name;final long size;
        Clip(String id,String name,long size){this.id=id;this.name=name;this.size=size;}
    }
    static final class Queue {
        final String token=UUID.randomUUID().toString();
        final ArrayList<Clip> clips=new ArrayList<>();
    }
    private static volatile Queue pending;
    static void open(Main owner,List<Object> rows,Main.Cloud first,int request){
        Queue q=new Queue();
        int index=-1;
        for(Object o:rows)if(o instanceof Main.Cloud){
            Main.Cloud f=(Main.Cloud)o;
            if(f.kind!=first.kind||f.expiresAt!=0)continue;
            if(f.id.equals(first.id))index=q.clips.size();
            q.clips.add(new Clip(f.id,f.name,f.size));
        }
        if(index<0){owner.toast("文件已变动，请刷新归档");return;}
        pending=q;
        owner.startActivityForResult(new Intent(owner,Player.class).putExtra("queue",q.token)
            .putExtra("pin",owner.link.pin).putExtra("video",first.kind==Groups.VIDEO)
            .putExtra("index",index).putExtra("id",first.id).putExtra("name",first.name).putExtra("size",first.size),request);
    }

    final Handler ui=new Handler(Looper.getMainLooper());
    final HandlerThread mediaThread=new HandlerThread("TaoDrive-player");
    Handler media;
    Queue queue;
    PlayerPages pages;
    int index,duration,position,videoW,videoH;
    boolean video,active,surfaceReady,ready,dragging,playing,completed,paused,error;
    volatile int generation;
    LinearLayout topBar,bottomBar;
    boolean immersive;
    int height,mode;
    boolean playlistOpen;
    // Continue and repeat are opt-in for this playback session only.
    final Runnable advance=()->{
        if(!active||!ready||!completed||error||playlistOpen||pages.motion!=null||pages.offset!=0)return;
        if(mode==2)togglePlay();
        else if(mode==1&&index+1<queue.clips.size())step(1);
    };
    String modeName(){return mode==1?"顺序连播":mode==2?"单条循环":"播完停止";}
    void playlist(){
        if(queue==null||pages.motion!=null||playlistOpen)return;
        ui.removeCallbacks(advance);
        playlistOpen=true;
        int count=queue.clips.size();
        String[] rows=new String[count];
        for(int i=0;i<count;i++)rows[i]=(i+1)+"  "+queue.clips.get(i).name;
        android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(this)
            .setTitle("播放列表  ·  "+modeName())
            .setSingleChoiceItems(rows,index,(d,i)->{
                d.dismiss();
                if(!active||i==index)return;
                pages.reset();
                if(Math.abs(i-index)==1)step(i-index);
                else{pages.incoming=null;pages.incomingId="";switchClip(i-index);pages.bind();}
            }).setNegativeButton("关闭",null).setNeutralButton("播放方式",(d,i)->chooseMode()).create();
        dialog.setOnDismissListener(d->{playlistOpen=false;});
        dialog.show();
        dialog.getListView().setSelection(Math.max(0,index-2));
    }
    void chooseMode(){
        ui.removeCallbacks(advance);
        android.app.AlertDialog dlg=new android.app.AlertDialog.Builder(this).setTitle("仅本次播放 · 连播会使用网络")
            .setSingleChoiceItems(new String[]{"播完停止","按列表连播至末尾","单条循环"},mode,(d,i)->{
                mode=i;d.dismiss();updateCounter();
                if(completed&&mode!=0)ui.postDelayed(advance,500);
            }).setNegativeButton("取消",null).create();
        dlg.show();
    }
    void updateCounter(){
        counter.setText("列表 "+(index+1)+"/"+queue.clips.size()+"  ▾   ·   "+modeName()+"  ·  "+size(clip().size));
    }
    float speed=1f;
    TextView speedKey,qualityKey;
    final Runnable hideTip=()->{if(ready&&!error&&playing)message(video?"":"正在播放音频");};
    int layoutFlags(){return View.SYSTEM_UI_FLAG_LAYOUT_STABLE|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;}
    void full(boolean on){
        immersive=on;
        WindowMotion.bars(topBar,bottomBar,!on);
        getWindow().getDecorView().setSystemUiVisibility(layoutFlags()|(on?View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY:0));
        if(Build.VERSION.SDK_INT>=30){
            WindowInsetsController controller=getWindow().getInsetsController();
            if(controller!=null){
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                if(on)controller.hide(WindowInsets.Type.systemBars());else controller.show(WindowInsets.Type.systemBars());
            }
        }
        area.post(this::fit);
    }
    public void onBackPressed(){if(immersive)full(false);else super.onBackPressed();}
    boolean wide(){return getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE;}
    void orientationLabels(){
        if(orientationKey==null)return;
        orientationKey.setText(wide()?"竖屏":"横屏");
        int mode=getRequestedOrientation();
        lockKey.setText(mode==ActivityInfo.SCREEN_ORIENTATION_USER||mode==ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED?"锁定":"自动");
        if(tip!=null)tip.setVisibility(wide()?View.GONE:View.VISIBLE);
    }
    void rotate(){
        pages.reset();
        boolean horizontal=!wide();
        setRequestedOrientation(horizontal?ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE:ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
        full(horizontal);orientationLabels();
    }
    void rotationLock(){
        int mode=getRequestedOrientation();
        boolean auto=mode==ActivityInfo.SCREEN_ORIENTATION_USER||mode==ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
        setRequestedOrientation(auto?ActivityInfo.SCREEN_ORIENTATION_LOCKED:ActivityInfo.SCREEN_ORIENTATION_USER);
        orientationLabels();flash(auto?"已锁定当前方向":"跟随系统旋转");
    }
    public void onConfigurationChanged(Configuration next){
        super.onConfigurationChanged(next);
        if(pages==null)return;
        pages.reset();orientationLabels();full(immersive);
    }
    void speedMenu(){
        final float[] choices={.5f,.75f,1f,1.25f,1.5f,2f};
        new android.app.AlertDialog.Builder(this).setTitle("播放速度").setItems(new String[]{"0.5×","0.75×","1×","1.25×","1.5×","2×"},(d,i)->{
            speed=choices[i];speedKey.setText(speed+"×");int ticket=generation;
            if(ready)media.post(()->{
                if(ticket!=generation||player==null)return;
                try{boolean resume=player.isPlaying();player.setPlaybackParams(player.getPlaybackParams().setSpeed(speed));if(!resume)player.pause();}
                catch(Exception e){post(ticket,()->{speed=1;speedKey.setText("1×");toast("此解码器不支持倍速");});}
            });
        }).show();
    }
    void qualityMenu(){
        new android.app.AlertDialog.Builder(this).setTitle("画质 · 首次转码需等待 NAS 处理")
            .setItems(new String[]{"原画","1080P","720P","480P"},(d,i)->{
                height=new int[]{0,1080,720,480}[i];qualityKey.setText(height==0?"原画":height+"P");load();
            }).show();
    }
    void jump(int offset){
        if(!ready)return;
        ui.removeCallbacks(advance);
        int at=Math.min(Math.max(0,position+offset),Math.max(0,duration-100)),ticket=generation;
        position=at;seek.setProgress(at);completed=false;
        media.post(()->{if(ticket==generation&&player!=null)try{player.seekTo(at,MediaPlayer.SEEK_CLOSEST);}catch(Exception ignored){}});
        flash(offset>0?"快进 10 秒":"后退 10 秒");
    }
    void flash(String text){message(text);ui.removeCallbacks(hideTip);ui.postDelayed(hideTip,850);}
    void gestures(){
        android.media.AudioManager am=getSystemService(android.media.AudioManager.class);
        GestureDetector taps=new GestureDetector(this,new GestureDetector.SimpleOnGestureListener(){
            public boolean onDown(MotionEvent e){return true;}
            public boolean onSingleTapConfirmed(MotionEvent e){if(immersive)full(false);else togglePlay();return true;}
            public boolean onDoubleTap(MotionEvent e){jump(e.getX()<area.getWidth()/2f?-10000:10000);return true;}
        });
        area.setOnTouchListener(new View.OnTouchListener(){
            float x,y,light;int volume,max;boolean vertical,multi,horizontal;
            VelocityTracker speed;
            public boolean onTouch(View v,MotionEvent ev){
                if(pages.motion!=null)return true;
                if(ev.getActionMasked()==MotionEvent.ACTION_DOWN){
                    if(speed!=null)speed.recycle();
                    speed=VelocityTracker.obtain();
                }
                if(speed!=null)speed.addMovement(ev);
                if(ev.getActionMasked()==MotionEvent.ACTION_DOWN)ui.removeCallbacks(advance);
                taps.onTouchEvent(ev);
                float dx=ev.getX()-x,dy=ev.getY()-y;
                switch(ev.getActionMasked()){
                    case MotionEvent.ACTION_DOWN:
                        x=ev.getX();y=ev.getY();horizontal=vertical=multi=false;light=getWindow().getAttributes().screenBrightness;
                        if(light<0)light=android.provider.Settings.System.getInt(getContentResolver(),"screen_brightness",128)/255f;
                        volume=am.getStreamVolume(3);max=am.getStreamMaxVolume(3);break;
                    case MotionEvent.ACTION_POINTER_DOWN:multi=true;pages.reset();break;
                    case MotionEvent.ACTION_MOVE:
                        if(multi)break;
                        if(!vertical&&!horizontal){
                            if(Math.abs(dx)>dp(10)&&Math.abs(dx)>1.2f*Math.abs(dy))horizontal=true;
                            else if(Math.abs(dy)>dp(20)&&Math.abs(dy)>1.3f*Math.abs(dx))vertical=true;
                        }
                        if(horizontal){pages.drag(dx);break;}
                        if(vertical){
                            float amount=-dy/Math.max(1,v.getHeight())*1.25f;
                            if(x<v.getWidth()/2f){
                                WindowManager.LayoutParams lp=getWindow().getAttributes();
                                lp.screenBrightness=Math.max(.03f,Math.min(1f,light+amount));getWindow().setAttributes(lp);
                                flash("亮度 "+Math.round(lp.screenBrightness*100)+"%");
                            }else{
                                int level=Math.min(max,Math.max(0,Math.round(volume+amount*max)));
                                try{am.setStreamVolume(3,level,0);flash("音量 "+level+" / "+max);}catch(SecurityException ignored){}
                            }
                        }
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        float velocity=0;
                        if(speed!=null){speed.computeCurrentVelocity(1000);velocity=speed.getXVelocity();speed.recycle();speed=null;}
                        if(horizontal&&!multi)pages.release(velocity,ev.getActionMasked()==MotionEvent.ACTION_CANCEL);
                        horizontal=false;break;
                }
                return true;
            }
        });
    }
    volatile RemoteMedia source;
    volatile MediaRead preparation;
    java.util.concurrent.Future<?> preparing;
    final java.util.concurrent.ExecutorService conversions=java.util.concurrent.Executors.newSingleThreadExecutor();
    boolean transitioning;
    int networkRetries;
    final Runnable attemptAgain=()->{if(active&&error&&surfaceReady&&pages.motion==null)load();};
    void revealScreen(){
        if(poster.getVisibility()!=View.VISIBLE||transitioning||error)return;
        transitioning=true;
        int shown=generation;
        poster.animate().alpha(0).setDuration(145).withEndAction(()->{
            if(generation==shown){poster.setVisibility(View.GONE);transitioning=false;}
        }).start();
    }
    void prepareClip(Clip item,int ticket,int quality,java.util.function.LongConsumer start){
        if(quality==0){start.accept(item.size);return;}
        message("NAS 正在准备 "+quality+"P 副本…\n可点原画直接播放");
        MediaRead poll=new MediaRead(0,8000,false);preparation=poll;
        preparing=conversions.submit(()->{
            try{
                int errors=0;
                while(ticket==generation){
                    poll.checkOpen();
                    String path="/stream?id="+item.id+"&h="+quality+"&prepare=1";
                    byte[] data;
                    try{data=link.request(path,null,0,0,poll);errors=0;}
                    catch(IOException transientError){
                        poll.checkOpen();
                        if(++errors>2)throw transientError;
                        post(ticket,()->message("正在重新连接转码任务…"));
                        Thread.sleep(1000);continue;
                    }
                    JSONObject response=new JSONObject(new String(data,"UTF-8"));
                    long bytes=response.getLong("Size");
                    if(bytes<0)throw new IOException("转码失败");
                    if(bytes>0){if(ticket==generation)start.accept(bytes);return;}
                    long done=Math.max(0,response.optLong("Through")),total=response.optLong("Duration");
                    String progress=response.optBoolean("Queued")?"正在排队":total>0?
                        Math.min(99L,done*100/total)+"%":done>0?"已处理 "+VideoCovers.time(done):"正在准备";
                    post(ticket,()->message("NAS 转码 "+quality+"P  ·  "+progress+"\n可点原画直接播放"));
                    Thread.sleep(1250);
                }
            }catch(Exception e){post(ticket,()->{
                failed(ticket);
                post(ticket,()->message("当前画质暂时不可用\n可切换原画，或点按重试"));
            });}
        });
    }
    MediaPlayer player; // touched only on the media thread
    Link link;
    FrameLayout area;
    TextureView screen;
    Surface textureSurface;
    TextView orientationKey,lockKey;
    ImageView poster;
    TextView title,counter,status,play,previous,next,elapsed,end,tip;
    SeekBar seek;
    Clip clip(){return queue.clips.get(index);}
    String key(){return link.pin+"-"+clip().id;}
    String clock(int ms){return VideoCovers.time(ms);}
    public void onCreate(Bundle state){
        super.onCreate(state);
        Intent in=getIntent();
        try{
            link=new Link(this,null);
            if(!link.pin.equals(in.getStringExtra("pin")))throw new IllegalStateException();
        }catch(Exception e){toast("配对信息已变更，请重新打开");finish();return;}
        queue=pending;
        video=in.getBooleanExtra("video",true);
        if(queue==null||!queue.token.equals(in.getStringExtra("queue"))){
            queue=new Queue();
            Bundle current=state==null?in.getExtras():state;
            queue.clips.add(new Clip(current.getString("id"),current.getString("name"),current.getLong("size")));
        }else index=state==null?in.getIntExtra("index",0):state.getInt("index");
        position=state==null?resumeAt():state.getInt("position");
        paused=state!=null&&state.getBoolean("paused");
        if(state!=null){mode=state.getInt("mode");speed=state.getFloat("speed",1f);height=state.getInt("height");}
        getWindow().setStatusBarColor(0xff101b1b);getWindow().setNavigationBarColor(0xff101b1b);
        mediaThread.start();media=new Handler(mediaThread.getLooper());
        getWindow().getDecorView().setSystemUiVisibility(layoutFlags());
        FrameLayout page=new FrameLayout(this);page.setBackgroundColor(Color.BLACK);
        LinearLayout top=row(null);pad(top,10,4);WindowMotion.overlay(top,true);
        control(top,"返回",v->finish());
        LinearLayout center=col(top);weight(center);pad(center,6,3);
        title=shortText(bold(center,"",16,Color.WHITE));title.setGravity(Gravity.CENTER);
        gap(center,3);counter=txt(center,"",12,0xffaeccc4);counter.setGravity(Gravity.CENTER);
        counter.setSingleLine();counter.setEllipsize(android.text.TextUtils.TruncateAt.END);
        asButton(center);center.setOnClickListener(v->playlist());center.setContentDescription("查看播放列表和播放方式");
        control(top,"更多",v->{result(true);finish();});
        area=new FrameLayout(this);area.setBackgroundColor(Color.BLACK);
        page.addView(area,new FrameLayout.LayoutParams(MATCH,MATCH));
        pages=new PlayerPages(this);
        screen=new TextureView(this);screen.setSurfaceTextureListener(this);
        pages.center.addView(screen,new FrameLayout.LayoutParams(MATCH,MATCH,Gravity.CENTER));
        poster=new ImageView(this);poster.setScaleType(ImageView.ScaleType.FIT_CENTER);poster.setBackgroundColor(Color.BLACK);
        pages.center.addView(poster,new FrameLayout.LayoutParams(MATCH,MATCH,Gravity.CENTER));
        status=txt(null,"正在缓冲…",14,Color.WHITE);status.setGravity(Gravity.CENTER);pad(status,14,10);
        status.setBackground(bg(0xaa172421,12));
        pages.center.addView(status,new FrameLayout.LayoutParams(WRAP,WRAP,Gravity.CENTER));
        area.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->fit());
        gestures();
        LinearLayout controls=col(null);pad(controls,14,7);WindowMotion.overlay(controls,false);
        page.addView(top,new FrameLayout.LayoutParams(MATCH,WRAP,Gravity.TOP));
        page.addView(controls,new FrameLayout.LayoutParams(MATCH,WRAP,Gravity.BOTTOM));
        // System bars affect the hit targets, never the decoded picture.
        page.setOnApplyWindowInsetsListener((v,i)->{
            int l=i.getStableInsetLeft(),t=i.getStableInsetTop(),r=i.getStableInsetRight(),b=i.getStableInsetBottom();
            if(Build.VERSION.SDK_INT>=30){
                android.graphics.Insets safe=i.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                l=safe.left;t=safe.top;r=safe.right;b=safe.bottom;
            }
            top.setPadding(l+dp(10),t+dp(4),r+dp(10),dp(4));
            controls.setPadding(l+dp(14),dp(7),r+dp(14),b+dp(7));return i;
        });
        topBar=top;bottomBar=controls;
        LinearLayout extra=strip(controls);extra.setBackground(bg(0xff233133,17));
        speedKey=control(extra,"1×",v->speedMenu());weight(speedKey);
        if(video){
            qualityKey=control(extra,"原画",v->qualityMenu());weight(qualityKey);
            orientationKey=control(extra,"横屏",v->rotate());weight(orientationKey);
            lockKey=control(extra,"锁定",v->rotationLock());weight(lockKey);
            TextView btn=control(extra,"全屏",v->full(true));weight(btn);
            for(int k=0;k<extra.getChildCount();k++){
                TextView key=(TextView)extra.getChildAt(k);key.setTextSize(13);pad(key,1,4);
                key.setSingleLine();key.setMinWidth(dp(60));key.setTextSize(14);
            }
        }
        gap(controls,6);tip=txt(controls,"",13,0xffbfd0cb);tip.setGravity(Gravity.CENTER);tip.setSingleLine();tip.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout line=row(controls);
        elapsed=txt(line,"00:00",13,Color.WHITE);elapsed.setFontFeatureSettings("tnum");
        seek=new SeekBar(this);seek.setContentDescription("播放进度");line.addView(seek,params(0,48));weight(seek);
        seek.setProgressTintList(android.content.res.ColorStateList.valueOf(0xff62dcb8));
        seek.setThumbTintList(android.content.res.ColorStateList.valueOf(0xff62dcb8));
        end=txt(line,"00:00",13,Color.WHITE);end.setFontFeatureSettings("tnum");
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar s,int value,boolean user){if(user)elapsed.setText(clock(value));}
            public void onStartTrackingTouch(SeekBar s){dragging=true;ui.removeCallbacks(advance);}
            public void onStopTrackingTouch(SeekBar s){
                dragging=false;if(!ready)return;
                int target=position=s.getProgress(),ticket=generation;
                completed=false;
                media.post(()->{if(ticket==generation&&player!=null)try{player.seekTo(target,MediaPlayer.SEEK_CLOSEST_SYNC);}catch(Exception ignored){}});
            }
        });
        LinearLayout bar=row(controls);
        previous=control(bar,video?"上一个":"上一首",v->step(-1));weight(previous);
        play=control(bar,"缓冲中",v->togglePlay());weight(play);play.setBackground(touch(0xff86e5cb,24));play.setTextColor(0xff103932);play.setTextSize(16);
        next=control(bar,video?"下一个":"下一首",v->step(1));weight(next);
        setContentView(page);labels();orientationLabels();pages.bind();
        speedKey.setText(speed==1?"1×":speed+"×");
        if(qualityKey!=null)qualityKey.setText(height==0?"原画":height+"P");
        if(state!=null&&state.getBoolean("immersive"))full(true);
    }
    TextView control(LinearLayout p,String s,View.OnClickListener f){
        TextView b=action(p,s,f);b.setTextColor(0xffb2f2df);pad(b,9,8);return b;
    }
    void labels(){
        title.setText(clip().name);
        updateCounter();
        previous.setEnabled(index>0);next.setEnabled(index+1<queue.clips.size());
        previous.setAlpha(previous.isEnabled()?1:.35f);next.setAlpha(next.isEnabled()?1:.35f);
        tip.setText(queue.clips.size()>1?"左右滑动切换 · 双击跳转 · 左亮度右音量":"轻点画面播放或暂停");
        result(false);
    }
    void result(boolean more){
        setResult(Activity.RESULT_OK,new Intent().putExtra("played",clip().id).putExtra("video",video).putExtra("more",more));
    }
    void step(int delta){
        int target=index+delta;
        if(target<0||target>=queue.clips.size()){toast(delta<0?"已经是第一个":"已经是最后一个");return;}
        pages.settle(delta);
    }
    void switchClip(int delta){
        remember();networkRetries=0;index+=delta;paused=false;position=resumeAt();labels();load();
    }
    void fit(){
        if(videoW<=0||videoH<=0||area.getWidth()==0||area.getHeight()==0)return;
        float ratio=Math.min(area.getWidth()/(float)videoW,area.getHeight()/(float)videoH);
        int w=Math.max(1,Math.round(videoW*ratio)),h=Math.max(1,Math.round(videoH*ratio));
        if(screen.getWidth()!=w||screen.getHeight()!=h)screen.setLayoutParams(new FrameLayout.LayoutParams(w,h,Gravity.CENTER));
    }
    void message(String msg){status.setText(msg);status.setVisibility(msg.isEmpty()?View.GONE:View.VISIBLE);}
    void state(boolean now){
        playing=now;area.setKeepScreenOn(now);
        play.setText(now?"暂停":completed?"重播":"播放");
        message(video?(now?"":completed?"播放完毕":"已暂停"):(now?"正在播放音频":"已暂停"));
    }
    void togglePlay(){
        ui.removeCallbacks(advance);
        if(error){networkRetries=0;paused=false;load();return;}
        if(!ready)return;
        int ticket=generation;
        boolean start=!playing,replay=completed;
        paused=!start;completed=false;state(start);
        media.post(()->{
            if(ticket!=generation||player==null)return;
            try{if(replay)player.seekTo(0);if(start)player.start();else player.pause();}
            catch(Exception e){failed(ticket);}
        });
    }
    void failed(int ticket){
        ui.post(()->{
            if(ticket!=generation)return;
            error=true;ready=playing=false;seek.setEnabled(false);play.setText("重试");area.setKeepScreenOn(false);
            message("网络异常或手机不支持此格式\n点按重试，也可以左右滑动切换");
        });
    }
    void post(int ticket,Runnable action){ui.post(()->{if(ticket==generation)action.run();});}
    void sample(int ticket,MediaPlayer mp){
        if(ticket!=generation||mp!=player)return;
        try{
            int pos=mp.getCurrentPosition();
            post(ticket,()->{if(!dragging&&!completed&&ready){if(pos>position+300)networkRetries=0;position=pos;elapsed.setText(clock(pos));seek.setProgress(pos);}});
            media.postDelayed(()->sample(ticket,mp),500);
        }catch(Exception ignored){}
    }
    void captureFrame(int ticket,String key){
        if(ticket!=generation||!active||!surfaceReady||videoW<=0||videoH<=0||error)return;
        float scale=352f/Math.max(videoW,videoH);
        final long ms=duration;
        try{
            Bitmap frame=screen.getBitmap(Math.max(1,Math.round(videoW*scale)),Math.max(1,Math.round(videoH*scale)));
            if(frame!=null)media.post(()->VideoCovers.fromPlayback(getApplicationContext(),key,frame,ms));
        }catch(RuntimeException|OutOfMemoryError ignored){}
    }
    void load(){
        if(!active||!surfaceReady)return;
        stopStream();
        int ticket=generation;
        final Clip item=clip();
        final int resume=position;final int quality=height;
        final boolean start=!paused;
        videoW=videoH=duration=0;completed=error=dragging=false;
        seek.setEnabled(false);seek.setProgress(0);elapsed.setText(clock(resume));end.setText("–:––");
        play.setText("缓冲中");message("正在缓冲…");
        poster.animate().cancel();transitioning=false;poster.setAlpha(1f);
        Bitmap quick=item.id.equals(pages.incomingId)?pages.incoming:null;
        if(quick==null)quick=VideoCovers.rendered.get(key());
        poster.setImageBitmap(quick);poster.setVisibility(View.VISIBLE);seek.setSecondaryProgress(0);
        final Surface surface=textureSurface;
        final String key=link.pin+"-"+item.id;
        if(video&&quick==null)pages.background.submit(()->{
            Bitmap bmp=CloudThumbs.readVideo(this,key);
            if(bmp!=null)post(ticket,()->{if(!ready&&poster.getVisibility()==View.VISIBLE)poster.setImageBitmap(bmp);});
        });
        prepareClip(item,ticket,quality,bytes->media.post(()->{
            if(ticket!=generation)return;
            try{
                RemoteMedia src=new RemoteMedia(link,item.id,bytes,false).variant(item.id,quality);source=src;
                if(ticket!=generation){src.close();return;}
                MediaPlayer mp=player=new MediaPlayer();
                mp.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(video?AudioAttributes.CONTENT_TYPE_MOVIE:AudioAttributes.CONTENT_TYPE_MUSIC).build());
                mp.setSurface(surface);
                mp.setOnErrorListener((p,a,b)->{
                    if(b==MediaPlayer.MEDIA_ERROR_IO||b==MediaPlayer.MEDIA_ERROR_TIMED_OUT){
                        post(ticket,()->{
                            if(!active||error)return;
                            if(networkRetries++==0&&!paused){
                                error=true;ready=playing=false;area.setKeepScreenOn(false);
                                play.setText("重试");message("网络暂时中断，正在接续播放…");
                                ui.postDelayed(attemptAgain,1300);
                            }else failed(ticket);
                        });
                    }else failed(ticket);
                    return true;
                });
                mp.setOnBufferingUpdateListener((p,pct)->post(ticket,()->{
                    if(ready)seek.setSecondaryProgress((int)((long)duration*Math.max(0,Math.min(pct,100))/100));
                }));
                mp.setOnVideoSizeChangedListener((p,w,h)->post(ticket,()->{videoW=w;videoH=h;fit();}));
                mp.setOnInfoListener((p,what,arg)->{
                    post(ticket,()->{
                        if(error)return;
                        if(what==MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START){
                            revealScreen();
                            if(video&&poster.getDrawable()==null)ui.postDelayed(()->captureFrame(ticket,key),450);
                        }
                        if(what==MediaPlayer.MEDIA_INFO_BUFFERING_START&&playing)message("正在缓冲 · "+link.route());
                        if(what==MediaPlayer.MEDIA_INFO_BUFFERING_END&&playing)message(video?"":"正在播放音频");
                    });
                    return false;
                });
                mp.setOnCompletionListener(p->post(ticket,()->{
                    if(error)return;
                    completed=true;paused=true;position=0;elapsed.setText(clock(duration));seek.setProgress(duration);state(false);remember();
                    if(mode==2||mode==1&&index+1<queue.clips.size()){
                        message(mode==2?"即将重复播放":"即将播放下一条");
                        ui.removeCallbacks(advance);ui.postDelayed(advance,850);
                    }
                }));
                mp.setOnPreparedListener(p->{
                    if(ticket!=generation||p!=player)return;
                    try{
                        int d=Math.max(0,p.getDuration()),w=p.getVideoWidth(),h=p.getVideoHeight();
                        int at=resume>0&&resume<d-1500?resume:0;
                        if(at>0)p.seekTo(at,MediaPlayer.SEEK_CLOSEST_SYNC);
                        if(start)p.start();
                        if(speed!=1)try{p.setPlaybackParams(p.getPlaybackParams().setSpeed(speed));if(!start)p.pause();}catch(Exception ignored){}
                        post(ticket,()->{
                            ready=true;duration=d;position=at;videoW=w;videoH=h;fit();
                            if(video)VideoCovers.remember(key,d);
                            seek.setMax(Math.max(1,d));seek.setEnabled(d>0);seek.setProgress(at);end.setText(clock(d));
                            state(start);
                            if(at>0)tip.setText("从 "+clock(at)+" 继续播放  ·  拖动进度条可回到开头");
                            if(!video)poster.setVisibility(View.GONE);
                        });
                        sample(ticket,p);
                    }catch(Exception e){failed(ticket);}
                });
                mp.setDataSource(src);
                if(ticket==generation)mp.prepareAsync();
            }catch(Exception e){failed(ticket);}
        }));
    }
    void stopStream(){
        ui.removeCallbacks(advance);ui.removeCallbacks(hideTip);ui.removeCallbacks(attemptAgain);
        generation++;
        ready=playing=false;
        if(area!=null)area.setKeepScreenOn(false);
        MediaRead previous=preparation;preparation=null;if(previous!=null)previous.cancel();
        if(preparing!=null){preparing.cancel(true);preparing=null;}
        RemoteMedia old=source;if(old!=null)old.cancel();
        if(media!=null)media.post(()->{
            RemoteMedia src=source;source=null;
            if(src!=null)src.close();
            if(player!=null){player.release();player=null;}
        });
    }
    int resumeAt(){
        if(!video)return 0;
        PlaybackHistory.Mark m=PlaybackHistory.load(this,link).get(clip().id);
        return m==null?0:m.at;
    }
    void remember(){
        if(!video||link==null||queue==null||duration<=0)return;
        PlaybackHistory.save(this,link,clip().id,position,duration,completed);
    }
    protected void onResume(){
        super.onResume();
        if(Privacy.enabled(this)&&((Privacy)getApplication()).locked)return;
        active=true;if(surfaceReady)load();
    }
    protected void onPause(){active=false;if(pages!=null)pages.reset();remember();stopStream();super.onPause();}
    protected void onSaveInstanceState(Bundle out){
        super.onSaveInstanceState(out);
        if(queue==null)return;
        out.putInt("mode",mode);out.putFloat("speed",speed);out.putInt("height",height);out.putBoolean("immersive",immersive);
        out.putInt("index",index);out.putInt("position",position);out.putBoolean("paused",paused);
        out.putString("id",clip().id);out.putString("name",clip().name);out.putLong("size",clip().size);
    }
    public void onSurfaceTextureAvailable(SurfaceTexture texture,int width,int height){
        textureSurface=new Surface(texture);surfaceReady=true;if(active)load();
    }
    public void onSurfaceTextureSizeChanged(SurfaceTexture texture,int w,int h){fit();}
    public void onSurfaceTextureUpdated(SurfaceTexture texture){
        if(ready&&video&&poster.getVisibility()==View.VISIBLE)revealScreen();
    }
    public boolean onSurfaceTextureDestroyed(SurfaceTexture texture){
        surfaceReady=false;stopStream();releaseSurface();return true;
    }
    void releaseSurface(){
        Surface old=textureSurface;textureSurface=null;
        if(old!=null&&(media==null||!media.post(old::release)))old.release();
    }
    protected void onDestroy(){
        stopStream();ui.removeCallbacksAndMessages(null);
        if(pages!=null)pages.close();
        conversions.shutdownNow();
        if(screen!=null)screen.setSurfaceTextureListener(null);
        releaseSurface();
        if(media!=null)mediaThread.quitSafely();
        if(isFinishing()&&pending==queue)pending=null;
        super.onDestroy();
    }
}

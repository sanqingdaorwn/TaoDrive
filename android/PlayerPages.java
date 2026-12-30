package cn.taodrive;

import android.animation.*;
import android.graphics.*;
import android.view.*;
import android.view.animation.DecelerateInterpolator;
import android.widget.*;
import java.util.concurrent.*;

/** One live decoder. The adjacent pages need only their small covers. */
final class PlayerPages {
    final Player p;
    final FrameLayout center;
    final Side left,right;
    final ExecutorService background=Executors.newFixedThreadPool(2);
    ValueAnimator motion;
    float offset;
    Bitmap incoming;
    String incomingId="";
    boolean closed;
    final class Side {
        final FrameLayout page;
        final ImageView picture;
        final TextView label;
        String id="";
        Future<?> fetch;
        Bitmap cover;
        Side(){
            page=new FrameLayout(p);page.setBackgroundColor(Color.BLACK);
            picture=new ImageView(p);picture.setScaleType(ImageView.ScaleType.FIT_CENTER);
            page.addView(picture,new FrameLayout.LayoutParams(-1,-1));
            label=p.shortText(p.txt(null,"",14,Color.WHITE));label.setGravity(Gravity.CENTER);
            p.pad(label,16,10);label.setBackgroundColor(0x85111e1d);
            page.addView(label,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
            p.area.addView(page,new FrameLayout.LayoutParams(-1,-1));
            page.setVisibility(View.INVISIBLE);
        }
        void bind(int index){
            if(fetch!=null)fetch.cancel(true);
            id="";cover=null;picture.setImageDrawable(null);
            if(index<0||index>=p.queue.clips.size())return;
            Player.Clip target=p.queue.clips.get(index);
            id=target.id;
            String key=p.link.pin+"-"+id;
            label.setText((p.video?"▶  ":"♫  ")+target.name);
            if(!p.video||closed)return;
            cover=VideoCovers.rendered.get(key);
            if(cover!=null){picture.setImageBitmap(cover);return;}
            fetch=background.submit(()->{
                try{
                    Bitmap thumb=CloudThumbs.readVideo(p,key);
                    if(thumb==null&&!Thread.currentThread().isInterrupted()&&p.link.current()){
                        byte[] bytes=p.link.request("/thumb?id="+target.id+"&poster=1",null,0,0);
                        Library.check();
                        thumb=CloudThumbs.decode(bytes,448);
                        if(thumb!=null)VideoCovers.cachePoster(p,key,thumb);
                    }
                    Bitmap image=thumb;
                    if(image!=null&&!Thread.currentThread().isInterrupted())p.ui.post(()->{
                        if(!closed&&id.equals(target.id)){cover=image;picture.setImageBitmap(image);}
                    });
                }catch(Exception|OutOfMemoryError ignored){}
            });
        }
    }
    PlayerPages(Player player){
        p=player;
        left=new Side();right=new Side();
        center=new FrameLayout(p);center.setBackgroundColor(Color.BLACK);
        p.area.addView(center,new FrameLayout.LayoutParams(-1,-1));
    }
    void bind(){left.bind(p.index-1);right.bind(p.index+1);move(0);}
    boolean available(int direction){return p.index+direction>=0&&p.index+direction<p.queue.clips.size();}
    void move(float x){
        int w=p.area.getWidth();
        offset=x;
        center.setTranslationX(x);
        left.page.setTranslationX(x-w);
        right.page.setTranslationX(x+w);
        left.page.setVisibility(x>0&&!left.id.isEmpty()?View.VISIBLE:View.INVISIBLE);
        right.page.setVisibility(x<0&&!right.id.isEmpty()?View.VISIBLE:View.INVISIBLE);
    }
    void drag(float x){
        if(motion!=null)return;
        int w=p.area.getWidth();
        if(!available(x<0?1:-1))x*=.19f;
        move(Math.max(-w,Math.min(w,x)));
    }
    void release(float velocity,boolean cancelled){
        int step=offset<0?1:-1;
        boolean far=Math.abs(offset)>p.area.getWidth()*.23f;
        boolean fast=velocity*offset>0&&Math.abs(offset)>p.dp(18)&&Math.abs(velocity)>p.dp(580);
        settle(!cancelled&&available(step)&&(far||fast)?step:0);
    }
    void settle(int step){
        if(motion!=null||closed||!p.active||!available(step))return;
        float end=-p.area.getWidth()*step;
        if(step==0&&offset==0)return;
        motion=ValueAnimator.ofFloat(offset,end);
        motion.setDuration(135L+Math.min(115L,Math.round(115f*Math.abs(end-offset)/Math.max(1,p.area.getWidth()))));
        motion.setInterpolator(new DecelerateInterpolator(1.4f));
        motion.addUpdateListener(v->move((Float)v.getAnimatedValue()));
        motion.addListener(new AnimatorListenerAdapter(){
            public void onAnimationEnd(Animator a){
                if(a!=motion)return;
                motion=null;
                if(step!=0&&p.active){
                    Side side=step>0?right:left;
                    incoming=side.cover;incomingId=side.id;
                    p.switchClip(step);
                    bind();
                }else move(0);
            }
        });
        motion.start();
    }
    void reset(){
        if(motion!=null){ValueAnimator old=motion;motion=null;old.cancel();}
        move(0);
    }
    void close(){closed=true;reset();background.shutdownNow();}
}

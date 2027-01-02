package cn.taodrive;

import android.animation.*;
import android.content.Context;
import android.graphics.*;
import android.view.*;
import android.view.animation.PathInterpolator;
import android.widget.*;

/** One window, at most two view trees. Only the front tree may handle input. */
final class PageMotion extends FrameLayout {
    static final int START=1, PAGE=2, SOURCE=3, FILTER=4, ARRANGE=5, FOCUS=6, PICK=7;
    private static final PathInterpolator EASE=new PathInterpolator(.22f,.74f,.25f,1);
    private Screen current, previous;
    private final Main owner;
    private ValueAnimator running;
    private ViewTreeObserver.OnPreDrawListener pending;
    private float progress=1,fromNav,fromSource,fromType;
    private int style, direction;
    private boolean first;

    static final class Screen extends LinearLayout {
        final int section,source,kind,layout;
        final String key;
        final boolean focus,pick;
        View media,footer,brand;
        Track navigation,sources,types;
        boolean retiring;
        Screen(Main a){
            super(a);setOrientation(VERTICAL);
            section=a.link==null?-2:a.registering?-1:a.page;
            source=section!=1?-1:!a.cloudTab?0:a.inTrash?2:1;
            kind=a.filter+1;layout=section==1?a.columns():0;
            key=a.activeAlbum;focus=section==1&&a.focusGallery;pick=section==1&&a.selecting;
        }
        // Keep outgoing cells at their last coordinates. A new sort or a new
        // number of columns applies only to the incoming adapter.
        @Override protected void onMeasure(int w,int h){
            if(retiring&&getWidth()>0){setMeasuredDimension(getWidth(),getHeight());return;}
            super.onMeasure(w,h);
        }
        @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
            if(!retiring)super.onLayout(changed,l,t,r,b);
        }
        // A fading screen must never receive taps meant for the current screen.
        @Override public boolean dispatchTouchEvent(MotionEvent e){return !retiring&&super.dispatchTouchEvent(e);}
    }

    // The moving fill is painted behind the labels. There is no extra child to
    // consume width and no animated margin or requestLayout in this class.
    static final class Track extends LinearLayout {
        static final int NAV=0, SEGMENT=1, TYPE=2;
        final Paint brush=new Paint(Paint.ANTI_ALIAS_FLAG);
        final int role;
        final float density;
        float at;
        Track(Context c,int role,int initial){
            super(c);this.role=role;at=initial;density=getResources().getDisplayMetrics().density;
            setOrientation(HORIZONTAL);setGravity(Gravity.CENTER_VERTICAL);setWillNotDraw(false);
        }
        void position(float n){if(at!=n){at=n;invalidate();}}
        @Override protected void onDraw(Canvas c){
            super.onDraw(c);
            if(getChildCount()==0)return;
            float p=Math.max(0,Math.min(getChildCount()-1,at));
            View a=getChildAt((int)p),b=getChildAt(Math.min(getChildCount()-1,(int)p+1));
            float t=p-(int)p;
            float x=a.getLeft()+(b.getLeft()-a.getLeft())*t,w=a.getWidth()+(b.getWidth()-a.getWidth())*t;
            if(w<=0)return;
            float top=a.getTop(),bottom=a.getBottom(),round=13*density;
            brush.setColor(role==SEGMENT?DriveUi.WHITE:DriveUi.MINT);
            if(role==NAV){
                float size=Math.min(w,50*density);x+=(w-size)/2;w=size;
                View icon=((ViewGroup)a).getChildAt(0);
                top+=icon.getTop();bottom=top+icon.getHeight();round=16*density;
            }else if(role==TYPE){
                x+=3*density;w-=6*density;top+=6*density;bottom-=6*density;round=21*density;
            }
            c.drawRoundRect(x,top,x+w,bottom,round,round,brush);
        }
    }

    PageMotion(Main a,boolean cold){
        super(a);owner=a;first=cold;
        setBackgroundColor(DriveUi.PAPER);
        setOnApplyWindowInsetsListener((v,i)->{
            int l=i.getSystemWindowInsetLeft(),t=i.getSystemWindowInsetTop(),
                r=i.getSystemWindowInsetRight(),b=i.getSystemWindowInsetBottom();
            if(l!=getPaddingLeft()||r!=getPaddingRight()||t!=getPaddingTop()||b!=getPaddingBottom())
                setPadding(l,t,r,b);
            return i;
        });
    }
    private int change(Screen a,Screen b){
        if(a==null)return first?START:0;
        if(a.section!=b.section)return PAGE;
        if(b.section!=1)return 0;
        if(a.source!=b.source)return SOURCE;
        if(a.kind!=b.kind)return FILTER;
        if(a.focus!=b.focus)return FOCUS;
        if(a.pick!=b.pick)return PICK;
        if(a.layout!=b.layout||!a.key.equals(b.key))return ARRANGE;
        return 0;
    }
    private static float read(Track t,int fallback){return t==null?fallback:t.at;}
    private void removePending(){
        if(pending!=null&&getViewTreeObserver().isAlive())getViewTreeObserver().removeOnPreDrawListener(pending);
        pending=null;
    }
    void finishNow(){
        removePending();
        if(running!=null){ValueAnimator old=running;running=null;old.cancel();}
        if(current!=null)frame(1);
        if(previous!=null){removeView(previous);previous=null;}
        style=0;
    }
    void show(Screen next){
        Screen present=current;
        int mode=change(present,next);
        first=false;
        boolean enabled=ValueAnimator.areAnimatorsEnabled()&&(owner.visible||present==null);
        // A scan, status poll, or thumbnail cache hit can arrive mid-gesture.
        // Replace only the live data and keep the exact same animation clock.
        if(mode==0&&enabled&&present!=null&&(pending!=null||running!=null)){
            removeView(present);current=next;
            addView(next,new LayoutParams(-1,-1));frame(progress);return;
        }
        float navStart=present==null?next.section:read(present.navigation,next.section);
        float sourceStart=present==null?next.source:read(present.sources,next.source);
        float typeStart=present==null?next.kind:read(present.types,next.kind);
        finishNow();
        if(!enabled||present!=null&&!present.isLaidOut())mode=0;
        if(present!=null){
            if(mode==0)removeView(present);
            else{
                previous=present;previous.retiring=true;
                previous.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                previous.setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
                previous.clearFocus();
                if(previous.footer!=null)previous.footer.setAlpha(0f);
            }
        }
        current=next;
        addView(current,new LayoutParams(-1,-1));
        if(mode==0)return;
        style=mode;direction=1;
        if(previous!=null){
            if(mode==PAGE)direction=next.section<previous.section?-1:1;
            else if(mode==SOURCE)direction=next.source<previous.source?-1:1;
            else if(mode==FILTER)direction=next.kind<previous.kind?-1:1;
            else if(mode==FOCUS)direction=next.focus?-1:1;
        }
        fromNav=mode==PAGE?navStart:next.section;
        fromSource=mode==SOURCE?sourceStart:next.source;
        fromType=mode==FILTER?typeStart:next.kind;
        frame(0);
        pending=()->{
            removePending();
            ValueAnimator animator=ValueAnimator.ofFloat(0,1);running=animator;
            animator.setDuration(style==START?380:style==PAGE?280:style==SOURCE?245:style==PICK?160:205);
            animator.setInterpolator(EASE);
            animator.addUpdateListener(a->{if(a==running)frame((Float)a.getAnimatedValue());});
            animator.addListener(new AnimatorListenerAdapter(){
                public void onAnimationEnd(Animator a){if(a==running){running=null;finishNow();}}
            });
            animator.start();
            return true;
        };
        getViewTreeObserver().addOnPreDrawListener(pending);
    }
    private void frame(float p){
        progress=p;
        if(style==0)return;
        Screen n=current;
        if(n.navigation!=null)n.navigation.position(fromNav+(n.section-fromNav)*p);
        if(n.sources!=null)n.sources.position(fromSource+(n.source-fromSource)*p);
        if(n.types!=null)n.types.position(fromType+(n.kind-fromType)*p);
        if(style==START){
            n.setAlpha(.12f+.88f*p);n.setTranslationY(owner.dp(22)*(1-p));
            if(n.brand!=null){float scale=.73f+.27f*p;n.brand.setScaleX(scale);n.brand.setScaleY(scale);n.brand.setRotation(-13*(1-p));}
            return;
        }
        boolean local=style==SOURCE||style==FILTER||style==ARRANGE||style==PICK;
        float delta=owner.dp(style==PAGE?36:style==SOURCE?30:style==FILTER?18:0)*direction;
        apply(n,local,delta*(1-p),p,true);
        if(previous!=null)apply(previous,local,-delta*p*.55f,1-p,false);
    }
    private void apply(Screen s,boolean mediaOnly,float dx,float alpha,boolean incoming){
        for(int i=0;i<s.getChildCount();i++){
            View child=s.getChildAt(i);
            if(child==s.footer)continue;
            if(mediaOnly&&child!=s.media){child.setAlpha(incoming?1:0);continue;}
            // Avoid a white flash between two coincident thumbnail grids.
            child.setAlpha(style==PICK&&!incoming?1f:alpha);
            child.setTranslationX(dx);
            if(style==FOCUS)child.setTranslationY(owner.dp(16)*direction*(incoming?alpha-1:1-alpha));
        }
    }
}

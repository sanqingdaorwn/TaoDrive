package cn.taodrive;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.*;
import android.view.animation.PathInterpolator;

/** Native transitions for secondary activities, dialogs and overlaid viewer controls. */
final class WindowMotion {
    private static final PathInterpolator CURVE=new PathInterpolator(.2f,.7f,.28f,1);
    private static int anim(Activity a,String name){
        return a.getResources().getIdentifier("tao_"+name,"anim",a.getPackageName());
    }
    static void dialog(Activity a,Window w,boolean sheet){
        if(w==null)return;
        if(!ValueAnimator.areAnimatorsEnabled()){w.setWindowAnimations(0);return;}
        int style=a.getResources().getIdentifier(sheet?"TaoSheetMotion":"TaoPhotoMotion","style",a.getPackageName());
        if(style!=0)w.setWindowAnimations(style);
    }
    static void launch(Activity a){
        if(Build.VERSION.SDK_INT<31||!ValueAnimator.areAnimatorsEnabled())return;
        a.getSplashScreen().setOnExitAnimationListener(splash->{
            // The decor is ready. Never hold the system splash for disk or network work.
            if(a.isFinishing()||a.isDestroyed()||!ValueAnimator.areAnimatorsEnabled()){
                splash.remove();return;
            }
            splash.animate().alpha(0).setDuration(155).setInterpolator(CURVE)
                .setListener(new android.animation.AnimatorListenerAdapter(){
                    @Override public void onAnimationEnd(android.animation.Animator animation){
                        splash.animate().setListener(null);splash.remove();
                    }
                }).start();
        });
    }
    static void activity(Activity a){
        if(Build.VERSION.SDK_INT>=34){
            boolean enabled=ValueAnimator.areAnimatorsEnabled();
            a.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN,enabled?anim(a,"open"):0,enabled?anim(a,"recede"):0);
            a.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE,enabled?anim(a,"return"):0,enabled?anim(a,"close"):0);
        }
    }
    static void opened(Activity a,Intent i){
        if(Build.VERSION.SDK_INT>=34||i==null||i.getComponent()==null||!a.getPackageName().equals(i.getComponent().getPackageName()))return;
        String cls=i.getComponent().getClassName();
        if(!Storage.class.getName().equals(cls)&&!Player.class.getName().equals(cls)&&!Scan.class.getName().equals(cls))return;
        if(ValueAnimator.areAnimatorsEnabled())a.overridePendingTransition(anim(a,"open"),anim(a,"recede"));
        else a.overridePendingTransition(0,0);
    }
    static void closed(Activity a){
        if(Build.VERSION.SDK_INT<34){
            if(ValueAnimator.areAnimatorsEnabled())a.overridePendingTransition(anim(a,"return"),anim(a,"close"));
            else a.overridePendingTransition(0,0);
        }
    }
    static void overlay(View layer,boolean top){
        layer.setClickable(true);
        layer.setBackground(new GradientDrawable(top?GradientDrawable.Orientation.TOP_BOTTOM:GradientDrawable.Orientation.BOTTOM_TOP,
            new int[]{0xf5080e10,0xd5131c1f,0xb512191c}));
    }
    static void bars(View top,View bottom,boolean visible){
        show(top,visible,-1);show(bottom,visible,1);
    }
    private static void show(View v,boolean visible,int sign){
        v.animate().cancel();
        int dest=visible?View.VISIBLE:View.INVISIBLE;
        boolean motion=v.isLaidOut()&&ValueAnimator.areAnimatorsEnabled();
        if(!motion){
            v.setAlpha(visible?1:0);v.setTranslationY(0);v.setVisibility(dest);return;
        }
        if(v.getVisibility()==View.INVISIBLE&&!visible)return;
        float dy=sign*18*v.getResources().getDisplayMetrics().density;
        if(visible&&v.getVisibility()!=View.VISIBLE){v.setAlpha(0);v.setTranslationY(dy);v.setVisibility(View.VISIBLE);}
        v.setImportantForAccessibility(visible?View.IMPORTANT_FOR_ACCESSIBILITY_AUTO:View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        v.animate().alpha(visible?1:0).translationY(visible?0:dy)
            .setDuration(visible?200:155).setInterpolator(CURVE).withEndAction(()->v.setVisibility(dest)).start();
    }
}

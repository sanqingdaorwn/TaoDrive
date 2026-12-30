package cn.taodrive;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.ViewConfiguration;
import android.widget.ImageView;

/** Offsets are in view pixels, relative to the fit-centred photo. */
final class ZoomPhoto extends ImageView {
    interface Listener {
        void step(int delta);
        void zoomChanged(float value);
    }
    private final Listener listener;
    private final ScaleGestureDetector pinch;
    private final GestureDetector taps;
    private final Matrix matrix=new Matrix();
    private final int minSwipe;
    private float factor=1, tx, ty, lastX, lastY, startX, startY;
    private boolean multi,allowSwipe,tapped;

    ZoomPhoto(Context ctx,Listener handler){
        super(ctx);
        listener=handler;
        setScaleType(ScaleType.MATRIX);
        minSwipe=Math.max(ViewConfiguration.get(ctx).getScaledTouchSlop()*3,
                Math.round(48*getResources().getDisplayMetrics().density));
        pinch=new ScaleGestureDetector(ctx,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            @Override public boolean onScale(ScaleGestureDetector d){
                zoomTo(factor*d.getScaleFactor(),d.getFocusX(),d.getFocusY());
                return true;
            }
        });
        pinch.setQuickScaleEnabled(false);
        taps=new GestureDetector(ctx,new GestureDetector.SimpleOnGestureListener(){
            public boolean onDown(MotionEvent e){return true;}
            @Override public boolean onDoubleTap(MotionEvent e){
                if(multi)return false;
                tapped=true;allowSwipe=false;
                zoomTo(factor>1.001f?1:3,e.getX(),e.getY());return true;
            }
        });
        taps.setIsLongpressEnabled(false);
        setContentDescription("双指缩放，双击放大或还原，原始比例下左右滑动切换照片");
    }
    void display(Bitmap bm,boolean reset){
        if(reset){factor=1;tx=ty=0;listener.zoomChanged(factor);}
        setImageBitmap(bm);
        applyMatrix();
    }
    void toggle(){zoomTo(factor>1.001f?1:3,getWidth()/2f,getHeight()/2f);}
    float scale(){return factor;}
    void zoomTo(float next,float fx,float fy){
        if(getDrawable()==null||!Float.isFinite(next))return;
        next=Math.max(1,Math.min(8,next));
        float ratio=next/factor;
        tx=tx*ratio+(fx-getWidth()/2f)*(1-ratio);
        ty=ty*ratio+(fy-getHeight()/2f)*(1-ratio);
        factor=next;applyMatrix();listener.zoomChanged(factor);
    }
    private void applyMatrix(){
        if(getDrawable()==null||getWidth()==0||getHeight()==0)return;
        float iw=getDrawable().getIntrinsicWidth(),ih=getDrawable().getIntrinsicHeight();
        if(iw<=0||ih<=0)return;
        float w=getWidth(),h=getHeight(),s=Math.min(w/iw,h/ih)*factor;
        float left=(w-iw*s)/2,top=(h-ih*s)/2;
        float maxX=Math.max(0,-left),maxY=Math.max(0,-top);
        tx=Math.max(-maxX,Math.min(maxX,tx));ty=Math.max(-maxY,Math.min(maxY,ty));
        matrix.setScale(s,s);matrix.postTranslate(left+tx,top+ty);setImageMatrix(matrix);
    }
    @Override protected void onSizeChanged(int w,int h,int oldW,int oldH){
        super.onSizeChanged(w,h,oldW,oldH);applyMatrix();
    }
    @Override public boolean onTouchEvent(MotionEvent e){
        int action=e.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            multi=tapped=false;allowSwipe=factor<=1.001f;
            lastX=startX=e.getX();lastY=startY=e.getY();
        }
        if(e.getPointerCount()>1){multi=true;allowSwipe=false;}
        pinch.onTouchEvent(e);taps.onTouchEvent(e);
        if(action==MotionEvent.ACTION_POINTER_UP&&e.getPointerCount()==2){
            int remaining=e.getActionIndex()==0?1:0;
            lastX=e.getX(remaining);lastY=e.getY(remaining);
        }
        if(action==MotionEvent.ACTION_MOVE&&e.getPointerCount()==1){
            if(factor>1.001f&&!pinch.isInProgress()){
                tx+=e.getX()-lastX;ty+=e.getY()-lastY;applyMatrix();
            }
            lastX=e.getX();lastY=e.getY();
        }
        if(action==MotionEvent.ACTION_UP&&allowSwipe&&!multi&&!tapped&&factor<=1.001f){
            float dx=e.getX()-startX,dy=e.getY()-startY;
            if(Math.abs(dx)>minSwipe&&Math.abs(dx)>Math.abs(dy)*1.3f)listener.step(dx<0?1:-1);
        }
        return true;
    }
}

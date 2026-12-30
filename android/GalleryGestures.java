package cn.taodrive;

import android.view.*;
import android.widget.AbsListView;
import java.util.List;

/** Observe at Activity level so changing the selection bar cannot break a drag. */
final class GalleryGestures {
    final Main a;
    boolean zoom,sweep,add,inside,started;
    int last,columns,target;
    float distance,rawX,rawY,startX,startY;
    final int[] loc=new int[2];
    final Runnable scroll=this::edgeScroll;
    GalleryGestures(Main a){this.a=a;}
    void begin(int position,boolean select){
        if(!inside||!a.selecting||zoom)return;
        sweep=true;add=select;last=position;started=false;
    }
    void stop(){
        a.ui.removeCallbacks(scroll);
        zoom=sweep=inside=started=false;
    }
    float span(MotionEvent e){
        return (float)Math.hypot(e.getX(0)-e.getX(1),e.getY(0)-e.getY(1));
    }
    void select(){
        AbsListView view=a.listView;
        if(view==null||!a.selecting||!sweep||view.getCount()==0||view.getWidth()<1||view.getHeight()<1)return;
        view.getLocationOnScreen(loc);
        int x=Math.max(view.getPaddingLeft()+1,Math.min(view.getWidth()-view.getPaddingRight()-1,(int)rawX-loc[0]));
        int y=Math.max(2,Math.min(view.getHeight()-3,(int)rawY-loc[1]));
        int pos=view.pointToPosition(x,y);
        List<Object> rows=a.currentRows();
        if(pos<0||pos==last||pos>=rows.size()||last<0||last>=rows.size())return;
        int dir=pos>last?1:-1;
        while(last!=pos){
            Object o=rows.get(last+=dir);
            String key=Main.pickKey(o);
            if(add&&a.picked.add(key))a.pickedSize+=Main.pickBytes(o);
            else if(!add&&a.picked.remove(key))a.pickedSize-=Main.pickBytes(o);
        }
        a.updatePicked(rows);
    }
    void edgeScroll(){
        a.ui.removeCallbacks(scroll);
        if(!sweep||!started||a.listView==null||!a.selecting)return;
        a.listView.getLocationOnScreen(loc);
        float y=rawY-loc[1];
        int dir=y<a.dp(32)?-1:y>a.listView.getHeight()-a.dp(32)?1:0;
        if(dir!=0&&a.listView.canScrollList(dir)){
            a.listView.scrollListBy(dir*a.dp(10));
            select();a.ui.postDelayed(scroll,32);
        }
    }
    boolean consume(MotionEvent e){
        int action=e.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            stop();
            if(a.page!=1||a.listView==null)return false;
            a.listView.getLocationOnScreen(loc);
            startX=e.getRawX();startY=e.getRawY();
            inside=startY>=loc[1]&&startY<loc[1]+a.listView.getHeight();
            return false;
        }
        if(!inside)return false;
        if(action==MotionEvent.ACTION_POINTER_DOWN&&e.getPointerCount()==2&&!a.inTrash&&!a.selecting&&!zoom){
            distance=Math.max(a.dp(10),span(e));columns=target=a.columns();zoom=true;
            a.cancelListTouch(e);return true;
        }
        if(zoom){
            if(action==MotionEvent.ACTION_MOVE&&e.getPointerCount()==2){
                float ratio=span(e)/distance;
                int offset=ratio<.54f?2:ratio<.82f?1:ratio>1.8f?-2:ratio>1.22f?-1:0;
                target=Math.max(1,Math.min(5,columns+offset));
            }
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
                stop();
                if(action==MotionEvent.ACTION_UP&&a.page==1&&a.listView!=null&&target!=columns)a.layoutColumns(target);
            }
            return true;
        }
        if(sweep){
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL||!a.selecting||a.listView==null){
                if(!started)a.cancelListTouch(e);
                stop();return true;
            }
            if(action==MotionEvent.ACTION_MOVE&&e.getPointerCount()==1){
                rawX=e.getRawX();rawY=e.getRawY();
                if(!started&&Math.hypot(rawX-startX,rawY-startY)<a.dp(12))return true;
                if(!started){started=true;a.cancelListTouch(e);}
                select();edgeScroll();
            }
            return true;
        }
        return false;
    }
}

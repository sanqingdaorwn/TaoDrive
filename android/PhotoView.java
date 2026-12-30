package cn.taodrive;

import android.app.Dialog;
import android.graphics.*;
import android.media.ExifInterface;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.Future;

/** Full photo bytes are requested only for an explicitly opened item. */
final class PhotoView extends Dialog {
    private final Main owner;
    private final Link source;
    private final ArrayList<Main.Cloud> photos=new ArrayList<>();
    private final TextView title,detail;
    private final ImageView image;
    private int current,version;
    private Future<?> task;
    PhotoView(Main a,List<Object> entries,Main.Cloud first){
        super(a,android.R.style.Theme_Material_NoActionBar_Fullscreen);
        owner=a;source=a.link;
        for(Object o:entries)if(o instanceof Main.Cloud&&Groups.typeOf(((Main.Cloud)o).name)==Groups.PHOTO)photos.add((Main.Cloud)o);
        LinearLayout root=a.col(null);root.setBackgroundColor(0xff101c1b);a.pad(root,10,12);
        root.setOnApplyWindowInsetsListener((v,i)->{v.setPadding(a.dp(10)+i.getSystemWindowInsetLeft(),a.dp(12)+i.getSystemWindowInsetTop(),
            a.dp(10)+i.getSystemWindowInsetRight(),a.dp(12)+i.getSystemWindowInsetBottom());return i;});
        LinearLayout bar=a.row(root);
        control(bar,"关闭",v->dismiss());
        title=a.shortText(a.txt(bar,"",15,Color.WHITE));a.weight(title);title.setGravity(Gravity.CENTER);
        control(bar,"更多",v->{Main.Cloud f=photos.get(current);dismiss();a.options(f);});
        image=new ImageView(a);image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        root.addView(image,a.params(-1,0));a.weight(image);
        GestureDetector gestures=new GestureDetector(a,new GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(MotionEvent e){return true;}
            @Override public boolean onFling(MotionEvent start,MotionEvent end,float vx,float vy){
                if(start==null||Math.abs(vx)<=Math.abs(vy)||Math.abs(start.getX()-end.getX())<a.dp(36))return false;
                load(current+(vx<0?1:-1));return true;
            }
            @Override public boolean onDoubleTap(MotionEvent e){
                image.setScaleType(image.getScaleType()==ImageView.ScaleType.FIT_CENTER?ImageView.ScaleType.CENTER_CROP:ImageView.ScaleType.FIT_CENTER);
                return true;
            }
        });
        image.setOnTouchListener((v,e)->gestures.onTouchEvent(e));
        detail=a.txt(root,"",13,0xffc5d8d1);detail.setGravity(Gravity.CENTER);
        LinearLayout footer=a.row(root);footer.setGravity(Gravity.CENTER);
        control(footer,"上一张",v->load(current-1));control(footer,"下一张",v->load(current+1));
        setContentView(root);setOnDismissListener(d->{version++;if(task!=null)task.cancel(true);image.setImageDrawable(null);});
        show();load(photos.indexOf(first));
    }
    void control(LinearLayout parent,String label,View.OnClickListener f){
        TextView button=owner.action(parent,label,f);button.setTextColor(0xffb1ead9);owner.pad(button,16,10);
    }
    private void load(int pos){
        if(pos<0||pos>=photos.size())return;
        current=pos;int ticket=++version;
        if(task!=null)task.cancel(true);
        Main.Cloud f=photos.get(pos);
        title.setText((pos+1)+" / "+photos.size());detail.setText("加载中 · "+Main.size(f.size));
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);image.setImageBitmap(owner.cache.get(source.pin+"-"+f.id));
        task=owner.network.submit(()->{
            try{
                if(f.size>32*1024*1024L)throw new IOException("照片超过 32 MB，请在更多中另存查看");
                byte[] data=source.request("/file?id="+f.id,null,0,0);
                Library.check();
                Bitmap bm=decode(data);
                if(bm==null)throw new IOException("图片格式不受支持，请另存查看");
                owner.ui.post(()->{if(owner.live()&&isShowing()&&ticket==version){
                    image.setImageBitmap(bm);detail.setText(f.name+"  ·  "+Main.size(f.size));
                }});
            }catch(Exception e){
                owner.ui.post(()->{if(isShowing()&&ticket==version)detail.setText(owner.reason(e));});
            }
        });
    }
    static Bitmap decode(byte[] data)throws Exception{
        if(Build.VERSION.SDK_INT>=28){
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(data)),(decoder,info,src)->{
                int side=Math.max(info.getSize().getWidth(),info.getSize().getHeight());
                decoder.setTargetSampleSize(Math.max(1,(side+2559)/2560));
            });
        }
        BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(data,0,data.length,o);o.inJustDecodeBounds=false;o.inSampleSize=1;
        while(Math.max(o.outWidth,o.outHeight)/o.inSampleSize>2560)o.inSampleSize*=2;
        Bitmap src=BitmapFactory.decodeByteArray(data,0,data.length,o);
        if(src!=null){
            try{
                ExifInterface exif=new ExifInterface(new ByteArrayInputStream(data));
                int orientation=exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,1);
                if(orientation==3||orientation==6||orientation==8){
                    Matrix m=new Matrix();m.setRotate(orientation==6?90:orientation==8?-90:180);
                    return Bitmap.createBitmap(src,0,0,src.getWidth(),src.getHeight(),m,true);
                }
            }catch(IOException ignored){}
        }
        return src;
    }
}

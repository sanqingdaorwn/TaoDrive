package cn.taodrive;

import android.animation.*;
import android.app.Dialog;
import android.graphics.*;
import android.media.ExifInterface;
import android.os.*;
import android.view.*;
import android.view.animation.DecelerateInterpolator;
import android.widget.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.HttpsURLConnection;

/** Only the active page requests media. The two sides use small, private thumbnails. */
final class PhotoView extends Dialog {
    private final Main owner;
    private final Link source;
    private final ArrayList<Main.Cloud> photos=new ArrayList<>();
    private final TextView title,detail,taken,star,original,prev,next;
    private final ZoomPhoto image;
    private final FrameLayout viewport;
    private final LinearLayout bar,bottom;
    private final ImageView left,right;
    private final ExecutorService io=Executors.newFixedThreadPool(2);
    private final ExecutorService nearby=Executors.newSingleThreadExecutor();
    private TextView zoom;
    private int current,version;
    private MediaRead request;
    private Future<?> task,sides;
    private ValueAnimator motion;
    private float offset;
    private boolean closed,loading;
    private Bitmap before,after;
    private static final long ORIGINAL_LIMIT=32L<<20;

    PhotoView(Main a,List<Object> entries,Main.Cloud first){
        super(a,android.R.style.Theme_Material_NoActionBar_Fullscreen);
        owner=a;source=a.link;
        if(Privacy.enabled(a))getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        for(Object o:entries)if(o instanceof Main.Cloud&&((Main.Cloud)o).kind==Groups.PHOTO&&((Main.Cloud)o).expiresAt==0)
            photos.add((Main.Cloud)o);
        int start=photos.indexOf(first);
        if(start<0){photos.clear();photos.add(first);start=0;}
        WindowMotion.dialog(a,getWindow(),false);
        FrameLayout root=new FrameLayout(a);root.setBackgroundColor(0xff0b1011);
        root.setOnApplyWindowInsetsListener((v,i)->{v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),
            i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());return i;});
        bar=a.row(null);a.pad(bar,6,3);WindowMotion.overlay(bar,true);
        control(bar,"关闭",v->dismiss());
        title=a.shortText(a.bold(bar,"",16,Color.WHITE));a.weight(title);title.setGravity(Gravity.CENTER);title.setFontFeatureSettings("tnum");
        star=control(bar,"☆",v->{
            String id=item().id;
            android.content.SharedPreferences prefs=a.tools.favorites();
            if(prefs.contains(id))prefs.edit().remove(id).apply();else prefs.edit().putBoolean(id,true).apply();
            updateStar();changed=true;
        });star.setTextSize(23);
        control(bar,"更多",v->{Main.Cloud f=item();dismiss();a.options(f);});
        viewport=new FrameLayout(a);viewport.setClipChildren(true);
        root.addView(viewport,new FrameLayout.LayoutParams(-1,-1));
        left=side();right=side();
        image=new ZoomPhoto(a,new ZoomPhoto.Listener(){
            public boolean animating(){return motion!=null;}
            public void drag(float dx){
                if(motion!=null)return;
                if(!valid(current+(dx<0?1:-1)))dx*=.18f;
                move(dx);
            }
            public void release(boolean cancel,float speed){
                int direction=offset<0?1:-1;
                boolean far=Math.abs(offset)>viewport.getWidth()*.22f;
                boolean fling=offset*speed>0&&Math.abs(offset)>a.dp(14)&&Math.abs(speed)>a.dp(550);
                animateTo(!cancel&&valid(current+direction)&&(far||fling)?direction:0);
            }
            public void chrome(){
                controlsVisible=!controlsVisible;
                WindowMotion.bars(bar,bottom,controlsVisible);
            }
            public void zoomChanged(float f){
                if(zoom!=null){
                    zoom.setText(f>1.001f?String.format(Locale.CHINA,"%.1f×",f):"放大");
                    zoom.setContentDescription(f>1.001f?"还原图片大小":"放大图片");
                }
            }
        });
        viewport.addView(image,new FrameLayout.LayoutParams(-1,-1));
        bottom=a.col(null);a.pad(bottom,10,8);WindowMotion.overlay(bottom,false);
        root.addView(bar,new FrameLayout.LayoutParams(-1,-2,Gravity.TOP));
        root.addView(bottom,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        taken=a.shortText(a.bold(bottom,"",16,Color.WHITE));taken.setGravity(Gravity.CENTER);
        a.gap(bottom,4);
        detail=a.txt(bottom,"",13,0xffc5d8d1);detail.setGravity(Gravity.CENTER);
        detail.setLines(2);detail.setEllipsize(android.text.TextUtils.TruncateAt.END);
        a.gap(bottom,9);LinearLayout footer=a.stacked()?a.strip(bottom):a.row(bottom);
        footer.setBackground(a.bg(0xff243133,18));footer.setGravity(Gravity.CENTER);
        prev=control(footer,"上一张",v->animateTo(-1));
        zoom=control(footer,"放大",v->image.toggle());
        original=control(footer,"原图",v->{if(!loading)fetch(item().size<=ORIGINAL_LIMIT);});
        next=control(footer,"下一张",v->animateTo(1));
        for(int i=0;i<footer.getChildCount();i++){
            TextView v=(TextView)footer.getChildAt(i);
            if(!owner.stacked())a.weight(v);
            v.setGravity(Gravity.CENTER);v.setTextSize(14);a.pad(v,owner.stacked()?10:2,9);
        }
        setContentView(root);setOnDismissListener(d->dispose());
        show();load(start,null);
    }
    private boolean changed,controlsVisible=true;
    Main.Cloud item(){return photos.get(current);}
    String currentId(){return item().id;}
    boolean valid(int i){return i>=0&&i<photos.size();}
    void updateStar(){
        boolean favorite=owner.tools.favorites().contains(currentId());
        star.setText(favorite?"★":"☆");star.setContentDescription(favorite?"取消收藏":"收藏");
        star.setTextColor(favorite?0xffffcd76:0xffb1ead9);
    }
    ImageView side(){
        ImageView side=new ImageView(owner);side.setScaleType(ImageView.ScaleType.FIT_CENTER);
        side.setVisibility(View.INVISIBLE);viewport.addView(side,new FrameLayout.LayoutParams(-1,-1));return side;
    }
    TextView control(LinearLayout parent,String label,View.OnClickListener f){
        TextView b=owner.action(parent,label,f);b.setTextColor(0xffb1ead9);owner.pad(b,11,9);return b;
    }
    void move(float x){
        int width=viewport.getWidth();
        offset=Math.max(-width,Math.min(width,x));
        image.setTranslationX(offset);
        left.setTranslationX(offset-width);right.setTranslationX(offset+width);
        left.setVisibility(offset>0&&valid(current-1)?View.VISIBLE:View.INVISIBLE);
        right.setVisibility(offset<0&&valid(current+1)?View.VISIBLE:View.INVISIBLE);
    }
    void animateTo(int step){
        if(motion!=null||closed||!valid(current+step)||(step==0&&offset==0))return;
        float end=-step*viewport.getWidth();
        motion=ValueAnimator.ofFloat(offset,end);
        motion.setDuration(125L+(long)Math.min(125f,125f*Math.abs(end-offset)/Math.max(1,viewport.getWidth())));
        motion.setInterpolator(new DecelerateInterpolator(1.45f));
        motion.addUpdateListener(v->move((Float)v.getAnimatedValue()));
        motion.addListener(new AnimatorListenerAdapter(){
            @Override public void onAnimationEnd(Animator v){
                if(v!=motion||closed)return;motion=null;
                if(step!=0)load(current+step,step<0?before:after);
                move(0);
            }
        });
        motion.start();
    }
    private void bindSides(){
        if(sides!=null)sides.cancel(true);
        int at=current;
        before=valid(at-1)?owner.cache.get(source.pin+"-"+photos.get(at-1).id):null;
        after=valid(at+1)?owner.cache.get(source.pin+"-"+photos.get(at+1).id):null;
        left.setImageBitmap(before);right.setImageBitmap(after);
        final boolean needLeft=before==null,needRight=after==null;
        sides=nearby.submit(()->{
            for(int step:new int[]{1,-1}){
                if(Thread.currentThread().isInterrupted())return;
                if(!valid(at+step)||!(step==1?needRight:needLeft))continue;
                Main.Cloud f=photos.get(at+step);
                try{
                    String key=source.pin+"-"+f.id;
                    Bitmap hit=CloudThumbs.readPhoto(owner,key);
                    if(hit==null&&!source.offline&&source.current())hit=CloudThumbs.load(owner,source,f.id,false);
                    if(hit==null)continue;
                    Bitmap preview=hit;owner.cache.put(key,preview);
                    owner.ui.post(()->{
                        if(closed||at!=current||!owner.live())return;
                        if(step<0){before=preview;left.setImageBitmap(preview);}
                        else{after=preview;right.setImageBitmap(preview);}
                    });
                }catch(Exception|OutOfMemoryError ignored){}
            }
        });
    }
    void cancelImage(){
        if(request!=null){request.cancel();request=null;}
        if(task!=null){task.cancel(true);task=null;}
    }
    private void load(int pos,Bitmap cover){
        if(!valid(pos))return;
        current=pos;
        Main.Cloud f=item();
        prev.setEnabled(pos>0);next.setEnabled(pos+1<photos.size());
        prev.setAlpha(prev.isEnabled()?1f:.35f);next.setAlpha(next.isEnabled()?1f:.35f);
        title.setText((pos+1)+" / "+photos.size());updateStar();
        taken.setText(f.stamp());
        image.display(cover==null?owner.cache.get(source.pin+"-"+f.id):cover,true);
        bindSides();
        boolean metered=true;
        try{metered=owner.getSystemService(android.net.ConnectivityManager.class).isActiveNetworkMetered();}catch(Exception ignored){}
        fetch(f.size<=(metered?1536L<<10:6L<<20));
    }
    private void fetch(boolean full){
        cancelImage();int ticket=++version;
        Main.Cloud f=item();
        loading=true;original.setEnabled(false);original.setAlpha(.6f);
        original.setText(full?"加载原图":"高清预览");
        detail.setText("加载中 · "+f.name+"  ·  "+Main.size(f.size));
        MediaRead reader=new MediaRead(f.size,20000,false);request=reader;
        task=io.submit(()->{
            try{
                reader.checkOpen();
                if(!source.current())throw new IOException("当前空间已切换");
                if(imageMissing(f)){
                    Bitmap thumb=CloudThumbs.readPhoto(owner,source.pin+"-"+f.id);
                    if(thumb!=null)owner.ui.post(()->{
                        if(!closed&&owner.live()&&ticket==version&&image.getDrawable()==null)image.display(thumb,false);
                    });
                }
                if(source.offline)throw new IOException("离线预览，联网后可重试");
                byte[] data;
                if(full){
                    if(f.size<=0||f.size>ORIGINAL_LIMIT)throw new IOException("大图请通过更多菜单另存查看");
                    data=source.request("/file?id="+f.id,null,0,(int)f.size,reader);
                    reader.checkOpen();
                    if(!f.id.equals(Link.hex(MessageDigest.getInstance("SHA-256").digest(data))))throw new IOException("原图校验不符");
                }else data=source.request("/preview?id="+f.id,null,0,0,reader);
                reader.checkOpen();
                Bitmap bm=decode(data);
                if(bm==null)throw new IOException("无法解码，请通过更多菜单另存查看");
                reader.checkOpen();
                owner.ui.post(()->{
                    if(!owner.live()||closed||ticket!=version)return;
                    image.display(bm,false);
                    loading=false;
                    original.setText(full?"原图已验":f.size>ORIGINAL_LIMIT?"高清图":"原图 "+Main.size(f.size));
                    original.setEnabled(!full&&f.size<=ORIGINAL_LIMIT);original.setAlpha(original.isEnabled()?1f:.65f);
                    detail.setText(f.name+"  ·  "+Main.size(f.size)+"\n"+f.folder()+(f.place.isEmpty()?"":"  ·  "+f.place));
                });
            }catch(Exception|OutOfMemoryError e){
                owner.ui.post(()->{
                    if(!owner.live()||closed||ticket!=version)return;
                    loading=false;
                    boolean canFull=f.size<=ORIGINAL_LIMIT;
                    original.setEnabled(true);original.setAlpha(1f);
                    original.setText(!full&&canFull?"原图 "+Main.size(f.size):"重试");
                    detail.setText(source.offline?"离线缩略图 · "+f.name:
                      !full&&canFull?"预览不可用，可点原图加载":"暂时不能显示，请重试或在更多中另存");
                });
            }
        });
    }
    boolean imageMissing(Main.Cloud f){return owner.cache.get(source.pin+"-"+f.id)==null;}
    void dispose(){
        if(closed)return;closed=true;version++;
        if(motion!=null){ValueAnimator old=motion;motion=null;old.cancel();}
        cancelImage();nearby.shutdownNow();io.shutdownNow();
        image.setImageDrawable(null);left.setImageDrawable(null);right.setImageDrawable(null);
        if(owner.viewer!=this)return;
        owner.viewer=null;
        if(owner.live()&&owner.link==source&&owner.page==1&&owner.cloudTab&&!owner.inTrash){
            if(changed&&owner.visible)owner.render(true);
            owner.reveal=currentId();owner.showPlayed();
        }
    }
    static Bitmap decode(byte[] data)throws Exception{
        if(Build.VERSION.SDK_INT>=28){
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(data)),(decoder,info,src)->{
                int side=Math.max(info.getSize().getWidth(),info.getSize().getHeight());
                decoder.setTargetSampleSize(Math.max(1,(side+3519)/3520));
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
                if(orientation>=2&&orientation<=8){
                    Matrix m=new Matrix();
                    switch(orientation){
                        case 2:m.setScale(-1,1);break;
                        case 3:m.setRotate(180);break;
                        case 4:m.setScale(1,-1);break;
                        case 5:m.setRotate(90);m.postScale(-1,1);break;
                        case 6:m.setRotate(90);break;
                        case 7:m.setRotate(-90);m.postScale(-1,1);break;
                        case 8:m.setRotate(-90);break;
                    }
                    return Bitmap.createBitmap(src,0,0,src.getWidth(),src.getHeight(),m,true);
                }
            }catch(IOException ignored){}
        }
        return src;
    }
}

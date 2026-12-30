package cn.taodrive;

import android.app.Application;
import android.content.*;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.Uri;
import android.os.Looper;
import android.os.Environment;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.*;
import static org.junit.Assert.*;
import static cn.taodrive.Groups.*;

@RunWith(RobolectricTestRunner.class)
@Config(manifest=Config.NONE,sdk=35,qualifiers="zh-rCN-w411dp-h895dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class MediaFlowTest {
    static String cfg="{\"pin\":\"test-identity\",\"hosts\":[],\"key\":\"demo\"}";
    Application app;
    SharedPreferences prefs;
    public static class DemoMain extends Main {
        @Override void refreshCloud(boolean force){
            online=true;checking=false;paintBadge();
        }
    }
    public static class MediaFixture extends ContentProvider {
        public boolean onCreate(){return true;}
        public Uri insert(Uri u, ContentValues v){return null;}
        public String getType(Uri u){return "image/jpeg";}
        public int update(Uri u,ContentValues v,String a,String[] b){return 0;}
        public int delete(Uri u,String a,String[] b){throw new AssertionError("no media deletes");}
        public Cursor query(Uri u,String[] cols,String selection,String[] args,String order) {
            if(!selection.contains("is_pending=0")||!selection.contains("is_trashed=0"))throw new AssertionError("pending/trash");
            String url=u.toString();MatrixCursor c=new MatrixCursor(cols);
            if(url.contains("images")){
                for(int i=1;i<=826;i++)add(c,i,"IMG_"+i+".jpg",3150000L,i<=803?"DCIM/Camera/":i<=824?"Pictures/Screenshots/":"Download/");
            }else if(url.contains("video")){
                for(int i=1;i<=67;i++)add(c,i,"VID_"+i+".mp4",194000000L,i<=23?"DCIM/Camera/":"Movies/ScreenRecorder/");
            }else if(url.contains("audio")){
                for(int i=1;i<=132;i++)add(c,i,"music_"+i+".m4a",5450000L,i<=89?"Music/":"Recordings/");
            }
            return c;
        }
        static void add(MatrixCursor c,int i,String name,long size,String folder){
            c.addRow(new Object[]{i,name,size,1732000000+i,folder,1000+i});
        }
    }
    @Before public void prepare(){
        app=RuntimeEnvironment.getApplication();
        prefs=app.getSharedPreferences("vault",0);prefs.edit().clear().putString("config",cfg).commit();
        MediaFixture fixture=new MediaFixture();ProviderInfo info=new ProviderInfo();info.authority="media";
        fixture.attachInfo(app,info);ShadowContentResolver.registerProviderInternal("media",fixture);
        ShadowStatFs.registerStats(Environment.getDataDirectory().getPath(),67108864,23480000,23930000);
    }
    @Test public void lifecycleAndPermissions()throws Exception {
        assertEquals(1,Library.requests(32,true,true).length);
        assertEquals(3,Library.requests(33,true,true).length);
        assertEquals(4,Library.requests(34,true,true).length);
        assertEquals(0,Library.scan(app,prefs,-1).docs.size());
        ActivityController<DemoMain> life=Robolectric.buildActivity(DemoMain.class).setup();
        DemoMain a=life.get();assertTrue(a.registering);
        shot(a,"permission",411,870);
        Shadows.shadowOf(app).grantPermissions(Library.ACCESS);
        a.onRequestPermissionsResult(8,Library.ACCESS,new int[]{0,0,0});
        syncUi(a);
        assertFalse(a.registering);assertEquals(0,Library.mask(prefs));
        assertEquals(1025,a.lib.docs.size());assertEquals(67,a.lib.number[VIDEO]);assertEquals(132,a.lib.number[AUDIO]);
        assertEquals(803,a.lib.count[CAMERA]);assertEquals(21,a.lib.count[CAPTURE]);assertEquals(44,a.lib.count[SCREEN]);
        assertEquals(2,a.lib.count[DOWNLOAD]);assertEquals(43,a.lib.count[RECORDING]);assertEquals(89,a.lib.count[MUSIC]);
        assertEquals(0,a.lib.sum(Library.mask(prefs),true));
        Switch camera=findSwitch(a.root,LABELS[CAMERA]),video=findSwitch(a.root,LABELS[MOVIE]),rec=findSwitch(a.root,LABELS[SCREEN]);
        camera.performClick();video.performClick();rec.performClick();
        assertEquals(870,a.lib.sum(Library.mask(prefs),false));
        assertEquals(803L*3150000L+67L*194000000L,a.lib.sum(Library.mask(prefs),true));
        assertFalse(prefs.getBoolean("auto",false));assertFalse(a.busy);
        shot(a,"home",411,870);shot(a,"compact",340,684);
        a.schedule(true);assertTrue(prefs.getBoolean("auto",false));
        a.setMask(1<<CAMERA);assertFalse(prefs.getBoolean("auto",true));
        a.filter=AUDIO;a.go(1);assertEquals(132,a.listView.getCount());
        a.go(2);a.go(3);a.go(0);
        life.pause();Shadows.shadowOf(app).denyPermissions(Library.ACCESS);
        Shadows.shadowOf(app).grantPermissions(Library.PARTIAL);
        life.resume();syncUi(a);
        assertEquals(Library.SOME,a.lib.permission[PHOTO]);assertEquals(Library.NONE,a.lib.permission[AUDIO]);
        assertEquals(0,a.lib.number[AUDIO]);assertEquals(AUDIO,a.lib.missing(1<<MUSIC));
        life.pause();Shadows.shadowOf(app).denyPermissions(Library.PARTIAL);
        life.resume();syncUi(a);assertEquals(0,a.lib.docs.size());
        assertEquals(PHOTO,a.lib.missing(Library.mask(prefs)));
        life.pause().stop().destroy();
    }
    @Test public void previouslyPairedSkipAndReopen()throws Exception {
        prefs.edit().putString("folder","content://example/tree/primary%3AOld").putBoolean("auto",true).apply();
        assertEquals(CUSTOM_BIT,Library.mask(prefs));
        ActivityController<DemoMain> life=Robolectric.buildActivity(DemoMain.class).setup();
        DemoMain a=life.get();assertTrue(a.registering);a.finishIntro();syncUi(a);
        assertTrue(prefs.getBoolean("auto",false));assertTrue(prefs.contains("folder"));assertEquals(cfg,prefs.getString("config",""));
        assertTrue(prefs.getBoolean("intro2",false));assertFalse(a.registering);
        life.pause().stop().destroy();
        life=Robolectric.buildActivity(DemoMain.class).setup();a=life.get();syncUi(a);assertFalse(a.registering);
        life.pause().stop().destroy();
    }
    @Test public void classifications() {
        assertEquals(SCREEN,Groups.classify(VIDEO,"DCIM/Camera","Screenrecording_202603.mp4"));
        assertEquals(CAPTURE,Groups.classify(PHOTO,"Pictures/截图","1.jpg"));
        assertEquals(RECORDING,Groups.classify(AUDIO,"Sounds/录音","1.wav"));
        assertEquals(MOVIE,Groups.classify(VIDEO,"/storage/emulated/0/DCIM/Camera","VID1.mp4"));
        assertEquals(OTHER_IMAGE,Groups.classify(PHOTO,"Pictures/QQ","IMG1.jpg"));
        assertEquals(OTHER_VIDEO,Groups.classify(VIDEO,"Movies","Upload.avi"));
    }
    static Switch findSwitch(View x,String label){
        if(x instanceof Switch&&label.equals(x.getContentDescription()))return (Switch)x;
        if(x instanceof ViewGroup){
            ViewGroup g=(ViewGroup)x;
            for(int i=0;i<g.getChildCount();i++){Switch s=findSwitch(g.getChildAt(i),label);if(s!=null)return s;}
        }
        return null;
    }
    static void syncUi(DemoMain a)throws Exception{
        if(a.scanTask!=null)a.scanTask.get(20,java.util.concurrent.TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
    static void shot(DemoMain a,String name,int width,int height)throws Exception{
        int w=a.dp(width),h=a.dp(height);
        View v=a.root;v.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));v.layout(0,0,w,h);
        Bitmap bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        v.draw(new Canvas(bitmap));
        try(OutputStream stream=new FileOutputStream(name+".png")){bitmap.compress(Bitmap.CompressFormat.PNG,100,stream);}
        bitmap.recycle();
    }

    @Test public void onlySelectedFilesAreSentAndCached()throws Exception{
        Shadows.shadowOf(app).grantPermissions(Library.ACCESS);
        int scope=1<<DOWNLOAD;
        prefs.edit().putInt("scope",scope).commit();
        Library lib=Library.scan(app,prefs,scope);
        assertEquals(2,lib.docs.size());
        byte[] bytes=new byte[(int)lib.docs.get(0).size];
        new Random(54).nextBytes(bytes);
        int[] reads={0};
        for(Library.Doc d:lib.docs){
            assertEquals(DOWNLOAD,d.group);
            Shadows.shadowOf(app.getContentResolver()).registerInputStreamSupplier(d.uri,()->{
                reads[0]++;return new ByteArrayInputStream(bytes);
            });
        }
        String hash=Link.hex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        ByteArrayOutputStream uploaded=new ByteArrayOutputStream();
        Link fake=new Link(app,null){
            @Override String get(String path){
                if(path.equals("/list"))return uploaded.size()==bytes.length?"[{\"ID\":\""+hash+"\"}]":"[]";
                assertTrue(path.startsWith("/upload?id="+hash));
                return "{\"done\":false,\"offset\":0}";
            }
            @Override byte[] request(String path,byte[] chunk,long start,int count)throws Exception{
                assertTrue(path.startsWith("/upload?id="+hash));
                assertTrue(path.endsWith("&offset="+uploaded.size()));
                uploaded.write(chunk);
                return ("{\"offset\":"+uploaded.size()+",\"done\":"+(uploaded.size()==bytes.length)+"}").getBytes("UTF-8");
            }
        };
        assertTrue(fake.sync(scope,false,s->{}).contains("新增 1 个"));
        assertArrayEquals(bytes,uploaded.toByteArray());
        int before=reads[0];
        assertTrue(fake.sync(scope,false,s->{}).contains("已有 2 个"));
        assertEquals(before,reads[0]);
        try{fake.sync(scope,true,s->{});fail("Scheduled upload without consent");}catch(InterruptedException expected){}
        assertEquals(before,reads[0]);
    }
    @Test public void firstRunWithoutNAS()throws Exception{
        prefs.edit().clear().commit();
        ActivityController<DemoMain> life=Robolectric.buildActivity(DemoMain.class).setup();
        DemoMain a=life.get();
        assertNull(a.link);assertNull(a.scanTask);
        shot(a,"pair",411,870);
        life.pause().stop().destroy();
    }

}

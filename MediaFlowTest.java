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
            Object[] row={i,name,size,1732000000+i,folder,1000+i,1691000000000L+i};
            c.addRow(Arrays.copyOf(row,c.getColumnCount()));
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
        a.filter=-1;prefs.edit().putInt("localOrder",2).apply();a.render(false);
        assertEquals(VIDEO,((Library.Doc)a.listView.getItemAtPosition(0)).type());
        prefs.edit().putInt("localOrder",3).apply();a.render(false);
        assertEquals(PHOTO,((Library.Doc)a.listView.getItemAtPosition(0)).type());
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
                if(path.startsWith("/list"))return uploaded.size()==bytes.length?"[{\"ID\":\""+hash+"\"}]":"[]";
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


    @Test public void nasOnlyPhotosCanBeBrowsedWithoutLocalSources()throws Exception{
        prefs.edit().putBoolean("intro2",true).commit();
        ActivityController<DemoMain> life=Robolectric.buildActivity(DemoMain.class).setup();
        DemoMain a=life.get();syncUi(a);assertEquals(0,a.lib.docs.size());
        String pin=String.format("%064x",77);
        java.util.concurrent.atomic.AtomicInteger calls=new java.util.concurrent.atomic.AtomicInteger();
        a.link=new Link(app,cfg.replace("test-identity",pin)){
            @Override byte[] request(String path,byte[] data,long start,int count)throws Exception{
                if(!path.matches("/thumb\\?id=[a-f0-9]{64}"))throw new AssertionError("unexpected full photo transfer");
                calls.incrementAndGet();
                int i=Integer.parseInt(path.substring(path.length()-2),16);
                Bitmap b=Bitmap.createBitmap(240,240,Bitmap.Config.ARGB_8888);
                Canvas c=new Canvas(b);
                android.graphics.Paint p=new android.graphics.Paint(3);
                int[] sky={0xFFf5bdb0,0xFF8cbacc,0xFF88b8ac,0xFFB7A3BC,0xFFF3DA9A,0xFF7fa6b4,0xFFcbdfd6,0xFFf1aa87};
                int[] hill={0xff9a5143,0xff224464,0xff235443,0xff593a61,0xff835432,0xff23596c,0xff30695b,0xff9e4832};
                int q=i%sky.length;
                c.drawColor(sky[q]);p.setColor(0xfffff0cc);c.drawCircle(50+(i*49)%138,42+(i*17)%53,18+(i%4)*5,p);
                for(int j=0;j<3;j++){
                    android.graphics.Path line=new android.graphics.Path();
                    line.moveTo(-15,170+13*j);line.lineTo((i*25+j*47)%200,76+(i%5)*7+j*34);line.lineTo(255,110+j*35);line.lineTo(255,245);line.lineTo(-15,245);line.close();
                    p.setColor(hill[q]);p.setAlpha(90+j*77);c.drawPath(line,p);
                }
                ByteArrayOutputStream out=new ByteArrayOutputStream();b.compress(Bitmap.CompressFormat.JPEG,85,out);b.recycle();return out.toByteArray();
            }
        };
        a.cloud=new ArrayList<>();
        for(int i=0;i<32;i++){
            org.json.JSONObject f=new org.json.JSONObject().put("ID",String.format("%064x",i+1)).put("Name","Image_"+i+".jpg").put("Size",870543).put("When",1704000000000L);
            a.cloud.add(new Main.Cloud(f));
        }
        a.remote();assertTrue(a.listView instanceof GridView);
        shot(a,"cloud",411,870);
        awaitThumbs(a);shot(a,"cloud",411,870);
        assertEquals(3,((GridView)a.listView).getNumColumns());
        assertTrue(calls.get()>0);assertTrue(calls.get()<32);
        int hits=calls.get();a.cache.evictAll();prefs.edit().putInt("cloudColumns",1).apply();a.render(false);
        shot(a,"rows",411,870);awaitThumbs(a);shot(a,"rows",411,870);
        assertEquals(hits,calls.get());
        assertTrue(a.listView instanceof ListView);
        for(int col:new int[]{2,4}){
            prefs.edit().putInt("cloudColumns",col).apply();a.render(false);shot(a,"grid"+col,411,870);
            assertEquals(col,((GridView)a.listView).getNumColumns());awaitThumbs(a);
        }
        life.pause().stop().destroy();
    }
    static void awaitThumbs(DemoMain a)throws Exception {
        java.util.concurrent.CyclicBarrier barrier=new java.util.concurrent.CyclicBarrier(3);
        for(int j=0;j<2;j++)a.thumbs.submit(()->{barrier.await(8,java.util.concurrent.TimeUnit.SECONDS);return true;});
        barrier.await(8,java.util.concurrent.TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }


    @Test public void foldersAndDateOrder() throws Exception{
        prefs.edit().putBoolean("intro2",true).commit();
        ActivityController<DemoMain> life=Robolectric.buildActivity(DemoMain.class).setup();
        DemoMain a=life.get();syncUi(a);
        org.json.JSONObject item=new org.json.JSONObject().put("Name","A.mov").put("Size",6200).put("Media","video")
            .put("ID","a").put("When",1900000000000L).put("Captured",1620000000000L)
            .put("Folders",new org.json.JSONArray().put("Movies/Trip").put("DCIM/Trip"));
        Main.Cloud old=new Main.Cloud(item);
        Main.Cloud recent=new Main.Cloud(item.put("Size",5500000000L).put("ID","b").put("When",1800000000000L)
            .put("Taken",1710000000000L).put("Origin","exif")
            .put("Place",new org.json.JSONArray().put(28.41).put(119.28))
            .put("Folders",new org.json.JSONArray().put("Movies/Camera")));
        Main.Cloud unknown=new Main.Cloud(new org.json.JSONObject().put("Name","unknown.jpg").put("Size",100).put("ID","c").put("When",1990000000000L));
        a.cloud=Arrays.asList(unknown,old,recent);a.remote();
        assertSame(recent,a.listView.getItemAtPosition(0));assertSame(unknown,a.listView.getItemAtPosition(2));
        prefs.edit().putInt("cloudOrder",1).apply();a.render(false);assertSame(old,a.listView.getItemAtPosition(0));
        prefs.edit().putInt("cloudOrder",2).apply();a.render(false);assertSame(recent,a.listView.getItemAtPosition(0));
        prefs.edit().putInt("cloudOrder",5).putInt("cloudColumns",1).apply();a.render(false);
        assertSame(recent,a.listView.getItemAtPosition(0));assertSame(unknown,a.listView.getItemAtPosition(2));
        prefs.edit().putInt("cloudOrder",6).apply();a.render(false);assertSame(unknown,a.listView.getItemAtPosition(0));
        assertSame(recent,a.listView.getItemAtPosition(2));prefs.edit().putInt("cloudOrder",2).apply();
        a.geoFilter=recent.place;a.render(false);assertEquals(1,a.listView.getCount());
        a.geoFilter="";a.album="DCIM/Trip";a.filter=VIDEO;a.render(false);
        assertEquals(1,a.listView.getCount());assertSame(old,a.listView.getItemAtPosition(0));
        a.album="Movies/Trip";a.render(false);assertSame(old,a.listView.getItemAtPosition(0));
        life.pause().stop().destroy();
    }
    @Test public void zoomPanResetAndSwipe()throws Exception{
        int[] flips={0};
        ZoomPhoto v=new ZoomPhoto(app,new ZoomPhoto.Listener(){
            public void step(int d){flips[0]+=d;}public void zoomChanged(float value){}
        });
        v.layout(0,0,600,700);
        v.display(Bitmap.createBitmap(500,500,Bitmap.Config.ARGB_8888),true);
        v.toggle();assertEquals(3f,v.scale(),.01);
        long time=android.os.SystemClock.uptimeMillis();
        v.onTouchEvent(MotionEvent.obtain(time,time,0,490f,320f,0));
        v.onTouchEvent(MotionEvent.obtain(time,time+50,2,150f,325f,0));
        v.onTouchEvent(MotionEvent.obtain(time,time+100,1,140f,325f,0));
        float[] values=new float[9];v.getImageMatrix().getValues(values);assertTrue(values[2]<-600);
        assertEquals(0,flips[0]);
        v.zoomTo(22,200,150);assertEquals(8,v.scale(),.01);
        v.toggle();assertEquals(1,v.scale(),.01);
        time+=900;
        v.onTouchEvent(MotionEvent.obtain(time,time,0,490f,320f,0));
        v.onTouchEvent(MotionEvent.obtain(time,time+50,2,100f,325f,0));
        v.onTouchEvent(MotionEvent.obtain(time,time+100,1,80f,325f,0));
        assertEquals(1,flips[0]);
        time+=1000;
        v.onTouchEvent(MotionEvent.obtain(time,time,0,180f,320f,0));
        MotionEvent.PointerProperties[] pp={new MotionEvent.PointerProperties(),new MotionEvent.PointerProperties()};
        pp[0].id=0;pp[1].id=1;
        MotionEvent.PointerCoords[] xy={new MotionEvent.PointerCoords(),new MotionEvent.PointerCoords()};
        for(int i=0;i<6;i++){
            xy[0].x=180-i*28;xy[1].x=420+i*28;xy[0].y=xy[1].y=320;
            xy[0].pressure=xy[1].pressure=1;
            int action=i==0?261:i==5?262:2;
            v.onTouchEvent(MotionEvent.obtain(time,time+i*20,action,2,pp,xy,0,0,1f,1f,0,0,8194,0));
        }
        v.onTouchEvent(MotionEvent.obtain(time,time+140,1,10f,320f,0));
        assertTrue("pinch",v.scale()>1f);assertEquals(1,flips[0]);
    }
    @Test public void attachSourcesToExistingVideosWithoutSendingFiles() throws Exception{
        Shadows.shadowOf(app).grantPermissions(Library.ACCESS);
        int mask=(1<<SCREEN)|(1<<MOVIE)|(1<<OTHER_VIDEO);
        prefs.edit().putInt("scope",mask).apply();
        Library snap=Library.scan(app,prefs,mask);assertEquals(67,snap.docs.size());
        String id=String.format("%064x",116);
        try(ArchiveIndex index=new ArchiveIndex(app,"test-identity")){
           for(Library.Doc x:snap.docs)index.remember(x,id);
        }
        Set<String> sources=new TreeSet<>();
        Link l=new Link(app,null){
            @Override String get(String path){
                assertEquals("/list?catalog=1",path);
                return "{\"Items\":[{\"ID\":\""+id+"\"}],\"Pending\":0}";
            }
            @Override byte[] request(String path,byte[] chunk,long start,int n)throws Exception{
                assertEquals("/sources",path);
                org.json.JSONArray data=new org.json.JSONArray(new String(chunk,"UTF-8"));
                for(int j=0;j<data.length();j++){
                    org.json.JSONObject x=data.getJSONObject(j);assertEquals("video",x.getString("Media"));
                    assertTrue(x.getLong("Captured")>0);sources.add(x.getString("Folder"));
                }
                return ("{\"stored\":"+data.length()+"}").getBytes("UTF-8");
            }
        };
        assertTrue(l.sync(mask,false,s->{}).contains("已有 67 个"));
        assertEquals(new TreeSet<>(Arrays.asList("DCIM/Camera","Movies/ScreenRecorder")),sources);
    }


    @Test public void streamingTransferUsesPairedLanAndKeepsResumeOffset()throws Exception{
        assertTrue(Link.sharesSubnet(new byte[]{10,0,1,4},new byte[]{10,0,1,7},24));
        assertFalse(Link.sharesSubnet(new byte[]{10,0,1,4},new byte[]{10,0,2,4},24));
        assertFalse(Link.sharesSubnet(new byte[]{10,0,1,4},new byte[]{10,0,1,5},32));
        int mask=1<<MOVIE;prefs.edit().putInt("scope",mask).commit();
        byte[] file=new byte[7*1024*1024+13];new Random(55).nextBytes(file);
        String id=Link.hex(java.security.MessageDigest.getInstance("SHA-256").digest(file));
        ByteArrayOutputStream actual=new ByteArrayOutputStream();
        actual.write(file,0,120000);
        Library.Doc doc=new Library.Doc(Uri.parse("content://media/external/video/media/147"),"large.mp4",file.length,MOVIE,"Camera",1700000000,3);
        Shadows.shadowOf(app.getContentResolver()).registerInputStreamSupplier(doc.uri,()->new ByteArrayInputStream(file));
        int[] requests={0};
        Link l=new Link(app,null){
            @Override String get(String path){return "{\"offset\":120000,\"done\":false,\"streamMax\":134217728}";}
            @Override javax.net.ssl.HttpsURLConnection connect(String h,String path)throws Exception{
                assertTrue(path.endsWith("&offset=120000"));requests[0]++;
                return new javax.net.ssl.HttpsURLConnection(new java.net.URL("https://localhost")){
                    public void disconnect(){}
                    public void connect(){}
                    public boolean usingProxy(){return false;}
                    public String getCipherSuite(){return "fixture";}
                    public java.security.cert.Certificate[] getLocalCertificates(){return null;}
                    public java.security.cert.Certificate[] getServerCertificates(){return null;}
                    public OutputStream getOutputStream(){return actual;}
                    public int getResponseCode(){return 200;}
                    public InputStream getInputStream()throws IOException{
                        return new ByteArrayInputStream(("{\"offset\":"+actual.size()+",\"done\":true}").getBytes("UTF-8"));
                    }
                };
            }
        };
        l.host="192.168.50.20:24483";
        Link.Meter m=new Link.Meter(s->{});
        assertTrue(l.sendFile(doc,id,mask,false,"Test",s->{},m,new byte[512*1024]));
        assertEquals(1,requests[0]);assertEquals(file.length-120000,m.all);
        assertArrayEquals(file,actual.toByteArray());
    }

}

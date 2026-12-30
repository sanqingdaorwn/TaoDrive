package cn.taodrive;

import android.app.Application;
import android.content.*;
import android.content.pm.ProviderInfo;
import android.database.*;
import android.net.Uri;
import java.io.*;
import java.util.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowContentResolver;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(manifest=Config.NONE,sdk=35)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
public class SafetyFlowTest {
    Application app;
    SharedPreferences prefs;
    static String fixtureId(int n){return String.format(Locale.ROOT,"%064x",n);}
    static String config(String user)throws Exception{
        return new JSONObject().put("pin",fixtureId(177)).put("hosts",new JSONArray()).put("key",user+fixtureId(222)).toString();
    }
    static String user(int n){return String.format(Locale.ROOT,"%032x.",n);}
    static class Photos extends ContentProvider {
        public boolean onCreate(){return true;}
        public Uri insert(Uri uri,ContentValues values){throw new AssertionError();}
        public String getType(Uri u){return "image/jpeg";}
        public int update(Uri u,ContentValues v,String s,String[] p){throw new AssertionError();}
        public int delete(Uri u,String s,String[] p){throw new AssertionError("must not delete originals");}
        public Cursor query(Uri uri,String[] cols,String selection,String[] args,String order){
            MatrixCursor c=new MatrixCursor(cols);
            if(uri.toString().contains("images"))for(int i=1;i<=4;i++)
                c.addRow(new Object[]{i,"sample"+i+".jpg",1024L,1710000000L,"DCIM/",100+i,1710000000000L});
            return c;
        }
    }
    @Before public void prepare()throws Exception{
        app=RuntimeEnvironment.getApplication();
        prefs=app.getSharedPreferences("vault",0);prefs.edit().clear().putString("config",config("")).commit();
        ProviderInfo info=new ProviderInfo();info.authority="media";
        Photos p=new Photos();p.attachInfo(app,info);ShadowContentResolver.registerProviderInternal("media",p);
        Shadows.shadowOf(app).grantPermissions(Library.ACCESS);
        SafetyService.current=null;
    }
    class FakeLink extends Link {
        int reads,calls;
        boolean fail,partial;
        FakeLink()throws Exception{super(app,null);}
        @Override String sha(Library.Doc f)throws Exception{
            reads++;long n=ContentUris.parseId(f.uri);if(n==4)throw new FileNotFoundException();
            return fixtureId((int)n);
        }
        @Override byte[] request(String path,byte[] data,long offset,int count)throws Exception{
            if(path.equals("/manifest"))throw new IllegalStateException("NAS HTTP 404");
            assertTrue(path.startsWith("/safety"));
            calls++;
            if(fail&&calls==2)throw new IllegalStateException("interrupted");
            JSONArray req=new JSONArray(new String(data,"UTF-8"));
            assertTrue(req.length()<=24);
            JSONObject res=new JSONObject();
            for(int i=0;i<req.length();i++){
                String id=req.getString(i);
                if(partial&&i==0)continue;
                res.put(id,id.equals(fixtureId(2))?"single":id.equals(fixtureId(3))?"error":"safe");
            }
            return res.toString().getBytes("UTF-8");
        }
        @Override String get(String path)throws Exception{
            assertEquals("/list?catalog=1",path);
            JSONArray rows=new JSONArray();
            for(int i=1;i<=28;i++)rows.put(new JSONObject().put("ID",fixtureId(i)).put("Size",1024L));
            return new JSONObject().put("Items",rows).toString();
        }
    }
    @Test public void memberScopePreservesLegacyAndPartitionsAllCaches()throws Exception{
        Link old=new Link(app,null),a=new Link(app,config(user(1))),b=new Link(app,config(user(2)));
        assertEquals(old.pin,old.certificate);
        assertEquals(a.certificate,b.certificate);
        assertNotEquals(a.pin,b.pin);assertNotEquals(a.pin,old.pin);
        assertEquals(64,a.pin.length());assertTrue(old.current());assertFalse(a.current());
        try(Offline left=new Offline(a);Offline right=new Offline(b)){
            left.state(fixtureId(1),"safe");Map<String,String> out=new HashMap<>();right.statuses(out);assertTrue(out.isEmpty());
        }
        JSONObject qr=new JSONObject(config(user(1)));qr.remove("key");qr.put("pair",user(1)+fixtureId(333));
        assertEquals(a.pin,Link.scope(qr));
    }
    @Test public void resumesAfterSecondBatchAndOnlyOffersVerifiedFiles()throws Exception{
        SafetyService service=Robolectric.buildService(SafetyService.class).create().get();
        FakeLink l=new FakeLink();long now=System.currentTimeMillis();
        SafetyService.Run r=SafetyService.current=new SafetyService.Run(l.pin,now);
        l.fail=true;
        try{service.inspect(r,l);fail();}catch(IllegalStateException expected){assertEquals("interrupted",expected.getMessage());}
        assertTrue(r.ready.isEmpty());assertEquals(24,r.results.size());assertEquals(4,l.reads);
        l.fail=false;
        SafetyService.Run resumed=SafetyService.current=new SafetyService.Run(l.pin,now);
        service.inspect(resumed,l);
        assertEquals(3,l.calls);assertEquals(5,l.reads);
        assertEquals(28,resumed.results.size());assertEquals(1,resumed.ready.size());
        assertEquals("sample1.jpg",resumed.ready.get(0).name);
        assertEquals(1024,resumed.bytes);assertTrue(resumed.line.contains("无法读取 1"));
        assertTrue(resumed.line.contains("异常 1"));
        try(Offline db=new Offline(l)){
            Library.Doc f=resumed.ready.get(0);
            assertEquals(fixtureId(1),db.localHash(f,now));
            assertNull(db.localHash(new Library.Doc(f.uri,f.name,f.size,f.group,f.album,f.modified,f.generation+1),now));
        }
    }
    @Test public void refusesPartialResponseAndSwitchOrPause()throws Exception{
        SafetyService service=Robolectric.buildService(SafetyService.class).create().get();
        FakeLink l=new FakeLink();SafetyService.Run r=SafetyService.current=new SafetyService.Run(l.pin,System.currentTimeMillis());
        l.partial=true;
        try{service.inspect(r,l);fail();}catch(JSONException expected){}
        assertTrue(r.ready.isEmpty());
        r.cancelled=true;
        try{SafetyService.guard(r,l);fail();}catch(InterruptedException expected){}
        r.cancelled=false;prefs.edit().putString("config",config(user(2))).commit();
        try{SafetyService.guard(r,l);fail();}catch(InterruptedException expected){}
    }
    public static class LocalService extends SafetyService {
        Link fake;
        @Override Link connect(){return fake;}
    }
    @Test public void redeliveryStartsWithoutActivityAndCompletes()throws Exception{
        LocalService service=Robolectric.buildService(LocalService.class).create().get();
        FakeLink l=new FakeLink();service.fake=l;
        long stamp=System.currentTimeMillis();
        SafetyService.progress(app).edit().putLong(l.pin,stamp).commit();
        Intent command=new Intent(app,SafetyService.class).putExtra("pin",l.pin).putExtra("start",stamp);
        int result=service.onStartCommand(command,android.app.Service.START_FLAG_REDELIVERY,4);
        assertEquals(android.app.Service.START_REDELIVER_INTENT,result);
        service.worker.join(15000);
        SafetyService.Run r=SafetyService.current;
        assertFalse(r.running);assertTrue(r.line,r.complete);assertEquals(1,r.ready.size());
        assertEquals(0,SafetyService.unfinished(app,l.pin));
        assertEquals(android.app.Service.START_NOT_STICKY,service.onStartCommand(command,0,5));
    }
    @Test public void checkpointExpires(){
        String key=fixtureId(177);long now=System.currentTimeMillis();
        SafetyService.progress(app).edit().putLong(key,now).commit();
        assertEquals(now,SafetyService.unfinished(app,key));
        SafetyService.progress(app).edit().putLong(key,now-86401000L).commit();
        assertEquals(0,SafetyService.unfinished(app,key));
    }
}

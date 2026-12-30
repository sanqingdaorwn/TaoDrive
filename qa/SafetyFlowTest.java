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
    @Before public void prepare()throws Exception{
        app=RuntimeEnvironment.getApplication();
        prefs=app.getSharedPreferences("vault",0);prefs.edit().clear().putString("config",config("")).commit();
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
}

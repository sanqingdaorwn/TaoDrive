package cn.taodrive;
import android.app.*;
import android.content.*;
import android.os.*;
import android.view.*;
import android.hardware.biometrics.*;

public class Privacy extends Application implements Application.ActivityLifecycleCallbacks {
    int count;
    boolean locked;
    public void onCreate(){super.onCreate();registerActivityLifecycleCallbacks(this);locked=enabled(this);}
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("privacy",0);}
    static boolean enabled(Context c){return prefs(c).getBoolean("lock",false);}
    static void configure(Main a){
        if(!a.getSystemService(KeyguardManager.class).isDeviceSecure()){a.toast("请先设置手机锁屏密码");return;}
        boolean next=!enabled(a);
        new AlertDialog.Builder(a).setTitle(next?"开启应用锁？":"关闭应用锁？").setMessage("使用手机系统验证。指纹和人脸可用性取决于系统，支持锁屏密码。开启后禁止截屏。")
          .setPositiveButton("确认",(d,i)->{prefs(a).edit().putBoolean("lock",next).apply();((Privacy)a.getApplication()).locked=next;a.recreate();}).setNegativeButton("取消",null).show();
    }
    static class Curtain {
        static void hide(Activity a){a.getWindow().getDecorView().setVisibility(View.INVISIBLE);}
        static void show(Activity a){a.getWindow().getDecorView().setVisibility(View.VISIBLE);}
    }
    public void onActivityCreated(Activity a,Bundle b){if(enabled(a))a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);}
    public void onActivityStarted(Activity a){
        count++;
        if(a instanceof Unlock)return;
        if(locked&&enabled(a)){
            Curtain.hide(a);a.startActivity(new Intent(a,Unlock.class));
        }
    }
    public void onActivityResumed(Activity a){
        if(a instanceof Unlock)return;
        if(!enabled(a)||!locked)Curtain.show(a);
        else Curtain.hide(a);
    }
    public void onActivityPaused(Activity a){}
    public void onActivityStopped(Activity a){
        count=Math.max(0,count-1);
        if(count==0&&!a.isChangingConfigurations()&&enabled(a))locked=true;
    }
    public void onActivitySaveInstanceState(Activity a,Bundle b){}
    public void onActivityDestroyed(Activity a){}
    public static final class Unlock extends Activity {
        boolean done;
        public void onCreate(Bundle b){
            super.onCreate(b);
            android.widget.TextView label=new android.widget.TextView(this);label.setGravity(Gravity.CENTER);
            label.setText("桃夭云盘 · 请验证身份");setContentView(label);
            KeyguardManager km=getSystemService(KeyguardManager.class);
            if(!km.isDeviceSecure()){finishAffinity();return;}
            if(Build.VERSION.SDK_INT>=30){
                BiometricPrompt gate=new BiometricPrompt.Builder(this).setTitle("解锁桃夭云盘")
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG|BiometricManager.Authenticators.DEVICE_CREDENTIAL).build();
                gate.authenticate(new CancellationSignal(),getMainExecutor(),new BiometricPrompt.AuthenticationCallback(){
                    public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r){unlock();}
                    public void onAuthenticationError(int code,CharSequence msg){if(!done&&!isChangingConfigurations())finishAffinity();}
                });
            }else{
                Intent i=km.createConfirmDeviceCredentialIntent("解锁桃夭云盘","请验证手机密码");
                if(i==null)finishAffinity();else startActivityForResult(i,11);
            }
        }
        void unlock(){done=true;((Privacy)getApplication()).locked=false;finish();}
        protected void onActivityResult(int n,int r,Intent i){if(n==11&&r==RESULT_OK)unlock();else finishAffinity();}
        public void onBackPressed(){finishAffinity();}
    }
}

package cn.taodrive;
import android.app.*;
import android.content.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import android.hardware.Camera;
import com.google.zxing.*;
import com.google.zxing.common.*;
import com.google.zxing.qrcode.*;
public class Scan extends Activity implements SurfaceHolder.Callback,Camera.PreviewCallback{
 Camera cam;long next;
 public void finish(){super.finish();WindowMotion.closed(this);}
 public void onCreate(Bundle b){super.onCreate(b);WindowMotion.activity(this);SurfaceView s=new SurfaceView(this);s.getHolder().addCallback(this);setContentView(s);Toast.makeText(this,"将电脑上的配对码完整放入画面中央",Toast.LENGTH_LONG).show();}
 public void surfaceCreated(SurfaceHolder h){
 try{cam=Camera.open();cam.setDisplayOrientation(90);Camera.Parameters p=cam.getParameters();
 if(p.getSupportedFocusModes().contains("continuous-picture"))p.setFocusMode("continuous-picture");
 cam.setParameters(p);cam.setPreviewDisplay(h);cam.setPreviewCallback(this);cam.startPreview();}
 catch(Exception e){Toast.makeText(this,"相机不可用",Toast.LENGTH_LONG).show();finish();}}
 public void surfaceChanged(SurfaceHolder h,int f,int w,int ht){}
 public void surfaceDestroyed(SurfaceHolder h){if(cam!=null){cam.setPreviewCallback(null);cam.release();cam=null;}}
 public void onPreviewFrame(byte[] b,Camera c){
 if(System.currentTimeMillis()<next)return;next=System.currentTimeMillis()+250;
 try{Camera.Size s=c.getParameters().getPreviewSize();String code=new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(new PlanarYUVLuminanceSource(b,s.width,s.height,0,0,s.width,s.height,false)))).getText();
 if(code.startsWith("{")&&code.contains("\"pair\"")){c.setPreviewCallback(null);setResult(-1,new Intent().putExtra("qr",code));finish();}
 }catch(Exception ignored){}}
}

import com.google.zxing.*;
import com.google.zxing.common.*;
import com.google.zxing.qrcode.*;
import java.awt.image.*;
import java.util.*;
import java.io.*;
import java.nio.file.*;
class CheckQR{
 public static void main(String[] args)throws Exception{
 String data=Files.readString(Path.of("TaoVault/Pair.html")).split("base64,")[1].split("'")[0];
 BufferedImage img=javax.imageio.ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(data)));
 int w=img.getWidth(),h=img.getHeight();
 int[] pixels=img.getRGB(0,0,w,h,null,0,w);
 byte[] y=new byte[pixels.length];for(int i=0;i<y.length;i++)y[i]=(byte)(pixels[i]&255);
 BinaryBitmap code=new BinaryBitmap(new HybridBinarizer(new PlanarYUVLuminanceSource(y,w,h,0,0,w,h,false)));
 try{System.out.print(new QRCodeReader().decode(code).getText());}
 catch(ReaderException e){System.out.print(new QRCodeReader().decode(code,Collections.singletonMap(DecodeHintType.PURE_BARCODE,Boolean.TRUE)).getText());}
 }
}

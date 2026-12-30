package cn.taodrive;

import android.content.*;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.*;
import java.util.*;

// Read-only handoff to the Android package installer. The provider is not
// exported. An explicit URI grant names one verified private APK exactly.
public final class VerifiedApk extends ContentProvider {
    static final String MIME="application/vnd.android.package-archive";
    static Uri uri(Context c,File file)throws IOException{
        Uri u=new Uri.Builder().scheme("content").authority(c.getPackageName()+".verifiedapk")
            .appendPath(file.getParentFile().getName()).appendPath(file.getName()).build();
        if(!resolve(c,u).equals(file.getCanonicalFile()))throw new FileNotFoundException();
        return u;
    }
    private static File resolve(Context c,Uri u)throws IOException{
        List<String> parts=u.getPathSegments();
        String kind=c.getPackageName().equals("cn.taodrive")?"stable":"preview";
        if(!"content".equals(u.getScheme())||!(c.getPackageName()+".verifiedapk").equals(u.getAuthority())||
           parts.size()!=2||!parts.get(0).matches("mobile-[a-f0-9]{64}-"+kind)||
           !parts.get(1).matches("[1-9][0-9]{0,9}-[a-f0-9]{64}\\.apk"))throw new FileNotFoundException();
        File root=c.getNoBackupFilesDir().getCanonicalFile();
        File file=new File(new File(root,parts.get(0)),parts.get(1));
        if(!file.equals(file.getCanonicalFile())||!file.isFile()||file.length()<1||file.length()>(512L<<20))
            throw new FileNotFoundException();
        return file;
    }
    public boolean onCreate(){return true;}
    public String getType(Uri u){return MIME;}
    public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
        if(!"r".equals(mode))throw new FileNotFoundException();
        try{return ParcelFileDescriptor.open(resolve(getContext(),uri),ParcelFileDescriptor.MODE_READ_ONLY);}
        catch(IOException e){throw new FileNotFoundException();}
    }
    public Cursor query(Uri u,String[] projection,String where,String[] params,String order){
        if(projection==null)projection=new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE};
        MatrixCursor out=new MatrixCursor(projection);
        try{
            File f=resolve(getContext(),u);
            Object[] row=new Object[projection.length];
            for(int i=0;i<row.length;i++){
                if(OpenableColumns.DISPLAY_NAME.equals(projection[i]))row[i]="TaoDrive-"+f.getName().split("-")[0]+".apk";
                if(OpenableColumns.SIZE.equals(projection[i]))row[i]=f.length();
            }
            out.addRow(row);
        }catch(IOException ignored){}
        return out;
    }
    public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}
    public int update(Uri u,ContentValues v,String s,String[] args){throw new UnsupportedOperationException();}
    public int delete(Uri u,String s,String[] args){throw new UnsupportedOperationException();}
}

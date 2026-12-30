package cn.taodrive;

import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import java.io.IOException;
import java.util.*;
import static cn.taodrive.Groups.*;

/** A snapshot built off the main thread. It never grants access or uploads files. */
final class Library {
    static final int NONE=0, SOME=1, ALL=2;
    static final String LEGACY="android.permission.READ_EXTERNAL_STORAGE";
    static final String PARTIAL="android.permission.READ_MEDIA_VISUAL_USER_SELECTED";
    static final String[] ACCESS={"android.permission.READ_MEDIA_IMAGES",
            "android.permission.READ_MEDIA_VIDEO","android.permission.READ_MEDIA_AUDIO"};
    static final Uri[] COLLECTIONS={MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,MediaStore.Audio.Media.EXTERNAL_CONTENT_URI};

    static boolean granted(Context c,String permission) {
        return c.checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED;
    }
    static int access(Context c,int type) {
        if(type==FOLDER)return c.getSharedPreferences("vault",0).contains("folder")?ALL:NONE;
        if(Build.VERSION.SDK_INT<33)return granted(c,LEGACY)?ALL:NONE;
        if(granted(c,ACCESS[type]))return ALL;
        if(type!=AUDIO && Build.VERSION.SDK_INT>=34 && granted(c,PARTIAL)) return SOME;
        return NONE;
    }
    static String[] requests(int sdk, boolean visual, boolean audio) {
        if(sdk<33)return new String[]{LEGACY};
        ArrayList<String> list=new ArrayList<>();
        if(visual){
            list.add(ACCESS[PHOTO]);list.add(ACCESS[VIDEO]);
            if(sdk>=34)list.add(PARTIAL);
        }
        if(audio)list.add(ACCESS[AUDIO]);
        return list.toArray(new String[0]);
    }
    static int mask(SharedPreferences p) {
        return p.getInt("scope",p.contains("folder")?CUSTOM_BIT:0);
    }
    static String folderLabel(SharedPreferences p) {
        String tree=p.getString("folder",null);
        return tree==null?"选择目录":DocumentsContract.getTreeDocumentId(Uri.parse(tree));
    }
    static final class Doc {
        final Uri uri;
        final String name,album;
        String folder="";long captured=0,duration=0;
        final int group;
        final long size,modified,generation;
        Doc(Uri u,String n,long len,int g,String a,long m,long version) {
            uri=u;name=n;size=len;group=g;album=a;modified=m;generation=version;
        }
        int type(){return KIND[group];}
        // Only cache stable MediaStore revisions. Always re-hash before a local cleanup.
        String revision() {
            if(generation<=0 || group==CUSTOM)return "";
            return size+"|"+modified+"|"+generation+"|"+name;
        }
    }
    final ArrayList<Doc> docs=new ArrayList<>();
    final int[] count=new int[LABELS.length],number=new int[4],permission=new int[4];
    final long[] bytes=new long[LABELS.length],volume=new long[4];
    final boolean[] unavailable=new boolean[4];
    void add(Doc d){
        docs.add(d);
        count[d.group]++;bytes[d.group]+=d.size;
        number[d.type()]++;volume[d.type()]+=d.size;
    }
    long sum(int mask,boolean sizes){
        long total=0;
        for(int g=0;g<count.length;g++)if(selected(mask,g))total+=sizes?bytes[g]:count[g];
        return total;
    }
    int missing(int mask) {
        for(int g=0;g<count.length;g++)if(selected(mask,g)
            && (permission[KIND[g]]==NONE||unavailable[KIND[g]]))return KIND[g];
        return -1;
    }
    static Library scan(Context c,SharedPreferences prefs,int mask)throws InterruptedException {
        Library result=new Library();
        for(int t=0;t<4;t++){
            check();
            result.permission[t]=access(c,t);
            boolean need=false;
            for(int g=0;g<LABELS.length;g++)if(KIND[g]==t&&selected(mask,g))need=true;
            if(!need||result.permission[t]==NONE)continue;
            try{
                List<Doc> rows=t==FOLDER
                    ?folder(c,Uri.parse(prefs.getString("folder",""))):media(c,t);
                for(Doc d:rows)if(selected(mask,d.group))result.add(d);
            }catch(IOException|RuntimeException denied){result.unavailable[t]=true;}
        }
        result.docs.sort((a,b)->Long.compare(b.captured>0?b.captured:b.modified,a.captured>0?a.captured:a.modified));
        return result;
    }
    static void check() throws InterruptedException {
        if(Thread.currentThread().isInterrupted())throw new InterruptedException();
    }
    static List<Doc> folder(Context c,Uri root)throws IOException,InterruptedException{
        List<Doc> rows=new ArrayList<>();
        Uri kids=DocumentsContract.buildChildDocumentsUriUsingTree(root,DocumentsContract.getTreeDocumentId(root));
        try(Cursor x=c.getContentResolver().query(kids,new String[]{"document_id","_display_name","_size","mime_type","last_modified"},null,null,null)){
            if(x==null)throw new IOException("无法读取目录");
            while(x.moveToNext()){
                check();
                if(DocumentsContract.Document.MIME_TYPE_DIR.equals(x.getString(3))||x.getLong(2)<=0||x.isNull(1))continue;
                Uri u=DocumentsContract.buildDocumentUriUsingTree(root,x.getString(0));
                String folder=DocumentsContract.getTreeDocumentId(root);
                int sep=folder.indexOf(':');if(sep>=0)folder=folder.substring(sep+1);
                if(folder.indexOf('/')==-1 && folder.matches("[0-9]+"))folder="自定义目录";
                Doc doc=new Doc(u,x.getString(1),x.getLong(2),CUSTOM,"自定义目录",x.getLong(4),0);
                doc.folder=folder;rows.add(doc);
            }
        }
        return rows;
    }
    static List<Doc> media(Context c,int type)throws IOException,InterruptedException{
        int sdk=Build.VERSION.SDK_INT;
        Uri base=COLLECTIONS[type];
        List<Doc> rows=new ArrayList<>();
        List<String> cols=new ArrayList<>(Arrays.asList("_id","_display_name","_size","date_modified",
                sdk>=29?"relative_path":"_data"));
        if(sdk>=30)cols.add("generation_modified");
        if(type==VIDEO)cols.add("duration");
        if(type==PHOTO||type==VIDEO)cols.add("datetaken");
        String where="_size>0"+(sdk>=29?" AND is_pending=0":"")+(sdk>=30?" AND is_trashed=0":"");
        try(Cursor x=c.getContentResolver().query(base,cols.toArray(new String[0]),where,null,"date_modified DESC")){
            if(x==null)throw new IOException("媒体库不可用");
            while(x.moveToNext()){
                check();
                String name=x.getString(1);
                if(name==null||name.isEmpty()||x.getLong(2)<=0)continue;
                String path=x.isNull(4)?"":x.getString(4);
                if(sdk<29)path=path.substring(0,Math.max(0,path.lastIndexOf('/')))
                    .replaceFirst("^/storage/(emulated/[0-9]+|[^/]+)/","").replaceFirst("^/sdcard/","");
                while(path.endsWith("/"))path=path.substring(0,path.length()-1);
                String album=path.substring(path.lastIndexOf('/')+1);
                Doc item=new Doc(ContentUris.withAppendedId(base,x.getLong(0)),name,x.getLong(2),
                        classify(type,path,name),album.isEmpty()?"未分类":album,x.getLong(3)*1000,
                        sdk>=30?x.getLong(5):0);
                item.folder=path;
                if(type==VIDEO)item.duration=x.getLong(cols.size()-2);
                if(type==PHOTO||type==VIDEO)item.captured=x.getLong(cols.size()-1);
                rows.add(item);
            }
        }
        return rows;
    }
}

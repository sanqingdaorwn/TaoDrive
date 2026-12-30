package cn.taodrive;

import android.content.ContentResolver;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.IOException;
import java.util.*;

// Every component is supplied to the document provider as a display name. No
// server path is treated as a file URI or as an existing local directory.
final class BatchFolders {
    private final ContentResolver resolver;
    private final Uri root;
    private final Map<String,Uri> folders=new HashMap<>();
    private final Map<Uri,Set<String>> used=new HashMap<>();
    private final Set<Uri> created=new HashSet<>();
    final String title;

    BatchFolders(ContentResolver cr,Uri tree)throws Exception {
        resolver=cr;
        Uri base=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
        title="桃夭下载-"+new java.text.SimpleDateFormat("yyyyMMdd-HHmmss",Locale.US).format(new Date())
            +"-"+UUID.randomUUID().toString().substring(0,5);
        created.add(base);
        root=create(base,DocumentsContract.Document.MIME_TYPE_DIR,title);
    }
    private Uri create(Uri parent,String type,String name)throws Exception {
        Uri child=DocumentsContract.createDocument(resolver,parent,type,name);
        if(child==null||!created.add(child))throw new IOException("文件夹不可写或名称已占用");
        return child;
    }
    private static String limit(String name,int bytes){
        int total=0,i=0;
        while(i<name.length()){
            int cp=name.codePointAt(i);
            total+=cp<128?1:cp<2048?2:cp<65536?3:4;
            if(total>bytes)break;
            i+=Character.charCount(cp);
        }
        return name.substring(0,i);
    }
    private String available(Uri parent,String name,boolean file) {
        String raw=name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}\\u202a-\\u202e\\u2066-\\u2069]","_")
            .trim().replaceAll("^[. ]+|[. ]+$","");
        if(raw.isEmpty())raw=file?"未命名":Main.UNKNOWN_DIR;
        int dot=file?raw.lastIndexOf('.'):-1;
        String ext=dot>0&&raw.length()-dot<=16?raw.substring(dot):"";
        String base=limit(raw.substring(0,raw.length()-ext.length()),file?168:106);
        Set<String> names=used.computeIfAbsent(parent,k->new TreeSet<>(String.CASE_INSENSITIVE_ORDER));
        String candidate=base+ext;
        for(int n=2;!names.add(candidate);n++)candidate=base+" ("+n+")"+ext;
        return candidate;
    }
    Uri directory(Main.Cloud f,String album,boolean preserve)throws Exception {
        if(!preserve)return root;
        String source=!album.isEmpty()&&f.folders.contains(album)?album:f.folders.isEmpty()?Main.UNKNOWN_DIR:f.folders.get(0);
        String[] components=source.replace('\\','/').split("/+",12);
        Uri current=root;
        StringBuilder key=new StringBuilder();
        for(String part:components){
            if(part.isEmpty())continue;
            key.append(part.length()).append(':').append(part);
            String path=key.toString();
            Uri next=folders.get(path);
            if(next==null){
                next=create(current,DocumentsContract.Document.MIME_TYPE_DIR,available(current,part,false));
                folders.put(path,next);
            }
            current=next;
        }
        return current;
    }
    Uri file(Uri parent,String mime,String name)throws Exception {
        return create(parent,mime==null?"application/octet-stream":mime,available(parent,name,true));
    }
    void incomplete(Uri dest,String id) {
        try{DocumentsContract.renameDocument(resolver,dest,"未完成-"+id.substring(0,12)+"-"+UUID.randomUUID().toString().substring(0,5)+".incomplete");}
        catch(Exception ignored){}
    }
}

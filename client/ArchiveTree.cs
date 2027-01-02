using System;
using System.IO;
using System.Linq;
using System.Text;
using System.Collections.Generic;
using System.Security.Cryptography;
using System.Threading;

namespace TaoClient {
    // A supplement is only needed when a content-addressed file cannot describe a
    // second name, an empty directory or a zero-length file on a 0.9.14 NAS.
    public sealed class TreeRecord {
        public string Folder {get;set;}
        public string Name {get;set;}
        public string Content {get;set;} // null: dir, "" : empty file, otherwise object ID
    }
    public sealed class TreeDocument {
        public string Format {get;set;}
        public TreeRecord[] Records {get;set;}
    }
    sealed partial class DriveApi {
        internal const string RootLabel="电脑上传";
        const string IndexLabel="电脑目录记录",IndexFormat="TaoDrive.Tree.1";
        readonly Dictionary<string,TreeDocument> trees=new Dictionary<string,TreeDocument>();

        static bool Segment(string text) {
            return !String.IsNullOrEmpty(text)&&text!="."&&text!=".."&&text.Length<=255
                &&text.IndexOfAny(Path.GetInvalidFileNameChars())<0&&!text.Any(Char.IsControl);
        }
        static bool ValidRecord(TreeRecord e) {
            return e!=null&&e.Folder!=null&&e.Folder.Length<=2048&&
                (e.Folder==RootLabel||e.Folder.StartsWith(RootLabel+"/",StringComparison.Ordinal))&&
                e.Folder.Split('/').All(Segment)&&Segment(e.Name)&&
                (String.IsNullOrEmpty(e.Content)||HashID.IsMatch(e.Content));
        }
        internal static bool IndexItem(Entry e) {
            return e.Size>0&&e.Size<=1024*1024&&e.Name=="目录记录-"+e.ID.Substring(0,16)+".taotree"
                &&e.Folders!=null&&e.Folders.Contains(IndexLabel);
        }
        // No paths supplied by the NAS are used for local I/O. These are display
        // names, resolved only against the active account's live manifest.
        internal TreeDocument ReadTree(Entry item,CancellationToken ct) {
            TreeDocument parsed;
            if(trees.TryGetValue(item.ID,out parsed))return parsed;
            byte[] body;
            using(var res=Open("GET","/file?id="+item.ID,null,ct)){
                if(res.ContentLength!=item.Size)throw new IOException("目录记录长度不符。");
                body=ReadReply(res,ct);
            }
            if(Digest(body)!=item.ID)throw new IOException("目录记录校验失败。");
            parsed=Decode<TreeDocument>(body);
            if(parsed==null||parsed.Format!=IndexFormat||parsed.Records==null||parsed.Records.Length>1000||!parsed.Records.All(ValidRecord))
                throw new InvalidDataException("目录记录格式无效。");
            trees[item.ID]=parsed;
            return parsed;
        }
        internal void ConfirmDocument(string id,CancellationToken ct){
            if(!HashID.IsMatch(id)||Decode<Ack>(Send("GET","/verify?id="+id,null,ct)).verified!=id)
                throw new IOException("NAS 目录记录核对失败。");
        }
        internal string SaveTree(IEnumerable<TreeRecord> records,CancellationToken ct) {
            var doc=new TreeDocument{Format=IndexFormat,Records=records.ToArray()};
            if(!doc.Records.All(ValidRecord))throw new IOException("目录或名称无法保存，请先保留本地文件。");
            var bytes=Encode(doc);
            if(bytes.Length>1024*1024)throw new IOException("目录记录超出单页限制。");
            string name="目录记录-"+Digest(bytes).Substring(0,16)+".taotree";
            using(var ms=new MemoryStream(bytes,false))
                return SendContent(ms,name,IndexLabel,0,delegate{},ct);
        }
        internal static string LocalHash(FileStream file,Action<string,long,long> progress,CancellationToken token) {
            byte[] data=new byte[512*1024];
            using(var h=SHA256.Create()){
                int n;
                while((n=file.Read(data,0,data.Length))!=0){
                    token.ThrowIfCancellationRequested();
                    h.TransformBlock(data,0,n,null,0);
                    progress("复核本机",file.Position,file.Length);
                }
                h.TransformFinalBlock(new byte[0],0,0);
                return Hex(h.Hash);
            }
        }
    }

    sealed class ArchiveTree {
        internal const string DirectoryKind="directory";
        readonly Dictionary<string,List<Entry>> children=new Dictionary<string,List<Entry>>(StringComparer.Ordinal);
        readonly Dictionary<string,Entry> dirs=new Dictionary<string,Entry>(StringComparer.Ordinal);
        readonly HashSet<string> paths=new HashSet<string>(StringComparer.Ordinal);
        readonly HashSet<string> records=new HashSet<string>(StringComparer.Ordinal);
        internal readonly HashSet<string> Documents=new HashSet<string>();
        internal int Unreadable;
        internal static string Place(string raw) {
            string name=String.Join("/",(raw??"").Replace('\\','/').Split('/').Where(v=>v.Length>0&&v!="."&&v!=".."));
            if(name==DriveApi.RootLabel)return "";
            return name.StartsWith(DriveApi.RootLabel+"/",StringComparison.Ordinal)?name.Substring(DriveApi.RootLabel.Length+1):name;
        }
        internal static string Parent(string path) {
            int p=path.LastIndexOf('/');
            return p<0?"":path.Substring(0,p);
        }
        internal static string Join(string folder,string name){return folder.Length==0?name:folder+"/"+name;}
        static string Key(string folder,string name,string id){return folder+"\0"+name+"\0"+id;}
        internal bool HasFile(string folder,string name,string id){return paths.Contains(Key(Place(folder),name,id));}
        internal bool HasDirectory(string path){return path==""||dirs.ContainsKey(path);}
        readonly HashSet<string> overrides=new HashSet<string>(StringComparer.Ordinal);
        internal bool HasAlias(string folder,string id){return overrides.Contains(Key(Place(folder),"",id));}
        internal bool HasRecord(TreeRecord r){return records.Contains(Key(r.Folder,r.Name,r.Content??"/"));}
        internal IEnumerable<Entry> At(string path){
            List<Entry> list;
            return children.TryGetValue(path,out list)?(IEnumerable<Entry>)list:new Entry[0];
        }
        internal IEnumerable<Entry> Under(string path) {
            string prefix=path==""?"":path+"/";
            return children.Where(p=>p.Key==path||p.Key.StartsWith(prefix,StringComparison.Ordinal)).SelectMany(p=>p.Value);
        }
        List<Entry> ListAt(string path){
            List<Entry> list;
            if(!children.TryGetValue(path,out list))children[path]=list=new List<Entry>();
            return list;
        }
        void Ensure(string path,long size,long date,int count) {
            // Iterative, even for unusually deep labels from older clients.
            for(string child=path;child!="";child=Parent(child)){
                Entry dir;
                if(!dirs.TryGetValue(child,out dir)){
                    string up=Parent(child);
                    string name=child.Substring(child.LastIndexOf('/')+1);
                    dirs[child]=dir=new Entry{ID="dir:"+child,Directory=true,PathLabel=up,Name=name};
                    ListAt(up).Add(dir);
                }
                dir.Size+=size;dir.When=Math.Max(dir.When,date);dir.FileCount+=count;
            }
        }
        void AddFile(string folder,Entry item){
            if(!paths.Add(Key(folder,item.Name,item.ID)))return;
            item.PathLabel=folder;
            ListAt(folder).Add(item);
            Ensure(folder,item.Size,item.DisplayTime,1);
        }
        public ArchiveTree(DriveApi drive,Snapshot snap,CancellationToken ct) {
            var byID=snap.Items.ToDictionary(x=>x.ID);
            foreach(var doc in snap.Items.Where(DriveApi.IndexItem)){
                ct.ThrowIfCancellationRequested();
                TreeDocument tree;
                try{tree=drive.ReadTree(doc,ct);}
                catch(Exception){ct.ThrowIfCancellationRequested();Unreadable++;continue;}
                Documents.Add(doc.ID);
                foreach(var r in tree.Records){
                    if(!records.Add(Key(r.Folder,r.Name,r.Content??"/")))continue;
                    string folder=Place(r.Folder);
                    if(r.Content==null){Ensure(Join(folder,r.Name),0,doc.When,0);continue;}
                    if(r.Content.Length==0){
                        AddFile(folder,new Entry{Name=r.Name,ID="",Size=0,When=doc.When,Virtual=true,Folders=new[]{r.Folder}});
                        continue;
                    }
                    Entry item;
                    // A deleted original cannot be resurrected by a name record.
                    if(!byID.TryGetValue(r.Content,out item)||DriveApi.IndexItem(item)||item.Folders==null||!item.Folders.Contains(r.Folder))continue;
                    overrides.Add(Key(folder,"",item.ID));
                    var alias=item.CopyForFolder();
                    alias.Name=r.Name;alias.Virtual=true;
                    AddFile(folder,alias);
                }
            }
            foreach(var file in snap.Items){
                ct.ThrowIfCancellationRequested();
                if(Documents.Contains(file.ID))continue;
                var sources=file.Folders;
                if(sources==null||sources.Length==0)sources=new[]{""};
                foreach(var source in sources){
                    var folder=Place(source);
                    if(!overrides.Contains(Key(folder,"",file.ID)))AddFile(folder,file.CopyForFolder());
                }
            }
        }
    }
}
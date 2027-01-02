using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Web.Script.Serialization;

namespace TaoClient {
    public sealed class Connection {
        public string user {get;set;}
        public string name {get;set;}
        public string pin {get;set;}
        public string[] hosts {get;set;}
        public string key {get;set;}
        public string pair {get;set;}
        public string last {get;set;}
        public string Identity {get{return pin+"."+user;}}
        public override string ToString(){return name+"  ·  "+user.Substring(0,Math.Min(6,user.Length))+" @ "+pin.Substring(0,6);}
    }
    public sealed class Entry {
        public string ID {get;set;}
        public string Name {get;set;}
        public long Size {get;set;}
        public long When {get;set;}
        public long Captured {get;set;}
        public long Taken {get;set;}
        public long Modified {get;set;}
        public string Origin {get;set;}
        public long DisplayTime {get{return Taken>0&&Origin=="exif"?Taken:Captured>0?Captured:Taken>0?Taken:Modified>0?Modified:When;}}
        public long DeletedAt {get;set;}
        public long ExpiresAt {get;set;}
        public string[] Folders {get;set;}
        public string Media {get;set;}
        internal bool Directory,Virtual;
        internal int FileCount;
        internal string PathLabel;
        internal string RowKey {get{return ID+"\0"+PathLabel+"\0"+(Virtual?Name:"");}}
        internal Entry CopyForFolder(){return (Entry)MemberwiseClone();}
        public string Kind {
            get {
                if(Directory)return ArchiveTree.DirectoryKind;
                if(Media=="photo"||Media=="video"||Media=="audio")return Media;
                return TypeFor(Name);
            }
        }
        public static string TypeFor(string name){
            string ext=Path.GetExtension(DriveApi.SafeName(name)).ToLowerInvariant().TrimStart('.');
            if(" jpg jpeg heic heif gif png bmp webp avif dng tiff ".Contains(" "+ext+" "))return "photo";
            if(" mp4 m4v mov mkv webm mpg mpeg flv avi ts wmv 3gp ".Contains(" "+ext+" "))return "video";
            if(" mp3 m4a wma flac wav ogg aac amr opus ".Contains(" "+ext+" "))return "audio";
            return "file";
        }
    }
    public sealed class Snapshot {
        public string[] Pages {get;set;}
        public string[] TrashPages {get;set;}
        public int Format {get;set;}
        public Entry[] Trash {get;set;}
        public Entry[] Items {get;set;}
    }
    public sealed class Ack {
        public long offset {get;set;}
        public bool done {get;set;}
        public long streamMax {get;set;}
        public int Changed {get;set;}
        public int stored {get;set;}
        public string verified {get;set;}
        public string key {get;set;}
    }
    static class Profiles {
        internal static string Folder=Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"TaoDrive","Client");
        static string Target(string identity){return Path.Combine(Folder,identity+".bin");}
        internal static List<Connection> Load(){
            var list=new List<Connection>();
            if(Directory.Exists(Folder))foreach(string file in Directory.GetFiles(Folder,"*.bin")){
                try{
                    var data=ProtectedData.Unprotect(File.ReadAllBytes(file),null,DataProtectionScope.CurrentUser);
                    var c=DriveApi.Decode<Connection>(data);
                    DriveApi.Validate(c,false);
                    if(String.Equals(file,Target(c.Identity),StringComparison.OrdinalIgnoreCase))list.Add(c);
                }catch(Exception){}
            }
            return list;
        }
        internal static void Save(Connection c){
            DriveApi.Validate(c,false);
            Directory.CreateDirectory(Folder);
            var data=ProtectedData.Protect(DriveApi.Encode(c),null,DataProtectionScope.CurrentUser);
            var path=Target(c.Identity);
            var tmp=Path.Combine(Folder,Guid.NewGuid().ToString("N")+".tmp");
            try{
                File.WriteAllBytes(tmp,data);
                if(File.Exists(path))File.Replace(tmp,path,null);else File.Move(tmp,path);
            }finally{if(File.Exists(tmp))File.Delete(tmp);}
        }
        internal static void Remove(Connection c){DriveApi.Validate(c,false);File.Delete(Target(c.Identity));}
    }

    sealed class ApiFailure : IOException {
        internal readonly int Code;
        internal ApiFailure(int code):base(code==401?"配对已失效，请重新连接。":code==403?"配对码已使用、已过期，或用户已停用。":
             code==404?"文件已移动或不存在，请刷新。":code==409?"文件状态有变化，请检查回收站，刷新后重试。":
             code==422?"文件内容校验失败。":code==503?"存储暂不可用。":"服务返回 HTTP "+code){Code=code;}
    }
    sealed partial class DriveApi {
        string catalogTag;
        Snapshot lastCatalog;
        static readonly Regex HashID=new Regex(@"\A[0-9a-f]{64}\z");
        static readonly Regex Endpoint=new Regex(@"\A(?:\[(?<ip>[0-9a-fA-F:]+)\]|(?<ip>[0-9.]+)):(?<port>[0-9]{1,5})\z");
        internal readonly Connection Account;
        Dictionary<string,Entry[]> cached=new Dictionary<string,Entry[]>();
        internal DriveApi(Connection c){Account=c;}
        internal static byte[] Encode(object data){return Encoding.UTF8.GetBytes(new JavaScriptSerializer().Serialize(data));}
        internal static T Decode<T>(byte[] data){return new JavaScriptSerializer{MaxJsonLength=32*1024*1024}.Deserialize<T>(Encoding.UTF8.GetString(data));}
        internal static string Hex(byte[] bytes){return BitConverter.ToString(bytes).Replace("-","").ToLowerInvariant();}
        internal static string Digest(byte[] data){using(var sha=SHA256.Create())return Hex(sha.ComputeHash(data));}
        static bool Host(string h){
            var m=Endpoint.Match(h??"");IPAddress ip;
            if(!m.Success||!IPAddress.TryParse(m.Groups["ip"].Value,out ip))return false;
            int port=Int32.Parse(m.Groups["port"].Value);
            if(port<1||port>65535)return false;
            if(IPAddress.IsLoopback(ip))return true;
            if(port!=24483&&(port<24500||port>24599))return false;
            var b=ip.GetAddressBytes();
            return ip.AddressFamily==AddressFamily.InterNetwork?
                (b[0]==10||b[0]==192&&b[1]==168||b[0]==172&&b[1]>=16&&b[1]<=31):(b[0]&224)==32;
        }
        internal static void Validate(Connection c,bool pairing){
            if(c==null||!HashID.IsMatch(c.pin??"")||c.hosts==null||c.hosts.Length<1||c.hosts.Length>16||!c.hosts.All(Host))
                throw new InvalidDataException("配对串不完整，或未包含有效的 NAS 地址。");
            if(String.IsNullOrEmpty(c.user))c.user="owner";
            if(c.user!="owner"&&!Regex.IsMatch(c.user,@"\A[a-f0-9]{32}\z"))throw new InvalidDataException("用户编号无效。");
            string credential=(pairing?c.pair:c.key)??"";
            string prefix=c.user=="owner"?"":c.user+".";
            if(!credential.StartsWith(prefix,StringComparison.Ordinal)||!HashID.IsMatch(credential.Substring(prefix.Length)))
                throw new InvalidDataException("账号与配对信息不匹配。");
            if(String.IsNullOrWhiteSpace(c.name))c.name=c.user=="owner"?"主用户":"个人库";
            if(c.name.Length>64||c.name.Any(Char.IsControl))throw new InvalidDataException("名称无效。");
            if(!c.hosts.Contains(c.last))c.last=null;
            if(pairing)c.key=null;else c.pair=null;
        }
        internal static Connection ReadCode(string code){
            if(code.Length>8192)throw new InvalidDataException("配对串过长。");
            Connection c;
            try{c=Decode<Connection>(Encoding.UTF8.GetBytes(code.Trim()));}
            catch(Exception){throw new InvalidDataException("请从管理中心的配对页面复制完整配对串。");}
            Validate(c,true);return c;
        }
        internal void Pair(CancellationToken token){
            Validate(Account,true);
            string path="/pair?name="+Uri.EscapeDataString(Environment.MachineName);
            var answer=Decode<Ack>(Send("POST",path,new byte[0],token));
            Account.key=answer.key;Account.pair=null;Validate(Account,false);
        }
        bool Trusted(X509Certificate cert){
            if(cert==null||Digest(cert.GetRawCertData())!=Account.pin)return false;
            using(var x=new X509Certificate2(cert))return DateTime.Now>=x.NotBefore&&DateTime.Now<=x.NotAfter;
        }
        HttpWebResponse Open(string method,string path,byte[] body,CancellationToken token,
                long start=0,string tag=null,int length=0,Action<Stream> write=null,long end=-1){
            var endpoints=Account.hosts.OrderByDescending(h=>h==Account.last).Distinct();
            bool mismatch=false;
            foreach(string h in endpoints){
                token.ThrowIfCancellationRequested();
                var req=(HttpWebRequest)WebRequest.Create("https://"+h+path);
                req.Method=method;req.Proxy=null;req.AllowAutoRedirect=false;
                req.Timeout=method=="GET"&&!path.StartsWith("/verify")?18000:180000;
                req.ReadWriteTimeout=120000;
                req.ConnectionGroupName=Account.Identity;
                if(tag!=null)req.Headers[HttpRequestHeader.IfNoneMatch]=tag;
                if(end>=0)req.AddRange(start,end);else if(start>0)req.AddRange(start);
                if(write!=null)req.AllowWriteStreamBuffering=false;
                req.ServerCertificateValidationCallback=(sender,cert,chain,errors)=>{
                    bool ok=Trusted(cert);if(!ok)mismatch=true;return ok;
                };
                bool pairing=path.StartsWith("/pair?");
                if(pairing&&Account.user!="owner")req.Headers["X-Tao-Account"]=Account.user;
                req.Headers[HttpRequestHeader.Authorization]="Bearer "+(pairing?Account.pair:Account.key);
                using(token.Register(req.Abort)){
                    try{
                        if(write!=null){
                            req.ContentType="application/octet-stream";
                            req.ContentLength=length;
                            using(var output=req.GetRequestStream())write(output);
                        }else if(body!=null){
                            req.ContentType=method=="PUT"?"application/octet-stream":"application/json";
                            req.ContentLength=body.Length;
                            if(body.Length>0)using(var s=req.GetRequestStream())s.Write(body,0,body.Length);
                        }
                        var reply=(HttpWebResponse)req.GetResponse();
                        if(tag!=null&&reply.StatusCode==HttpStatusCode.NotModified){Account.last=h;return reply;}
                        if(reply.StatusCode!=(end>=0||start>0?HttpStatusCode.PartialContent:HttpStatusCode.OK)){reply.Close();throw new IOException("服务返回意外状态。");}
                        Account.last=h;return reply;
                    }catch(WebException e){
                        token.ThrowIfCancellationRequested();
                        var unchanged=e.Response as HttpWebResponse;
                        if(tag!=null&&unchanged!=null&&unchanged.StatusCode==HttpStatusCode.NotModified){Account.last=h;return unchanged;}
                        using(var response=unchanged){
                            if(response!=null)throw new ApiFailure((int)response.StatusCode);
                        }
                        // A server may have committed a write before the connection broke.
                        if(method!="GET"&&!pairing)break;
                    }
                }
            }
            throw new IOException(mismatch?"服务器证书与配对信息不符或已过期，已停止连接。":"连接中断，请确认服务已启动、地址可达。再次上传同一文件可续传。");
        }
        byte[] Send(string method,string path,byte[] body,CancellationToken token){
            using(var response=Open(method,path,body,token))return ReadReply(response,token);
        }
        static byte[] ReadReply(HttpWebResponse response,CancellationToken token){
            using(token.Register(response.Close))
            using(var input=response.GetResponseStream())
            using(var output=new MemoryStream()){
                int n;byte[] buf=new byte[32768];
                while((n=input.Read(buf,0,buf.Length))>0){
                    token.ThrowIfCancellationRequested();
                    if(output.Length+n>32*1024*1024)throw new IOException("返回内容过大。");
                    output.Write(buf,0,n);
                }
                return output.ToArray();
            }
        }
        Entry[] ReadPages(string[] keys,Dictionary<string,Entry[]> next,CancellationToken token){
            if(keys==null)throw new InvalidDataException("目录缺少分页信息。");
            var all=new List<Entry>();
            foreach(string key in keys){
                token.ThrowIfCancellationRequested();
                if(!HashID.IsMatch(key??"")||next.ContainsKey(key))throw new InvalidDataException("目录分页无效。");
                Entry[] page;
                if(!cached.TryGetValue(key,out page)){
                    byte[] bytes=Send("GET","/manifest?part="+key,null,token);
                    if(Digest(bytes)!=key)throw new IOException("目录页校验失败。");
                    page=Decode<Entry[]>(bytes);
                }
                next.Add(key,page);all.AddRange(page);
            }
            return all.ToArray();
        }
        internal Snapshot Browse(CancellationToken token){
            for(int pass=0;;pass++){
                try{
                    Snapshot result;
                    string tag;
                    using(var reply=Open("GET","/manifest?format=2",null,token,tag:pass==0?catalogTag:null)){
                        if(reply.StatusCode==HttpStatusCode.NotModified&&lastCatalog!=null)return lastCatalog;
                        byte[] body=ReadReply(reply,token);
                        tag=reply.Headers["ETag"];
                        if(tag!="\""+Digest(body)+"\"")tag=null;
                        result=Decode<Snapshot>(body);
                    }
                    var next=new Dictionary<string,Entry[]>();
                    result.Items=ReadPages(result.Pages,next,token);
                    result.Trash=result.Format==2?ReadPages(result.TrashPages,next,token):result.Trash??new Entry[0];
                    foreach(var f in result.Items.Concat(result.Trash))
                        if(f==null||!HashID.IsMatch(f.ID??"")||f.Size<=0||f.Size>(1L<<40)||f.Name==null)
                            throw new InvalidDataException("目录条目无效。");
                    token.ThrowIfCancellationRequested();
                    cached=next;lastCatalog=result;catalogTag=tag;
                    return result;
                }catch(ApiFailure e){if(e.Code!=409||pass>0)throw;}
            }
        }
        internal byte[] Preview(Entry e,CancellationToken token){
            if(e.Kind=="photo"&&e.DeletedAt==0){
                try{return Send("GET","/preview?id="+e.ID,null,token);}
                catch(ApiFailure ex){if(ex.Code!=404&&ex.Code!=415)throw;}
            }
            return Send("GET","/thumb?id="+e.ID+(e.DeletedAt>0?"&bin=1":"")+(e.Kind=="video"?"&poster=1":""),null,token);
        }
        internal void Rename(Entry f,string name,CancellationToken token){
            var request=new {Action="rename",Name=name,IDs=new[]{f.ID}};
            if(Decode<Ack>(Send("POST","/organize",Encode(request),token)).Changed!=1)throw new IOException("文件未改名。");
        }
        internal void Change(Entry[] selection,bool restore,CancellationToken token){
            for(int i=0;i<selection.Length;i+=256){
                var rows=selection.Skip(i).Take(256).Select(f=>new{f.ID,f.When,f.DeletedAt}).ToArray();
                var reply=Decode<Ack>(Send("POST",restore?"/restore":"/trash",Encode(rows),token));
                if(reply.Changed!=rows.Length)throw new IOException("部分文件状态已改变，请刷新后检查。");
            }
        }
        internal void Upload(string path,Action<string,long,long> progress,CancellationToken token){
            Upload(path,RootLabel,progress,token);
        }
        internal string Upload(string path,string folder,Action<string,long,long> progress,CancellationToken token){
            if(Encoding.UTF8.GetByteCount(folder)>2048)throw new IOException("来源目录过长。");string name=Path.GetFileName(path);
            using(var file=new FileStream(path,FileMode.Open,FileAccess.Read,FileShare.Read,262144,FileOptions.SequentialScan)){
                return SendContent(file,name,folder,(long)(File.GetLastWriteTimeUtc(path)-new DateTime(1970,1,1,0,0,0,DateTimeKind.Utc)).TotalMilliseconds,progress,token);
            }
        }
        internal string SendContent(Stream file,string name,string folder,long modified,Action<string,long,long> progress,CancellationToken token){
                if(Encoding.UTF8.GetByteCount(folder)>2048)throw new IOException("来源目录过长。");
                long size=file.Length;
                if(size<=0||size>(1L<<40))throw new IOException("服务端仅接受非空且不超过 1 TiB 的文件。");
                byte[] buf=new byte[512*1024];
                string id;
                using(var sha=SHA256.Create()){
                    int n;
                    while((n=file.Read(buf,0,buf.Length))>0){
                        token.ThrowIfCancellationRequested();sha.TransformBlock(buf,0,n,null,0);
                        progress("计算摘要",file.Position,size);
                    }
                    sha.TransformFinalBlock(new byte[0],0,0);id=Hex(sha.Hash);
                }
                string query="/upload?id="+id+"&size="+size+"&name="+Uri.EscapeDataString(name);
                Ack ack=null;
                int retries=0;
                while(ack==null||!ack.done){
                    token.ThrowIfCancellationRequested();
                    try{
                        if(ack==null){
                            ack=Decode<Ack>(Send("GET",query,null,token));
                            if(ack.done)break;
                        }
                        long offset=ack.offset;
                        if(offset<0||offset>=size||ack.streamMax<=0)throw new InvalidDataException("服务器续传位置无效。");
                        int length=(int)Math.Min(Math.Min(32L<<20,ack.streamMax),size-offset);
                        file.Position=offset;
                        using(var response=Open("PUT",query+"&offset="+offset,null,token,length:length,write:output=>{
                            int remaining=length;
                            while(remaining>0){
                                token.ThrowIfCancellationRequested();
                                int count=file.Read(buf,0,Math.Min(remaining,buf.Length));
                                if(count==0)throw new EndOfStreamException();
                                output.Write(buf,0,count);
                                remaining-=count;
                                progress("上传",file.Position,size);
                            }
                        }))ack=Decode<Ack>(ReadReply(response,token));
                        if(ack.offset!=offset+length&&!ack.done)throw new InvalidDataException("续传位置不一致，请刷新。");
                        retries=0;
                    }catch(IOException ex){
                        token.ThrowIfCancellationRequested();
                        var failure=ex as ApiFailure;
                        if(retries>=2||ex is EndOfStreamException||(failure!=null&&failure.Code!=409&&failure.Code!=500&&failure.Code!=502&&failure.Code!=504))throw;
                        // The last PUT may have been committed. Always query before sending any more data.
                        ack=null;
                        progress("重连确认位置",file.Position,size);
                        if(token.WaitHandle.WaitOne(++retries*900))token.ThrowIfCancellationRequested();
                    }
                }
                progress("核对原件",size,size);
                if(ack.offset!=size||Decode<Ack>(Send("GET","/verify?id="+id,null,token)).verified!=id)
                    throw new IOException("NAS 校验失败，手机和电脑原件均保留。");
                var info=new {ID=id,Folder=folder,Media=Entry.TypeFor(name),Modified=modified};
                if(Decode<Ack>(Send("POST","/sources",Encode(new[]{info}),token)).stored!=1)
                    throw new IOException("原件已核对，归档目录未确认。可重试此项。");
                return id;
        }
        internal static string SafeName(string name){
            string s=new string((name??"").Select(c=>Path.GetInvalidFileNameChars().Contains(c)||Char.IsControl(c)?'_':c).ToArray()).Trim().TrimEnd('.');
            if(s.Length==0)s="未命名";
            if(Regex.IsMatch(s,@"^(CON|AUX|PRN|NUL|CONIN\$|CONOUT\$|COM[0-9¹²³]|LPT[0-9¹²³])\s*(\.|$)",RegexOptions.IgnoreCase)||s.Equals("desktop.ini",StringComparison.OrdinalIgnoreCase)||s.Equals("autorun.inf",StringComparison.OrdinalIgnoreCase))s="_"+s;
            return s;
        }
    }
}


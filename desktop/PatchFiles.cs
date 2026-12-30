using System;
using System.IO;
using System.IO.Compression;
using System.Text;
using System.Security.Cryptography;
using System.Text.RegularExpressions;
using System.Web.Script.Serialization;
using System.Diagnostics;
using System.Windows.Forms;

partial class Desk {
    // A hash stored in a local patch verifies consistency, not its publisher.
    // Only the two named binaries are ever staged or installed.
    sealed class Patch {
        internal const string Manifest="TaoPatch.json";
        internal const string Pending="TaoUpdate.pending";
        internal static readonly string[] Files={"TaoDesk.exe","TaoDrive.exe"};
        internal static readonly string Root=InstallRoot();
        static string InstallRoot(){
            string path=Path.GetFullPath(AppDomain.CurrentDomain.BaseDirectory);
            return path.Length==Path.GetPathRoot(path).Length?path:path.TrimEnd('\\');
        }
        internal static readonly UTF8Encoding Utf8=new UTF8Encoding(false,true);
        internal const int Limit=96*1024*1024;
        public int Version {get;set;}
        public string Name {get;set;}
        public string Desktop {get;set;}
        public string Server {get;set;}
        internal string Hash(int i){return i==0?Desktop:Server;}
        internal string Details(){
            return Name+"   ·   构建 "+Version+"\r\n管理中心   "+Desktop.Substring(0,16)+"…\r\n服务程序   "+Server.Substring(0,16)+"…";
        }
        internal static void Require(bool ok,string message){if(!ok)throw new InvalidDataException(message);}
        internal static void Plain(string path,bool dir){
            FileAttributes a=File.GetAttributes(path);
            Require((a&FileAttributes.ReparsePoint)==0&&((a&FileAttributes.Directory)!=0)==dir,"请使用本机普通文件和文件夹。");
        }
        internal static string Folder(string parent,string name){
            Require(name!=null&&Regex.IsMatch(name,@"\A[A-Za-z0-9_-]{1,80}\z"),"文件夹名称无效。");
            Plain(parent,true);
            var dst=Path.Combine(parent,name);
            Require(!File.Exists(dst)&&!Directory.Exists(dst),"目录已存在，未覆盖任何文件。");
            Directory.CreateDirectory(dst);Plain(dst,true);return dst;
        }
        internal static void Write(string path,string text){
            byte[] bytes=Utf8.GetBytes(text);
            using(var f=new FileStream(path,FileMode.CreateNew,FileAccess.Write,FileShare.None)){
                f.Write(bytes,0,bytes.Length);f.Flush(true);
            }
        }
        internal static string Read(string path){
            Plain(path,false);
            Require(new FileInfo(path).Length<=8192,"升级记录过大。");
            return File.ReadAllText(path,Utf8).Trim();
        }
        internal static string Sum(string path){
            Plain(path,false);
            using(var f=File.Open(path,FileMode.Open,FileAccess.Read,FileShare.Read)){
                Require(f.Length>=4096&&f.Length<=Limit&&f.ReadByte()==77&&f.ReadByte()==90,"程序文件不完整。");
                f.Position=0;
                using(var sha=SHA256.Create())return BitConverter.ToString(sha.ComputeHash(f)).Replace("-","").ToLowerInvariant();
            }
        }
        internal static Patch Inspect(string dir,int version,string name){
            Plain(dir,true);
            return new Patch{Version=version,Name=name,Desktop=Sum(Path.Combine(dir,Files[0])),Server=Sum(Path.Combine(dir,Files[1]))};
        }
        internal static Patch Parse(string text){
            var p=new JavaScriptSerializer().Deserialize<Patch>(text);
            Require(p!=null&&p.Version>=1&&p.Name!=null&&Regex.IsMatch(p.Name,@"\A\d{1,4}\.\d{1,4}\.\d{1,5}\z"),"补丁版本无效。");
            Require(Regex.IsMatch(p.Desktop??"",@"\A[a-fA-F0-9]{64}\z")&&Regex.IsMatch(p.Server??"",@"\A[a-fA-F0-9]{64}\z"),"补丁校验清单不完整。");
            p.Desktop=p.Desktop.ToLowerInvariant();p.Server=p.Server.ToLowerInvariant();return p;
        }
        internal static Patch Load(string dir){
            Plain(dir,true);
            Patch p=Parse(Read(Path.Combine(dir,Manifest)));p.Verify(dir);return p;
        }
        internal void Save(string dir){Write(Path.Combine(dir,Manifest),new JavaScriptSerializer().Serialize(this));}
        internal void Verify(string dir){
            Plain(dir,true);
            for(int i=0;i<2;i++)Require(Hash(i)==Sum(Path.Combine(dir,Files[i])),Files[i]+" 与清单不符，请重新获取完整补丁。");
        }
        internal static void Copy(Stream input,string file,long length){
            Require(length>=4096&&length<=Limit,"程序大小异常。");
            using(var output=new FileStream(file,FileMode.CreateNew,FileAccess.Write,FileShare.None)){
                byte[] buf=new byte[131072];long copied=0;
                for(int n;(n=input.Read(buf,0,buf.Length))>0;){
                    copied+=n;Require(copied<=length,"补丁内容过长。");output.Write(buf,0,n);
                }
                Require(copied==length,"程序文件不完整。");output.Flush(true);
            }
        }
        internal static void CopyOne(string src,string dest){
            Plain(src,false);
            using(var f=File.Open(src,FileMode.Open,FileAccess.Read,FileShare.Read))Copy(f,dest,f.Length);
        }
        internal void Stage(string source,string dir){
            Verify(source);
            foreach(string file in Files)CopyOne(Path.Combine(source,file),Path.Combine(dir,file));
            Verify(dir);Save(dir);
        }
        internal static Patch Import(string archive,string updates){
            Plain(archive,false);Plain(updates,true);
            using(var f=File.Open(archive,FileMode.Open,FileAccess.Read,FileShare.Read))
            using(var zip=new ZipArchive(f,ZipArchiveMode.Read)){
                Require(zip.Entries.Count>=3&&zip.Entries.Count<=8,"请选择服务端升级补丁 ZIP。");
                ZipArchiveEntry[] chosen=new ZipArchiveEntry[3];
                foreach(var item in zip.Entries){
                    // Ignore optional launcher or readme. Never use an entry's path on disk.
                    int i=item.FullName==Files[0]?0:item.FullName==Files[1]?1:item.FullName==Manifest?2:-1;
                    if(i<0)continue;
                    Require(chosen[i]==null,"补丁内有重名程序。");chosen[i]=item;
                }
                Require(chosen[0]!=null&&chosen[1]!=null&&chosen[2]!=null&&chosen[2].Length>0&&chosen[2].Length<=8192,
                    "补丁缺少校验清单或程序文件，请使用 0.9.9 起生成的服务端补丁。");
                byte[] body=new byte[(int)chosen[2].Length];
                using(var reader=new BinaryReader(chosen[2].Open())){
                    int pos=0;
                    while(pos<body.Length){
                        int n=reader.Read(body,pos,body.Length-pos);Require(n>0,"清单未读完整。");pos+=n;
                    }
                    Require(reader.BaseStream.ReadByte()==-1,"补丁清单长度无效。");
                }
                Patch p=Parse(Utf8.GetString(body).TrimStart('\uFEFF'));
                Require(p.Version>ReleaseBuild,"当前已是同一构建或更新版本。旧版本请通过下方回退功能选择。");
                string next=Path.Combine(updates,p.Version.ToString());
                if(Directory.Exists(next)){
                    Patch prior=Load(next);
                    Require(prior.Version==p.Version&&prior.Name==p.Name&&prior.Desktop==p.Desktop&&prior.Server==p.Server,"同版本已有不同的文件，未覆盖。");
                    return prior;
                }
                string stage=Folder(updates,"Import-"+Guid.NewGuid().ToString("N"));
                for(int i=0;i<2;i++)using(var input=chosen[i].Open())Copy(input,Path.Combine(stage,Files[i]),chosen[i].Length);
                p.Verify(stage);p.Save(stage);Directory.Move(stage,next);
                return p;
            }
        }
        internal static Patch Previous(string dir){
            Plain(dir,true);
            if(File.Exists(Path.Combine(dir,Manifest))){
                Patch p=Load(dir);Require(p.Version>=15,"该版本不支持当前备份保护状态。");return p;
            }
            // Rollback folders from the earlier SSH deliveries also have
            // a stable channel descriptor. Its version is only a label.
            string marker=Path.Combine(dir,"stable.json");
            Require(File.Exists(marker),"旧目录没有可识别的版本说明。");
            var hint=new JavaScriptSerializer().Deserialize<Patch>(Read(marker));
            Require(hint!=null&&hint.Version>=15&&hint.Version<ReleaseBuild&&Regex.IsMatch(hint.Name??"",@"\A\d+\.\d+\.\d+\z"),"无法识别原版本，请保留此目录。");
            return Inspect(dir,hint.Version,hint.Name);
        }
        internal static string Prepare(string from,Patch p){
            Plain(Root,true);Plain(from,true);
            Require(!File.Exists(Path.Combine(Root,Pending)),"另一次更新尚未完成，请先处理。");
            Patch before=Inspect(Root,ReleaseBuild,ReleaseName);
            Require(before.Desktop!=p.Desktop||before.Server!=p.Server,"两个程序都与当前版本相同。");
            string key="Rollback-"+DateTime.Now.ToString("yyyyMMdd-HHmmss")+"-"+Guid.NewGuid().ToString("N").Substring(0,12);
            string dir=Folder(Root,key);
            before.Stage(Root,dir);
            p.Stage(from,Folder(dir,"incoming"));
            Write(Path.Combine(dir,"Rollback.marker"),key);
            return dir;
        }
        internal static bool Confirm(IWin32Window owner,string dir,Patch p,bool back){
            string note=back?"将恢复所选旧程序。旧版本可能不认识新版功能，请先确认兼容。":"安装前会再次检查是否有传输或硬盘任务。";
            if(back&&!File.Exists(Path.Combine(dir,Manifest)))note+="\n旧备份没有原校验清单，版本取自当时手机发布记录。";
            return MessageBox.Show(owner,p.Details()+"\n\n"+dir+"\n\n"+note+
                "\n仅切换两个 EXE，保留当前程序副本。不会恢复、移动或删除归档，也不更改手机更新渠道和备份盘。"+
                "\n\n校验值不能证明发布者身份。请确认来源可信，是否继续？",
                back?"回退服务端程序？":"升级服务端？",MessageBoxButtons.YesNo,MessageBoxIcon.Warning,MessageBoxDefaultButton.Button2)==DialogResult.Yes;
        }
    }
}

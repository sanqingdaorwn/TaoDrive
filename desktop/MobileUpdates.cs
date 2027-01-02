using System;
using System.IO;
using System.IO.Compression;
using System.Text;
using System.Security.Cryptography;
using System.Drawing;
using System.Windows.Forms;
using System.Threading.Tasks;
using System.Web.Script.Serialization;

partial class Desk {
    // Parse just Android's binary XML string pool and root manifest attributes.
    // No unzipping paths, executing APKs or dependence on an Android SDK on the NAS.
    sealed class ApkManifest {
        readonly byte[] b;
        int pool, strings, count, limit, table;
        bool utf8;
        static void Require(bool ok){if(!ok)throw new InvalidDataException("无法识别 APK 中的 AndroidManifest.xml。");}
        int Short(int p){Require(p>=0&&p<=b.Length-2);return BitConverter.ToUInt16(b,p);}
        int Int(int p){Require(p>=0&&p<=b.Length-4);return BitConverter.ToInt32(b,p);}
        int Len8(ref int p){
            Require(p<limit);int n=b[p++];
            if(n<128)return n;Require(p<limit);return ((n&127)<<8)|b[p++];
        }
        string Str(int id){
            Require(id>=0&&id<count);
            int p=checked(strings+Int(table+4*id));
            Require(p>=strings&&p<limit);
            if(utf8){
                Len8(ref p);int length=Len8(ref p);Require(length<=limit-p);
                return new UTF8Encoding(false,true).GetString(b,p,length);
            }
            int n=Short(p);p+=2;
            if(n>=32768){n=((n&32767)<<16)|Short(p);p+=2;}
            Require(n<=(limit-p)/2);return Encoding.Unicode.GetString(b,p,2*n);
        }
        public ApkManifest(byte[] bytes){b=bytes;}
        public MobileRelease Parse(){
            Require(Short(0)==3&&Int(4)==b.Length&&Short(2)>=8);
            var r=new MobileRelease();
            for(int p=Short(2);p<b.Length;){
                int type=Short(p),h=Short(p+2),n=Int(p+4);
                Require(h>=8&&n>=h&&n<=b.Length-p);
                if(type==1){
                    Require(h>=28&&pool==0);
                    pool=p;limit=p+n;count=Int(p+8);utf8=(Int(p+16)&256)!=0;
                    table=p+h;strings=checked(p+Int(p+20));
                    Require(count>=0&&count<=(n-h)/4&&strings>=table+4*count&&strings<limit);
                }else if(type==258){
                    int ext=p+h;
                    Require(n-h>=20&&Str(Int(ext+4))=="manifest");
                    int start=Short(ext+8),width=Short(ext+10),num=Short(ext+12);
                    Require(start>=20&&width>=20&&num<=(n-h-start)/width&&start<=n-h);
                    for(int i=0;i<num;i++){
                        int a=ext+start+i*width;
                        string name=Str(Int(a+4));int ns=Int(a),kind=b[a+15],v=Int(a+16);
                        if(ns==-1&&name=="package"&&kind==3)r.Package=Str(v);
                        if(ns<0||Str(ns)!="http://schemas.android.com/apk/res/android")continue;
                        if(name=="versionCode"&&(kind==16||kind==17))r.Version=v;
                        if(name=="versionCodeMajor"&&v!=0)throw new InvalidDataException("不支持扩展内部版本号。");
                        if(name=="versionName"&&kind==3)r.Name=Str(v);
                    }
                    r.Channel();
                    if(r.Version<=0||String.IsNullOrWhiteSpace(r.Name)||r.Name.Length>80)throw new InvalidDataException("缺少有效版本号或版本名，需使用本项目构建的 APK。");
                    return r;
                }
                p+=n;
            }
            throw new InvalidDataException("缺少 manifest。");
        }
    }
    public sealed class MobileRelease {
        public string Package,Name,Notes,SHA256;
        public int Version;
        public long Size;
        public string Channel(){
            if(Package=="cn.taodrive")return "stable";
            if(Package=="cn.taodrive.preview091")return "preview";
            throw new InvalidDataException("请选择桃夭云盘正式版或预览版 APK。");
        }
        public string Summary(){return (Channel()=="stable"?"正式版":"预览版")+"  "+Name+"  ·  内部版本 "+Version+"  ·  "+(Size/1048576.0).ToString("0.00")+" MB";}
    }
    static MobileRelease ReadApk(string path,string dir){
        if(!String.Equals(Path.GetExtension(path),".apk",StringComparison.OrdinalIgnoreCase))throw new InvalidDataException("请选择 .apk 文件。");
        using(var f=new FileStream(path,FileMode.Open,FileAccess.Read,FileShare.Read)){
            if(f.Length<1||f.Length>512L*1024*1024)throw new InvalidDataException("APK 大小应在 512 MB 以内。");
            MobileRelease r;
            using(var z=new ZipArchive(f,ZipArchiveMode.Read,true)){
                var entry=z.GetEntry("AndroidManifest.xml");
                if(entry==null||entry.Length<=0||entry.Length>4194304)throw new InvalidDataException("安装包清单缺失或过大。");
                byte[] buf=new byte[(int)entry.Length];
                using(var input=entry.Open()){
                    int done=0;while(done<buf.Length){int n=input.Read(buf,done,buf.Length-done);if(n==0)throw new EndOfStreamException();done+=n;}
                    if(input.ReadByte()!=-1)throw new InvalidDataException();
                }
                r=new ApkManifest(buf).Parse();
            }
            r.Size=f.Length;f.Position=0;
            using(var sha=System.Security.Cryptography.SHA256.Create())r.SHA256=BitConverter.ToString(sha.ComputeHash(f)).Replace("-","").ToLowerInvariant();
            if(dir!=null){
                string channel=Path.Combine(dir,r.Channel());
                Directory.CreateDirectory(channel);
                string obj=Path.Combine(channel,r.SHA256+".apk"),tmp=obj+"."+Guid.NewGuid().ToString("N")+".part";
                if(!File.Exists(obj)){
                    try{
                        f.Position=0;
                        using(var dst=new FileStream(tmp,FileMode.CreateNew,FileAccess.Write,FileShare.None)){f.CopyTo(dst);dst.Flush(true);}
                        File.Move(tmp,obj);
                    }finally{if(File.Exists(tmp))File.Delete(tmp);}
                }else{
                    using(var input=File.OpenRead(obj))using(var sha=System.Security.Cryptography.SHA256.Create())
                        if(BitConverter.ToString(sha.ComputeHash(input)).Replace("-","").ToLowerInvariant()!=r.SHA256)throw new IOException("已有安装包不完整，请检查 Updates 下对应的 APK。");
                }
            }
            return r;
        }
    }
    static void MobilePointer(string file,string data){
        string tmp=file+"."+Guid.NewGuid().ToString("N")+".tmp";
        try{
            File.WriteAllText(tmp,data,new UTF8Encoding(false));
            if(File.Exists(file))File.Replace(tmp,file,null);else File.Move(tmp,file);
        }finally{if(File.Exists(tmp))File.Delete(tmp);}
    }
    static MobileRelease Existing(string dir,string channel){
        string path=Path.Combine(dir,channel+".json");
        return File.Exists(path)?new JavaScriptSerializer().Deserialize<MobileRelease>(File.ReadAllText(path)):null;
    }
    void MobileUpdates(){
        string dir=Path.Combine(home,"Updates"),legacy=Path.Combine(dir,"legacy-channel.txt");
        using(var win=new Form{Text="客户端更新管理",ClientSize=new Size(694,538),StartPosition=FormStartPosition.CenterParent,Font=Font,BackColor=Paper,AllowDrop=true,MaximizeBox=false,FormBorderStyle=FormBorderStyle.FixedDialog}){
            var live=TextAt(win,"",20,8,482,60,10,Ink,true);
            Btn(win,"Windows 更新",516,20,156,WindowsUpdates);
            var drop=TextAt(win,"将一个 APK 拖到窗口中，或点击右侧选择",20,76,478,59,11,Green,true);
            drop.BackColor=Color.White;drop.TextAlign=ContentAlignment.MiddleCenter;
            var detail=TextAt(win,"仅发布自己信任的安装包，手机安装前会核对签名。",22,139,650,34,9,Grey,false);
            TextAt(win,"更新说明   ·   手机下载前可见",22,178,630,28,10,Ink,true);
            var notes=new TextBox{Bounds=new Rectangle(22,211,650,130),Multiline=true,ScrollBars=ScrollBars.Vertical,MaxLength=3000,AcceptsReturn=true};
            win.Controls.Add(notes);
            var hint=TextAt(win,"拖入只读取信息，确认发布后才可下载。",22,348,465,44,9,Grey,false);
            TextAt(win,"旧版手机升级入口   ·   0.9.3 及更早版本共用一个入口",22,402,650,28,10,Ink,true);
            var pick=new ComboBox{Bounds=new Rectangle(22,435,438,36),DropDownStyle=ComboBoxStyle.DropDownList};
            pick.Items.AddRange(new object[]{"使用原 Updates 目录中的数字命名 APK","仅提供已发布的正式版","仅提供已发布的预览版","关闭旧版入口"});
            win.Controls.Add(pick);
            string[] keys={"","stable","preview","off"};
            TextAt(win,"新版手机自动分流。两种旧版并存时请分批切换入口，升级后可关闭旧版入口。",22,484,649,40,9,Grey,false);
            Action refresh=()=>{
                try{
                    var stable=Existing(dir,"stable");var preview=Existing(dir,"preview");
                    live.Text=(stable==null?"正式版  ·  尚未发布":stable.Summary())+Environment.NewLine+(preview==null?"预览版  ·  尚未发布":preview.Summary());
                    pick.SelectedIndex=File.Exists(legacy)?Array.IndexOf(keys,File.ReadAllText(legacy).Trim()):0;
                }catch(Exception ex){live.Text="读取发布记录失败 · "+ex.Message;}
            };
            MobileRelease selected=null;string path=null;bool waiting=false;
            win.FormClosing+=(o,e)=>{if(waiting)e.Cancel=true;};
            Action<string> load=async file=>{
                if(waiting)return;
                waiting=true;selected=null;drop.Text="正在识别安装包…";detail.Text="";notes.Clear();
                try{
                    var r=await Task.Run(()=>ReadApk(file,null));var old=Existing(dir,r.Channel());
                    path=file;selected=r;drop.Text=r.Summary();detail.Text=r.Package+"    ·    "+Path.GetFileName(file);
                    if(old!=null&&old.SHA256==r.SHA256)notes.Text=old.Notes;
                    hint.Text="填写本次更新说明，然后发布到对应版本。";
                }catch(Exception ex){drop.Text="请重新选择 APK";hint.Text=ex.Message;}
                finally{waiting=false;}
            };
            notes.AllowDrop=false;
            win.DragEnter+=(o,e)=>{if(!waiting&&e.Data.GetDataPresent(DataFormats.FileDrop))e.Effect=DragDropEffects.Copy;};
            win.DragDrop+=(o,e)=>{var files=e.Data.GetData(DataFormats.FileDrop) as string[];if(files!=null&&files.Length==1)load(files[0]);else hint.Text="请一次拖入一个 APK。";};
            Btn(win,"选择 APK",516,87,156,()=>{using(var dlg=new OpenFileDialog{Filter="Android 安装包|*.apk"})if(dlg.ShowDialog(win)==DialogResult.OK)load(dlg.FileName);});
            Btn(win,"确认发布",516,351,156,async ()=>{
                if(waiting)return;
                if(selected==null||String.IsNullOrWhiteSpace(notes.Text)){hint.Text="请选择 APK 并填写更新说明。";return;}
                waiting=true;
                try{
                    var old=Existing(dir,selected.Channel());
                    if(old!=null&&(old.Version>selected.Version||old.Version==selected.Version&&old.SHA256!=selected.SHA256))throw new IOException("换包必须提高内部版本号。");
                    string text=notes.Text.Trim();
                    if(MessageBox.Show(win,selected.Summary()+"\n\n将向对应版本的配对设备提供下载。请确认来源可信。","发布客户端更新？",MessageBoxButtons.OKCancel,MessageBoxIcon.Question)!=DialogResult.OK)return;
                    hint.Text="正在复制更新包…";
                    var current=await Task.Run(()=>ReadApk(path,dir));
                    if(current.SHA256!=selected.SHA256)throw new IOException("文件已改变，请重新选择。");
                    current.Notes=text;
                    MobilePointer(Path.Combine(dir,current.Channel()+".json"),new JavaScriptSerializer().Serialize(current));
                    refresh();hint.Text="已发布。旧版手机请在下方选择升级入口。";
                }catch(Exception ex){hint.Text="未发布 · "+ex.Message;}
                finally{waiting=false;}
            },true);
            Btn(win,"保存旧版入口",490,432,182,()=>{
                if(waiting||pick.SelectedIndex<0)return;
                try{
                    string choice=keys[pick.SelectedIndex];Directory.CreateDirectory(dir);
                    if(choice==""){if(File.Exists(legacy))File.Delete(legacy);}
                    else{
                        if(choice!="off"&&Existing(dir,choice)==null)throw new IOException("请先发布对应版本。");
                        MobilePointer(legacy,choice);
                    }
                    hint.Text="已保存旧版入口。";
                }catch(Exception ex){hint.Text=ex.Message;}
            });
            refresh();win.ShowDialog(this);
        }
    }
}

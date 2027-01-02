using System;
using System.IO;
using System.IO.Compression;
using System.Text;
using System.Windows.Forms;
using System.Drawing;
using System.Web.Script.Serialization;
using TaoClient;

partial class Desk {
    static WindowsRelease ReadWindowsPackage(string file,string dir){
        var json=new JavaScriptSerializer{MaxJsonLength=65536};
        using(var fs=new FileStream(file,FileMode.Open,FileAccess.Read,FileShare.Read)){
            if(fs.Length>130L*1024*1024)throw new InvalidDataException("升级包过大。");
            using(var zip=new ZipArchive(fs,ZipArchiveMode.Read)){
                var meta=zip.GetEntry("windows.json");
                var installer=zip.GetEntry("TaoClientSetup.exe");
                if(zip.Entries.Count!=2||meta==null||meta.Length>65536||installer==null)
                    throw new InvalidDataException("请选择 TaoClient-update-版本号.zip 电脑更新包。");
                WindowsRelease item;
                using(var reader=new StreamReader(meta.Open(),Encoding.UTF8))item=json.Deserialize<WindowsRelease>(reader.ReadToEnd());
                item.Validate();
                if(installer.Length!=item.Size)throw new InvalidDataException("安装包长度错误。");
                string store=Path.Combine(dir,"windows");
                Directory.CreateDirectory(store);
                Patch.Plain(dir,true);Patch.Plain(store,true);
                string dest=Path.Combine(store,item.SHA256+".exe"),tmp=Path.Combine(store,Guid.NewGuid().ToString("N")+".tmp");
                try{
                    using(var output=new FileStream(tmp,FileMode.CreateNew,FileAccess.ReadWrite,FileShare.None))
                    using(var input=installer.Open()){
                        byte[] buf=new byte[131072];
                        int n;
                        while((n=input.Read(buf,0,buf.Length))>0){
                            if(output.Position+n>item.Size)throw new InvalidDataException("安装包超出声明的大小。");
                            output.Write(buf,0,n);
                        }
                        output.Flush(true);item.Verify(output);
                    }
                    if(File.Exists(dest)){
                        Patch.Plain(dest,false);using(var old=File.OpenRead(dest))item.Verify(old);
                    }else File.Move(tmp,dest);
                    return item;
                }finally{if(File.Exists(tmp))File.Delete(tmp);}
            }
        }
    }
    void WindowsUpdates(){
        string dir=Path.Combine(home,"Updates"),ptr=Path.Combine(dir,"windows.json");
        using(var win=new Form{Text="Windows 客户端更新",Font=Font,ClientSize=new Size(624,450),BackColor=Paper,
            StartPosition=FormStartPosition.CenterParent,FormBorderStyle=FormBorderStyle.FixedDialog,
            MaximizeBox=false,MinimizeBox=false,AllowDrop=true}){
            var state=TextAt(win,"",23,12,576,47,13,Ink,true);
            var drop=TextAt(win,"拖入 TaoClient-update 更新包（ZIP）",24,72,415,58,11,Green,true);
            drop.BackColor=Color.White;drop.TextAlign=ContentAlignment.MiddleCenter;
            var hint=TextAt(win,"安装向导 EXE 用于首次安装。此处选择用于下发的 ZIP。",24,137,576,45,9,Grey,false);
            TextAt(win,"电脑端更新说明",24,186,550,28,10,Ink,true);
            var notes=new TextBox{Multiline=true,ScrollBars=ScrollBars.Vertical,MaxLength=3000,Bounds=new Rectangle(24,220,576,133)};
            win.Controls.Add(notes);
            var json=new JavaScriptSerializer{MaxJsonLength=65536};
            WindowsRelease selected=null;
            Func<WindowsRelease> current=()=>{
                if(!File.Exists(ptr))return null;
                var rel=json.Deserialize<WindowsRelease>(File.ReadAllText(ptr,Encoding.UTF8));rel.Validate();return rel;
            };
            Action refresh=()=>{
                try{
                    var live=current();
                    state.Text=live==null?"Windows x64  ·  暂未发布":"Windows x64  ·  正在提供 "+live.Name;
                    notes.Text=live==null?"":live.Notes;
                }catch(Exception ex){state.Text=ex.Message;}
            };
            bool busy=false;
            win.FormClosing+=(s,e)=>{if(busy)e.Cancel=true;};
            Action<string> load=async path=>{
                if(busy)return;
                busy=true;selected=null;
                try{
                    hint.Text="正在核对签名与安装包…";
                    var item=await System.Threading.Tasks.Task.Run(()=>ReadWindowsPackage(path,dir));
                    var old=current();
                    if(old!=null&&(item.Version<old.Version||item.Version==old.Version&&item.SHA256!=old.SHA256))
                        throw new InvalidDataException("请使用更高版本，不能替换同一版本的文件。");
                    selected=item;
                    drop.Text="Windows  "+item.Name+"    ·    "+(item.Size/1048576.0).ToString("0.00")+" MB";
                    hint.Text="签名和文件核对通过，确认发布后电脑才能收到此版本。";notes.Text=item.Notes;
                }catch(Exception ex){drop.Text="重新选择电脑更新包";hint.Text=ex.Message;}
                finally{busy=false;}
            };
            win.DragEnter+=(s,e)=>{if(!busy&&e.Data.GetDataPresent(DataFormats.FileDrop))e.Effect=DragDropEffects.Copy;};
            win.DragDrop+=(s,e)=>{var files=e.Data.GetData(DataFormats.FileDrop) as string[];if(files!=null&&files.Length==1)load(files[0]);};
            Btn(win,"选择 ZIP",453,83,146,()=>{using(var d=new OpenFileDialog{Filter="电脑更新包|*.zip"})if(d.ShowDialog(win)==DialogResult.OK)load(d.FileName);});
            TextAt(win,"只向已配对的电脑提供。手机渠道保持独立。",24,372,415,48,9,Grey,false);
            Btn(win,"确认发布",453,378,146,()=>{
                if(busy||selected==null||String.IsNullOrWhiteSpace(notes.Text)){hint.Text="请选择更新包并填写说明。";return;}
                try{
                    var old=current();
                    if(old!=null&&(selected.Version<old.Version||selected.Version==old.Version&&selected.SHA256!=old.SHA256))
                        throw new IOException("当前发布版本有变化，请重新选择。");
                    string file=Path.Combine(dir,"windows",selected.SHA256+".exe");
                    Patch.Plain(file,false);
                    using(var f=File.OpenRead(file)){
                        selected.Notes=notes.Text.Trim();selected.Verify(f);
                        MobilePointer(ptr,json.Serialize(selected));
                    }
                    selected=null;refresh();hint.Text="已发布。在电脑客户端点击「检查更新」即可获取。";
                }catch(Exception ex){hint.Text=ex.Message;}
            });
            refresh();win.ShowDialog(this);
        }
    }
}
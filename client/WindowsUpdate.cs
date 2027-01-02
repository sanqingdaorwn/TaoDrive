using System;
using System.IO;
using System.Diagnostics;
using System.Drawing;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace TaoClient {
    sealed partial class DriveApi {
        const string WinChannel="/updates?channel=windows";
        internal WindowsRelease WindowsUpdate(CancellationToken ct){
            WindowsRelease item;
            try{item=Decode<WindowsRelease>(Send("GET",WinChannel,null,ct));}
            catch(ApiFailure e){
                if(e.Code==400||e.Code==404)throw new IOException("当前 NAS 暂不支持电脑更新。请将管理中心和服务端升级到 0.9.17 或更新版本。");
                throw;
            }
            if(item==null)throw new InvalidDataException("无法识别更新清单。");
            if(item.Version==0)return null;
            item.Validate();
            return item;
        }
        internal string FetchSetup(WindowsRelease release,Action<string,long,long> progress,CancellationToken ct){
            release.Validate();
            if(!release.Newer())throw new InvalidOperationException("只允许升级到更高版本。");
            string dir=Path.Combine(Profiles.Folder,"Updates",release.SHA256);
            Directory.CreateDirectory(dir);
            if((File.GetAttributes(dir)&FileAttributes.ReparsePoint)!=0)throw new IOException("请检查更新缓存目录。");
            string exe=Path.Combine(dir,"TaoClientSetup.exe"),part=exe+".part";
            if(File.Exists(exe)){
                using(var cached=File.OpenRead(exe)){FileIdentity(cached);release.Verify(cached);}
                return exe;
            }
            if(File.Exists(part)&&(File.GetAttributes(part)&FileAttributes.ReparsePoint)!=0)
                throw new IOException("请检查未完成的安装包。");
            using(var output=new FileStream(part,FileMode.OpenOrCreate,FileAccess.ReadWrite,FileShare.None,131072)){
                FileIdentity(output);
                if(output.Length>release.Size)throw new IOException("更新缓存长度不符。");
                long start=output.Length;
                output.Position=start;
                if(start<release.Size){
                    string uri=WinChannel+"&get="+release.Version+"&sha="+release.SHA256;
                    using(var response=Open("GET",uri,null,ct,start))
                    using(ct.Register(response.Close))
                    using(var input=response.GetResponseStream()){
                        if(response.ContentLength!=release.Size-start||!String.IsNullOrEmpty(response.ContentEncoding)||
                            (start>0&&response.Headers["Content-Range"]!="bytes "+start+"-"+(release.Size-1)+"/"+release.Size))
                            throw new IOException("安装包下载区间不符。");
                        var b=new byte[128*1024];
                        while(output.Position<release.Size){
                            ct.ThrowIfCancellationRequested();
                            int n=input.Read(b,0,(int)Math.Min(b.Length,release.Size-output.Position));
                            if(n==0)throw new IOException("下载中断，再次检查更新可继续下载。");
                            output.Write(b,0,n);
                            progress("下载",output.Position,release.Size);
                        }
                    }
                }
                output.Flush(true);
                try{release.Verify(output);}
                catch(InvalidDataException){output.SetLength(0);throw;}
                ct.ThrowIfCancellationRequested();
            }
            File.Move(part,exe);
            return exe;
        }
    }

    public sealed partial class ClientWindow {
        Button updates;
        readonly System.Windows.Forms.Timer updateTimer=new System.Windows.Forms.Timer{Interval=6*60*60*1000};
        DriveApi checkedAccount;
        CancellationTokenSource backgroundCheck;
        void UpdateButton(Control rail){
            updates=ButtonAt(rail,"检查更新",20,572,171,38,CheckUpdate,false);
            updates.Anchor=AnchorStyles.Bottom|AnchorStyles.Left;
            updates.AccessibleName="从当前 NAS 检查 Windows 客户端更新";
            updateTimer.Tick+=(s,e)=>{if(work==null&&api!=null)AutomaticUpdate(true);};
            updateTimer.Start();
            FormClosed+=(s,e)=>{updateTimer.Dispose();ForgetUpdate();};
        }
        void ForgetUpdate(){
            if(backgroundCheck!=null)backgroundCheck.Cancel();
            checkedAccount=null;
            updates.Text="检查更新";
        }
        void MarkUpdate(WindowsRelease item){
            updates.Text=item!=null&&item.Newer()?"更新至 "+item.Name:"检查更新";
        }
        async void AutomaticUpdate(bool force=false){
            if(api==null||backgroundCheck!=null||(!force&&api==checkedAccount))return;
            var target=api;
            checkedAccount=target;
            using(var source=new CancellationTokenSource(TimeSpan.FromSeconds(20))){
                backgroundCheck=source;
                try{
                    var item=await Task.Run(()=>target.WindowsUpdate(source.Token));
                    if(!IsDisposed&&!source.IsCancellationRequested&&api==target)MarkUpdate(item);
                }catch(Exception){/* A failed background request never interrupts a transfer. */}
                finally{
                    backgroundCheck=null;
                    if(!IsDisposed&&target!=api&&api!=null&&work==null)AutomaticUpdate();
                }
            }
        }
        bool Offer(WindowsRelease item){
            using(var f=new Form{Text="电脑客户端更新",Font=Font,ForeColor=Ink,BackColor=Color.White,
                ClientSize=new Size(554,373),StartPosition=FormStartPosition.CenterParent,MinimizeBox=false,
                MaximizeBox=false,FormBorderStyle=FormBorderStyle.FixedDialog,ShowInTaskbar=false,
                AutoScaleMode=AutoScaleMode.Dpi,AutoScaleDimensions=new SizeF(96,96)}){
                LabelAt(f,"桃夭云盘  "+item.Name,26,13,508,46,17,Ink,true);
                LabelAt(f,"当前 "+Version+"     /     Windows x64     /     "+Bytes(item.Size)+"     /     签名已核对",28,59,500,29,10,Mint,false);
                var notes=new TextBox{Text=(item.Notes??"").Replace("\r\n","\n").Replace("\n","\r\n"),
                    ReadOnly=true,Multiline=true,ScrollBars=ScrollBars.Vertical,BorderStyle=BorderStyle.None,
                    BackColor=Paper,ForeColor=Ink,Bounds=new Rectangle(30,101,495,126),AccessibleName="NAS 更新说明"};
                f.Controls.Add(notes);
                LabelAt(f,"从当前 NAS 下载并核对安装包。安装时将退出客户端，保留配对信息和文件。",28,240,496,52,10,Muted,false);
                f.CancelButton=ButtonAt(f,"以后再说",257,308,112,41,()=>f.Close(),false);
                ButtonAt(f,"下载并安装",381,308,145,41,()=>f.DialogResult=DialogResult.OK,true);
                return f.ShowDialog(this)==DialogResult.OK;
            }
        }
        async void CheckUpdate(){
            if(api==null||work!=null)return;
            if(backgroundCheck!=null)backgroundCheck.Cancel();
            work=new CancellationTokenSource();
            var ct=work.Token;var target=api;
            bool started=false;
            meter.Value=0;Actions();Notice("正在从 NAS 检查电脑更新…");
            try{
                var item=await Task.Run(()=>target.WindowsUpdate(ct));
                ct.ThrowIfCancellationRequested();
                MarkUpdate(item);
                if(item==null||!item.Newer()){
                    Notice(item==null?"NAS 尚未发布电脑安装包。":"当前版本 "+Version+"，NAS 暂无更高版本。");return;
                }
                if(!Offer(item)){Notice("有可用更新 "+item.Name+"，可在左下角继续。");return;}
                var report=Progress("桃夭云盘 "+item.Name,0,1);
                string path=await Task.Run(()=>target.FetchSetup(item,report,ct));
                using(var file=new FileStream(path,FileMode.Open,FileAccess.Read,FileShare.Read)){
                    DriveApi.FileIdentity(file);item.Verify(file);
                    ct.ThrowIfCancellationRequested();
                    var installer=Process.Start(new ProcessStartInfo(path){UseShellExecute=false,WorkingDirectory=Path.GetDirectoryName(path)});
                    if(installer==null)throw new IOException("无法启动安装向导。");
                    installer.Dispose();started=true;
                }
            }catch(Exception ex){
                string reason=ct.IsCancellationRequested?"已取消更新，当前程序未替换。":ex.Message;
                Notice(reason,true);
                if(!ct.IsCancellationRequested)MessageBox.Show(this,reason,"检查电脑更新",MessageBoxButtons.OK,MessageBoxIcon.Information);
            }finally{work.Dispose();work=null;Actions();}
            if(started)Close();
        }
    }
}
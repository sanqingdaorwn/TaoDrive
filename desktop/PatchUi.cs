using System;
using System.IO;
using System.Windows.Forms;
using System.Drawing;
using System.Collections.Generic;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using System.Diagnostics;

partial class Desk {
    void PatchTab(TabPage page){
        TextAt(page,"服务端  "+ReleaseName+"    ·    构建 "+ReleaseBuild,22,12,430,32,13,Ink,true);
        TextAt(page,"导入服务端升级补丁 ZIP。选择安装时才会短暂停服，手机安装包另行发布。",22,46,686,31,9,Grey,false);
        string store=Path.Combine(home,"Updates");
        var releases=new List<string>();
        var prior=new List<string>();
        var queue=new ComboBox{DropDownStyle=ComboBoxStyle.DropDownList,Bounds=new Rectangle(22,136,471,33)};
        var backups=new ComboBox{DropDownStyle=ComboBoxStyle.DropDownList,Bounds=new Rectangle(22,265,471,33)};
        page.Controls.Add(queue);page.Controls.Add(backups);
        TextAt(page,"待安装的补丁",22,93,302,28,11,Ink,true);
        TextAt(page,"已保存的旧程序",22,203,522,30,11,Ink,true);
        TextAt(page,"回退也会保存当前版本。只切换两个服务端程序，原件、配对和备份盘设置保持不变。",22,231,690,27,9,Grey,false);
        var label=TextAt(page,"",22,328,685,96,10,Grey,false);
        label.AutoEllipsis=false;
        Action refresh=()=>{
            queue.Items.Clear();releases.Clear();backups.Items.Clear();prior.Clear();
            if(Directory.Exists(store)){
                Patch.Plain(store,true);
                var sorted=new SortedDictionary<int,string>();
                foreach(string path in Directory.GetDirectories(store)){
                    int id;
                    if(Int32.TryParse(Path.GetFileName(path),out id)&&id>ReleaseBuild&&Path.GetFileName(path)==id.ToString()
                      &&File.Exists(Path.Combine(path,Patch.Manifest)))sorted[id]=path;
                }
                foreach(var row in sorted){
                    releases.Insert(0,row.Value);
                    try{
                        Patch.Plain(row.Value,true);
                        Patch p=Patch.Parse(Patch.Read(Path.Combine(row.Value,Patch.Manifest)));
                        queue.Items.Insert(0,p.Name+"    ·    构建 "+row.Key);
                    }catch{queue.Items.Insert(0,"清单异常    ·    构建 "+row.Key);}
                }
            }
            if(queue.Items.Count>0)queue.SelectedIndex=0;
            var folders=new DirectoryInfo(home).GetDirectories("Rollback-*");
            Array.Sort(folders,(a,b)=>b.CreationTimeUtc.CompareTo(a.CreationTimeUtc));
            foreach(DirectoryInfo folder in folders){
                if((folder.Attributes&FileAttributes.ReparsePoint)!=0||
                    !Regex.IsMatch(folder.Name,@"\ARollback-[0-9a-fA-F-]{8,60}\z"))continue;
                string path=folder.FullName;
                if(!File.Exists(Path.Combine(path,Patch.Files[0]))||!File.Exists(Path.Combine(path,Patch.Files[1])))continue;
                try{
                    bool legacy=!File.Exists(Path.Combine(path,Patch.Manifest));
                    Patch m=Patch.Parse(Patch.Read(Path.Combine(path,legacy?"stable.json":Patch.Manifest)));
                    if(m.Version<15||m.Version>=ReleaseBuild)continue;
                    prior.Add(path);backups.Items.Add(m.Name+"   ·   "+folder.CreationTime.ToString("yyyy-MM-dd  HH:mm:ss")+
                        (legacy?"   ·   旧备份":"   ·   有校验清单"));
                }catch{}
            }
            if(backups.Items.Count>0)backups.SelectedIndex=0;
            label.Text="可安装 "+releases.Count+" 个补丁，保留 "+prior.Count+" 套较早版本。\n若出现中断，请从原安装目录启动管理中心。切勿在回退文件夹中启动服务。";
        };
        bool preparing=false;
        Action<bool> run=async back=>{
            if(preparing||queuedPatch!=null||leaving)return;
            int index=back?backups.SelectedIndex:queue.SelectedIndex;
            if(index<0){label.Text=back?"尚无可识别的回退版本。":"请先导入较新的服务端升级补丁。";return;}
            string src=back?prior[index]:releases[index];
            preparing=true;
            try{
                Patch.Require(server!=null&&!server.HasExited&&S(latest,"PatchReady")=="True"&&N(latest,"Build")==ReleaseBuild,
                    "请等待服务正常启动，并确认管理中心与服务程序版本一致。");
                Patch.Require(!working&&N(latest,"Transfers")==0,"请先等待传输、备份或核验结束。");
                label.Text="正在核对两个程序文件…";
                Patch next=await Task.Run(()=>back?Patch.Previous(src):Patch.Load(src));
                if(page.IsDisposed)return;
                Patch.Require(back?next.Version<ReleaseBuild:next.Version>ReleaseBuild&&next.Version.ToString()==Path.GetFileName(src),"版本或更新目录不匹配。");
                if(!Patch.Confirm(page,src,next,back)){label.Text="已取消。服务继续运行。";return;}
                label.Text="正在保留旧版并核对新程序，服务仍在运行…";
                string prepared=await Task.Run(()=>Patch.Prepare(src,next));
                if(page.IsDisposed||leaving)return;
                Patch.Require(!working&&server!=null&&!server.HasExited,"有任务在运行，请稍后再试。");
                queuedPatch=prepared;
                server.StandardInput.WriteLine("update-stop");
                state.Text="正在确认服务空闲…";
                var win=page.FindForm();if(win!=null)win.Close();
            }catch(Exception e){queuedPatch=null;if(!page.IsDisposed)label.Text="未切换程序 · "+e.GetBaseException().Message;}
            finally{preparing=false;}
        };
        Btn(page,"导入补丁 ZIP",523,86,157,async ()=>{
            if(preparing||queuedPatch!=null)return;
            using(var pick=new OpenFileDialog{Filter="服务端升级补丁 (*.zip)|*.zip",Title="选择可信的桃夭云盘服务端补丁"}){
                if(pick.ShowDialog(page)!=DialogResult.OK)return;
                preparing=true;
                try{
                    label.Text="正在读取版本并核对补丁…";
                    string file=pick.FileName;
                    Directory.CreateDirectory(store);
                    Patch imported=await Task.Run(()=>Patch.Import(file,store));
                    if(page.IsDisposed)return;
                    refresh();
                    queue.SelectedIndex=releases.IndexOf(Path.Combine(store,imported.Version.ToString()));
                    label.Text="校验通过，尚未安装。\n"+imported.Details();
                }catch(Exception e){if(!page.IsDisposed)label.Text="未导入 · "+e.GetBaseException().Message;}
                finally{preparing=false;}
            }
        });
        Btn(page,"安装所选版本",523,133,157,()=>run(false),true);
        Btn(page,"回退至所选版本",523,262,157,()=>run(true));
        Btn(page,"刷新列表",22,436,144,()=>{if(!preparing)try{refresh();}catch(Exception e){label.Text=e.Message;}});
        Btn(page,"打开备份位置",182,436,174,()=>{
            try{if(backups.SelectedIndex>=0)Open(prior[backups.SelectedIndex]);else label.Text="请先选择一份旧程序副本。";}
            catch(Exception e){label.Text=e.Message;}
        });
        refresh();
    }
    void OnServiceEnd(Process exited){
        if(exited!=server)return;
        working=false;
        if(queuedPatch!=null){
            string dir=queuedPatch;queuedPatch=null;
            try{
                Patch.Require(exited.ExitCode==0,"原服务异常结束，未切换程序。");
                BeginInstaller(dir,false);leaving=true;Close();return;
            }catch(Exception ex){
                Log(ex.GetBaseException().Message);
                try{
                    Patch.Load(dir).Verify(home);
                    if(!File.Exists(Path.Combine(home,Patch.Pending))&&!Listening(InstalledPort(home))){
                        Log("原程序未修改，重新启动服务。");StartServer();return;
                    }
                }catch(Exception retry){Log(retry.GetBaseException().Message);}
            }
        }
        if(leaving||patchBoot){Close();return;}
        state.Text="服务已停止";ShowWindow();Log("请确认没有其它实例运行后，重新打开管理中心。");
    }
    void OnServiceMessage(string message){
        if(queuedPatch!=null&&message.Contains("TAO_PATCH_BUSY")){
            queuedPatch=null;state.Text="●  运行中  ·  "+Port();
            ShowWindow();
            MessageBox.Show(this,"有设备正在访问、刚完成传输或正在执行维护任务。此次未切换，原服务继续运行。请空闲后再点击安装。","暂缓更新");
        }
        Log(message);
    }
}

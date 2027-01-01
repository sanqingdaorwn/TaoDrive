using System;
using System.IO;
using System.Windows.Forms;
using System.Diagnostics;
using System.Text.RegularExpressions;
using System.Threading;
using System.Net.NetworkInformation;

partial class Desk {
    const int ReleaseBuild=23;
    const string ReleaseName="0.9.14";
    static bool patchBoot;
    string queuedPatch;
    static readonly Regex OperationId=new Regex(@"\ARollback-\d{8}-\d{6}-[0-9a-f]{12}\z");
    static void BeginInstaller(string folder,bool recover){
        string name=Path.GetFileName(folder);
        Patch.Require(OperationId.IsMatch(name)&&Patch.Read(Path.Combine(folder,"Rollback.marker"))==name,"更新目录不完整。");
        Patch.Load(folder);
        if(!recover)Patch.Load(Path.Combine(folder,"incoming"));
        var helper=new ProcessStartInfo(Path.Combine(folder,Patch.Files[0]),(recover?"--recover ":"--replace ")+Process.GetCurrentProcess().Id){
            WorkingDirectory=folder,UseShellExecute=false
        };
        using(var p=Process.Start(helper))Patch.Require(p!=null,"无法启动程序切换。");
    }
    static bool InUse(string root){
        foreach(var file in Patch.Files){
            foreach(var p in Process.GetProcessesByName(Path.GetFileNameWithoutExtension(file))){
                using(p)try{
                    if(String.Equals(p.MainModule.FileName,Path.Combine(root,file),StringComparison.OrdinalIgnoreCase))return true;
                }catch(InvalidOperationException){}catch(System.ComponentModel.Win32Exception){return true;}
            }
        }
        return false;
    }
    static int InstalledPort(string root){
        string path=Path.Combine(root,"Port.txt");if(!File.Exists(path))return 24483;
        int n;Patch.Require(Int32.TryParse(Patch.Read(path),out n)&&n>=24500&&n<=24599,"服务端口设置无效。");return n;
    }
    static bool Listening(int port){
        foreach(var ep in IPGlobalProperties.GetIPGlobalProperties().GetActiveTcpListeners())if(ep.Port==port)return true;
        return false;
    }
    static void ReadyToSwap(string root){
        Patch.Plain(root,true);
        Patch.Require(!InUse(root)&&!Listening(InstalledPort(root)),"原服务或同端口程序仍在运行，未强制退出。");
        foreach(string file in Patch.Files){
            string path=Path.Combine(root,file);
            Patch.Plain(path,false);
            using(File.Open(path,FileMode.Open,FileAccess.ReadWrite,FileShare.None)){}
        }
    }
    static void SwapFile(string root,string folder,string source,int index,string before,string after){
        string name=Patch.Files[index],target=Path.Combine(root,name);
        if(before==after)return;
        string stage=Path.Combine(folder,"swap-"+Guid.NewGuid().ToString("N"));
        Patch.CopyOne(Path.Combine(source,name),stage);
        Patch.Require(Patch.Sum(stage)==after&&Patch.Sum(target)==before,"程序在准备期间发生变化，停止更新。");
        File.Replace(stage,target,stage+".previous");
        Patch.Require(Patch.Sum(target)==after,"替换后的文件校验失败。");
    }
    static void Mark(string root,string dir){
        string pending=Path.Combine(root,Patch.Pending);
        string tmp=Path.Combine(dir,"pending-"+Guid.NewGuid().ToString("N"));
        Patch.Write(tmp,Path.GetFileName(dir));
        File.Move(tmp,pending);
    }
    static void Unmark(string root,string dir,string tag){
        string src=Path.Combine(root,Patch.Pending);
        Patch.Require(Patch.Read(src)==Path.GetFileName(dir),"另一个更新正在进行。");
        File.Move(src,Path.Combine(dir,tag+"-"+Guid.NewGuid().ToString("N")+".txt"));
    }
    static void RestorePair(string root,string dir,Patch old,Patch next){
        ReadyToSwap(root);
        old.Verify(dir);
        string pending=Path.Combine(root,Patch.Pending);
        if(!File.Exists(pending))Mark(root,dir);
        Patch.Require(Patch.Read(pending)==Path.GetFileName(dir),"请先处理正在进行的更新。");
        // Never overwrite a file introduced by another administrator.
        for(int i=0;i<2;i++){
            string h=Patch.Sum(Path.Combine(root,Patch.Files[i]));
            Patch.Require(h==old.Hash(i)||h==next.Hash(i),"检测到其它来源的程序，已停止自动回退。");
        }
        for(int i=1;i>=0;i--){
            string h=Patch.Sum(Path.Combine(root,Patch.Files[i]));
            if(h!=old.Hash(i))SwapFile(root,dir,dir,i,h,old.Hash(i));
        }
        old.Verify(root);
        Unmark(root,dir,"recovered");
    }
    static void RememberBuild(string root,string dir,int build){
        string path=Path.Combine(root,"Applied.txt");
        int prior;
        if(File.Exists(path)&&(!Int32.TryParse(Patch.Read(path),out prior)||prior>=build))return;
        string tmp=Path.Combine(dir,"build-"+Guid.NewGuid().ToString("N"));
        Patch.Write(tmp,build.ToString());
        if(File.Exists(path))File.Replace(tmp,path,tmp+".before");else File.Move(tmp,path);
    }
    static bool StartPair(string root){
        int port=InstalledPort(root);
        if(InUse(root)||Listening(port))return false;
        using(var desk=Process.Start(new ProcessStartInfo(Path.Combine(root,Patch.Files[0]),"--patch-start"){UseShellExecute=false,WorkingDirectory=root})){
            if(desk==null)return false;
            int good=0;
            for(int n=0;n<160;n++){
                if(desk.WaitForExit(500))return false;
                if(!Listening(port)){good=0;continue;}
                bool mine=false;
                foreach(var svc in Process.GetProcessesByName("TaoDrive")){
                    using(svc)try{
                        if(String.Equals(svc.MainModule.FileName,Path.Combine(root,Patch.Files[1]),StringComparison.OrdinalIgnoreCase))mine=true;
                    }catch(InvalidOperationException){}catch(System.ComponentModel.Win32Exception){}
                }
                if(mine&&++good>=3)return true;
                if(!mine)good=0;
            }
            return false;
        }
    }
    static void Installer(string[] args){
        string dir=Patch.Root;
        string key=Path.GetFileName(dir);
        if(args.Length!=2||!OperationId.IsMatch(key))return;
        try{
            int pid;
            Patch.Require(Int32.TryParse(args[1],out pid)&&pid>0&&pid!=Process.GetCurrentProcess().Id,"安装进程标记无效。");
            string root=Directory.GetParent(dir).FullName;
            Patch.Require(Patch.Read(Path.Combine(dir,"Rollback.marker"))==key,"目录标记无效。");
            try{using(var owner=Process.GetProcessById(pid))Patch.Require(owner.WaitForExit(30000),"旧管理中心仍在运行，请稍后重试。");}
            catch(ArgumentException){}
            string incoming=Path.Combine(dir,"incoming"),pending=Path.Combine(root,Patch.Pending);
            Patch old=Patch.Load(dir);
            Patch next=Patch.Parse(Patch.Read(Path.Combine(incoming,Patch.Manifest)));
            if(args[0]=="--recover"){
                Patch.Require(File.Exists(pending)&&Patch.Read(pending)==key,"没有匹配的恢复任务。");
                RestorePair(root,dir,old,next);
                Patch.Require(StartPair(root),"原程序已恢复，请在安装目录重新打开管理中心。");
                return;
            }
            try{
                ReadyToSwap(root);
                old.Verify(root);next.Verify(incoming);
                Patch.Require(old.Version==ReleaseBuild&&next.Version>=15,"安装助手或保护功能与程序版本不一致。");
                Mark(root,dir);
            }catch(Exception setup){
                bool resumed=false;
                try{
                    old.Verify(root);
                    if(!File.Exists(pending)&&!InUse(root)&&!Listening(InstalledPort(root)))resumed=StartPair(root);
                }catch{}
                MessageBox.Show("升级准备中止，原程序未替换。"+(resumed?"已重新启动原服务。":"请查看原安装目录和服务状态。")+"\n"+setup.Message);
                return;
            }
            try{
                // The manager is replaced last. A power loss between writes
                // therefore leaves a manager that recognises the recovery flag.
                for(int i=1;i>=0;i--)SwapFile(root,dir,incoming,i,old.Hash(i),next.Hash(i));
                next.Verify(root);
                Unmark(root,dir,"switched");
                if(!StartPair(root))throw new IOException("未确认新服务正常监听。");
            }catch(Exception failure){
                Patch.Require(!InUse(root),"未确认服务状态，程序仍在运行。未强行结束，请查看管理中心。\n"+failure.Message);
                RestorePair(root,dir,old,next);
                bool started=StartPair(root);
                MessageBox.Show("未完成更新，两个原程序已恢复。"+(started?"原服务已重新启动。":"请在原安装目录重新启动。")+"\n"+failure.Message,
                    "已回退",MessageBoxButtons.OK,MessageBoxIcon.Warning);
                return;
            }
            try{RememberBuild(root,dir,Math.Max(old.Version,next.Version));}
            catch(Exception e){MessageBox.Show("服务已启动，版本记录写入失败。\n"+e.Message);}
        }catch(Exception ex){
            MessageBox.Show(ex.GetBaseException().Message+"\n保留了程序副本。若需手动恢复，请在服务退出后将此目录中的两个 EXE 一起复制回原安装目录。\n"+dir+
              "\n不要在回退目录启动云盘，也不要移动 TaoVault。","服务端维护",MessageBoxButtons.OK,MessageBoxIcon.Warning);
        }
    }
    static bool Upgrade(string[] args){
        if(args.Length>0&&(args[0]=="--replace"||args[0]=="--recover")){Installer(args);return true;}
        string here=Patch.Root;
        string flag=Path.Combine(here,Patch.Pending);
        if(File.Exists(flag)){
            try{
                string key=Patch.Read(flag);
                Patch.Require(OperationId.IsMatch(key),"上一次的升级标记无法识别。");
                string backup=Path.Combine(here,key);
                Patch original=Patch.Load(backup);
                if(MessageBox.Show("检测到未完成的程序切换。为避免混用两个版本，暂不启动服务。是否恢复以下两个旧程序？\n\n"+
                    original.Details()+"\n"+backup,"恢复中断的更新",MessageBoxButtons.YesNo,MessageBoxIcon.Warning,MessageBoxDefaultButton.Button2)==DialogResult.Yes)
                    BeginInstaller(backup,true);
            }catch(Exception e){MessageBox.Show("更新尚未完成。请保留安装目录与旧程序副本。\n"+e.Message);}
            return true;
        }
        if(File.Exists(Path.Combine(here,"Rollback.marker"))||Regex.IsMatch(Path.GetFileName(here),@"^Rollback-[0-9-]+$")){
            MessageBox.Show("这是程序回退副本。请从原安装目录启动，以免误开空库。");return true;
        }
        if(args.Length!=0)return false;
        try{
            string dir=Path.Combine(here,"Updates");
            if(!Directory.Exists(dir))return false;
            Patch.Plain(dir,true);
            int highest=ReleaseBuild,ver;
            string applied=Path.Combine(here,"Applied.txt");
            if(File.Exists(applied)&&Int32.TryParse(Patch.Read(applied),out ver))highest=Math.Max(highest,ver);
            string next=null;
            foreach(var path in Directory.GetDirectories(dir)){
                if(Int32.TryParse(Path.GetFileName(path),out ver)&&ver>highest&&Path.GetFileName(path)==ver.ToString()&&
                   File.Exists(Path.Combine(path,Patch.Manifest))){highest=ver;next=path;}
            }
            if(next==null)return false;
            Patch input=Patch.Load(next);
            Patch.Require(input.Version==highest,"更新目录与补丁版本不一致。");
            if(!Patch.Confirm(null,next,input,false))return false;
            BeginInstaller(Patch.Prepare(next,input),false);
            return true;
        }catch(Exception e){MessageBox.Show("未应用本地补丁，将继续启动现有程序。\n"+e.Message);return false;}
    }
}

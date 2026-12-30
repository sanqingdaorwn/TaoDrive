using System;
using System.IO;
using System.Windows.Forms;
using System.Diagnostics;
using System.Threading;

partial class Desk{
    static bool Upgrade(string[] args){
        string here=AppDomain.CurrentDomain.BaseDirectory;
        string[] programs={"TaoDesk.exe","TaoDrive.exe"};
        if(args.Length==2&&args[0]=="--replace"){
            int number;
            if(!Int32.TryParse(args[1],out number)||number<=16||!File.Exists(Path.Combine(here,"Rollback.marker")))return true;
            var parent=Directory.GetParent(here.TrimEnd('\\'));
            if(parent==null)return true;
            string root=parent.FullName,source=Path.Combine(root,"Updates",number.ToString());
            Thread.Sleep(1800);
            try{
                foreach(var name in programs)if(!File.Exists(Path.Combine(source,name))||!File.Exists(Path.Combine(here,name)))throw new IOException("更新文件缺失");
                using(var f=File.Open(Path.Combine(root,"TaoDrive.exe"),FileMode.Open,FileAccess.ReadWrite,FileShare.None)){}
                foreach(var name in programs){
                    string stage=Path.Combine(root,Guid.NewGuid().ToString("N")+".stage");
                    File.Copy(Path.Combine(source,name),stage);
                    File.Replace(stage,Path.Combine(root,name),null);
                }
                File.WriteAllText(Path.Combine(root,"Applied.txt"),number.ToString());
                Process.Start(Path.Combine(root,"TaoDesk.exe"));
            }catch(Exception e){MessageBox.Show("未完成更新。请保留 TaoVault。旧版程序在 "+here+"\n"+e.Message);}
            return true;
        }
        if(args.Length!=0)return false;
        try{
            var dir=Path.Combine(here,"Updates");
            if(!Directory.Exists(dir))return false;
            int highest=16,ver;
            if(File.Exists(Path.Combine(here,"Applied.txt"))&&Int32.TryParse(File.ReadAllText(Path.Combine(here,"Applied.txt")),out ver))highest=Math.Max(highest,ver);
            string next=null;
            foreach(var path in Directory.GetDirectories(dir)){
                if(Int32.TryParse(Path.GetFileName(path),out ver)&&ver>highest&&Path.GetFileName(path)==ver.ToString()&&File.Exists(Path.Combine(path,"TaoDrive.exe"))&&File.Exists(Path.Combine(path,"TaoDesk.exe"))){highest=ver;next=path;}
            }
            if(next==null)return false;
            if(MessageBox.Show("发现本地更新包 "+next+"\n程序未验证发布者。仅在确认文件来自可信来源，且旧服务已经退出时继续。将保存两个旧 EXE 的副本，数据目录保持原样。","安装本地更新？",MessageBoxButtons.YesNo,MessageBoxIcon.Warning,MessageBoxDefaultButton.Button2)!=DialogResult.Yes)return false;
            string backup=Directory.CreateDirectory(Path.Combine(here,"Rollback-"+DateTime.Now.ToString("yyyyMMdd-HHmmss"))).FullName;
            foreach(var name in programs)File.Copy(Path.Combine(here,name),Path.Combine(backup,name));
            File.WriteAllText(Path.Combine(backup,"Rollback.marker"),highest.ToString());
            Process.Start(Path.Combine(backup,"TaoDesk.exe"),"--replace "+highest);
            return true;
        }catch(Exception e){MessageBox.Show(e.Message);return false;}
    }
}

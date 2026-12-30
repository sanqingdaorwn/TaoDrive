using System;
using System.IO;
using System.Collections.Generic;
using System.Linq;
using System.Net;
using System.Threading;
using System.Text;
using System.Drawing;
using System.Windows.Forms;
using System.Reflection;
using TaoClient;

static class ClientFlow {
    static void Require(bool result,string detail){if(!result)throw new Exception("Failed: "+detail);}
    static void Tick(string stage,long current,long total){}
    static void ExpectFailure(Action action){
        try{action();}catch(IOException){return;}
        throw new Exception("The action was expected to fail.");
    }
    static void Screenshot(DriveApi api,Snapshot snap,string path){
        if(String.IsNullOrEmpty(path))return;
        Application.EnableVisualStyles();Application.SetCompatibleTextRenderingDefault(false);
        using(var f=new ClientWindow()){
            var flags=BindingFlags.Instance|BindingFlags.NonPublic;
            var t=typeof(ClientWindow);
            t.GetField("api",flags).SetValue(f,api);
            t.GetField("snapshot",flags).SetValue(f,snap);
            var select=(Button)t.GetField("picker",flags).GetValue(f);
            select.Text=" ▾  "+api.Account.ToString();
            t.GetMethod("Filter",flags).Invoke(f,null);
            var status=(Label)t.GetField("status",flags).GetValue(f);
            status.Text="已连接  ·  文件列表已刷新";
            typeof(Control).GetMethod("CreateControl",BindingFlags.Instance|BindingFlags.NonPublic,null,new[]{typeof(bool)},null).Invoke(f,new object[]{true});
            using(var bmp=new Bitmap(f.Width,f.Height)){f.DrawToBitmap(bmp,new Rectangle(Point.Empty,f.Size));bmp.Save(path);}
        }
    }
    [STAThread] public static int Main(string[] args){
        ServicePointManager.SecurityProtocol=SecurityProtocolType.Tls12;
        ServicePointManager.Expect100Continue=false;
        var ct=CancellationToken.None;
        string dir=args[0];Profiles.Folder=Path.Combine(dir,"profiles");
        var first=Encoding.UTF8.GetString(Convert.FromBase64String(Console.ReadLine()));
        var second=Encoding.UTF8.GetString(Convert.FromBase64String(Console.ReadLine()));
        Connection wrong=DriveApi.ReadCode(first);wrong.pin=new String('0',64);
        ExpectFailure(()=>new DriveApi(wrong).Pair(ct));
        var api=new DriveApi(DriveApi.ReadCode(first));api.Pair(ct);
        Console.WriteLine("Certificate mismatch rejected, real member paired");
        var b=new DriveApi(DriveApi.ReadCode(second));b.Pair(ct);
        ExpectFailure(()=>new DriveApi(DriveApi.ReadCode(first)).Pair(ct));
        Profiles.Save(api.Account);Profiles.Save(b.Account);
        Require(Profiles.Load().Count==2,"profiles");
        api=new DriveApi(Profiles.Load().Single(x=>x.user==api.Account.user));
        Require(api.Browse(ct).Items.Length==0,"empty list");
        byte[] raw=new byte[5*1024*1024+19];new Random(9).NextBytes(raw);
        var src=Path.Combine(dir,"照片归档 · 测试 + 文件.bin");File.WriteAllBytes(src,raw);
        bool aborted=false;
        using(var stop=new CancellationTokenSource()){
            try{api.Upload(src,(s,n,total)=>{if(s=="上传"&&n<total)stop.Cancel();},stop.Token);}
            catch(OperationCanceledException){aborted=true;}
        }
        Require(aborted&&api.Browse(ct).Items.Length==0,"interruption");
        int writes=0;
        api.Upload(src,(s,n,total)=>{if(s=="上传")writes++;},ct);
        Require(writes==1,"resumed after first 4 MiB");
        api.Upload(src,Tick,ct);
        var item=api.Browse(ct).Items.Single();
        Require(item.Name==Path.GetFileName(src)&&item.Size==raw.Length&&item.Folders.Contains("电脑上传"),"unicode and dedup");
        Require(!b.Browse(ct).Items.Any(),"isolation");
        ExpectFailure(()=>b.Download(item,dir,Tick,ct));
        var dest=api.Download(item,dir,Tick,ct);
        Require(dest!=src&&File.ReadAllBytes(dest).SequenceEqual(raw),"non-overwriting download");
        var bad=new Entry{ID=item.ID,Name="broken",Size=1};
        ExpectFailure(()=>api.Download(bad,dir,Tick,ct));
        Require(!File.Exists(Path.Combine(dir,"broken"))&&!Directory.GetFiles(dir,"*.part").Any(),"download cleanup");
        Require(DriveApi.SafeName(@"..\..\CON:abc.txt").IndexOfAny(Path.GetInvalidFileNameChars())<0&&DriveApi.SafeName("con.jpg")=="_con.jpg","filenames");
        api.Rename(item,"旧照片备份.bin",ct);
        Require(api.Browse(ct).Items.Single().Name=="旧照片备份.bin","rename");
        api.Change(new[]{item},false,ct);
        var bin=api.Browse(ct);
        Require(!bin.Items.Any()&&bin.Trash.Single().DeletedAt>0,"trash");
        api.Change(bin.Trash,true,ct);
        Require(api.Browse(ct).Items.Single().ID==item.ID,"restore");
        string photo=Path.Combine(dir,"假期合影.png");
        using(var image=new Bitmap(100,80))image.Save(photo,System.Drawing.Imaging.ImageFormat.Png);
        api.Upload(photo,Tick,ct);
        var catalog=api.Browse(ct);
        var preview=api.Preview(catalog.Items.Single(x=>x.Kind=="photo"),ct);
        Require(preview.Length>1,"preview");
        Screenshot(api,catalog,Environment.GetEnvironmentVariable("TAO_CLIENT_SCREEN"));
        Profiles.Remove(b.Account);
        Require(Profiles.Load().Count==1,"forget");
        Console.WriteLine("Passed: DPAPI, upload, cancellation and resume, deduplication, cross-account denial, verified download, no overwrite, cleanup, rename, trash, restore and thumbnail");
        return 0;
    }
}

using System;
using System.IO;
using System.Linq;
using System.Collections.Generic;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace TaoClient {
    public sealed partial class ClientWindow {
        void Stage(string message,int value){
            var active=work;
            BeginInvoke((Action)delegate{
                if(active!=work||active==null)return;
                meter.Value=Math.Max(0,Math.Min(1000,value));
                Notice(message);
            });
        }
        async void PlanSelection(string[] paths){
            if(api==null||work!=null||tab==5)return;
            if((pending!=null||retryPaths!=null&&retryPaths!=paths)&&MessageBox.Show(this,
                "新传输将替换之前的重试列表，继续吗？","选择上传范围",MessageBoxButtons.YesNo,
                MessageBoxIcon.Question,MessageBoxDefaultButton.Button2)!=DialogResult.Yes)return;
            typing.Stop();
            work=new CancellationTokenSource();
            CancellationToken ct=work.Token;
            meter.Value=0;Actions();Notice("正在统计所选项目…");
            bool moved=false,confirmed=false,enteredCleanup=false;
            string result=null;
            bool warning=false;
            RecycleGuard guard=null;
            IntPtr owner=Handle;
            try{
                try{
                    var plan=await Task.Run(()=>FolderPlan.Scan(paths,ct));
                    ct.ThrowIfCancellationRequested();
                    if(!Review(plan,out moved)){Notice("已取消，本机文件保留。");return;}
                    confirmed=true;
                    pending=null;retryPaths=plan.Roots.ToArray();
                    Notice("正在核对 NAS 归档目录…");
                    var before=await Task.Run(()=>new ArchiveTree(api,api.Browse(ct),ct));
                    if(before.Unreadable>0)throw new IOException("部分目录记录无法读取，请刷新后再试。");
                    int units=Math.Max(1,plan.Files.Count)*(moved?2:1)+1;
                    var docs=await Task.Run(()=>{
                        int i=0;
                        foreach(var f in plan.Files){
                            ct.ThrowIfCancellationRequested();
                            var show=Progress(f.Name,i++,units);
                            try{
                                using(var file=FolderPlan.OpenStable(f,false)){
                                    f.ID=f.Size==0?"":api.SendContent(file,f.Name,f.Folder,
                                        (f.Stamp-621355968000000000L)/10000,show,ct);
                                }
                                show("已上传",1,1);
                            }catch(Exception ex){
                                if(ex is ApiFailure||ct.IsCancellationRequested)throw;
                                throw new IOException(f.Name+"  ·  "+ex.Message,ex);
                            }
                        }
                        Stage("正在记录目录和原始文件名…",1000*i/units);
                        var extra=plan.Supplements(before,api.Browse(ct));
                        var ids=new List<string>();
                        for(int offset=0;offset<extra.Count;offset+=64){
                            ct.ThrowIfCancellationRequested();
                            ids.Add(api.SaveTree(extra.Skip(offset).Take(64),ct));
                        }
                        return ids;
                    });
                    if(moved){
                        await Task.Run(()=>plan.ValidateLocal((f,i)=>{
                            using(var file=FolderPlan.OpenStable(f,false)){
                                var show=Progress(f.Name,plan.Files.Count+i,units);
                                if(!f.Keep)RecycleGuard.CheckStreams(f.Full);
                                if(f.Size!=0&&DriveApi.LocalHash(file,show,ct)!=f.ID)
                                    throw new IOException("内容发生变化，停止清理。"+f.Name);
                                show("本机已核对",1,1);
                            }
                        },ct));
                    }
                    Notice("确认原件和目录均在 NAS 活动归档中…");
                    var fresh=await Task.Run(()=>api.Browse(ct));
                    var tree=await Task.Run(()=>new ArchiveTree(api,fresh,ct));
                    await Task.Run(()=>{
                        plan.ConfirmRemote(fresh,tree,docs);
                        if(moved&&(plan.Files.Any(x=>x.Size==0||tree.HasAlias(x.Folder,x.ID))||plan.Directories.Any(d=>d.Empty)))
                            foreach(var id in tree.Documents)api.ConfirmDocument(id,ct);
                    });
                    ct.ThrowIfCancellationRequested();
                    snapshot=fresh;archive=tree;
                    currentPath="";tab=FoldersTab;query.Clear();Filter();RevealUpload(plan);
                    retryPaths=null;
                    string summary="已归档 "+plan.Files.Count.ToString("N0")+" 个文件、"+plan.Directories.Count.ToString("N0")+" 个文件夹";
                    if(!moved){
                        warning=plan.Skipped.Count>0;
                        result=summary+"  ·  本机文件保留"+(warning?"，跳过 "+plan.Skipped.Count+" 项":"");
                    }else{
                        enteredCleanup=true;
                        Notice("核对完成，正在移入本机回收站…");
                        var approved=plan.Files.Where(f=>!f.Keep).ToList();
                        int n=approved.Count;
                        guard=new RecycleGuard(ct,i=>{
                            if(i%16==0||i==n||i==1)Stage("移入回收站  "+i+" / "+n,1000*(units-1)/units+1000*i/Math.Max(1,n)/units);
                        });
                        await Task.Run(()=>guard.Run(approved,owner));
                        warning=guard.Failure!=null||ct.IsCancellationRequested||guard.Count!=n;
                        result=summary+"  ·  回收站已接收 "+guard.Count.ToString("N0")+" 个";
                        if(warning)result+="。清理已停止。"+guard.Failure;
                        else result+=plan.Retained.Count==0?"，本机目录保留。":"，保留 "+plan.Retained.Count+" 个文件和目录。";
                        if(plan.Skipped.Count>0)result+=" 跳过 "+plan.Skipped.Count+" 项。";
                    }
                }catch(Exception ex){
                    warning=true;
                    string msg=ct.IsCancellationRequested?"操作已停止。":ex.Message;
                    result=enteredCleanup?"NAS 已归档，请检查本机回收站。"+msg:"未清理本机。"+msg;
                    if(ex is ApiFailure&&(((ApiFailure)ex).Code==401||((ApiFailure)ex).Code==403)){
                        pending=null;retryPaths=null;snapshot=null;archive=null;Filter();
                    }else if(confirmed&&!ct.IsCancellationRequested&&!enteredCleanup){
                        result+="  请刷新查看已上传项目。";
                    }
                }
                if(warning&&confirmed&&!ct.IsCancellationRequested&&!enteredCleanup&&retryPaths!=null){
                        try{
                            var latest=await Task.Run(()=>api.Browse(ct));
                            var tree=await Task.Run(()=>new ArchiveTree(api,latest,ct));
                            snapshot=latest;archive=tree;Filter(true);
                        }catch(Exception){}
                }
            }finally{
                work.Dispose();work=null;Actions();
                if(result!=null){
                    Notice(result,warning);
                    if(warning&&!IsDisposed)MessageBox.Show(this,result,"归档提示",MessageBoxButtons.OK,MessageBoxIcon.Information);
                }
            }
        }
    }
}
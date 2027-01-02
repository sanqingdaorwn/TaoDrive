using System;
using System.IO;
using System.Linq;
using System.Text;
using System.Collections.Generic;
using System.Threading;
using System.Text.RegularExpressions;

namespace TaoClient {
    sealed class UploadSource {
        internal string Full,Folder,Name,Identity,ID;
        internal long Size,Stamp;
        internal FileAttributes Attributes;
        internal bool IsDir,Empty,Keep;
        internal TreeRecord Record(){return new TreeRecord{Folder=Folder,Name=Name,Content=ID};}
    }

    // This immutable list of paths is the only scope the user can approve.
    // Retrying goes back through the selection sheet, never straight into a move.
    sealed class FolderPlan {
        static readonly StringComparer Local=StringComparer.OrdinalIgnoreCase;
        internal readonly List<UploadSource> Files=new List<UploadSource>(),Directories=new List<UploadSource>();
        internal readonly List<string> Roots=new List<string>();
        internal readonly List<string> Skipped=new List<string>();
        internal string KeepReason;
        internal readonly List<string> Retained=new List<string>();
        internal int Hidden;
        internal bool Incomplete;
        internal long Total;
        internal bool CanMove{get{return KeepReason==null&&!Incomplete&&Directories.Count!=0&&Files.Count>Retained.Count;}}
        static bool Below(string path,string parent){
            return Local.Equals(path,parent)||path.StartsWith(parent.TrimEnd('\\')+"\\",StringComparison.OrdinalIgnoreCase);
        }
        static bool Protected(string path){
            foreach(var id in new[]{Environment.SpecialFolder.Windows,Environment.SpecialFolder.ProgramFiles,
                Environment.SpecialFolder.ProgramFilesX86,Environment.SpecialFolder.CommonApplicationData,
                Environment.SpecialFolder.ApplicationData,Environment.SpecialFolder.LocalApplicationData}){
                var dir=Environment.GetFolderPath(id);
                if(dir.Length>0&&Below(path,dir))return true;
            }
            return Below(AppDomain.CurrentDomain.BaseDirectory.TrimEnd('\\'),path)
                ||Below(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile),path)
                ||Below(Profiles.Folder,path);
        }
        static string Clean(string path){
            string p=Path.GetFullPath(path);
            if(Local.Equals(p,Path.GetPathRoot(p))||p.StartsWith(@"\\?\")||p.StartsWith(@"\\.\"))
                throw new IOException("请在磁盘内选择具体的文件夹。");
            return p.TrimEnd('\\');
        }
        static void CheckAncestors(string path){
            for(DirectoryInfo dir=Directory.GetParent(path);dir!=null;dir=dir.Parent)
                if((dir.Attributes&FileAttributes.ReparsePoint)!=0)throw new IOException("路径经过链接或目录联接。");
        }
        internal static FolderPlan Scan(string[] selection,CancellationToken ct){
            var plan=new FolderPlan();
            var names=new HashSet<string>(Local);
            foreach(string root in selection.Select(Clean).Distinct(Local).OrderBy(x=>x.Length)){
                if(plan.Roots.Any(p=>Below(root,p)))continue;
                if(!names.Add(Path.GetFileName(root)))throw new IOException("所选顶层项目有同名项。请分别上传或先改名，避免目录合并。");
                CheckAncestors(root);
                if(Protected(root))throw new IOException("请选择具体的个人资料文件夹，避开系统、用户配置及程序目录。");
                if(root.StartsWith(@"\\")||new DriveInfo(Path.GetPathRoot(root)).DriveType!=DriveType.Fixed)
                    plan.KeepReason="仅本机固定磁盘支持移入回收站。";
                plan.Roots.Add(root);
                plan.Visit(root,DriveApi.RootLabel,ct);
            }
            if(plan.Files.Count==0&&plan.Directories.Count==0)
                throw new IOException(plan.Skipped.Count==0?"没有可上传的项目。":plan.Skipped[0]);
            return plan;
        }
        void Visit(string path,string parent,CancellationToken ct){
            ct.ThrowIfCancellationRequested();
            try{
                var attrs=File.GetAttributes(path);
                string name=Path.GetFileName(path);
                if((attrs&(FileAttributes.ReparsePoint|FileAttributes.System))!=0||
                    Regex.IsMatch(name,@"(?i)^\.Tao-[0-9a-f]{32}\.part$")||
                    name.Equals("TaoVault",StringComparison.OrdinalIgnoreCase)||name.Equals("TaoUsers",StringComparison.OrdinalIgnoreCase))
                {
                    Skipped.Add(path+"  ·  链接、系统项、资料库或传输暂存项");
                    return;
                }
                if((attrs&FileAttributes.Hidden)!=0)Hidden++;
                if(Encoding.UTF8.GetByteCount(parent)>2048)throw new IOException("目录路径过长");
                var f=new UploadSource{Full=path,Folder=parent,Name=name,Attributes=attrs,
                    Stamp=File.GetLastWriteTimeUtc(path).Ticks,IsDir=(attrs&FileAttributes.Directory)!=0};
                if(f.IsDir){
                    string[] kids=Directory.GetFileSystemEntries(path);
                    f.Empty=kids.Length==0;
                    Directories.Add(f);
                    foreach(string child in kids)Visit(child,parent+"/"+name,ct);
                }else{
                    using(var file=new FileStream(path,FileMode.Open,FileAccess.Read,FileShare.Read)){
                        f.Size=file.Length;
                        if(f.Size>(1L<<40))throw new IOException("单个文件超过 1 TiB");
                        try{f.Identity=DriveApi.FileIdentity(file);}
                        catch(IOException){f.Identity=null;}
                        string reason=f.Identity==null?"多重链接或标识不明":
                            parent==DriveApi.RootLabel?"单独选择的文件":
                            (attrs&(FileAttributes.Encrypted|FileAttributes.ReadOnly))!=0?"加密或只读":"";
                        if(reason==""&&KeepReason==null){
                            try{RecycleGuard.CheckStreams(path);}
                            catch(IOException){reason="有附加数据流或磁盘不支持检查";}
                        }
                        if(reason!=""){f.Keep=true;Retained.Add(path+"  ·  "+reason);}
                    }
                    Files.Add(f);Total+=f.Size;
                }
            }catch(OperationCanceledException){throw;}
            catch(Exception e){Incomplete=true;Skipped.Add(path+"  ·  "+e.Message);}
        }
        internal static FileStream OpenStable(UploadSource f,bool deleting){
            CheckAncestors(f.Full);
            if(File.GetAttributes(f.Full)!=f.Attributes)throw new IOException("属性已改变，请重新选择。");
            var stream=new FileStream(f.Full,FileMode.Open,FileAccess.Read,
                deleting?(FileShare.Read|FileShare.Delete):FileShare.Read,262144,FileOptions.SequentialScan);
            try{
                if(stream.Length!=f.Size||File.GetLastWriteTimeUtc(f.Full).Ticks!=f.Stamp||
                    (f.Identity!=null&&DriveApi.FileIdentity(stream)!=f.Identity))
                    throw new IOException("文件已变动，请重新选择。");
                return stream;
            }catch{stream.Dispose();throw;}
        }
        // Check the original list again before allowing even the first recycle operation.
        internal void ValidateLocal(Action<UploadSource,int> check,CancellationToken ct){
            foreach(var dir in Directories){
                ct.ThrowIfCancellationRequested();
                if(File.GetAttributes(dir.Full)!=dir.Attributes||File.GetLastWriteTimeUtc(dir.Full).Ticks!=dir.Stamp)
                    throw new IOException("目录已变化，已保留本机文件。"+dir.Name);
            }
            for(int i=0;i<Files.Count;i++){
                ct.ThrowIfCancellationRequested();
                check(Files[i],i);
            }
        }

        internal List<TreeRecord> Supplements(ArchiveTree before,Snapshot live){
            var rows=live.Items.ToDictionary(e=>e.ID);
            var extra=new List<TreeRecord>();
            foreach(var dir in Directories.Where(f=>f.Empty)){
                extra.Add(dir.Record());
            }
            foreach(var f in Files.Where(f=>f.Size==0)){
                extra.Add(f.Record());
            }
            foreach(var group in Files.Where(f=>f.Size>0).GroupBy(f=>new {f.ID,f.Folder})){
                Entry item;
                if(!rows.TryGetValue(group.Key.ID,out item)||item.DeletedAt!=0||item.Size!=group.First().Size||DriveApi.IndexItem(item))
                    throw new IOException("NAS 活动归档未确认原件，已保留本机文件。"+group.First().Name);
                string folder=group.Key.Folder;
                if(item.Folders==null||!item.Folders.Contains(folder))
                    throw new IOException("NAS 未记录来源目录，可能已手动整理。保留本机文件。"+group.First().Name);
                // Where the NAS already had a name in this same folder, keep it
                // alongside new aliases, but don't invent a name from another folder.
                if(group.All(f=>f.Name==item.Name)&&!before.HasRecord(group.First().Record())
                    &&!before.HasAlias(folder,item.ID))continue;
                if(before.HasFile(folder,item.Name,item.ID))
                    extra.Add(new TreeRecord{Folder=folder,Name=item.Name,Content=item.ID});
                foreach(var f in group)extra.Add(f.Record());
            }
            return extra.Where(q=>!before.HasRecord(q))
                .GroupBy(r=>new{r.Folder,r.Name,r.Content}).Select(x=>x.First())
                .OrderBy(x=>x.Folder,StringComparer.Ordinal).ThenBy(x=>x.Name,StringComparer.Ordinal).ToList();
        }
        internal void ConfirmRemote(Snapshot snap,ArchiveTree tree,IEnumerable<string> docs){
            if(tree.Unreadable>0||!docs.All(id=>tree.Documents.Contains(id)))
                throw new IOException("目录记录不完整，已保留本机文件。");
            var active=snap.Items.ToDictionary(e=>e.ID);
            foreach(var f in Files){
                Entry e;
                if(!tree.HasFile(f.Folder,f.Name,f.ID)||(f.Size>0&&
                    (!active.TryGetValue(f.ID,out e)||e.Size!=f.Size||e.DeletedAt!=0||e.Folders==null||!e.Folders.Contains(f.Folder))))
                    throw new IOException("未能在 NAS 归档确认原路径，已保留本机文件。"+f.Name);
            }
            foreach(var dir in Directories.Where(d=>d.Empty))
                if(!tree.HasDirectory(ArchiveTree.Place(dir.Folder+"/"+dir.Name)))
                    throw new IOException("空目录未确认，已保留本机文件。"+dir.Name);
        }
    }
}
using System;
using System.IO;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Threading;

namespace TaoClient {
    // Only individual files from an approved, verified plan are submitted to Shell.
    // No DeleteFile, recursive directory deletion or erase fallback.
    [ComImport, Guid("43826D1E-E718-42EE-BC55-A1E261C37BFE"),InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    public interface IShellItem {
        void BindToHandler(IntPtr ctx,ref Guid handler,ref Guid iid,out IntPtr result);
        void GetParent(out IShellItem parent);
        void GetDisplayName(uint type,[MarshalAs(UnmanagedType.LPWStr)]out string name);
        void GetAttributes(uint mask,out uint attributes);
        void Compare(IShellItem other,uint hint,out int order);
    }
    [ComImport,Guid("947AAB5F-0A5C-4C13-B4D6-4BF7836FC9F8"),InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IFileOperation {
        void Advise(IRecycleEvents events,out uint cookie);
        void Unadvise(uint cookie);
        void SetOperationFlags(uint flags);
        void SetProgressMessage([MarshalAs(UnmanagedType.LPWStr)]string msg);
        void SetProgressDialog(IntPtr dialog);
        void SetProperties(IntPtr properties);
        void SetOwnerWindow(IntPtr window);
        void ApplyPropertiesToItem(IntPtr item);
        void ApplyPropertiesToItems(IntPtr items);
        void RenameItem(IntPtr a,IntPtr b,IntPtr c);
        void RenameItems(IntPtr a,IntPtr b);
        void MoveItem(IntPtr a,IntPtr b,IntPtr c,IntPtr d);
        void MoveItems(IntPtr a,IntPtr b);
        void CopyItem(IntPtr a,IntPtr b,IntPtr c,IntPtr d);
        void CopyItems(IntPtr a,IntPtr b);
        void DeleteItem(IShellItem item,IRecycleEvents events);
        void DeleteItems(IntPtr items);
        void NewItem(IntPtr a,uint b,IntPtr c,IntPtr d,IntPtr e);
        void PerformOperations();
        void GetAnyOperationsAborted([MarshalAs(UnmanagedType.Bool)]out bool aborted);
    }
    [ComVisible(true),Guid("04B0F1A7-9490-44BC-96E1-4296A31252E2"),InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    public interface IRecycleEvents {
        void StartOperations();
        void FinishOperations(int result);
        void PreRenameItem(uint f,IntPtr a,IntPtr b);
        void PostRenameItem(uint f,IntPtr a,IntPtr b,int hr,IntPtr c);
        void PreMoveItem(uint f,IntPtr a,IntPtr b,IntPtr c);
        void PostMoveItem(uint f,IntPtr a,IntPtr b,IntPtr c,int hr,IntPtr d);
        void PreCopyItem(uint f,IntPtr a,IntPtr b,IntPtr c);
        void PostCopyItem(uint f,IntPtr a,IntPtr b,IntPtr c,int hr,IntPtr d);
        [PreserveSig] int PreDeleteItem(uint flags,IShellItem item);
        [PreserveSig] int PostDeleteItem(uint flags,IShellItem item,int result,IntPtr recycled);
        void PreNewItem(uint f,IntPtr a,IntPtr b);
        void PostNewItem(uint f,IntPtr a,IntPtr b,IntPtr c,uint attr,int hr,IntPtr d);
        void UpdateProgress(uint total,uint done);
        void ResetTimer();
        void PauseTimer();
        void ResumeTimer();
    }

    [ComVisible(true),ClassInterface(ClassInterfaceType.None)]
    public sealed class RecycleGuard:IRecycleEvents {
        const int Cancel=unchecked((int)0x800704C7);
        const uint Recycle=0x80,FileSystemPath=0x80058000;
        const uint Silent=4,AllowUndo=0x40,NoErrorUI=0x400,WarnOnErase=0x4000,
            RecycleOnDelete=0x80000,EarlyFailure=0x100000;
        [DllImport("shell32.dll",CharSet=CharSet.Unicode,ExactSpelling=true,PreserveSig=false)]
        static extern void SHCreateItemFromParsingName(string path,IntPtr binding,ref Guid iid,[MarshalAs(UnmanagedType.Interface)]out IShellItem item);
        [StructLayout(LayoutKind.Sequential,CharSet=CharSet.Unicode)]
        struct StreamInfo {
            public long Size;
            [MarshalAs(UnmanagedType.ByValTStr,SizeConst=296)]public string Name;
        }
        [DllImport("kernel32.dll",SetLastError=true,CharSet=CharSet.Unicode,ExactSpelling=true)]
        static extern IntPtr FindFirstStreamW(string name,int level,out StreamInfo stream,uint flags);
        [DllImport("kernel32.dll",SetLastError=true,CharSet=CharSet.Unicode,ExactSpelling=true)]
        static extern bool FindNextStreamW(IntPtr find,out StreamInfo stream);
        [DllImport("kernel32.dll")]
        static extern bool FindClose(IntPtr find);
        internal static void CheckStreams(string path){
            StreamInfo s;
            IntPtr search=FindFirstStreamW(path,0,out s,0);
            if(search==new IntPtr(-1))throw new IOException("无法核对附加数据流，已保留本机文件。");
            try{
                do{
                    if(!String.Equals(s.Name,"::$DATA",StringComparison.OrdinalIgnoreCase))
                        throw new IOException("含有额外数据流，已保留本机文件。"+Path.GetFileName(path));
                }while(FindNextStreamW(search,out s));
                if(Marshal.GetLastWin32Error()!=38)throw new IOException("无法完整检查数据流。");
            }finally{FindClose(search);}
        }
        readonly Dictionary<string,UploadSource> allowed=new Dictionary<string,UploadSource>(StringComparer.OrdinalIgnoreCase);
        readonly CancellationToken token;
        readonly Action<int> progress;
        FileStream locked;
        internal string Failure;
        internal int Count;
        internal RecycleGuard(CancellationToken ct,Action<int> update){token=ct;progress=update;}
        public int PreDeleteItem(uint flags,IShellItem item){
            try{
                token.ThrowIfCancellationRequested();
                if((flags&Recycle)==0||locked!=null||Failure!=null)
                    throw new IOException("Windows 未确认使用回收站，已停止。");
                string name;
                item.GetDisplayName(FileSystemPath,out name);
                UploadSource source;
                if(!allowed.TryGetValue(name,out source)||source.IsDir||source.Identity==null)
                    throw new IOException("回收范围不符，已停止。");
                allowed.Remove(name);
                locked=FolderPlan.OpenStable(source,true);
                CheckStreams(name);
                return 0;
            }catch(Exception e){Failure=e.Message;ReleaseFile();return Cancel;}
        }
        void ReleaseFile(){if(locked!=null){locked.Dispose();locked=null;}}
        public int PostDeleteItem(uint flags,IShellItem item,int result,IntPtr recycled){
            ReleaseFile();
            if(result!=0||(flags&Recycle)==0){
                Failure="回收站未确认接收，已停止后续清理。";return Cancel;
            }
            Count++;progress(Count);
            return token.IsCancellationRequested?Cancel:0;
        }
        void Perform(List<UploadSource> files,IntPtr owner){
            var op=(IFileOperation)Activator.CreateInstance(Type.GetTypeFromCLSID(new Guid("3AD05575-8857-4850-9277-11B85BDB8E09"),true));
            try{
                op.SetOwnerWindow(owner);
                op.SetOperationFlags(RecycleOnDelete|AllowUndo|WarnOnErase|EarlyFailure|NoErrorUI|Silent);
                Guid iid=typeof(IShellItem).GUID;
                foreach(var f in files){
                    token.ThrowIfCancellationRequested();
                    allowed.Add(f.Full,f);
                    IShellItem item;
                    SHCreateItemFromParsingName(f.Full,IntPtr.Zero,ref iid,out item);
                    try{op.DeleteItem(item,this);}
                    finally{Marshal.ReleaseComObject(item);}
                }
                token.ThrowIfCancellationRequested();
                op.PerformOperations();
                bool aborted;
                op.GetAnyOperationsAborted(out aborted);
                if(aborted||Count!=files.Count)Failure=Failure??"Windows 未完成回收。";
            }finally{ReleaseFile();Marshal.ReleaseComObject(op);}
        }
        internal void Run(List<UploadSource> files,IntPtr owner){
            if(files.Count==0)return;
            var worker=new Thread(new ThreadStart(delegate {
                try{Perform(files,owner);}
                catch(Exception ex){Failure=Failure??(token.IsCancellationRequested?"已停止。":ex.Message);}
            }));
            worker.SetApartmentState(ApartmentState.STA);
            worker.Start();worker.Join();
        }
        public void StartOperations(){}
        public void FinishOperations(int result){}
        public void PreRenameItem(uint f,IntPtr a,IntPtr b){}
        public void PostRenameItem(uint f,IntPtr a,IntPtr b,int hr,IntPtr c){}
        public void PreMoveItem(uint f,IntPtr a,IntPtr b,IntPtr c){}
        public void PostMoveItem(uint f,IntPtr a,IntPtr b,IntPtr c,int hr,IntPtr d){}
        public void PreCopyItem(uint f,IntPtr a,IntPtr b,IntPtr c){}
        public void PostCopyItem(uint f,IntPtr a,IntPtr b,IntPtr c,int hr,IntPtr d){}
        public void PreNewItem(uint f,IntPtr a,IntPtr b){}
        public void PostNewItem(uint f,IntPtr a,IntPtr b,IntPtr c,uint attr,int hr,IntPtr d){}
        public void UpdateProgress(uint total,uint done){}
        public void ResetTimer(){}
        public void PauseTimer(){}
        public void ResumeTimer(){}
    }
}
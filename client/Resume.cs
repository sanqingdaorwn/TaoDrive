using System;
using System.IO;
using System.Net;
using System.Text;
using System.Threading;
using System.Security.Cryptography;
using System.Runtime.InteropServices;
using Microsoft.Win32.SafeHandles;

namespace TaoClient {
    sealed partial class DriveApi {
        // A resume ticket is local to this Windows profile, paired account, destination and content ID.
        // The file name alone never grants permission to append to an existing file.
        [StructLayout(LayoutKind.Sequential)]
        struct FileInfoNative {
            public uint Attributes,CreatedLow,CreatedHigh,AccessLow,AccessHigh,WriteLow,WriteHigh;
            public uint Volume,SizeHigh,SizeLow,Links,IndexHigh,IndexLow;
        }
        [DllImport("kernel32.dll",SetLastError=true)]
        static extern bool GetFileInformationByHandle(SafeFileHandle file,out FileInfoNative value);
        internal static string FileIdentity(FileStream file){
            FileInfoNative data;
            if(!GetFileInformationByHandle(file.SafeFileHandle,out data)||data.Links!=1||
                ((FileAttributes)data.Attributes&(FileAttributes.ReparsePoint|FileAttributes.Directory))!=0)
                throw new IOException("暂存文件无法安全续传。请换一个本地保存目录。");
            return data.Volume.ToString("x8")+data.IndexHigh.ToString("x8")+data.IndexLow.ToString("x8")
                    +data.CreatedHigh.ToString("x8")+data.CreatedLow.ToString("x8");
        }
        static string ReadTicket(FileStream file,byte[] scope){
            if(file.Length==0||file.Length>4096)return null;
            try{
                byte[] data=new byte[(int)file.Length];
                if(file.Read(data,0,data.Length)!=data.Length)return null;
                return Encoding.ASCII.GetString(ProtectedData.Unprotect(data,scope,DataProtectionScope.CurrentUser));
            }catch(CryptographicException){return null;}
        }
        static void SaveTicket(FileStream file,string ticket,byte[] scope){
            var data=ProtectedData.Protect(Encoding.ASCII.GetBytes(ticket),scope,DataProtectionScope.CurrentUser);
            file.Position=0;file.Write(data,0,data.Length);file.SetLength(data.Length);file.Flush(true);
        }
        static FileStream OpenPart(string root,FileStream record,byte[] scope,long size,out string path){
            var fields=(ReadTicket(record,scope)??"").Split('.');
            Guid id;
            if(fields.Length==2&&Guid.TryParseExact(fields[0],"N",out id)){
                path=Path.Combine(root,".Tao-"+id.ToString("N")+".part");
                if(File.Exists(path)&&(File.GetAttributes(path)&FileAttributes.ReparsePoint)==0){
                    var prior=new FileStream(path,FileMode.Open,FileAccess.ReadWrite,FileShare.None,262144);
                    try{
                        if(FileIdentity(prior)==fields[1]&&prior.Length<=size)return prior;
                    }catch{prior.Dispose();throw;}
                    prior.Dispose();
                }
            }
            id=Guid.NewGuid();
            path=Path.Combine(root,".Tao-"+id.ToString("N")+".part");
            var fresh=new FileStream(path,FileMode.CreateNew,FileAccess.ReadWrite,FileShare.None,262144);
            try{
                SaveTicket(record,id.ToString("N")+"."+FileIdentity(fresh),scope);
                return fresh;
            }catch{fresh.Dispose();throw;}
        }
        void Receive(Entry item,FileStream output,byte[] buffer,Action<string,long,long> progress,CancellationToken token){
            // A complete partial file still requires an authorized GET before it can be published.
            long start=Math.Min(output.Length,item.Size-1);
            using(var response=Open("GET","/file?id="+item.ID,null,token,start))
            using(token.Register(response.Close))
            using(var input=response.GetResponseStream()){
                if(response.ContentLength!=item.Size-start||!String.IsNullOrEmpty(response.ContentEncoding)||
                        (start>0&&response.Headers["Content-Range"]!="bytes "+start+"-"+(item.Size-1)+"/"+item.Size))
                    throw new InvalidDataException("下载区间与原件不一致，已停止续传。");
                output.Position=start;
                while(output.Position<item.Size){
                    token.ThrowIfCancellationRequested();
                    int n=input.Read(buffer,0,(int)Math.Min(buffer.Length,item.Size-output.Position));
                    if(n==0)throw new EndOfStreamException("连接中断，已保留下载进度。");
                    output.Write(buffer,0,n);progress("下载",output.Position,item.Size);
                }
            }
        }
        internal string Download(Entry item,string directory,Action<string,long,long> progress,CancellationToken token){
            string root=Path.GetFullPath(directory);
            if(item.Virtual&&item.Size==0&&item.ID==""){
                token.ThrowIfCancellationRequested();
                string file=SafeName(item.Name);
                for(int i=0;i<10000;i++){
                    string target=Path.Combine(root,i==0?file:Path.GetFileNameWithoutExtension(file)+" ("+i+")"+Path.GetExtension(file));
                    if(File.Exists(target)||Directory.Exists(target))continue;
                    try{using(File.Open(target,FileMode.CreateNew,FileAccess.Write,FileShare.None)){}return target;}
                    catch(IOException){if(!File.Exists(target))throw;}
                }
                throw new IOException("同名文件过多。");
            }
            string key=Digest(Encoding.UTF8.GetBytes(Account.Identity+"|"+item.ID+"|"+root));
            string folder=Path.Combine(Profiles.Folder,"Resume");
            Directory.CreateDirectory(folder);
            string ticket=Path.Combine(folder,key+".resume");
            byte[] scope=Encoding.ASCII.GetBytes(key);
            if(File.Exists(ticket)&&(File.GetAttributes(ticket)&FileAttributes.ReparsePoint)!=0)
                throw new IOException("续传记录是链接，请换一个保存目录。");
            string dest=null;
            using(var record=new FileStream(ticket,FileMode.OpenOrCreate,FileAccess.ReadWrite,FileShare.Delete)){
                FileIdentity(record);
                string tmp;
                using(var output=OpenPart(root,record,scope,item.Size,out tmp)){
                    var buffer=new byte[512*1024];
                    for(int attempt=0;;attempt++){
                        try{Receive(item,output,buffer,progress,token);break;}
                        catch(IOException ex){
                            token.ThrowIfCancellationRequested();
                            if(ex is ApiFailure||attempt>=2)throw;
                            progress("重新连接",output.Position,item.Size);
                            if(token.WaitHandle.WaitOne(900*(attempt+1)))token.ThrowIfCancellationRequested();
                        }
                    }
                    output.Flush(true);
                    output.Position=0;
                    using(var sha=SHA256.Create()){
                        int n;
                        while((n=output.Read(buffer,0,buffer.Length))!=0){
                            token.ThrowIfCancellationRequested();
                            sha.TransformBlock(buffer,0,n,null,0);progress("核对下载",output.Position,item.Size);
                        }
                        sha.TransformFinalBlock(new byte[0],0,0);
                        if(output.Length!=item.Size||Hex(sha.Hash)!=item.ID){
                            record.SetLength(0);record.Flush(true);
                            throw new IOException("下载校验失败，已隔离为 .part 文件，重试会重新下载。");
                        }
                    }
                    FileIdentity(output);
                }
                token.ThrowIfCancellationRequested();
                string name=SafeName(item.Name);
                for(int i=0;i<10000;i++){
                    string target=Path.Combine(root,i==0?name:Path.GetFileNameWithoutExtension(name)+" ("+i+")"+Path.GetExtension(name));
                    if(File.Exists(target)||Directory.Exists(target))continue;
                    try{File.Move(tmp,target);dest=target;break;}
                    catch(IOException){if(!File.Exists(target)&&!Directory.Exists(target))throw;}
                }
                if(dest==null)throw new IOException("同名文件过多。");
                // Remove this ticket while we still own it, before the next download can acquire it.
                try{File.Delete(ticket);}catch(IOException){}catch(UnauthorizedAccessException){}
            }
            return dest;
        }
    }
}

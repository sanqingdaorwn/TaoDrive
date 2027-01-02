using System;
using System.IO;
using System.Net;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Threading;
using System.Threading.Tasks;

namespace TaoClient {
    public sealed class StreamInfo {
        public long Size {get;set;}
        public long Through {get;set;}
        public long Duration {get;set;}
        public bool Queued {get;set;}
    }
    sealed partial class DriveApi {
        internal long VideoVariant(Entry file,int height,Action<string> update,CancellationToken token) {
            if(file==null||file.Directory||file.DeletedAt!=0||file.Size<=0||!HashID.IsMatch(file.ID??""))
                throw new IOException("请先将视频还原到 NAS 归档。");
            if(height==0)return file.Size;
            if(height!=480&&height!=720&&height!=1080)throw new ArgumentException("未知清晰度。");
            string path="/stream?id="+file.ID+"&h="+height+"&prepare=1";
            while(true){
                token.ThrowIfCancellationRequested();
                StreamInfo job;
                try{job=Decode<StreamInfo>(Send("GET",path,null,token));}
                catch(ApiFailure e){if(e.Code==404)throw new IOException("NAS 未提供此转码，请检查服务端的 FFmpeg，或改用原画。");throw;}
                if(job==null||job.Size<0)throw new IOException("NAS 转码未完成，请选择原画或其他清晰度。");
                if(job.Size>0&&job.Size<=(1L<<40))return job.Size;
                if(job.Size>0)throw new InvalidDataException("转码文件大小异常。");
                string progress=job.Duration>0?"  "+Math.Min(99,100*job.Through/job.Duration)+"%":"…";
                update(job.Queued?"正在等待 NAS 转码…":"NAS 正在准备 "+height+"p"+progress);
                if(token.WaitHandle.WaitOne(1250))token.ThrowIfCancellationRequested();
            }
        }
        // Keep the paired credentials and certificate check in this client. The decoder
        // receives bytes only. It never opens a network address or a local proxy port.
        internal byte[] VideoPart(string path,long offset,int count,long total,CancellationToken token) {
            long last=offset+count-1;
            if(count<=0||count>1024*1024||offset<0||last>=total)throw new InvalidDataException("视频读取范围无效。");
            bool range=offset!=0||count!=total;
            for(int attempt=0;;attempt++){
                token.ThrowIfCancellationRequested();
                try{
                    using(var response=Open("GET",path,null,token,start:offset,end:range?last:-1))
                    using(token.Register(response.Close))
                    using(var stream=response.GetResponseStream()){
                        if(response.ContentLength!=count||!String.IsNullOrEmpty(response.ContentEncoding)||
                            (range&&response.Headers["Content-Range"]!="bytes "+offset+"-"+last+"/"+total))
                            throw new InvalidDataException("视频分段与当前文件不一致，请刷新归档。");
                        byte[] bytes=new byte[count];int at=0;
                        while(at<count){
                            token.ThrowIfCancellationRequested();
                            int n=stream.Read(bytes,at,count-at);
                            if(n==0)throw new EndOfStreamException("视频传输中断。");
                            at+=n;
                        }
                        return bytes;
                    }
                }catch(IOException e){
                    token.ThrowIfCancellationRequested();
                    if(e is ApiFailure||attempt>0)throw;
                    if(token.WaitHandle.WaitOne(450))token.ThrowIfCancellationRequested();
                }
            }
        }
    }

    sealed class VideoSource {
        const int BlockSize=512*1024;
        readonly DriveApi api;
        readonly string path;
        readonly long length;
        readonly CancellationToken token;
        readonly Dictionary<long,byte[]> cache=new Dictionary<long,byte[]>();
        readonly Queue<long> order=new Queue<long>();
        readonly object gate=new object();
        sealed class Pending {
            internal long Start;
            internal Task<byte[]> Data;
            internal CancellationTokenSource Stop;
        }
        Pending pending;
        internal volatile string Failure;
        internal VideoSource(DriveApi api,string id,int variant,long size,CancellationToken token){
            this.api=api;this.token=token;length=size;
            path=variant==0?"/file?id="+id:"/stream?id="+id+"&h="+variant;
        }
        void Retire(Pending p){
            if(p==null)return;
            if(!p.Data.IsCompleted)p.Stop.Cancel();
            p.Data.ContinueWith(t=>{if(t.IsFaulted)GC.KeepAlive(t.Exception);p.Stop.Dispose();},TaskScheduler.Default);
        }
        byte[] Block(long start){
            byte[] data;
            if(cache.TryGetValue(start,out data))return data;
            var p=pending;pending=null;
            if(p!=null&&p.Start==start){
                try{data=p.Data.GetAwaiter().GetResult();}
                finally{Retire(p);}
            }else{
                Retire(p);
                data=api.VideoPart(path,start,(int)Math.Min(BlockSize,length-start),length,token);
            }
            token.ThrowIfCancellationRequested();
            if(order.Count>=4)cache.Remove(order.Dequeue());
            cache[start]=data;order.Enqueue(start);
            long next=start+data.Length;
            if(next<length&&!cache.ContainsKey(next)){
                var c=CancellationTokenSource.CreateLinkedTokenSource(token);
                pending=new Pending{Start=next,Stop=c,
                    Data=Task.Run(()=>api.VideoPart(path,next,(int)Math.Min(BlockSize,length-next),length,c.Token))};
            }
            return data;
        }
        sealed class Cursor {internal long Position;}
        internal int Open(IntPtr ignored,out IntPtr cookie,out ulong size){
            cookie=IntPtr.Zero;size=0;
            try{
                if(token.IsCancellationRequested)return -1;
                size=(ulong)length;
                cookie=GCHandle.ToIntPtr(GCHandle.Alloc(new Cursor()));
                return 0;
            }catch(Exception){return -1;}
        }
        internal IntPtr Read(IntPtr cookie,IntPtr buffer,UIntPtr requested){
            try{
                token.ThrowIfCancellationRequested();
                var cursor=(Cursor)GCHandle.FromIntPtr(cookie).Target;
                lock(gate){
                    long pos=cursor.Position;
                    if(pos==length)return IntPtr.Zero;
                    long start=pos-pos%BlockSize;
                    byte[] block=Block(start);
                    int skip=(int)(pos-start);
                    int n=(int)Math.Min((ulong)(block.Length-skip),requested.ToUInt64());
                    Marshal.Copy(block,skip,buffer,n);
                    cursor.Position=pos+n;
                    return new IntPtr(n);
                }
            }catch(Exception ex){
                if(!token.IsCancellationRequested)Failure=ex.Message;
                return new IntPtr(-1);
            }
        }
        internal int Seek(IntPtr cookie,ulong offset){
            try{
                if(offset>(ulong)length||token.IsCancellationRequested)return -1;
                var cursor=(Cursor)GCHandle.FromIntPtr(cookie).Target;
                lock(gate)cursor.Position=(long)offset;
                return 0;
            }catch(Exception){return -1;}
        }
        internal void Close(IntPtr cookie){
            try{if(cookie!=IntPtr.Zero)GCHandle.FromIntPtr(cookie).Free();}catch(Exception){}
        }
        internal void Finish(){
            lock(gate){Retire(pending);pending=null;cache.Clear();order.Clear();}
        }
    }
}
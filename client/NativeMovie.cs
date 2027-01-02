using System;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Threading;
using System.Threading.Tasks;

namespace TaoClient {
    // LibVLC 3.x C API, x64. No URLs or authorization headers cross this boundary.
    static class Decoder {
        const string Library="libvlc.dll";
        const CallingConvention C=CallingConvention.Cdecl;
        [UnmanagedFunctionPointer(C)] internal delegate int OpenFn(IntPtr data,out IntPtr cookie,out ulong size);
        [UnmanagedFunctionPointer(C)] internal delegate IntPtr ReadFn(IntPtr cookie,IntPtr buffer,UIntPtr length);
        [UnmanagedFunctionPointer(C)] internal delegate int SeekFn(IntPtr cookie,ulong offset);
        [UnmanagedFunctionPointer(C)] internal delegate void CloseFn(IntPtr cookie);
        [DllImport("kernel32.dll",CharSet=CharSet.Unicode,ExactSpelling=true,SetLastError=true)]
        static extern IntPtr LoadLibraryExW(string path,IntPtr reserved,uint flags);
        [DllImport(Library,CallingConvention=C)] static extern IntPtr libvlc_new(int count,[MarshalAs(UnmanagedType.LPArray,ArraySubType=UnmanagedType.LPStr)]string[] args);
        [DllImport(Library,CallingConvention=C)] static extern void libvlc_release(IntPtr engine);
        [DllImport(Library,CallingConvention=C)] internal static extern IntPtr libvlc_media_new_callbacks(IntPtr engine,OpenFn open,ReadFn read,SeekFn seek,CloseFn close,IntPtr data);
        [DllImport(Library,CallingConvention=C)] internal static extern void libvlc_media_release(IntPtr media);
        [DllImport(Library,CallingConvention=C)] internal static extern IntPtr libvlc_media_player_new_from_media(IntPtr media);
        [DllImport(Library,CallingConvention=C)] internal static extern void libvlc_media_player_release(IntPtr player);
        [DllImport(Library,CallingConvention=C)] internal static extern void libvlc_media_player_set_hwnd(IntPtr player,IntPtr hwnd);
        [DllImport(Library,CallingConvention=C)] internal static extern void libvlc_video_set_key_input(IntPtr player,uint on);
        [DllImport(Library,CallingConvention=C)] internal static extern void libvlc_video_set_mouse_input(IntPtr player,uint on);
        [DllImport(Library,CallingConvention=C)] internal static extern int libvlc_media_player_play(IntPtr player);
        [DllImport(Library,CallingConvention=C)] internal static extern void libvlc_media_player_stop(IntPtr player);
        [DllImport(Library,CallingConvention=C)] internal static extern void libvlc_media_player_set_pause(IntPtr player,int pause);
        [DllImport(Library,CallingConvention=C)] internal static extern int libvlc_media_player_get_state(IntPtr player);
        [DllImport(Library,CallingConvention=C)] internal static extern long libvlc_media_player_get_time(IntPtr player);
        [DllImport(Library,CallingConvention=C)] internal static extern long libvlc_media_player_get_length(IntPtr player);
        [DllImport(Library,CallingConvention=C)] internal static extern void libvlc_media_player_set_time(IntPtr player,long ms);
        [DllImport(Library,CallingConvention=C)] internal static extern uint libvlc_media_player_has_vout(IntPtr player);
        [DllImport(Library,CallingConvention=C)] internal static extern int libvlc_audio_set_volume(IntPtr player,int value);
        static IntPtr engine;
        internal static IntPtr Engine(){
            if(engine!=IntPtr.Zero)return engine;
            string dir=Path.Combine(AppDomain.CurrentDomain.BaseDirectory,"video");
            foreach(string leaf in new[]{"libvlccore.dll",Library}){
                string path=Path.Combine(dir,leaf);
                if(!File.Exists(path)||LoadLibraryExW(path,IntPtr.Zero,0x100|0x800)==IntPtr.Zero)
                    throw new IOException("缺少电脑播放组件。请使用完整版安装向导，或将便携包中的 video 目录放在客户端旁。");
            }
            Environment.SetEnvironmentVariable("VLC_PLUGIN_PATH",Path.Combine(dir,"plugins"),EnvironmentVariableTarget.Process);
            string[] args={"--ignore-config","--quiet","--no-video-title-show","--no-sub-autodetect-file"};
            engine=libvlc_new(args.Length,args);
            if(engine==IntPtr.Zero)throw new IOException("播放组件未能启动，请用安装包修复。");
            return engine;
        }
        internal static void Shutdown(){
            if(engine!=IntPtr.Zero){libvlc_release(engine);engine=IntPtr.Zero;}
        }
    }

    // All calls touching this player run on one worker, including stop/release.
    // A viewer awaits worker exit before destroying or reusing its video window.
    sealed class Movie {
        readonly DriveApi api;
        readonly Entry row;
        readonly int height;
        readonly IntPtr hwnd;
        readonly CancellationTokenSource cancel=new CancellationTokenSource();
        readonly Task finished;
        Decoder.OpenFn open;
        Decoder.ReadFn read;
        Decoder.SeekFn seek;
        Decoder.CloseFn close;
        long requested=-1,elapsed,duration;
        volatile int targetVolume;
        volatile bool paused;
        internal volatile string Message="正在连接 NAS…";
        internal volatile bool Ended,Error;
        internal bool Paused{get{return paused;}}
        internal long Time{get{return Interlocked.Read(ref elapsed);}}
        internal long Length{get{return Interlocked.Read(ref duration);}}
        internal void Toggle(){paused=!paused;}
        internal void Volume(int value){targetVolume=value;}
        internal void Seek(long ms){
            if(Length>0)Interlocked.Exchange(ref requested,Math.Max(0,Math.Min(ms,Length-1)));
        }
        internal Movie(DriveApi service,Entry file,int quality,IntPtr target,int volume,long start){
            api=service;row=file;height=quality;hwnd=target;targetVolume=volume;
            if(start>0)requested=start;
            finished=Task.Factory.StartNew(Play,CancellationToken.None,TaskCreationOptions.LongRunning,TaskScheduler.Default);
        }
        internal async Task Stop(){
            await Task.Run(()=>cancel.Cancel());
            await finished;
            cancel.Dispose();
        }
        void Play(){
            var token=cancel.Token;
            VideoSource source=null;
            IntPtr media=IntPtr.Zero,player=IntPtr.Zero;
            try{
                var engine=Decoder.Engine();
                token.ThrowIfCancellationRequested();
                var size=api.VideoVariant(row,height,s=>Message=s,token);
                token.ThrowIfCancellationRequested();
                source=new VideoSource(api,row.ID,height,size,token);
                open=source.Open;read=source.Read;seek=source.Seek;close=source.Close;
                media=Decoder.libvlc_media_new_callbacks(engine,open,read,seek,close,IntPtr.Zero);
                if(media==IntPtr.Zero)throw new IOException("无法打开视频数据流。");
                player=Decoder.libvlc_media_player_new_from_media(media);
                if(player==IntPtr.Zero)throw new IOException("无法初始化播放器。");
                Decoder.libvlc_media_player_set_hwnd(player,hwnd);
                Decoder.libvlc_video_set_key_input(player,0);
                Decoder.libvlc_video_set_mouse_input(player,0);
                Message="正在缓冲…";
                if(Decoder.libvlc_media_player_play(player)!=0)throw new IOException("无法开始播放。");
                int volume=-1;
                bool held=false;
                var clock=Stopwatch.StartNew();
                long lastProgress=0,prior=-1;
                while(!token.WaitHandle.WaitOne(85)){
                    if(source.Failure!=null)throw new IOException(source.Failure);
                    int state=Decoder.libvlc_media_player_get_state(player);
                    if(state==6){
                        Ended=true;Message="播放结束";Interlocked.Exchange(ref elapsed,Length);break;
                    }
                    if(state==7||state==5)throw new IOException("无法解码这个视频。");
                    if(state==3||state==4){
                        if(volume!=targetVolume){
                            int desired=targetVolume;
                            if(Decoder.libvlc_audio_set_volume(player,desired)==0)volume=desired;
                        }
                        long length=Decoder.libvlc_media_player_get_length(player);
                        if(length>0){
                            Interlocked.Exchange(ref duration,length);
                            long jump=Interlocked.Exchange(ref requested,-1);
                            if(jump>=0){
                                Decoder.libvlc_media_player_set_time(player,Math.Min(jump,length-1));
                                lastProgress=clock.ElapsedMilliseconds;
                            }
                        }
                        long pos=Math.Max(0,Decoder.libvlc_media_player_get_time(player));
                        Interlocked.Exchange(ref elapsed,pos);
                        if(pos!=prior||paused){lastProgress=clock.ElapsedMilliseconds;prior=pos;}
                        if(held!=paused){held=paused;Decoder.libvlc_media_player_set_pause(player,held?1:0);}
                        if(pos>6000&&Decoder.libvlc_media_player_has_vout(player)==0)
                            throw new IOException("没有可显示的视频轨道。");
                        Message=clock.ElapsedMilliseconds-lastProgress>1800?"正在缓冲…":"";
                    }else Message="正在缓冲…";
                    if(!paused&&clock.ElapsedMilliseconds-lastProgress>42000)
                        throw new IOException("读取视频超时，请检查 NAS 连接。");
                }
            }catch(Exception e){
                if(!token.IsCancellationRequested){Message=e.Message;Error=true;}
            }finally{
                try{
                    cancel.Cancel();
                    if(player!=IntPtr.Zero){
                        Decoder.libvlc_media_player_stop(player);
                        Decoder.libvlc_media_player_release(player);
                    }
                    if(media!=IntPtr.Zero)Decoder.libvlc_media_release(media);
                    if(source!=null)source.Finish();
                }catch(Exception e){Message=e.Message;Error=true;}
                GC.KeepAlive(this);
            }
        }
    }
}
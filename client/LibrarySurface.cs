using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Linq;
using System.IO;
using System.Net;
using System.Collections.Generic;
using System.Threading;
using System.Threading.Tasks;
using System.Runtime.InteropServices;
using System.Windows.Forms;

namespace TaoClient {
    sealed partial class DriveApi {
        internal Image SmallPreview(Entry f,CancellationToken ct){
            if(!HashID.IsMatch(f.ID??""))return null;
            string path="/thumb?id="+f.ID+(f.DeletedAt>0?"&bin=1":"")+(f.Kind=="video"?"&poster=1":"");
            using(var reply=Open("GET",path,null,ct)){
                if(reply.ContentLength>4*1024*1024)return null;
                using(var data=new MemoryStream(ReadReply(reply,ct)))
                using(var src=Image.FromStream(data,false,true)){
                    ct.ThrowIfCancellationRequested();
                    var img=new Bitmap(96,72);
                    using(var g=Graphics.FromImage(img)){
                        float scale=Math.Max(96f/src.Width,72f/src.Height);
                        float w=src.Width*scale,h=src.Height*scale;
                        g.InterpolationMode=InterpolationMode.HighQualityBilinear;
                        g.DrawImage(src,(96-w)/2,(72-h)/2,w,h);
                    }
                    return img;
                }
            }
        }
    }
    public sealed partial class ClientWindow {
        readonly ViewSwap swap=new ViewSwap();
        readonly ToolTip tips=new ToolTip();
        readonly Dictionary<string,Image> covers=new Dictionary<string,Image>();
        readonly Queue<string> firstSeen=new Queue<string>();
        readonly Dictionary<string,int> waiting=new Dictionary<string,int>();
        readonly HashSet<string> fetching=new HashSet<string>();
        CancellationTokenSource thumbnails=new CancellationTokenSource();
        int activeImages;
        bool viewerOpen;
        readonly string[] symbols={"\uE8A9","\uEB9F","\uE714","\uE8D6","\uE8A5","\uE74D","\uE8B7"};
        [DllImport("user32.dll",CharSet=CharSet.Unicode)]static extern IntPtr SendMessage(IntPtr wnd,uint id,IntPtr w,string text);
        void IconFor(Button b,string icon,string tip){
            ((ActionButton)b).Symbol(icon);
            b.AccessibleName=tip;tips.SetToolTip(b,tip);
        }
        void InitLibrary(Panel rail,Panel search,Panel foot){
            IconFor(chooseFolder,"\uE8B7","上传文件夹");
            IconFor(send,"\uE898","上传文件");
            IconFor(get,"\uE896","下载到本机");
            IconFor(preview,"\uE890","打开、播放或预览");
            IconFor(rename,"\uE8AC","重命名");
            IconFor(trash,"\uE74D","移入回收站或还原");
            IconFor(refresh,"\uE72C","刷新  F5");
            IconFor(home,"\uE80F","归档根目录");
            IconFor(up,"\uE74A","上一级  Alt + ↑");
            IconFor(updates,"\uE895","检查电脑端更新");
            IconFor(picker,"\uE77B","选择当前用户");
            foreach(var b in new[]{send,get,preview,rename,trash,refresh,home,up}){
                b.ForeColor=Ink;b.BackColor=Paper;
            }
            updates.BackColor=Forest;updates.ForeColor=Mint;
            ((ActionButton)updates).Outlined=true;
            ((ActionButton)picker).Outlined=true;
            rail.Paint+=(s,e)=>{
                using(var p=new Pen(PaintKit.Line)){
                    e.Graphics.DrawLine(p,rail.Width-1,0,rail.Width-1,rail.Height);
                    e.Graphics.DrawLine(p,20,199,rail.Width-21,199);
                    e.Graphics.DrawLine(p,20,updates.Top-13,rail.Width-21,updates.Top-13);
                }
            };
            rail.Resize+=(s,e)=>rail.Invalidate();
            search.Paint+=(s,e)=>{
                e.Graphics.SmoothingMode=SmoothingMode.AntiAlias;
                PaintKit.Box(e.Graphics,new Rectangle(1,1,search.Width-3,search.Height-3),8,Color.White,query.Focused?Mint:PaintKit.Line);
                PaintKit.Icon(e.Graphics,"\uE721",new Rectangle(12,1,22,36),query.Focused?Mint:Muted);
                if(query.Focused)using(var pen=new Pen(Mint,2))e.Graphics.DrawLine(pen,9,search.Height-2,search.Width-10,search.Height-2);
            };
            query.HandleCreated+=(s,e)=>SendMessage(query.Handle,0x1501,new IntPtr(1),"搜索文件和目录    Ctrl + F");
            query.KeyDown+=(s,e)=>{if(e.KeyCode==Keys.Escape){query.Clear();grid.Focus();e.SuppressKeyPress=true;}};
            var clear=ButtonAt(search,"",264,5,30,28,()=>{query.Clear();query.Focus();},false);
            clear.BackColor=Color.White;clear.Visible=false;
            IconFor(clear,"\uE711","清除搜索");
            query.TextChanged+=(s,e)=>clear.Visible=query.Text.Length!=0;
            foot.Paint+=(s,e)=>{
                e.Graphics.SmoothingMode=SmoothingMode.AntiAlias;
                PaintKit.Box(e.Graphics,new Rectangle(0,0,foot.Width-1,foot.Height-1),10,Color.White,PaintKit.Line);
                using(var brush=new SolidBrush(status.ForeColor))e.Graphics.FillEllipse(brush,17,23,8,8);
            };
            status.ForeColorChanged+=(s,e)=>foot.Invalidate();
            foot.Resize+=(s,e)=>foot.Invalidate();
            grid.OwnerDraw=true;
            grid.DrawItem+=(s,e)=>{if(grid.View!=View.Details)e.DrawDefault=true;};
            grid.DrawColumnHeader+=DrawHeader;
            grid.DrawSubItem+=DrawCell;
            grid.MouseWheel+=(s,e)=>{waiting.Clear();swap.Finish();};
            grid.MouseDown+=(s,e)=>swap.Finish();
            grid.Resize+=(s,e)=>swap.Finish();
            grid.KeyDown+=(s,e)=>{if(e.KeyCode==Keys.Space&&preview.Enabled){OpenRow();e.SuppressKeyPress=true;}};
            KeyPreview=true;
            KeyDown+=(s,e)=>{
                if(work!=null)return;
                if(e.Control&&e.KeyCode==Keys.F){query.Focus();query.SelectAll();}
                else if(e.KeyCode==Keys.F5&&refresh.Enabled)RefreshData();
                else return;
                e.SuppressKeyPress=true;
            };
            Controls.Add(swap);
            FormClosed+=(s,e)=>{ClearCovers(true);tips.Dispose();};
        }
        void Highlight(int i){
            var b=(ActionButton)nav[i];
            b.Selected=i==tab;b.BackColor=b.Selected?PaintKit.Pale:Forest;
            b.ForeColor=b.Selected?Mint:Ink;b.Symbol(symbols[i]);b.Invalidate();
        }
        void SwapView(Action change,int direction){
            swap.Finish();waiting.Clear();
            if(!Visible||!grid.Visible||hint.Visible||!ViewSwap.CanAnimate()){change();return;}
            var old=ViewSwap.Render(grid);
            try{
                change();
                if(old!=null&&!hint.Visible){
                    swap.Begin(grid.Bounds,old,ViewSwap.Render(grid),direction);
                    old=null;
                }
            }finally{if(old!=null)old.Dispose();}
        }
        void DrawHeader(object sender,DrawListViewColumnHeaderEventArgs e){
            if(SystemInformation.HighContrast){e.DrawDefault=true;return;}
            var r=e.Bounds;
            using(var brush=new SolidBrush(Color.FromArgb(241,245,247)))e.Graphics.FillRectangle(brush,r);
            int x=e.ColumnIndex==0?12:8;
            var cell=new Rectangle(r.Left+x,r.Top,Math.Max(5,r.Width-x-6),r.Height);
            TextRenderer.DrawText(e.Graphics,e.Header.Text,Font,cell,e.ColumnIndex==sortColumn?Mint:Muted,
                TextFormatFlags.SingleLine|TextFormatFlags.NoPadding|TextFormatFlags.EndEllipsis|TextFormatFlags.NoPrefix|TextFormatFlags.VerticalCenter|
                (e.ColumnIndex==2?TextFormatFlags.Right:TextFormatFlags.Left));
        }
        void DrawCell(object sender,DrawListViewSubItemEventArgs e){
            if(e.ItemIndex<0||e.ItemIndex>=rows.Length)return;
            if(SystemInformation.HighContrast){e.DrawDefault=true;return;}
            var f=rows[e.ItemIndex];var g=e.Graphics;var r=e.Bounds;
            if(e.ColumnIndex==0)r.Width=grid.Columns[0].Width;
            if(r.Width<=2||r.Height<=2)return;
            var restore=g.Save();
            try{
                g.SetClip(r,CombineMode.Intersect);
                bool picked=e.Item.Selected;
                using(var b=new SolidBrush(picked?Color.FromArgb(219,242,235):Color.White))g.FillRectangle(b,r);
                using(var p=new Pen(Color.FromArgb(237,241,243)))g.DrawLine(p,r.Left,r.Bottom-1,r.Right,r.Bottom-1);
                var color=picked?Mint:e.ColumnIndex==0?Ink:Muted;
                int x=r.X+8;
                if(e.ColumnIndex==0){
                    g.SmoothingMode=SmoothingMode.AntiAlias;
                    int y=r.Y+(r.Height-34)/2;
                    var icon=new Rectangle(r.X+10,y,44,34);
                    if(picked)PaintKit.Box(g,new Rectangle(r.X+1,y+4,4,26),2,Mint,Color.Empty);
                    var kind=f.Kind;
                    var img=Cover(f,e.ItemIndex);
                    if(img!=null){
                        g.DrawImage(img,icon);
                        if(kind=="video"){
                            using(var dark=new SolidBrush(Color.FromArgb(142,10,22,30)))g.FillEllipse(dark,icon.X+12,y+7,20,20);
                            PaintKit.Icon(g,"\uE768",icon,Color.White,11);
                        }
                    }else if(f.Directory){
                        using(var tabBrush=new SolidBrush(Color.FromArgb(219,157,46)))g.FillPolygon(tabBrush,new[]{
                            new Point(icon.X+5,y+5),new Point(icon.X+18,y+5),new Point(icon.X+22,y+9),new Point(icon.Right-5,y+9),
                            new Point(icon.Right-5,y+26),new Point(icon.X+5,y+26)});
                        PaintKit.Box(g,new Rectangle(icon.X+5,y+12,34,17),3,Color.FromArgb(250,196,80),Color.Empty);
                    }else{
                        int k=Array.IndexOf(Types,kind);
                        Color fg=k==1?Mint:k==2?Color.FromArgb(89,74,166):k==3?Color.FromArgb(170,75,69):Color.FromArgb(52,99,146);
                        PaintKit.Box(g,new Rectangle(icon.X+5,y,34,33),7,PaintKit.Mix(Color.White,fg,12),Color.Empty);
                        PaintKit.Icon(g,symbols[Math.Max(0,k)],icon,fg,17);
                    }
                    x=r.X+65;
                }
                var bounds=new Rectangle(x,r.Top,Math.Max(0,r.Right-x-6),r.Height);
                TextRenderer.DrawText(g,e.SubItem.Text,Font,bounds,color,TextFormatFlags.NoPadding|TextFormatFlags.SingleLine|
                    TextFormatFlags.NoPrefix|TextFormatFlags.VerticalCenter|TextFormatFlags.EndEllipsis|TextFormatFlags.PreserveGraphicsClipping|
                    (e.ColumnIndex==2?TextFormatFlags.Right:TextFormatFlags.Left));
                if(grid.Focused&&e.Item.Focused&&e.ColumnIndex==0)ControlPaint.DrawFocusRectangle(g,Rectangle.Inflate(r,-2,-2));
            }finally{g.Restore(restore);}
        }
        static string CoverKey(Entry e){return e.ID+"|"+e.Kind+"|"+e.DeletedAt;}
        Image Cover(Entry e,int index){
            if(e.Directory||e.Size<=0||(e.Kind!="photo"&&e.Kind!="video"))return null;
            string key=CoverKey(e);
            Image image;
            if(covers.TryGetValue(key,out image))return image;
            if(api==null||work!=null||viewerOpen||fetching.Contains(key)||thumbnails==null)return null;
            if(waiting.Count>=52)waiting.Clear();
            waiting[key]=index;
            if(activeImages==0&&waiting.Count==1)BeginInvoke((Action)FillCovers);
            return null;
        }
        void FillCovers(){
            if(IsDisposed||!IsHandleCreated||thumbnails==null||viewerOpen||work!=null)return;
            while(activeImages<2&&waiting.Count>0){
                var pair=waiting.First();waiting.Remove(pair.Key);
                int index=pair.Value;
                if(index>=rows.Length||index>=grid.VirtualListSize||CoverKey(rows[index])!=pair.Key||
                    covers.ContainsKey(pair.Key)||!grid.ClientRectangle.IntersectsWith(grid.GetItemRect(index)))continue;
                if(!fetching.Add(pair.Key))continue;
                activeImages++;FetchCover(api,rows[index],index,pair.Key,thumbnails.Token);
            }
        }
        async void FetchCover(DriveApi owner,Entry entry,int index,string key,CancellationToken ct){
            Image image=null;
            try{image=await Task.Run(()=>owner.SmallPreview(entry,ct));}
            catch(Exception){/* The type glyph remains when this account has no preview. */}
            finally{
                activeImages--;
                if(!ct.IsCancellationRequested&&!IsDisposed&&api==owner){
                    fetching.Remove(key);
                    if(firstSeen.Count>=96){string stale=firstSeen.Dequeue();var old=covers[stale];covers.Remove(stale);if(old!=null)old.Dispose();}
                    firstSeen.Enqueue(key);covers[key]=image;image=null;
                    if(index<rows.Length&&index<grid.VirtualListSize&&grid.IsHandleCreated&&CoverKey(rows[index])==key)grid.Invalidate(grid.GetItemRect(index));else grid.Invalidate();
                }
                if(image!=null)image.Dispose();
                if(!IsDisposed&&IsHandleCreated)BeginInvoke((Action)FillCovers);
            }
        }
        void ClearCovers(bool closing=false){
            waiting.Clear();fetching.Clear();firstSeen.Clear();
            if(thumbnails!=null){var old=thumbnails;thumbnails=null;old.Cancel();old.Dispose();}
            foreach(var img in covers.Values)if(img!=null)img.Dispose();
            covers.Clear();
            if(!closing)thumbnails=new CancellationTokenSource();
        }
    }
}
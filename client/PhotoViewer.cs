using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace TaoClient {
    sealed class PhotoViewer:Form {
        readonly Entry[] files;
        readonly DriveApi api;
        readonly Button prev,next;
        readonly Label caption;
        readonly Canvas display;
        readonly Cinema video;
        readonly Panel bar;
        CancellationTokenSource loading;
        bool closing,ready,expanded;
        Rectangle saved;
        FormWindowState prior;
        int index;
        internal Entry Current {get{return files[index];}}
        internal PhotoViewer(DriveApi source,Entry[] entries,int start){
            api=source;files=entries;index=start;
            AutoScaleMode=AutoScaleMode.Dpi;
            AutoScaleDimensions=new SizeF(96,96);
            ClientSize=new Size(970,660);MinimumSize=new Size(605,392);
            Font=new Font("Microsoft YaHei UI",10);
            StartPosition=FormStartPosition.CenterParent;
            BackColor=Color.FromArgb(11,16,20);ForeColor=Color.White;
            KeyPreview=true;
            display=new Canvas{Dock=DockStyle.Fill};
            Controls.Add(display);
            bar=new Panel{Dock=DockStyle.Bottom,Height=58,BackColor=Color.FromArgb(21,28,34)};
            Controls.Add(bar);
            prev=Tool(bar,"← 上一项",10,()=>ShowAt(index-1));
            next=Tool(bar,"下一项 →",109,()=>ShowAt(index+1));
            Tool(bar,"适合窗口",208,()=>display.Reset());
            caption=new Label{TextAlign=ContentAlignment.MiddleRight,Bounds=new Rectangle(310,5,637,45),Anchor=AnchorStyles.Left|AnchorStyles.Right|AnchorStyles.Top,AutoEllipsis=true};
            bar.Controls.Add(caption);
            video=new Cinema(source,delta=>ShowAt(index+delta),FullScreen){Dock=DockStyle.Fill,Visible=false};
            Controls.Add(video);
            video.BringToFront();
            Shown+=(s,e)=>ShowAt(index);
            FormClosing+=ClosingViewer;
        }
        void FullScreen(){
            if(closing)return;
            SuspendLayout();
            if(!expanded){
                var bounds=Screen.FromControl(this).Bounds;
                saved=WindowState==FormWindowState.Normal?Bounds:RestoreBounds;prior=WindowState;
                WindowState=FormWindowState.Normal;FormBorderStyle=FormBorderStyle.None;
                Bounds=bounds;
            }else{
                FormBorderStyle=FormBorderStyle.Sizable;Bounds=saved;WindowState=prior;
            }
            expanded=!expanded;video.FullIcon(expanded);ResumeLayout(true);
        }
        protected override bool ProcessCmdKey(ref Message m,Keys keyData){
            Keys key=keyData&Keys.KeyCode;
            if(key==Keys.Escape){if(expanded)FullScreen();else Close();return true;}
            if(closing)return base.ProcessCmdKey(ref m,keyData);
            if(video.Visible&&video.HandleKey(key,(keyData&Keys.Control)!=0))return true;
            if(key==Keys.Left)ShowAt(index-1);
            else if(key==Keys.Right)ShowAt(index+1);
            else if(key==Keys.F11||key==Keys.F)FullScreen();
            else if(key==Keys.D0)display.Reset();
            else if(key==Keys.Add||key==Keys.Oemplus)display.ScaleCenter(1.3f);
            else if(key==Keys.Subtract||key==Keys.OemMinus)display.ScaleCenter(1/1.3f);
            else return base.ProcessCmdKey(ref m,keyData);
            return true;
        }
        async void ClosingViewer(object sender,FormClosingEventArgs e){
            if(ready)return;
            e.Cancel=true;
            if(closing)return;
            closing=true;Enabled=false;
            if(loading!=null){loading.Cancel();loading=null;}
            try{await video.Detach();}catch(Exception){}
            if(IsDisposed)return;
            ready=true;BeginInvoke((Action)Close);
        }
        Button Tool(Control panel,string text,int x,Action action){
            var b=new ActionButton{Text=text,ForeColor=Color.White,BackColor=Color.FromArgb(41,55,65),Bounds=new Rectangle(x,10,92,38)};
            b.Click+=(s,e)=>action();panel.Controls.Add(b);return b;
        }
        async void ShowAt(int at){
            if(at<0||at>=files.Length||IsDisposed||closing)return;
            if(loading!=null){loading.Cancel();loading=null;}
            index=at;
            Entry row=Current;
            prev.Enabled=at>0;next.Enabled=at+1<files.Length;
            Text=row.Name+"   ·   "+(at+1)+" / "+files.Length;
            bool movie=row.Kind=="video"&&row.DeletedAt==0;
            display.Visible=bar.Visible=!movie;
            video.Visible=movie;
            display.Replace(null,"正在载入…");
            if(movie){video.BringToFront();video.ShowVideo(row,index,files.Length);return;}
            var mine=loading=new CancellationTokenSource();
            caption.Text=row.DeletedAt>0?"回收站预览   ·   还原后可查看原件":"滚轮缩放   拖动平移   双击复位   F 全屏   Esc 关闭";
            display.Focus();
            try{
                await video.Detach();
                if(loading!=mine||IsDisposed)return;
                byte[] bytes=await Task.Run(()=>api.Preview(row,mine.Token));
                if(loading!=mine||IsDisposed)return;
                using(var data=new MemoryStream(bytes))
                using(var image=Image.FromStream(data,false,true))display.Replace(new Bitmap(image),"");
            }catch(Exception ex){
                if(loading==mine&&!IsDisposed)display.Replace(null,"无法载入预览\r\n"+ex.Message);
            }finally{if(loading==mine)loading=null;mine.Dispose();}
        }
        sealed class Canvas:Control {
            Bitmap image;
            float zoom=1,x,y;
            Point origin;
            public Canvas(){
                DoubleBuffered=true;
                ResizeRedraw=true;
                SetStyle(ControlStyles.Selectable,true);
                Cursor=Cursors.Hand;
            }
            public void Replace(Bitmap fresh,string message){
                if(image!=null)image.Dispose();
                image=fresh;Text=message;Reset();
            }
            public void Reset(){zoom=1;x=y=0;Invalidate();}
            protected override void Dispose(bool disposing){
                if(disposing&&image!=null){image.Dispose();image=null;}
                base.Dispose(disposing);
            }
            public void ScaleCenter(float ratio){ZoomAt(new Point(Width/2,Height/2),ratio);}
            void ZoomAt(Point p,float ratio){
                if(image==null)return;
                float next=Math.Max(1,Math.Min(16,zoom*ratio));
                x=(x-(p.X-Width/2f))*next/zoom+p.X-Width/2f;
                y=(y-(p.Y-Height/2f))*next/zoom+p.Y-Height/2f;
                zoom=next;Invalidate();
            }
            protected override void OnMouseWheel(MouseEventArgs e){ZoomAt(e.Location,(float)Math.Pow(1.2,e.Delta/120.0));}
            protected override void OnMouseDoubleClick(MouseEventArgs e){Reset();}
            protected override void OnMouseDown(MouseEventArgs e){Focus();origin=e.Location;Capture=true;}
            protected override void OnMouseMove(MouseEventArgs e){
                if(Capture&&e.Button==MouseButtons.Left){
                    x+=e.X-origin.X;y+=e.Y-origin.Y;origin=e.Location;Invalidate();
                }
            }
            protected override void OnMouseUp(MouseEventArgs e){Capture=false;}
            protected override void OnPaint(PaintEventArgs e){
                if(image==null){
                    TextRenderer.DrawText(e.Graphics,Text,Font,ClientRectangle,Color.White,
                        TextFormatFlags.HorizontalCenter|TextFormatFlags.VerticalCenter|TextFormatFlags.WordBreak|TextFormatFlags.NoPrefix);
                    return;
                }
                float scale=Math.Min((float)Width/image.Width,(float)Height/image.Height)*zoom;
                float w=image.Width*scale,h=image.Height*scale;
                float dx=Math.Max(0,(w-Width)/2),dy=Math.Max(0,(h-Height)/2);
                x=Math.Max(-dx,Math.Min(dx,x));y=Math.Max(-dy,Math.Min(dy,y));
                e.Graphics.InterpolationMode=InterpolationMode.HighQualityBilinear;
                e.Graphics.DrawImage(image,(Width-w)/2+x,(Height-h)/2+y,w,h);
            }
        }
    }
}

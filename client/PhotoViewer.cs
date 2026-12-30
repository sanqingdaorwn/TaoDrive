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
        CancellationTokenSource loading;
        int index;
        internal Entry Current {get{return files[index];}}
        internal PhotoViewer(DriveApi source,Entry[] entries,int start){
            api=source;files=entries;index=start;
            AutoScaleMode=AutoScaleMode.Dpi;
            AutoScaleDimensions=new SizeF(96,96);
            ClientSize=new Size(890,620);MinimumSize=new Size(580,360);
            Font=new Font("Microsoft YaHei UI",10);
            StartPosition=FormStartPosition.CenterParent;
            BackColor=Color.FromArgb(16,29,27);ForeColor=Color.White;
            KeyPreview=true;
            display=new Canvas{Dock=DockStyle.Fill};
            Controls.Add(display);
            var bar=new Panel{Dock=DockStyle.Bottom,Height=54,BackColor=Color.FromArgb(28,55,48)};
            Controls.Add(bar);
            prev=Tool(bar,"← 上一项",10,()=>ShowAt(index-1));
            next=Tool(bar,"下一项 →",109,()=>ShowAt(index+1));
            Tool(bar,"适合窗口",208,()=>display.Reset());
            caption=new Label{TextAlign=ContentAlignment.MiddleRight,Bounds=new Rectangle(312,4,562,46),Anchor=AnchorStyles.Left|AnchorStyles.Right|AnchorStyles.Top,AutoEllipsis=true};
            bar.Controls.Add(caption);
            KeyDown+=(s,e)=>{
                if(e.KeyCode==Keys.Escape)Close();
                else if(e.KeyCode==Keys.Left)ShowAt(index-1);
                else if(e.KeyCode==Keys.Right)ShowAt(index+1);
                else if(e.KeyCode==Keys.D0)display.Reset();
                else if(e.KeyCode==Keys.Add||e.KeyCode==Keys.Oemplus)display.ScaleCenter(1.3f);
                else if(e.KeyCode==Keys.Subtract||e.KeyCode==Keys.OemMinus)display.ScaleCenter(1/1.3f);
                else return;
                e.SuppressKeyPress=true;
            };
            Shown+=(s,e)=>ShowAt(index);
            FormClosed+=(s,e)=>{if(loading!=null){loading.Cancel();loading=null;}};
        }
        Button Tool(Control bar,string text,int x,Action action){
            var b=new Button{Text=text,FlatStyle=FlatStyle.Flat,BackColor=Color.FromArgb(45,89,76),Bounds=new Rectangle(x,9,92,36),TabStop=false};
            b.FlatAppearance.BorderSize=0;b.Click+=(s,e)=>action();bar.Controls.Add(b);return b;
        }
        async void ShowAt(int at){
            if(at<0||at>=files.Length||IsDisposed)return;
            if(loading!=null)loading.Cancel();
            var mine=loading=new CancellationTokenSource();
            index=at;
            Entry row=Current;
            prev.Enabled=at>0;next.Enabled=at+1<files.Length;
            Text=row.Name+"   ·   "+(at+1)+" / "+files.Length;
            caption.Text=(row.Kind=="video"?"视频封面":row.DeletedAt>0?"回收站缩略图":"照片预览")+"   ·   滚轮缩放   拖动平移   双击复位   Esc 关闭";
            display.Replace(null,"正在载入…");display.Focus();
            try{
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

using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.Runtime.InteropServices;
using System.Windows.Forms;

namespace TaoClient {
    static class PaintKit {
        internal static readonly Color Green=Color.FromArgb(3,106,88);
        internal static readonly Color Ink=Color.FromArgb(28,41,48);
        internal static readonly Color Pale=Color.FromArgb(220,240,235);
        internal static readonly Color Tint=Color.FromArgb(239,243,246);
        internal static readonly Color Line=Color.FromArgb(220,227,231);
        internal static Color Mix(Color a,Color b,int amount){
            int left=100-amount;
            return Color.FromArgb((a.R*left+b.R*amount)/100,(a.G*left+b.G*amount)/100,(a.B*left+b.B*amount)/100);
        }
        internal static void Box(Graphics g,Rectangle bounds,int r,Color color,Color edge){
            if(bounds.Width<3||bounds.Height<3)return;
            r=Math.Min(r,Math.Min(bounds.Width,bounds.Height)/2);
            int d=2*r;
            using(var path=new GraphicsPath()){
                path.AddArc(bounds.Left,bounds.Top,d,d,180,90);
                path.AddArc(bounds.Right-d,bounds.Top,d,d,270,90);
                path.AddArc(bounds.Right-d,bounds.Bottom-d,d,d,0,90);
                path.AddArc(bounds.Left,bounds.Bottom-d,d,d,90,90);
                path.CloseFigure();
                using(var brush=new SolidBrush(color))g.FillPath(brush,path);
                if(!edge.IsEmpty)using(var line=new Pen(edge))g.DrawPath(line,path);
            }
        }
        internal static void Icon(Graphics g,string glyph,Rectangle bounds,Color ink,float size=15f){
            using(var font=new Font("Segoe MDL2 Assets",size,FontStyle.Regular,GraphicsUnit.Pixel))
                TextRenderer.DrawText(g,glyph,font,bounds,ink,TextFormatFlags.NoPrefix|TextFormatFlags.NoPadding|TextFormatFlags.HorizontalCenter|TextFormatFlags.VerticalCenter|TextFormatFlags.SingleLine);
        }
    }
    sealed class ActionButton:Button {
        bool over,down;
        internal bool Navigation,Selected,Outlined,Round;
        internal string Glyph="";
        internal int Radius=7;
        internal void Symbol(string symbol){if(Glyph==symbol)return;Glyph=symbol;Invalidate();}
        internal ActionButton(){
            FlatStyle=FlatStyle.Flat;UseVisualStyleBackColor=false;FlatAppearance.BorderSize=0;
            Cursor=Cursors.Hand;DoubleBuffered=true;UseMnemonic=false;
            SetStyle(ControlStyles.ResizeRedraw,true);
        }
        protected override void OnMouseEnter(EventArgs e){base.OnMouseEnter(e);over=true;Invalidate();}
        protected override void OnMouseLeave(EventArgs e){base.OnMouseLeave(e);down=over=false;Invalidate();}
        protected override void OnMouseDown(MouseEventArgs e){base.OnMouseDown(e);down=true;Invalidate();}
        protected override void OnMouseUp(MouseEventArgs e){base.OnMouseUp(e);down=false;Invalidate();}
        protected override void OnPaint(PaintEventArgs e){
            if(Parent==null)return;
            var g=e.Graphics;
            g.SmoothingMode=SmoothingMode.AntiAlias;
            var bg=BackColor;var fg=ForeColor;
            var edge=Outlined?PaintKit.Line:Color.Empty;
            if(!Enabled){fg=PaintKit.Mix(fg,bg,55);edge=Color.Empty;}
            else if(over||down)bg=PaintKit.Mix(bg,fg,down?15:7);
            if(SystemInformation.HighContrast){
                bool marked=Selected||over||down;
                bg=marked?SystemColors.Highlight:SystemColors.Control;
                fg=!Enabled?SystemColors.GrayText:marked?SystemColors.HighlightText:SystemColors.ControlText;
                edge=fg;
            }
            g.Clear(Parent.BackColor);
            int h=Height,w=Width;
            PaintKit.Box(g,new Rectangle(1,1,w-3,h-3),Round?h/2:Radius,bg,edge);
            if(Selected&&Navigation)PaintKit.Box(g,new Rectangle(2,h/4,4,h/2),2,fg,Color.Empty);
            string label=Text.Trim();
            bool icon=Glyph.Length>0;
            bool left=Navigation||TextAlign==ContentAlignment.MiddleLeft;
            int inset=Navigation?17:10;
            int iconSize=Round?19:Navigation?17:15;
            int tx=left?inset:5;
            if(icon){
                int x=label==""?(w-22)/2:left?inset:Math.Max(2,(w-TextRenderer.MeasureText(label,Font,Size.Empty,TextFormatFlags.NoPadding|TextFormatFlags.SingleLine).Width-26)/2);
                PaintKit.Icon(g,Glyph,new Rectangle(x,0,22,h),fg,iconSize);
                tx=x+22+(Navigation?10:4);
            }
            if(label!=""){
                var align=left||icon?TextFormatFlags.Left:TextFormatFlags.HorizontalCenter;
                TextRenderer.DrawText(g,label,Font,new Rectangle(tx,0,Math.Max(0,w-tx-5),h),fg,align|TextFormatFlags.EndEllipsis|TextFormatFlags.NoPadding|TextFormatFlags.VerticalCenter|TextFormatFlags.SingleLine|TextFormatFlags.NoPrefix);
            }
            if(Focused&&ShowFocusCues)ControlPaint.DrawFocusRectangle(g,new Rectangle(4,4,w-9,h-9),fg,bg);
        }
    }
    // Only the viewport changes. Both frames are rendered by this app in memory,
    // never read from the desktop. Input and keyboard focus stay on the live list.
    sealed class ViewSwap:Control {
        readonly Timer frames=new Timer{Interval=15};
        readonly System.Diagnostics.Stopwatch watch=new System.Diagnostics.Stopwatch();
        Bitmap before,after;
        int direction;
        [DllImport("user32.dll")] static extern bool SystemParametersInfo(uint action,uint param,out int enabled,uint flags);
        internal static bool CanAnimate(){
            int enabled;
            return !SystemInformation.HighContrast&&!SystemInformation.TerminalServerSession&&
                SystemParametersInfo(0x1042,0,out enabled,0)&&enabled!=0;
        }
        internal ViewSwap(){
            Visible=false;TabStop=false;DoubleBuffered=true;BackColor=Color.White;
            SetStyle(ControlStyles.Selectable,false);
            frames.Tick+=(s,e)=>{if(watch.ElapsedMilliseconds>=175)Finish();else Invalidate();};
        }
        internal void Finish(){
            frames.Stop();watch.Reset();Visible=false;
            if(before!=null)before.Dispose();if(after!=null)after.Dispose();
            before=after=null;
        }
        internal static Bitmap Render(Control view){
            if(!view.IsHandleCreated||view.Width<5||view.Height<5||view.Width*(long)view.Height>4800000)return null;
            var image=new Bitmap(view.Width,view.Height);
            try{view.DrawToBitmap(image,new Rectangle(Point.Empty,view.Size));return image;}
            catch(Exception){image.Dispose();return null;}
        }
        internal void Begin(Rectangle area,Bitmap oldView,Bitmap newView,int dir){
            Finish();before=oldView;after=newView;
            if(before==null||after==null||before.Size!=after.Size){Finish();return;}
            direction=dir;Bounds=area;Visible=true;BringToFront();watch.Restart();frames.Start();
        }
        protected override void WndProc(ref Message m){
            if(m.Msg==0x84){m.Result=new IntPtr(-1);return;}
            base.WndProc(ref m);
        }
        protected override void OnPaint(PaintEventArgs e){
            if(before==null||after==null)return;
            float t=(float)Math.Min(1,watch.Elapsed.TotalMilliseconds/175d);
            float rest=(1-t)*(1-t)*(1-t);
            e.Graphics.DrawImageUnscaled(after,(int)(direction*12*rest),0);
            using(var a=new ImageAttributes()){
                a.SetColorMatrix(new ColorMatrix{Matrix33=rest});
                e.Graphics.DrawImage(before,new Rectangle((int)(-direction*5*(1-rest)),0,Width,Height),0,0,Width,Height,GraphicsUnit.Pixel,a);
            }
        }
        protected override void Dispose(bool disposing){if(disposing){Finish();frames.Dispose();}base.Dispose(disposing);}
    }
}
using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace TaoClient {
    sealed class Scrubber:Control {
        internal double Value;
        internal bool Dragging;
        internal Action<double> Commit;
        internal Func<double,string> Format;
        readonly ToolTip tip=new ToolTip();
        bool hot;
        internal Scrubber(){
            DoubleBuffered=true;TabStop=false;Cursor=Cursors.Hand;AccessibleRole=AccessibleRole.Slider;
            SetStyle(ControlStyles.ResizeRedraw,true);
        }
        internal void Set(double value){Value=Math.Min(1,Math.Max(0,value));Invalidate();}
        void MoveTo(int x){
            double fraction=Math.Min(1,Math.Max(0,(x-8)/(double)Math.Max(1,Width-16)));
            if(Dragging)Set(fraction);
            if(Format!=null)tip.Show(Format(fraction),this,Math.Max(0,Math.Min(x-17,Width-46)),-23,900);
        }
        protected override void OnMouseDown(MouseEventArgs e){
            if(e.Button!=MouseButtons.Left)return;
            Dragging=true;Capture=true;MoveTo(e.X);
        }
        protected override void OnMouseMove(MouseEventArgs e){MoveTo(e.X);}
        protected override void OnMouseEnter(EventArgs e){hot=true;Invalidate();}
        protected override void OnMouseLeave(EventArgs e){hot=false;tip.Hide(this);Invalidate();}
        protected override void OnMouseUp(MouseEventArgs e){
            if(!Dragging)return;
            MoveTo(e.X);Dragging=false;Capture=false;
            if(Commit!=null)Commit(Value);
        }
        protected override void OnMouseCaptureChanged(EventArgs e){if(!Capture)Dragging=false;base.OnMouseCaptureChanged(e);}
        protected override void OnPaint(PaintEventArgs e){
            var g=e.Graphics;g.SmoothingMode=SmoothingMode.AntiAlias;
            int y=Height/2,w=Width-16,x=8+(int)(w*Value);
            if(w<4)return;
            Color active=SystemInformation.HighContrast?SystemColors.Highlight:Color.FromArgb(94,221,187);
            using(var bg=new Pen(Color.FromArgb(72,87,95),4))g.DrawLine(bg,8,y,8+w,y);
            using(var fg=new Pen(active,4))g.DrawLine(fg,8,y,x,y);
            int r=hot||Dragging?7:5;
            if(Enabled)g.FillEllipse(Brushes.White,x-r,y-r,2*r,2*r);
        }
        protected override void Dispose(bool disposing){if(disposing)tip.Dispose();base.Dispose(disposing);}
    }

    sealed class Cinema:Panel {
        static readonly Color Night=Color.FromArgb(21,28,34),Fog=Color.FromArgb(184,201,209),
            Mint=Color.FromArgb(123,235,199);
        readonly DriveApi api;
        readonly Action<int> step;
        readonly Action full;
        readonly Panel screen,field,bar,top;
        readonly Label name,clock,note,hint,counter;
        readonly ActionButton play,volume,quality,expand,previous,next,retry,compatible;
        readonly Scrubber timeline,sound;
        readonly Timer poll=new Timer{Interval=100};
        readonly ToolTip tips=new ToolTip();
        Movie movie;
        Task drain=Task.FromResult(0);
        int serial,height,loudness=75,remembered=75;
        Entry file;
        internal Cinema(DriveApi owner,Action<int> navigate,Action toggleFull){
            api=owner;step=navigate;full=toggleFull;
            BackColor=Night;ForeColor=Color.White;Font=new Font("Microsoft YaHei UI",10);
            field=new Panel{BackColor=Color.FromArgb(8,12,17),Dock=DockStyle.Fill};
            top=new Panel{Dock=DockStyle.Top,Height=56,BackColor=Night};
            bar=new Panel{Dock=DockStyle.Bottom,Height=97,BackColor=Night};
            Controls.Add(field);Controls.Add(top);Controls.Add(bar);
            name=LabelIn(top,11,Color.White);
            counter=LabelIn(top,9,Mint);counter.TextAlign=ContentAlignment.MiddleRight;
            screen=new Panel{Dock=DockStyle.Fill,BackColor=Color.Black,TabStop=false};
            field.Controls.Add(screen);
            note=LabelIn(field,12,Color.White);note.TextAlign=ContentAlignment.MiddleCenter;
            hint=LabelIn(field,9,Fog);hint.TextAlign=ContentAlignment.MiddleCenter;
            retry=KeyButton(field,"","重新播放","重试",()=>LoadVideo(file,height,0));
            compatible=KeyButton(field,"","兼容模式","使用 720p",()=>LoadVideo(file,720,0));
            compatible.BackColor=PaintKit.Green;
            timeline=new Scrubber{AccessibleName="播放位置",BackColor=Night};
            sound=new Scrubber{AccessibleName="音量",BackColor=Night};
            timeline.Format=x=>movie==null?"":Stamp((long)(movie.Length*x));
            timeline.Commit=x=>{if(movie!=null&&movie.Length>0){if(movie.Ended)LoadVideo(file,height,(long)(movie.Length*x));else movie.Seek((long)(movie.Length*x));}};
            sound.Commit=x=>ChangeVolume((int)(x*100));sound.Set(loudness/100.0);
            sound.Format=x=>((int)(x*100))+"%";
            bar.Controls.Add(timeline);bar.Controls.Add(sound);
            previous=KeyButton(bar,"\uE892","上一项  Ctrl + ←","",()=>step(-1));
            play=KeyButton(bar,"\uE768","播放或暂停  空格","",Toggle);
            play.BackColor=Mint;play.ForeColor=Night;play.Round=true;
            next=KeyButton(bar,"\uE893","下一项  Ctrl + →","",()=>step(1));
            clock=LabelIn(bar,10,Color.White);
            volume=KeyButton(bar,"\uE767","静音或恢复  M","",Mute);
            quality=KeyButton(bar,"","画质与兼容模式","原画  ▾",QualityMenu);
            quality.BackColor=Color.FromArgb(40,54,62);
            expand=KeyButton(bar,"\uE740","切换全屏  F","",full);
            screen.MouseDoubleClick+=(s,e)=>{if(e.Button==MouseButtons.Left){Toggle();full();}};
            screen.MouseClick+=(s,e)=>{if(e.Button==MouseButtons.Left&&e.Clicks==1)Toggle();};
            poll.Tick+=(s,e)=>Present();
            SizeChanged+=(s,e)=>Arrange();
            field.Resize+=(s,e)=>Arrange();Arrange();
        }
        static Label LabelIn(Control p,float size,Color color){
            var label=new Label{UseMnemonic=false,Font=new Font("Microsoft YaHei UI",size),ForeColor=color,TextAlign=ContentAlignment.MiddleLeft,AutoEllipsis=true};
            p.Controls.Add(label);return label;
        }
        ActionButton KeyButton(Control c,string glyph,string tip,string text,Action action){
            var b=new ActionButton{Glyph=glyph,AccessibleName=tip,Text=text,ForeColor=Color.White,BackColor=c.BackColor,TabStop=true};
            tips.SetToolTip(b,tip);b.Click+=(s,e)=>action();c.Controls.Add(b);return b;
        }
        void Arrange(){
            if(expand==null)return;
            int w=bar.ClientSize.Width;
            name.SetBounds(23,5,Math.Max(20,w-188),45);
            counter.SetBounds(w-160,5,136,45);
            int mid=field.ClientSize.Height/2;
            note.SetBounds(26,mid-78,Math.Max(50,w-52),72);
            hint.SetBounds(26,mid-5,Math.Max(50,w-52),32);
            retry.SetBounds(compatible.Visible?w/2-110:(w-98)/2,mid+38,98,38);compatible.SetBounds(w/2,mid+38,114,38);
            timeline.SetBounds(16,2,Math.Max(12,w-32),27);
            previous.SetBounds(12,39,42,42);play.SetBounds(61,36,48,48);next.SetBounds(115,39,42,42);
            bool wide=w>=730;
            sound.Visible=wide;
            clock.SetBounds(165,38,Math.Max(100,w-165-(wide?332:215)),43);
            expand.SetBounds(w-60,39,42,42);quality.SetBounds(w-165,40,94,40);
            volume.SetBounds(w-(wide?317:212),40,40,40);
            sound.SetBounds(w-272,45,95,30);
        }
        internal static string Stamp(long ms){
            long n=Math.Max(0,ms/1000);
            return (n>=3600?(n/3600)+":":"")+(n/60%60).ToString("00")+":"+(n%60).ToString("00");
        }
        void QualityMenu(){
            if(file==null)return;
            var menu=new ContextMenuStrip{Font=Font};
            foreach(int variant in new[]{0,1080,720,480}){
                int to=variant;
                var item=new ToolStripMenuItem(to==0?"原画直连":to+"p   NAS 兼容转码"){Checked=to==height};
                item.Click+=(s,e)=>{long position=movie==null||movie.Ended?0:movie.Time;LoadVideo(file,to,position);};
                menu.Items.Add(item);
            }
            menu.Closed+=(s,e)=>{if(!IsDisposed)BeginInvoke((Action)menu.Dispose);};
            menu.Show(quality,new Point(0,0),ToolStripDropDownDirection.AboveLeft);
        }
        void Toggle(){
            if(movie==null)return;
            if(movie.Ended||movie.Error){LoadVideo(file,height,0);return;}
            movie.Toggle();Present();
        }
        void Mute(){ChangeVolume(loudness==0?remembered:0);}
        void ChangeVolume(int value){
            loudness=Math.Max(0,Math.Min(100,value));if(loudness!=0)remembered=loudness;
            sound.Set(loudness/100.0);
            volume.Symbol(loudness==0?"\uE74F":"\uE767");
            if(movie!=null)movie.Volume(loudness);
        }
        internal void FullIcon(bool expanded){expand.Symbol(expanded?"\uE73F":"\uE740");}
        internal bool HandleKey(Keys key,bool ctrl){
            switch(key){
                case Keys.Space:Toggle();break;
                case Keys.M:Mute();break;
                case Keys.F:case Keys.F11:full();break;
                case Keys.Left:case Keys.Right:
                    int sign=key==Keys.Left?-1:1;
                    if(ctrl)step(sign);
                    else if(movie!=null)movie.Seek(movie.Time+10000*sign);
                    break;
                case Keys.Up:case Keys.Down:ChangeVolume(loudness+(key==Keys.Up?5:-5));break;
                default:return false;
            }
            return true;
        }
        internal Task Detach(){
            serial++;poll.Stop();
            var old=movie;movie=null;
            if(old!=null)drain=old.Stop();
            return drain;
        }
        internal void ShowVideo(Entry entry,int index,int total){
            name.Text=entry.Name;counter.Text="NAS   ·   "+(index+1)+" / "+total;
            previous.Enabled=index>0;next.Enabled=index+1<total;
            LoadVideo(entry,0,0);
        }
        async void LoadVideo(Entry item,int selected,long start){
            if(item==null||IsDisposed)return;
            Task prior=Detach();int ticket=serial;
            file=item;height=selected;
            screen.Visible=false;
            quality.Text=(selected==0?"原画":selected+"p")+"  ▾";
            clock.Text="00:00  /  --:--";timeline.Set(0);timeline.Enabled=false;
            play.Enabled=false;play.Symbol("\uE768");
            note.Visible=hint.Visible=true;note.Text="正在打开视频…";
            hint.Text=height==0?"原画直连  ·  按需读取":"首次转码需要在 NAS 上处理完整视频";
            retry.Visible=compatible.Visible=false;
            try{
                await prior;
                if(ticket!=serial||IsDisposed)return;
                movie=new Movie(api,file,height,screen.Handle,loudness,start);
                poll.Start();Present();
            }catch(Exception ex){if(ticket==serial&&!IsDisposed){note.Text=ex.Message;retry.Visible=true;}}
        }
        void Present(){
            if(movie==null)return;
            string message=movie.Message;
            bool done=movie.Ended,failed=movie.Error,video=message.Length==0&&!done&&!failed;
            if(screen.Visible!=video)screen.Visible=video;
            note.Visible=hint.Visible=!video;
            play.Enabled=video||done||failed||movie.Paused;
            play.Symbol(done||failed||movie.Paused?"\uE768":"\uE769");
            if(!video){
                note.Text=message;
                hint.Text=done?"空格重播  ·  Ctrl + → 下一项":failed?"可以重试，或切换右下角的画质选项。":height==0?"原画直连  ·  按需读取":"兼容转码  ·  由 NAS 准备视频";
            }
            retry.Visible=failed||done;
            compatible.Visible=failed&&height!=720;
            retry.Text=done?"重新播放":"重试";
            if(done||failed)retry.Left=compatible.Visible?field.Width/2-110:(field.Width-retry.Width)/2;
            long length=movie.Length;
            timeline.Enabled=length>0&&!failed;
            if(!timeline.Dragging)timeline.Set(length>0?movie.Time/(double)length:0);
            clock.Text=Stamp(timeline.Dragging?(long)(length*timeline.Value):movie.Time)+"  /  "+(length>0?Stamp(length):"--:--");
            if(done||failed)poll.Stop();
        }
        protected override void Dispose(bool disposing){
            if(disposing){poll.Dispose();tips.Dispose();}
            base.Dispose(disposing);
        }
    }
}
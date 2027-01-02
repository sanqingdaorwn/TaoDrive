using System;
using System.IO;
using System.Text;
using System.Linq;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Threading;
using System.Threading.Tasks;
using System.Net;
using System.Windows.Forms;

[assembly: System.Reflection.AssemblyVersion("0.9.17.0")]
[assembly: System.Reflection.AssemblyFileVersion("0.9.17.0")]
[assembly: System.Reflection.AssemblyProduct("桃夭云盘 Windows 客户端")]

namespace TaoClient {
    sealed class LibraryList : ListView {
        public LibraryList(){DoubleBuffered=true;}
        [System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential)]
        struct ItemState {
            public uint mask;
            public int index,subItem;
            public uint state,stateMask;
            public IntPtr text;
            public int textLength,image;
            public IntPtr param;
            public int indent,group;
            public uint columns;
            public IntPtr columnData,formats;
            public int groupIndex;
        }
        [System.Runtime.InteropServices.DllImport("user32.dll")]
        static extern IntPtr SendMessage(IntPtr window,int message,IntPtr index,ref ItemState state);
        public void SelectEveryRow(){
            var data=new ItemState{state=2,stateMask=2};
            SendMessage(Handle,0x1000+43,new IntPtr(-1),ref data);
        }
    }
    public sealed partial class ClientWindow : Form {
        static readonly Color Forest=Color.FromArgb(18,55,50),Mint=Color.FromArgb(0,108,86),
          Light=Color.FromArgb(229,244,237),Paper=Color.FromArgb(243,245,246),
          Ink=Color.FromArgb(24,51,47),Muted=Color.FromArgb(83,102,98),Accent=Color.FromArgb(255,182,148);
        static readonly string[] Sections={"全部文件","图片","视频","音频","其他文件","回收站","NAS 归档"};
        static readonly string[] Types={"","photo","video","audio","file","trash"};
        readonly Button[] nav=new Button[7];
        readonly LibraryList grid=new LibraryList();
        readonly List<Connection> accounts=new List<Connection>();
        readonly Button picker;
        readonly TextBox query=new TextBox();
        readonly ProgressBar meter=new ProgressBar();
        Label title,subtitle,hint,status,selection;
        Button retry,add,forget,send,get,preview,rename,trash,refresh,stop;
        DriveApi api;
        Snapshot snapshot;
        Entry[] rows=new Entry[0];
        int tab=FoldersTab,sortColumn=3;
        bool descending=true,selecting;
        const string Version=WindowsRelease.Current;
        readonly System.Windows.Forms.Timer typing=new System.Windows.Forms.Timer{Interval=200};
        CancellationTokenSource work;
        public ClientWindow(){
            Text="桃夭云盘  ·  电脑客户端  "+Version;
            Icon=Icon.ExtractAssociatedIcon(Application.ExecutablePath);
            StartPosition=FormStartPosition.CenterScreen;
            Font=new Font("Microsoft YaHei UI",10);
            AutoScaleMode=AutoScaleMode.Dpi;AutoScaleDimensions=new SizeF(96,96);
            ClientSize=new Size(1050,680);MinimumSize=new Size(990,680);BackColor=Paper;ForeColor=Ink;
            var rail=PanelAt(this,0,0,213,680,Forest);rail.Anchor=AnchorStyles.Left|AnchorStyles.Top|AnchorStyles.Bottom;
            rail.Paint+=(s,e)=>{
                e.Graphics.SmoothingMode=SmoothingMode.AntiAlias;
                using(var peach=new SolidBrush(Accent)){
                    e.Graphics.FillEllipse(peach,25,31,26,25);e.Graphics.FillEllipse(peach,36,31,24,25);
                    e.Graphics.FillPolygon(peach,new[]{new Point(28,51),new Point(43,61),new Point(57,50)});
                    using(var arrow=new Pen(Forest,2.6f)){
                        e.Graphics.DrawLines(arrow,new[]{new Point(36,45),new Point(43,38),new Point(50,45)});
                        e.Graphics.DrawLine(arrow,43,38,43,53);
                    }
                }
                using(var leaf=new SolidBrush(Color.FromArgb(145,209,170)))
                    e.Graphics.FillClosedCurve(leaf,new[]{new Point(42,29),new Point(48,21),new Point(61,20),new Point(54,28)});
            };
            LabelAt(rail,"桃夭云盘",70,16,133,49,17,Color.White,true);
            LabelAt(rail,"当前用户",23,91,158,25,9,Color.FromArgb(163,202,186),false);
            picker=ButtonAt(rail,"尚未连接",22,121,169,34,PickAccount,false);
            picker.TextAlign=ContentAlignment.MiddleLeft;picker.BackColor=Color.White;picker.AutoEllipsis=true;
            add=ButtonAt(rail,"＋ 连接用户",22,160,110,34,PairDialog,false);
            forget=ButtonAt(rail,"移除",137,160,54,34,Forget,false);
            foreach(Button b in new[]{add,forget}){b.BackColor=Color.FromArgb(32,84,72);b.ForeColor=Color.White;b.Font=new Font(Font.FontFamily,9);}
            for(int pos=0;pos<7;pos++){
                int i=(pos+FoldersTab)%7,k=i;
                var b=nav[i]=ButtonAt(rail,"    "+Sections[i],15,214+44*pos+(i==5?9:0),183,39,()=>SetSection(k),false);
                b.TextAlign=ContentAlignment.MiddleLeft;b.FlatAppearance.MouseOverBackColor=Color.FromArgb(42,104,88);
            }
            UpdateButton(rail);
            var bottom=LabelAt(rail,"TaoDrive   /   "+Version,25,622,176,27,10,Color.FromArgb(151,193,178),false);
            bottom.Anchor=AnchorStyles.Left|AnchorStyles.Bottom;
            title=LabelAt(this,"全部文件",244,20,332,47,20,Ink,true);
            subtitle=LabelAt(this,"",247,70,767,26,10,Muted,false);
            subtitle.Anchor=AnchorStyles.Left|AnchorStyles.Right|AnchorStyles.Top;
            var search=PanelAt(this,716,27,301,38,Color.White);search.Anchor=AnchorStyles.Top|AnchorStyles.Right;
            LabelAt(search,"搜索",12,1,43,35,10,Muted,false);
            query.AccessibleName="搜索归档文件";query.SetBounds(60,8,228,26);
            query.Enter+=(s,e)=>search.Invalidate();query.Leave+=(s,e)=>search.Invalidate();
            search.Paint+=(s,e)=>{if(query.Focused)using(var pen=new Pen(Mint,2))e.Graphics.DrawRectangle(pen,1,1,search.Width-3,search.Height-3);};query.BorderStyle=BorderStyle.None;search.Controls.Add(query);
            query.TextChanged+=(s,e)=>{typing.Stop();typing.Start();};
            typing.Tick+=(s,e)=>{typing.Stop();if(work==null)Filter();};
            FormClosed+=(s,e)=>{typing.Dispose();if(grid.SmallImageList!=null)grid.SmallImageList.Dispose();};
            chooseFolder=ButtonAt(this,"上传文件夹",248,106,116,38,ChooseFolder,true);
            send=ButtonAt(this,"上传文件",371,106,94,38,ChooseFiles,false);
            get=ButtonAt(this,"下载到…",472,106,89,38,Download,false);
            preview=ButtonAt(this,"预览",568,106,72,38,OpenRow,false);
            rename=ButtonAt(this,"重命名",647,106,81,38,Rename,false);
            trash=ButtonAt(this,"移入回收站",735,106,112,38,Change,false);
            refresh=ButtonAt(this,"刷新",932,106,85,38,RefreshData,false);
            refresh.Anchor=AnchorStyles.Top|AnchorStyles.Right;
            home=ButtonAt(this,"根目录",248,157,78,33,()=>Go(""),false);
            up=ButtonAt(this,"上一级",332,157,78,33,GoUp,false);
            crumb=ButtonAt(this,"",416,157,601,33,ShowAncestors,false);
            crumb.TextAlign=ContentAlignment.MiddleLeft;crumb.AutoEllipsis=true;crumb.UseMnemonic=false;
            crumb.BackColor=Color.White;crumb.Anchor=AnchorStyles.Top|AnchorStyles.Left|AnchorStyles.Right;
            grid.SetBounds(248,201,769,356);grid.Anchor=AnchorStyles.Top|AnchorStyles.Left|AnchorStyles.Right|AnchorStyles.Bottom;
            grid.AccessibleName="归档文件列表";grid.View=View.Details;grid.FullRowSelect=true;grid.MultiSelect=true;grid.HideSelection=false;grid.BorderStyle=BorderStyle.None;
            grid.VirtualMode=true;grid.ForeColor=Ink;grid.HeaderStyle=ColumnHeaderStyle.Clickable;
            grid.ColumnClick+=(s,e)=>{
                if(work!=null)return;
                descending=sortColumn==e.Column?!descending:e.Column==2||e.Column==3;
                sortColumn=e.Column;Filter(true,false);
            };
            grid.Columns.Add("文件名",280);grid.Columns.Add("类型",81);grid.Columns.Add("大小",96,HorizontalAlignment.Right);grid.Columns.Add("媒体时间",161);
            grid.Columns.Add("来源目录",149);grid.ShowItemToolTips=true;grid.SmallImageList=RowImages();
            grid.RetrieveVirtualItem+=(s,e)=>{
                if(e.ItemIndex>=rows.Length){e.Item=new ListViewItem("");return;}
                e.Item=Describe(rows[e.ItemIndex],e.ItemIndex);
            };
            Action fitName=()=>{int available=grid.ClientSize.Width-16;
                for(int i=1;i<grid.Columns.Count;i++)available-=grid.Columns[i].Width;
                grid.Columns[0].Width=Math.Max(150,available);};
            grid.Resize+=(s,e)=>fitName();Shown+=(s,e)=>fitName();
            grid.SelectedIndexChanged+=(s,e)=>{if(!selecting)Actions();};
            grid.VirtualItemsSelectionRangeChanged+=(s,e)=>{if(!selecting)Actions();};
            grid.MouseDoubleClick+=(s,e)=>{if(e.Button==MouseButtons.Left&&grid.GetItemAt(e.X,e.Y)!=null)OpenRow();};
            grid.KeyDown+=ListKeys;
            Controls.Add(grid);
            hint=LabelAt(this,"",248,241,769,303,12,Muted,false);hint.TextAlign=ContentAlignment.MiddleCenter;
            hint.Anchor=grid.Anchor;hint.BackColor=Color.White;hint.BringToFront();
            selection=LabelAt(this,"",249,563,760,27,9,Muted,false);
            selection.Anchor=AnchorStyles.Left|AnchorStyles.Bottom|AnchorStyles.Right;
            var foot=PanelAt(this,248,599,769,58,Color.White);foot.Anchor=AnchorStyles.Left|AnchorStyles.Bottom|AnchorStyles.Right;
            status=LabelAt(foot,"",14,6,610,39,10,Mint,false);status.Anchor=AnchorStyles.Top|AnchorStyles.Left|AnchorStyles.Right;
            stop=ButtonAt(foot,"停止",672,8,82,35,()=>{if(work!=null)work.Cancel();},false);stop.Anchor=AnchorStyles.Top|AnchorStyles.Right;
            retry=ButtonAt(foot,"重试失败项",634,8,120,35,Retry,false);retry.Anchor=stop.Anchor;meter.SetBounds(0,53,769,5);meter.Anchor=AnchorStyles.Left|AnchorStyles.Right|AnchorStyles.Bottom;meter.Maximum=1000;foot.Controls.Add(meter);
            AllowDrop=true;
            DragEnter+=(s,e)=>e.Effect=send.Enabled&&e.Data.GetDataPresent(DataFormats.FileDrop)?DragDropEffects.Copy:DragDropEffects.None;
            DragDrop+=(s,e)=>{
                if(!send.Enabled)return;
                string[] paths=e.Data.GetData(DataFormats.FileDrop) as string[];
                if(paths==null||paths.Length==0)return;
                PlanSelection(paths);
            };
            FormClosing+=(s,e)=>{if(work!=null&&e.CloseReason==CloseReason.UserClosing){e.Cancel=true;work.Cancel();status.Text="正在停止任务，请稍后关闭。";}};
            Filter();
            Shown+=(s,e)=>{
                try{accounts.AddRange(Profiles.Load());}
                catch(Exception x){Notice(x.Message,true);}
                if(accounts.Count>0)Switch(accounts[0]);
                else PairDialog();
            };
        }
        static Panel PanelAt(Control p,int x,int y,int w,int h,Color color){
            var v=new Panel{Bounds=new Rectangle(x,y,w,h),BackColor=color};p.Controls.Add(v);return v;
        }
        static Label LabelAt(Control p,string text,int x,int y,int w,int h,int size,Color color,bool bold){
            var l=new Label{Bounds=new Rectangle(x,y,w,h),Font=new Font("Microsoft YaHei UI",size,bold?FontStyle.Bold:FontStyle.Regular),
                ForeColor=color,Text=text,TextAlign=ContentAlignment.MiddleLeft,AutoEllipsis=true,UseMnemonic=false};p.Controls.Add(l);return l;
        }
        static Button ButtonAt(Control p,string text,int x,int y,int w,int h,Action click,bool primary){
            var b=new Button{Text=text,Bounds=new Rectangle(x,y,w,h),FlatStyle=FlatStyle.Flat,Cursor=Cursors.Hand,
                BackColor=primary?Mint:Light,ForeColor=primary?Color.White:Mint};
            if(SystemInformation.HighContrast){b.FlatStyle=FlatStyle.System;b.UseVisualStyleBackColor=true;}
            else {
                b.FlatAppearance.BorderSize=0;
                b.Enter+=(s,e)=>{b.FlatAppearance.BorderSize=2;b.FlatAppearance.BorderColor=b.ForeColor;};
                b.Leave+=(s,e)=>b.FlatAppearance.BorderSize=0;
            }
            b.Click+=(s,e)=>click();p.Controls.Add(b);return b;
        }
        static string Date(long ms){
            try{return new DateTime(1970,1,1,0,0,0,DateTimeKind.Utc).AddMilliseconds(ms).ToLocalTime().ToString("yyyy-MM-dd  HH:mm");}
            catch(ArgumentOutOfRangeException){return "—";}
        }
        static string Bytes(long n){
            double v=n;int i=0;while(v>=1024&&i<4){i++;v/=1024;}
            return v.ToString(i==0?"0":"0.##")+" "+new[]{"B","KB","MB","GB","TB"}[i];
        }
        void Notice(string msg,bool error=false){status.Text=msg;status.ForeColor=error?Color.Firebrick:Mint;}
        Entry[] Selected(){return grid.SelectedIndices.Cast<int>().Where(i=>i<rows.Length).Select(i=>rows[i]).ToArray();}
        void Actions(){
            bool idle=work==null,connected=idle&&api!=null;
            retry.Text=retryPaths==null?"重试失败项":"重试上传";
            retry.Visible=idle&&(retryPaths!=null||(pending!=null&&pending.Owner==api));stop.Visible=!idle;meter.Visible=!idle;
            picker.Enabled=add.Enabled=idle;forget.Enabled=refresh.Enabled=connected;
            updates.Enabled=connected;
            query.Enabled=idle;grid.Enabled=idle;
            foreach(var b in nav)b.Enabled=idle;
            chooseFolder.Enabled=send.Enabled=connected&&tab!=5;
            ShowPath();
            int n=grid.SelectedIndices.Count;
            bool one=n==1&&grid.SelectedIndices[0]<rows.Length;
            Entry row=one?rows[grid.SelectedIndices[0]]:null;
            bool folders=false,aliases=false,documents=false;
            if(n>0&&inFolders){
                foreach(int index in grid.SelectedIndices){
                    if(index>=rows.Length)continue;
                    if(rows[index].Directory){folders=true;break;}
                    if(rows[index].Virtual)aliases=true;
                }
            }
            if(n>0&&!inFolders&&tab!=5&&archive!=null&&archive.Documents.Count>0)
                documents=grid.SelectedIndices.Cast<int>().Any(j=>j<rows.Length&&archive.Documents.Contains(rows[j].ID));
            bool files=connected&&n>0&&!folders;
            trash.Text=tab==5?"还原文件":"移入回收站";
            trash.Enabled=files&&!aliases&&!documents;
            get.Enabled=files&&tab!=5;
            rename.Enabled=files&&tab!=5&&one&&!aliases&&!documents;
            preview.Text=one&&row.Directory?"打开":"预览";
            preview.Enabled=connected&&one&&(row.Directory||(row.Size>0&&(row.Kind=="photo"||row.Kind=="video")));
            selection.Text=folders?"双击文件夹或按 Enter 打开，按退格键返回上一级。":documents?"目录记录保存了空目录和原始名称，请与归档一起保留。":
                n>0?"已选 "+n+" 项"+(aliases?"  ·  原名由目录记录保存，可直接下载。":""):tab==5?"回收站保留 30 天，过期后无法从这里还原。":
                "从资源管理器拖入多个文件夹，或点击「上传文件夹」。双击进入目录，退格返回。";
        }
        Entry[] Ordered(IEnumerable<Entry> items){
            Func<Entry,string> label=x=>sortColumn==1?x.Kind:sortColumn==4?(inFolders?x.PathLabel:String.Join("/",x.Folders??new string[0])):x.Name;
            Func<Entry,long> number=x=>sortColumn==2?x.Size:tab==5?x.ExpiresAt:x.DisplayTime;
            IOrderedEnumerable<Entry> sorted;
            if(sortColumn==2||sortColumn==3)sorted=descending?items.OrderByDescending(number):items.OrderBy(number);
            else sorted=descending?items.OrderByDescending(label,StringComparer.CurrentCultureIgnoreCase):items.OrderBy(label,StringComparer.CurrentCultureIgnoreCase);
            return sorted.ThenBy(x=>x.ID,StringComparer.Ordinal).ToArray();
        }
        void Filter(bool preserve=false,bool restoreTop=true){
            typing.Stop();
            var selected=preserve?new HashSet<string>(Selected().Select(v=>v.RowKey)):null;
            int top=restoreTop&&preserve&&rows.Length>0&&grid.IsHandleCreated&&grid.TopItem!=null?grid.TopItem.Index:-1;
            string anchor=top>=0&&top<rows.Length?rows[top].RowKey:null;
            string q=query.Text.Trim();
            for(int i=0;i<nav.Length;i++){
                nav[i].BackColor=tab==i?Color.FromArgb(39,101,85):Forest;
                nav[i].ForeColor=tab==i?Color.White:Color.FromArgb(194,222,212);
            }
            title.Text=Sections[tab];
            selecting=true;grid.BeginUpdate();
            try{
            grid.SelectedIndices.Clear();grid.VirtualListSize=0;
            ShowPath();
            rows=VisibleEntries(q);
            var titles=new[]{"文件名","类型","大小",tab==5?"到期时间":"媒体时间",inFolders?"内容 / 所在目录":"来源目录"};
            for(int i=0;i<titles.Length;i++)grid.Columns[i].Text=titles[i]+(sortColumn==i?(descending?" ↓":" ↑"):"");
            grid.VirtualListSize=rows.Length;
            if(selected!=null&&selected.Count>0){
                if(rows.Length==selected.Count&&rows.All(x=>selected.Contains(x.RowKey)))grid.SelectEveryRow();
                else for(int i=0;i<rows.Length;i++)if(selected.Contains(rows[i].RowKey))grid.SelectedIndices.Add(i);
            }
            }finally{grid.EndUpdate();selecting=false;}
            if(rows.Length>0&&anchor!=null){
                int target=Array.FindIndex(rows,x=>x.RowKey==anchor);
                if(target<0)target=Math.Min(top,rows.Length-1);
                grid.TopItem=grid.Items[target];
            }
            grid.Invalidate();
            int folderCount=rows.Count(x=>x.Directory);
            string counts=inFolders?folderCount.ToString("N0")+" 个文件夹  ·  "+(rows.Length-folderCount).ToString("N0")+" 个文件":rows.Length.ToString("N0")+" 项";
            subtitle.Text=api==null?"在左侧连接你的个人文件库":api.Account.ToString()+"  /  "+counts+(inFolders&&q!=""?"":"    ·    "+Bytes(rows.Sum(x=>x.Size)))+(archive!=null&&archive.Unreadable>0?"    部分目录记录未载入，请刷新":"");
            hint.Visible=rows.Length==0;
            hint.Text=api==null?"点击「连接用户」，粘贴管理中心生成的配对串。":snapshot==null?"等待载入文件列表":q!=""?"没有匹配的名称或目录":tab==5?"回收站为空":"这里还没有文件\r\n\r\n可以拖入文件或文件夹，或点击上方「上传文件夹」。";
            Actions();
        }
        void PickAccount(){
            if(accounts.Count==0){PairDialog();return;}
            var menu=new ContextMenuStrip{Font=Font};
            foreach(var account in accounts){
                var target=account;
                var item=new ToolStripMenuItem(account.ToString()){Checked=api!=null&&api.Account==account};
                item.Click+=(s,e)=>Switch(target);menu.Items.Add(item);
            }
            menu.Closed+=(s,e)=>BeginInvoke((Action)menu.Dispose);
            menu.Show(picker,0,picker.Height);
        }
        void Switch(Connection c){
            if(work!=null)return;ForgetUpdate();pending=null;picker.Text=c==null?"尚未连接":" ▾  "+c.ToString();
            api=c==null?null:new DriveApi(c);snapshot=null;archive=null;retryPaths=null;tab=FoldersTab;currentPath="";query.Clear();Filter();Notice("");
            if(api!=null)RefreshData();
        }
        void Forget(){
            if(api==null||work!=null)return;
            var c=api.Account;
            if(MessageBox.Show(this,"从这台电脑移除「"+c.ToString()+"」的连接？NAS 文件保留。若要撤销设备，请在服务端用户管理中操作。","移除连接",MessageBoxButtons.YesNo,MessageBoxIcon.Question,MessageBoxDefaultButton.Button2)!=DialogResult.Yes)return;
            try{Profiles.Remove(c);}catch(Exception e){Notice(e.Message,true);return;}
            accounts.Remove(c);Switch(accounts.FirstOrDefault());
        }
        void PairDialog(){
            if(work!=null)return;
            using(var f=new Form{ClientSize=new Size(570,380),Text="连接用户",BackColor=Color.White,Font=Font,ForeColor=Ink,
                     StartPosition=FormStartPosition.CenterParent,FormBorderStyle=FormBorderStyle.FixedDialog,MaximizeBox=false,MinimizeBox=false}){
                LabelAt(f,"连接到桃夭云盘",27,17,500,47,17,Ink,true);
                LabelAt(f,"请管理员打开 TaoDesk → 用户管理，选中你的账号并生成配对码。\r\n将配对页面上的完整配对串粘贴到下方，仅使用可信来源的配对串。",30,68,518,55,10,Muted,false);
                var input=new TextBox{Bounds=new Rectangle(31,135,508,112),Font=new Font("Consolas",10),Multiline=true,MaxLength=8192,ScrollBars=ScrollBars.Vertical};
                f.Controls.Add(input);
                var remember=new CheckBox{Bounds=new Rectangle(31,253,512,30),Text="在当前 Windows 用户下记住连接",Checked=true};
                f.Controls.Add(remember);
                var error=LabelAt(f,"",30,284,515,28,9,Color.Firebrick,false);
                var cancel=ButtonAt(f,"取消",320,323,100,38,()=>f.Close(),false);
                DriveApi result=null;
                Button ok=ButtonAt(f,"连接",433,323,105,38,()=>{},true);
                CancellationTokenSource pairing=null;
                f.FormClosing+=(s,e)=>{if(pairing!=null){e.Cancel=true;pairing.Cancel();}};
                ok.Click+=async(s,e)=>{
                    if(pairing!=null)return;
                    pairing=new CancellationTokenSource();input.Enabled=ok.Enabled=remember.Enabled=false;error.Text="正在验证服务器证书…";error.ForeColor=Mint;
                    try{
                        var c=DriveApi.ReadCode(input.Text);
                        var candidate=new DriveApi(c);
                        await Task.Run(()=>candidate.Pair(pairing.Token));
                        result=candidate;
                        try{if(remember.Checked)Profiles.Save(c);else Profiles.Remove(c);}
                        catch(Exception ex){MessageBox.Show(f,"已连接，但本地凭据保存失败。"+ex.Message);}
                    }catch(Exception ex){error.Text=pairing.IsCancellationRequested?"已停止。配对码如已失效，请重新生成。":ex.Message;error.ForeColor=Color.Firebrick;}
                    finally{pairing.Dispose();pairing=null;input.Enabled=ok.Enabled=remember.Enabled=true;}
                    if(result!=null)f.Close();
                };
                f.AcceptButton=ok;f.CancelButton=cancel;f.ShowDialog(this);
                if(result==null)return;
                accounts.RemoveAll(x=>x.Identity==result.Account.Identity);
                accounts.Add(result.Account);Switch(result.Account);
            }
        }
        async void Run(string label,Func<CancellationToken,string> job,bool reload){
            if(work!=null||api==null)return;
            if(typing.Enabled)Filter();
            work=new CancellationTokenSource();
            var ct=work.Token;
            meter.Value=0;Actions();Notice(label);
            try{
                string msg=await Task.Run(()=>job(ct));
                if(reload){
                    Notice("正在更新文件列表…");
                    var data=await Task.Run(()=>api.Browse(ct));
                    var tree=await Task.Run(()=>new ArchiveTree(api,data,ct));
                    snapshot=data;archive=tree;AutomaticUpdate();
                    Filter(true);
                }
                Notice(msg,pending!=null&&pending.Error!=null&&msg.Contains("失败"));
            }catch(Exception e){
                if(e is ApiFailure&&(((ApiFailure)e).Code==401||((ApiFailure)e).Code==403)){pending=null;retryPaths=null;snapshot=null;archive=null;Filter();}
                string info=ct.IsCancellationRequested?"已停止，已完成的文件保留。请刷新查看最新状态。":e.Message;
                Notice(info,true);
            }finally{work.Dispose();work=null;Actions();}
        }
        void RefreshData(){Run("读取文件列表…",ct=>"已连接  ·  文件列表已刷新",true);}
        Action<string,long,long> Progress(string name,int index,int count){
            var active=work;
            var watch=System.Diagnostics.Stopwatch.StartNew();
            long before=0;
            string lastStage="";
            double speed=0;
            return (stage,n,total)=>{
                if(lastStage!=stage||n<before){lastStage=stage;before=n;speed=0;watch.Restart();}
                if(watch.ElapsedMilliseconds<180&&n!=total)return;
                if(watch.ElapsedMilliseconds>=180){
                    double measured=(n-before)*1000.0/watch.ElapsedMilliseconds;
                    speed=speed==0?measured:speed*.65+measured*.35;
                }
                before=n;watch.Restart();
                string rate=speed>0&&(stage=="上传"||stage=="下载"||stage=="复核本机")?"    "+Bytes((long)speed)+"/s":"";
                BeginInvoke((Action)(()=>{
                    if(active!=work)return;
                    double part=(double)n/Math.Max(1,total);
                    double segment=stage=="计算摘要"?part*0.33:stage=="上传"?0.33+part*0.65:stage=="下载"?part*.9:stage=="核对下载"?.90+part*.10:part;
                    meter.Value=Math.Max(0,Math.Min(1000,(int)(1000*(index+segment)/count)));
                    Notice(stage+"  "+(index+1)+" / "+count+"    "+part.ToString("P0")+rate+"    "+name);
                }));
            };
        }
        void ChooseFiles(){
            using(var d=new OpenFileDialog{Title="选择上传的文件",Multiselect=true,CheckFileExists=true,RestoreDirectory=true}){
                if(d.ShowDialog(this)==DialogResult.OK)PlanSelection(d.FileNames);
            }
        }
        sealed class Transfer {
            internal string PathName;
            internal Entry Remote;
        }
        sealed class Batch {
            internal DriveApi Owner;
            internal string Destination,Error;
            internal Queue<Transfer> Items=new Queue<Transfer>();
        }
        Batch pending;
        void Retry(){
            if(work!=null)return;
            if(retryPaths!=null){PlanSelection(retryPaths);return;}
            if(pending!=null&&pending.Owner==api)ProcessBatch(pending);
        }
        void Download(){
            var files=Selected();
            using(var d=new FolderBrowserDialog{Description="选择保存目录。再次下载到同一目录可续传，同名文件自动另存。"}){
                if(d.ShowDialog(this)!=DialogResult.OK)return;
                var batch=new Batch{Owner=api,Destination=d.SelectedPath};
                foreach(var file in files)batch.Items.Enqueue(new Transfer{Remote=file,PathName=file.Name});
                ProcessBatch(batch);
            }
        }
        void ProcessBatch(Batch batch){
            if(work!=null||api!=batch.Owner)return;
            if((retryPaths!=null||(pending!=null&&pending!=batch))&&MessageBox.Show(this,"新传输将替换之前的重试列表，继续吗？","开始传输",MessageBoxButtons.YesNo)!=DialogResult.Yes)return;
            retryPaths=null;
            pending=batch;
            Run("开始下载…",ct=>{
                batch.Error=null;
                var failures=new Queue<Transfer>();
                int done=0;
                string saved="";
                try{
                    while(batch.Items.Count>0){
                        ct.ThrowIfCancellationRequested();
                        var item=batch.Items.Peek();
                        try{
                            var progress=Progress(Path.GetFileName(item.PathName),done+failures.Count,done+failures.Count+batch.Items.Count);
                            saved=batch.Owner.Download(item.Remote,batch.Destination,progress,ct);
                            done++;
                        }catch(Exception ex){
                            ct.ThrowIfCancellationRequested();
                            var failure=ex as ApiFailure;
                            if(failure!=null&&(failure.Code==401||failure.Code==403))throw;
                            if(batch.Error==null)batch.Error=Path.GetFileName(item.PathName)+"  "+ex.Message;
                            failures.Enqueue(item);
                        }
                        batch.Items.Dequeue();
                    }
                }finally{
                    foreach(var failed in failures)batch.Items.Enqueue(failed);
                    if(batch.Items.Count==0)pending=null;
                }
                string summary="下载成功 "+done+" 个文件";
                if(failures.Count>0)return summary+"，失败 "+failures.Count+" 项  ·  "+batch.Error;
                return summary+"  ·  "+(done==1?saved:batch.Destination);
            },false);
        }
        void Rename(){
            var row=Selected().Single();
            using(var f=new Form{Text="重命名",StartPosition=FormStartPosition.CenterParent,ClientSize=new Size(465,132),BackColor=Color.White,Font=Font,FormBorderStyle=FormBorderStyle.FixedDialog,MaximizeBox=false,MinimizeBox=false}){
                var field=new TextBox{Text=row.Name,Bounds=new Rectangle(23,23,418,30),MaxLength=200};f.Controls.Add(field);
                f.AcceptButton=ButtonAt(f,"保存",335,72,105,36,()=>{
                    string s=field.Text.Trim();
                    if(s==""||s!=DriveApi.SafeName(s)||s.Contains("..")||Encoding.UTF8.GetByteCount(s)>220){MessageBox.Show(f,"文件名过长或包含无效字符。");return;}
                    f.DialogResult=DialogResult.OK;
                },true);
                if(f.ShowDialog(this)!=DialogResult.OK)return;
                string name=field.Text.Trim();
                Run("正在改名…",ct=>{api.Rename(row,name,ct);return "已重命名为 "+name;},true);
            }
        }
        void Change(){
            var files=Selected().GroupBy(x=>x.ID).Select(g=>g.First()).ToArray();bool restore=tab==5;
            string msg=restore?"将所选 "+files.Length+" 项还原到当前用户库？":"将所选 "+files.Length+" 项移入「"+api.Account.ToString()+"」的回收站？同一原件所在的所有分类都会受影响，保留 30 天。";
            if(MessageBox.Show(this,msg,trash.Text,MessageBoxButtons.YesNo,MessageBoxIcon.Question,MessageBoxDefaultButton.Button2)!=DialogResult.Yes)return;
            Run("正在处理…",ct=>{api.Change(files,restore,ct);return (restore?"已还原 ":"已移入回收站 ")+files.Length+" 项";},true);
        }
        void Preview(){
            if(work!=null||api==null)return;
            var row=Selected().Single();
            var media=rows.Where(x=>x.Size>0&&(x.Kind=="photo"||x.Kind=="video")).ToArray();
            using(var viewer=new PhotoViewer(api,media,Array.IndexOf(media,row))){
                viewer.ShowDialog(this);
                var current=viewer.Current;
                int index=Array.IndexOf(rows,current);
                if(index>=0&&current!=row){
                    grid.SelectedIndices.Clear();grid.SelectedIndices.Add(index);grid.EnsureVisible(index);
                }
            }
        }
        [STAThread] public static void Main(){
            ServicePointManager.SecurityProtocol=SecurityProtocolType.Tls12;
            ServicePointManager.Expect100Continue=false;
            Application.EnableVisualStyles();Application.SetCompatibleTextRenderingDefault(false);
            using(var active=new Mutex(false,@"Local\TaoDrive_Windows_Client_09")){
                Application.Run(new ClientWindow());
                GC.KeepAlive(active);
            }
        }
    }
}


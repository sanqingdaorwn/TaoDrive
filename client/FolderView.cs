using System;
using System.IO;
using System.Linq;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace TaoClient {
    public sealed partial class ClientWindow {
        const int FoldersTab=6;
        string currentPath="";
        Button home,up,crumb,chooseFolder;
        ArchiveTree archive;
        string[] retryPaths;
        bool inFolders { get{return tab==FoldersTab;} }
        void SetSection(int n){
            int from=tab==FoldersTab?0:tab+1,to=n==FoldersTab?0:n+1;
            if(from==to&&query.Text==""&&(!inFolders||currentPath==""))return;
            SwapView(()=>{
                if(n==FoldersTab&&inFolders)currentPath="";
                tab=n;query.Clear();Filter();
            },to>=from?1:-1);
        }
        void Go(string path,bool selectChild=false){
            if(work!=null||archive==null||!archive.HasDirectory(path))return;
            string oldPath=currentPath;
            SwapView(()=>{currentPath=path;query.Clear();Filter();},path.Length<oldPath.Length?-1:1);
            if(selectChild){
                int i=Array.FindIndex(rows,e=>e.Directory&&e.ID=="dir:"+oldPath);
                if(i>=0){grid.SelectedIndices.Add(i);grid.EnsureVisible(i);grid.Items[i].Focused=true;}
            }
            grid.Focus();
        }
        void GoUp(){
            if(!inFolders||work!=null)return;
            if(query.Text.Length!=0){Go(currentPath);return;}
            if(currentPath.Length>0)Go(ArchiveTree.Parent(currentPath),true);
        }
        void ShowAncestors(){
            if(!inFolders||archive==null)return;
            var menu=new ContextMenuStrip{Font=Font};
            string path="";
            menu.Items.Add("NAS 归档",null,(s,e)=>Go(""));
            foreach(string part in currentPath.Split(new[]{'/'},StringSplitOptions.RemoveEmptyEntries)){
                path=ArchiveTree.Join(path,part);
                string to=path;
                menu.Items.Add("  ↳  "+part.Replace("&","&&"),null,(s,e)=>Go(to));
            }
            menu.Closed+=(s,e)=>BeginInvoke((Action)menu.Dispose);
            menu.Show(crumb,0,crumb.Height);
        }
        void ShowPath(){
            if(archive==null)currentPath="";
            while(currentPath.Length>0&&!archive.HasDirectory(currentPath))currentPath=ArchiveTree.Parent(currentPath);
            home.Enabled=inFolders&&archive!=null&&work==null&&(currentPath!=""||query.Text.Length!=0);
            up.Enabled=home.Enabled;
            crumb.Enabled=work==null&&archive!=null&&inFolders;
            string path=currentPath.Length==0?"根目录":currentPath.Replace("/","   ›   ");
            crumb.Text=inFolders?(query.Text.Trim().Length==0?"":"搜索范围  ·  ")+path:"按类型浏览  /  "+Sections[tab];
            crumb.AccessibleName=inFolders?"当前位置 "+path+"，点击选择上级目录":"当前分类 "+Sections[tab];
        }
        static ImageList RowImages(){
            var images=new ImageList{ImageSize=new Size(30,48),ColorDepth=ColorDepth.Depth32Bit};
            for(int i=0;i<2;i++){
                var image=new Bitmap(30,38);
                using(var g=Graphics.FromImage(image)){
                    g.SmoothingMode=SmoothingMode.AntiAlias;
                    if(i==0){
                        using(var fill=new SolidBrush(Color.FromArgb(211,156,66)))
                            g.FillPolygon(fill,new[]{new Point(3,10),new Point(12,10),new Point(15,13),new Point(27,13),new Point(27,28),new Point(3,28)});
                        using(var face=new SolidBrush(Color.FromArgb(248,196,99)))g.FillRectangle(face,3,15,24,13);
                    }else{
                        using(var fill=new SolidBrush(Light))g.FillRectangle(fill,6,7,17,24);
                        using(var ink=new Pen(Mint,1.35f)){
                            g.DrawPolygon(ink,new[]{new Point(6,7),new Point(17,7),new Point(23,13),new Point(23,31),new Point(6,31)});
                            g.DrawLines(ink,new[]{new Point(17,7),new Point(17,13),new Point(23,13)});
                            g.DrawLine(ink,10,20,19,20);g.DrawLine(ink,10,24,17,24);
                        }
                    }
                }
                images.Images.Add(image);
            }
            return images;
        }
        ListViewItem Describe(Entry f,int i){
            string from=String.Join(" · ",f.Folders??new string[0]);
            string detail=f.Directory?f.FileCount.ToString("N0")+" 个文件":inFolders?(String.IsNullOrEmpty(f.PathLabel)?"根目录":f.PathLabel):from;
            string kind=f.Directory?"文件夹":f.Kind=="file"?"文件":Sections[Array.IndexOf(Types,f.Kind)];
            string name=f.Name;
            var row=new ListViewItem(new[]{name,kind,Bytes(f.Size),Date(tab==5?f.ExpiresAt:f.DisplayTime),detail},f.Directory?0:1);
            row.ToolTipText=inFolders?ArchiveTree.Join(f.PathLabel??"",f.Name)+"\r\n"+(f.Directory?detail:Bytes(f.Size)):name+"\r\n归档于 "+Date(f.When)+"\r\n"+from;
            if(f.Virtual)row.ToolTipText+="\r\n由目录记录还原，可下载。";
            if(!SystemInformation.HighContrast){
                row.BackColor=i%2==0?Color.White:Color.FromArgb(249,251,250);
                row.ForeColor=f.Directory?Mint:Ink;
            }
            return row;
        }
        Entry[] VisibleEntries(string q){
            if(snapshot==null)return new Entry[0];
            Func<string,bool> matches=v=>v!=null&&v.IndexOf(q,StringComparison.CurrentCultureIgnoreCase)>=0;
            if(inFolders){
                if(archive==null)return new Entry[0];
                var shown=q==""?archive.At(currentPath):archive.Under(currentPath).Where(x=>matches(x.Name));
                var part=shown.ToLookup(f=>f.Directory);
                return Ordered(part[true]).Concat(Ordered(part[false])).ToArray();
            }
            return Ordered((tab==5?snapshot.Trash:snapshot.Items).Where(x=>
                (tab==0||tab==5||Types[tab]==x.Kind)&&(q==""||matches(x.Name)||(x.Folders!=null&&x.Folders.Any(matches)))));
        }
        void OpenRow(){
            if(work!=null||api==null)return;
            var items=Selected();
            if(items.Length!=1)return;
            Entry file=items[0];
            if(file.Directory){Go(ArchiveTree.Join(file.PathLabel,file.Name));return;}
            if(preview.Enabled)Preview();else if(get.Enabled)Download();
        }
        void ListKeys(object sender,KeyEventArgs e){
            if(e.Control&&e.KeyCode==Keys.A&&rows.Length>0){grid.SelectEveryRow();Actions();}
            else if(e.KeyCode==Keys.Enter)OpenRow();
            else if(inFolders&&(e.KeyCode==Keys.Back||(e.Alt&&e.KeyCode==Keys.Up)))GoUp();
            else return;
            e.SuppressKeyPress=true;
        }
        void RevealUpload(FolderPlan plan){
            var names=new HashSet<string>(plan.Roots.Select(Path.GetFileName),StringComparer.Ordinal);
            int first=-1;
            selecting=true;grid.BeginUpdate();
            try{
                for(int i=0;i<rows.Length;i++){
                    if(!rows[i].Directory||!names.Contains(rows[i].Name))continue;
                    if(first<0)first=i;
                    grid.SelectedIndices.Add(i);
                }
            }finally{grid.EndUpdate();selecting=false;}
            if(first>=0){grid.EnsureVisible(first);grid.Items[first].Focused=true;}
            Actions();
        }
        void ChooseFolder(){
            using(var d=new FolderBrowserDialog{Description="选择一个要归档的文件夹。也可以从资源管理器拖入多个文件夹。",ShowNewFolderButton=false}){
                if(d.ShowDialog(this)==DialogResult.OK)PlanSelection(new[]{d.SelectedPath});
            }
        }
        bool Review(FolderPlan plan,out bool move){
            move=false;
            using(var f=new Form{Text="上传到 NAS 归档",ClientSize=new Size(618,492),Font=Font,
                FormBorderStyle=FormBorderStyle.FixedDialog,BackColor=Color.White,ForeColor=Ink,
                StartPosition=FormStartPosition.CenterParent,MinimizeBox=false,MaximizeBox=false,ShowInTaskbar=false,
                AutoScaleMode=AutoScaleMode.Dpi,AutoScaleDimensions=new SizeF(96,96)}){
                LabelAt(f,"确认归档范围",26,15,319,42,17,Ink,true);
                LabelAt(f,plan.Files.Count.ToString("N0")+" 个文件  ·  "+Bytes(plan.Total),328,20,261,34,10,Mint,true).TextAlign=ContentAlignment.MiddleRight;
                LabelAt(f,"目标    "+api.Account.ToString()+"    /    NAS 归档根目录",28,59,561,29,10,Muted,false);
                var items=new ListBox{Bounds=new Rectangle(28,101,562,123),BorderStyle=BorderStyle.None,
                    BackColor=Paper,ForeColor=Ink,HorizontalScrollbar=true,IntegralHeight=false,AccessibleName="本次选择的路径和跳过项"};
                foreach(var root in plan.Roots)items.Items.Add("  "+root);
                if(plan.Directories.Count>0)foreach(var keepLocal in plan.Retained)items.Items.Add("  仅上传    "+keepLocal);
                foreach(var skip in plan.Skipped)items.Items.Add("  跳过    "+skip);
                f.Controls.Add(items);
                string counts="共 "+plan.Directories.Count.ToString("N0")+" 个文件夹"+(plan.Hidden>0?"，包含 "+plan.Hidden+" 个隐藏项":"");
                var detail=LabelAt(f,counts+"。同名目录合并，不覆盖已有内容。",28,227,562,30,9,Muted,false);
                if(plan.Skipped.Count>0){detail.ForeColor=Color.Firebrick;detail.Text="跳过 "+plan.Skipped.Count+" 项，另有 "+plan.Retained.Count+" 项仅上传。"+(plan.CanMove?"请核对上方清单。":"此次只复制可读文件。");}
                else if(plan.Directories.Count>0&&plan.Retained.Count>0){
                    detail.Text=counts+"。有 "+plan.Retained.Count+" 个文件仅上传，原因见上方列表。";
                }
                var keep=new RadioButton{Text="仅上传，保留电脑上的文件",Checked=true,Bounds=new Rectangle(28,269,556,30)};
                var clear=new RadioButton{Text="归档并清理本地  ·  将 "+(plan.Files.Count-plan.Retained.Count).ToString("N0")+" 个文件移入 Windows 回收站",Bounds=new Rectangle(28,304,556,30),Enabled=plan.CanMove};
                f.Controls.Add(keep);f.Controls.Add(clear);
                var help=LabelAt(f,"",48,341,540,72,9,Muted,false);
                var cancel=ButtonAt(f,"取消",316,431,99,39,()=>f.Close(),false);
                var accept=ButtonAt(f,"开始上传",427,431,163,39,()=>{f.DialogResult=DialogResult.OK;},true);
                Action update=()=>{
                    help.Text=clear.Checked?"整批上传核对通过后，仅回收所选目录内符合条件的文件。保留本机空目录。清空回收站后才释放空间。只核对 NAS 原件，未确认备份盘。"
                        :plan.KeepReason??(plan.Directories.Count==0?"选择文件夹时可用归档后清理。":"保留原目录结构。仅处理这次选择的内容，不会自动同步未来的增删。");
                    accept.Text=clear.Checked?"上传并移入回收站":"开始上传";
                };
                clear.CheckedChanged+=(s,e)=>update();update();
                f.CancelButton=cancel;
                if(f.ShowDialog(this)!=DialogResult.OK)return false;
                move=clear.Checked&&plan.CanMove;
                return true;
            }
        }
    }
}
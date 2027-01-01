using System;
using System.Text;
using System.IO;
using System.Collections.Generic;
using System.Windows.Forms;
using System.Drawing;
using System.Threading;
using System.Diagnostics;
using System.Management;
using System.Windows.Forms.DataVisualization.Charting;
using System.Web.Script.Serialization;

partial class Desk {
    Dictionary<string,object> latest=new Dictionary<string,object>();
    static string Port(){
        string file=Path.Combine(AppDomain.CurrentDomain.BaseDirectory,"Port.txt");
        return File.Exists(file)?File.ReadAllText(file).Trim():"24483";
    }
    static string BootName(){return Port()=="24483"?"TaoDriveDesk":"TaoDriveDesk"+Port();}
    void Pair(){
        if(server==null||server.HasExited)return;
        string file=Path.Combine(home,@"TaoVault\Pair.html");
        Send("pair");
        var t=new System.Windows.Forms.Timer{Interval=850};
        t.Tick+=(s,e)=>{t.Stop();t.Dispose();Open(file);};t.Start();
    }
    TabPage Page(TabControl tabs,string text){
        TabPage p=new TabPage(text){BackColor=SystemColors.Window,AutoScroll=true,AccessibleName=text,UseVisualStyleBackColor=false};tabs.TabPages.Add(p);return p;
    }
    NumericUpDown Number(Control panel,string text,int y,int value,int low,int high){
        TextAt(panel,text,24,y,495,32,10,Ink,false);
        NumericUpDown n=new NumericUpDown{Minimum=low,Maximum=high,Value=Math.Max(low,Math.Min(high,value)),Bounds=new Rectangle(530,y+2,120,30)};
        panel.Controls.Add(n);return n;
    }
    void SettingsTab(TabPage p){
        string file=Path.Combine(home,"Policy.json");
        var config=new Dictionary<string,int>();
        try{if(File.Exists(file))config=json.Deserialize<Dictionary<string,int>>(File.ReadAllText(file))??config;}catch{}
        Func<string,int> get=k=>config.ContainsKey(k)?config[k]:0;
        var down=Number(p,"NAS 接收限速（MB/s，0 不限）",20,get("in"),0,10000);
        var up=Number(p,"NAS 发送限速（MB/s，0 不限）",64,get("out"),0,10000);
        var audit=Number(p,"每周核验开始小时（0–23，-1 不限时段）",108,get("auditHour")-1,-1,23);
        var thumb=Number(p,"后台扫描旧封面的小时（0–23，-1 不限时段）",152,get("thumbHour")-1,-1,23);
        var keep=Number(p,"保留最近多少个备份版本（0 保留全部）",196,get("keep"),0,9999);
        TextAt(p,"超出的版本和独有原件会移至备份库 Retired 目录，不会自动永久删除。保留策略不直接释放容量。新备份使用只读保护。每日备份时间请在手机「存储与备份」内设置。",24,250,675,77,10,Grey,false);
        Btn(p,"应用策略",24,346,145,()=>{
            if(keep.Value>0&&MessageBox.Show("整理后较早版本不在手机列表中显示。要继续吗？","保留策略",MessageBoxButtons.YesNo)!=DialogResult.Yes)return;
            try{
                config["in"]=(int)down.Value;config["out"]=(int)up.Value;config["keep"]=(int)keep.Value;config["auditHour"]=(int)audit.Value+1;config["thumbHour"]=(int)thumb.Value+1;
                File.WriteAllText(file,json.Serialize(config),new UTF8Encoding(false));Send("policy");
                if(keep.Value>0)Send("rotate");
                MessageBox.Show("策略已保存。执行情况见主窗口记录。");
            }catch(Exception e){MessageBox.Show(e.Message);}
        },true);
        Btn(p,"保护已有备份",187,346,155,()=>Send("protect"));
        Btn(p,"撤回整理",550,346,133,()=>Send("undo"));
        Btn(p,"打开本地更新目录",356,346,180,()=>{string dir=Path.Combine(home,"Updates");Directory.CreateDirectory(dir);Open(dir);});
        TextAt(p,"手机更新请使用主界面「客户端更新管理」。Windows 更新请到「服务端升级」导入带校验清单的补丁 ZIP，再选择安装。请确认来源可信。",24,401,687,62,9,Grey,false);
    }
    void DevicesTab(TabPage p){
        TextAt(p,"最近访问时间在 90 秒内的设备标记为活跃。扫码加入同一空间会共享全部权限。",22,12,685,44,10,Ink,false);
        ListBox list=new ListBox{Bounds=new Rectangle(22,64,676,208)};
        p.Controls.Add(list);
        List<string> ids=new List<string>();
        Action refresh=()=>{
            ids.Clear();list.Items.Clear();
            if(!latest.ContainsKey("Devices"))return;
            foreach(object o in Rows(latest,"Devices")){
                var d=o as Dictionary<string,object>;
                if(d==null||String.IsNullOrEmpty(S(d,"ID")))continue;
                ids.Add(S(d,"ID"));
                DateTime seen=new DateTime(1970,1,1,0,0,0,DateTimeKind.Utc).AddMilliseconds(N(d,"Seen")).ToLocalTime();
                list.Items.Add(((DateTime.Now-seen).TotalSeconds<90?"活跃":"离线")+"    "+S(d,"Name")+"    "+S(d,"ID")+"    "+(N(d,"Seen")==0?"暂无访问":seen.ToString("MM-dd HH:mm"))+"   "+S(d,"Address"));
            }
        };
        refresh();
        Btn(p,"刷新",22,282,98,refresh);
        Btn(p,"新配对码",132,282,133,Pair);
        Btn(p,"打开访问记录",275,282,148,()=>Open(Path.Combine(home,@"TaoVault\Access.log")));
        Btn(p,"撤销所选设备",436,282,160,()=>{
            if(list.SelectedIndex<0)return;
            if(MessageBox.Show("停止接受该设备的新请求？已缓存的本机文件不会被远程抹除。","撤销",MessageBoxButtons.YesNo)==DialogResult.Yes)Send("drop "+ids[list.SelectedIndex]);
        });
        TextAt(p,"如需同一服务的多个用户，请回主窗口点「用户管理」。下方是旧版独立空间，每个空间另起服务和端口。",22,336,650,60,10,Grey,false);
        var port=Number(p,"新空间端口（24500–24599）",405,24500,24500,24599);
        Btn(p,"创建独立空间",22,454,180,()=>CreateSpace((int)port.Value),true);
    }
    void CreateSpace(int port){
        try{
            using(var d=new FolderBrowserDialog{Description="选择父目录，将在其中新建独立的用户文件夹"}){
                if(d.ShowDialog()!=DialogResult.OK)return;
                string target=Path.Combine(d.SelectedPath,"TaoSpace-"+port);
                if(Directory.Exists(target)||target.StartsWith(Path.Combine(home,"TaoVault"),StringComparison.OrdinalIgnoreCase))throw new IOException("请使用另一个位置或端口。");
                Directory.CreateDirectory(target);
                foreach(string name in new[]{"TaoDesk.exe","TaoDrive.exe"})File.Copy(Path.Combine(home,name),Path.Combine(target,name));
                string tools=Path.Combine(home,"tools");
                if(Directory.Exists(tools)){
                    string dest=Directory.CreateDirectory(Path.Combine(target,"tools")).FullName;
                    foreach(string f in Directory.GetFiles(tools))File.Copy(f,Path.Combine(dest,Path.GetFileName(f)));
                }
                File.WriteAllText(Path.Combine(target,"Port.txt"),port.ToString(),Encoding.ASCII);
                Open(target);
            }
        }catch(Exception e){MessageBox.Show(e.Message);}
    }
    void ReplicaTab(TabPage p){
        TextAt(p,"手机首页发起检查后，NAS 会继续运行。原件只读，健康盘可重建异常备份。传输和播放优先。",22,12,678,54,10,Ink,false);
        var list=new TextBox{Bounds=new Rectangle(22,74,674,358),ReadOnly=true,Multiline=true,ScrollBars=ScrollBars.Vertical,BackColor=Paper,ForeColor=Ink};
        p.Controls.Add(list);
        Action refresh=()=>{
            var rows=new List<string>();
            var health=Map(latest,"DiskHealth");
            rows.Add("  主存储    "+S(health,"Main"));
            rows.Add("  备份盘    "+S(health,"Target"));
            rows.Add("  "+(S(health,"Warning")==""?"每日自动核验 · 备份后复核 · 仅健康盘可自动修复":S(health,"Warning")));
            rows.Add("");
            var original=Map(latest,"OriginalCheck");
            string origStatus=S(original,"Status");
            if(origStatus!=""&&origStatus!="idle"){
                string stage=origStatus=="running"?"进行中":origStatus=="done"?"完成":origStatus=="paused"?"已暂停":origStatus=="cancelled"?"已取消":"中断";
                rows.Add("  主库单独核验原件    "+stage+"   "+N(original,"Done")+" / "+N(original,"Total")+
                    "    通过 "+N(original,"Single")+"    异常 "+N(original,"OriginalErrors")+"    跳过 "+N(original,"Skipped"));
                rows.Add("  原件核验与副本核验独立记录，单独原件通过不能释放手机空间。");
                rows.Add("");
            }
            foreach(object item in Rows(Map(latest,"Accounts"),"Users")){
                var user=item as Dictionary<string,object>;
                if(user==null)continue;
                var job=Map(user,"Check");
                string status=S(job,"Status"),caption=status=="running"?"检查中":status=="done"?"完成":status=="paused"?"已暂停":status=="failed"?"中断":status=="cancelled"?"已取消":"尚未检查";
                if(S(job,"Protected")=="True")caption="保护中，已保存进度";
                rows.Add("  "+S(user,"Name")+"    "+caption+"    "+N(job,"Done")+" / "+N(job,"Total")+"    未查 "+Math.Max(0,N(job,"Total")-N(job,"Done"))+"    复用 "+N(job,"Reused"));
                rows.Add("  双份已验 "+N(job,"Safe")+"    仅主盘 "+N(job,"Single")+"    无法核实 "+N(job,"Unavailable")+"    异常 "+N(job,"Failed")+"    跳过 "+N(job,"Skipped"));
                rows.Add("  原件异常 "+N(job,"OriginalErrors")+"    备份异常 "+N(job,"BackupErrors")+"    已修复 "+N(job,"Repaired")+(S(job,"Repairing")!=""?"    正在修复":""));
                if(S(job,"Note")!="")rows.Add("  "+S(job,"Note"));
                rows.Add("");
            }
            string result=String.Join(Environment.NewLine,rows.ToArray());
            if(list.Text!=result)list.Text=result;
        };
        var timer=new System.Windows.Forms.Timer{Interval=1800};
        timer.Tick+=(o,e)=>{if(p.Visible)refresh();};
        p.Disposed+=(o,e)=>timer.Dispose();
        refresh();timer.Start();
    }
    void PoolTab(TabPage p){
        TextAt(p,"扩展存储池",22,22,620,40,15,Ink,true);
        var drives=new ComboBox{DropDownStyle=ComboBoxStyle.DropDownList,Bounds=new Rectangle(22,94,531,36)};
        p.Controls.Add(drives);
        var joined=TextAt(p,"",22,145,660,35,10,Ink,true);
        var hint=TextAt(p,"",22,374,668,88,10,Grey,false);
        var available=new List<string>();
        Button add=null;
        Action refresh=()=>{
            var storage=Map(latest,"Storage");
            var backup=Map(storage,"Target");
            var used=new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            var letters=new List<string>();
            foreach(object obj in Rows(storage,"Pool")){
                var drive=obj as Dictionary<string,object>;
                if(drive==null)continue;
                string serial=S(drive,"Serial"), letter=S(drive,"Letter");
                if(serial.Length!=0)used.Add(serial);
                if(letter.Length!=0)letters.Add(letter+":");
            }
            joined.Text="已加入   "+(letters.Count==0?"无":String.Join("   ",letters.ToArray()));
            drives.Items.Clear();
            available.Clear();
            bool ready=storage.ContainsKey("Choices")&&Map(storage,"Main").Count>0;
            bool offline=S(storage,"Letter")!=""&&backup.Count==0;
            if(ready&&!offline)foreach(object obj in Rows(storage,"Choices")){
                var v=obj as Dictionary<string,object>;
                if(v==null||S(v,"Format")!="NTFS"||used.Contains(S(v,"Serial")))continue;
                string l=S(v,"Letter").ToUpperInvariant();
                long disk,free;
                if(l.Length!=1||l[0]<'A'||l[0]>'Z'||!Int64.TryParse(S(v,"Disk"),out disk)||disk<0||
                    !Int64.TryParse(S(v,"Free"),out free)||free<0)continue;
                if(backup.Count>0&&disk==N(backup,"Disk"))continue;
                available.Add(l);
                drives.Items.Add(l+":   "+S(v,"Label")+"   磁盘 "+disk+"   可用 "+Unit(free));
            }
            drives.Enabled=available.Count>0;
            add.Enabled=false;
            hint.Text=(!ready?"等待硬盘信息，请稍后刷新。":offline?"请先接回原备份盘。":
                available.Count==0?"暂无可加入的独立 NTFS 硬盘。":"请核对盘符、磁盘编号及容量后再操作。")+"  "+S(storage,"Warning");
        };
        Btn(p,"刷新",570,88,103,refresh);
        TextAt(p,"主盘剩余空间不足以同时容纳新文件和 4 GiB 余量时，新文件会优先放到独立的扩展盘。原有文件不会搬迁。必须同时保留主盘上的 TaoVault 和扩展盘的 TaoDrivePool。请勿将备份盘用作扩展盘。",22,193,660,109,11,Grey,false);
        add=Btn(p,"加入扩展盘",22,326,160,()=>{
            if(drives.SelectedIndex<0||drives.SelectedIndex>=available.Count)return;
            string l=available[drives.SelectedIndex];
            if(MessageBox.Show("确认加入 "+drives.Text+" ？配置后请保持硬盘连接。","扩展空间",MessageBoxButtons.YesNo)==DialogResult.Yes){Send("expand "+l);MessageBox.Show("请求已发送，结果请看运行记录。");}
        },true);
        drives.SelectedIndexChanged+=(sender,args)=>{add.Enabled=drives.SelectedIndex>=0;};
        refresh();
    }
    static double W(ManagementBaseObject row,string field){
        try{return Convert.ToDouble(row[field]);}catch{return 0;}
    }
    static string Smart(){
        var ps=Path.Combine(Environment.SystemDirectory,@"WindowsPowerShell\v1.0\powershell.exe");
        string script=@"[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false);$ErrorActionPreference='SilentlyContinue';foreach($d in Get-PhysicalDisk){$c=$d|Get-StorageReliabilityCounter; $v=@($c.Temperature,$c.PowerOnHours,$c.Wear,$c.ReadErrorsUncorrected,$c.WriteErrorsUncorrected);$line=$d.FriendlyName+'  '+$d.HealthStatus;for($i=0;$i -lt 5;$i++){if($null -eq $v[$i]){$line+='   —'}else{$line+='   '+$v[$i]}};$line};foreach($r in Get-CimInstance -Namespace root/wmi -ClassName MSStorageDriver_FailurePredictData){$b=$r.VendorSpecific;for($i=2;$i -lt 362;$i+=12){if($b[$i] -eq 5){'SMART 05  '+$r.InstanceName+'  '+[BitConverter]::ToUInt16($b,$i+5)}}}";
        var si=new ProcessStartInfo(ps,"-NoProfile -NonInteractive -Command \""+script+"\""){UseShellExecute=false,CreateNoWindow=true,WindowStyle=ProcessWindowStyle.Hidden,RedirectStandardOutput=true,StandardOutputEncoding=Encoding.UTF8};
        using(var proc=Process.Start(si)){return proc.StandardOutput.ReadToEnd();}
    }
    void Metrics(TabPage p){
        Chart chart=new Chart{Bounds=new Rectangle(8,8,710,265)};p.Controls.Add(chart);
        var area=new ChartArea();chart.ChartAreas.Add(area);
        area.AxisX.MajorGrid.Enabled=false;area.AxisY.MajorGrid.LineColor=Paper;area.AxisY.Minimum=0;chart.Legends.Add(new Legend{Docking=Docking.Bottom});
        foreach(string key in new[]{"CPU %","内存 %","磁盘 MB/s","接收 MB/s","发送 MB/s"}){
            var series=new Series(key){ChartType=SeriesChartType.FastLine,BorderWidth=2};chart.Series.Add(series);
        }
        var msg=TextAt(p,"正在采集系统状态…",20,279,689,35,10,Ink,true);
        TextAt(p,"物理盘   健康   温度°C   通电小时   磨损%   不可纠正读错 / 写错     ·    — 表示驱动未报告",20,321,700,30,9,Grey,false);
        var smart=new TextBox{Multiline=true,ReadOnly=true,ScrollBars=ScrollBars.Vertical,Bounds=new Rectangle(20,360,676,124),BackColor=Paper,BorderStyle=BorderStyle.None};
        p.Controls.Add(smart);
        ThreadPool.QueueUserWorkItem(o=>{
            string txt;try{txt=Smart();}catch{txt="";}
            Dispatch(()=>{if(!p.IsDisposed)smart.Text=String.IsNullOrWhiteSpace(txt)?"系统未提供 SMART 数据":txt;});
        });
        long oldRx=rx,oldTx=tx;
        DateTime last=DateTime.Now;
        int pending=0;
        var timer=new System.Windows.Forms.Timer{Interval=2000};
        timer.Tick+=(o,e)=>{
            if(!p.Visible||Interlocked.Exchange(ref pending,1)!=0)return;
            ThreadPool.QueueUserWorkItem(k=>{
                double cpu=0,mem=0,disk=0;
                try{
                    foreach(ManagementObject x in new ManagementObjectSearcher("SELECT LoadPercentage FROM Win32_Processor").Get())cpu=W(x,"LoadPercentage");
                    foreach(ManagementObject x in new ManagementObjectSearcher("SELECT FreePhysicalMemory,TotalVisibleMemorySize FROM Win32_OperatingSystem").Get())mem=100-100*W(x,"FreePhysicalMemory")/Math.Max(1,W(x,"TotalVisibleMemorySize"));
                    foreach(ManagementObject x in new ManagementObjectSearcher("SELECT DiskBytesPersec FROM Win32_PerfFormattedData_PerfDisk_PhysicalDisk WHERE Name='_Total'").Get())disk=W(x,"DiskBytesPersec")/1000000;
                    Dispatch(()=>{
                        if(p.IsDisposed)return;
                        double delta=Math.Max(0.1,(DateTime.Now-last).TotalSeconds);
                        double[] data={cpu,mem,disk,(rx-oldRx)/delta/1e6,(tx-oldTx)/delta/1e6};
                        oldRx=rx;oldTx=tx;last=DateTime.Now;
                        for(int j=0;j<data.Length;j++){var points=chart.Series[j].Points;points.AddY(data[j]);if(points.Count>60)points.RemoveAt(0);}
                        msg.Text=String.Format("CPU  {0:0}%    内存  {1:0}%    磁盘读写  {2:0.0} MB/s",cpu,mem,disk);
                    });
                }catch{Dispatch(()=>{if(!p.IsDisposed)msg.Text="系统计数器暂不可用";});}
                finally{Interlocked.Exchange(ref pending,0);}
            });
        };
        timer.Start();p.Disposed+=(o,e)=>timer.Dispose();
    }
    void LoadTab(TabControl tabs,string name,Action<TabPage> init){
        var tab=Page(tabs,name);
        try{init(tab);}
        catch(Exception ex){
            tabs.TabPages.Remove(tab);
            tab.Dispose();
            string message=name+" 暂不可用 · "+ex.GetBaseException().Message;
            Log(message);
            TextAt(Page(tabs,name),message+"  请查看主窗口运行记录，其他功能仍可使用。",22,24,668,150,10,Color.Firebrick,false);
        }
    }
    void Advanced(){
        using(var win=new Form{Text="管理与维护 · "+Port(),ClientSize=new Size(912,596),MinimumSize=new Size(650,470),
            BackColor=Paper,StartPosition=FormStartPosition.CenterParent,Font=Font,AutoScaleMode=AutoScaleMode.Dpi,AutoScaleDimensions=new SizeF(96,96)}){
            var tabs=new TabControl{Dock=DockStyle.Fill,AccessibleName="管理与维护",Font=Font};
            var head=new Panel{Dock=DockStyle.Top,Height=68,BackColor=Paper};
            var title=TextAt(head,"管理与维护",20,8,270,48,16,Ink,true);
            var hint=TextAt(head,"",290,9,584,47,10,Grey,false);
            hint.TextAlign=ContentAlignment.MiddleRight;
            hint.Anchor=AnchorStyles.Top|AnchorStyles.Left|AnchorStyles.Right;
            win.Controls.Add(tabs);win.Controls.Add(head);
            if(!SystemInformation.HighContrast){
                tabs.Alignment=TabAlignment.Left;tabs.Multiline=true;
                tabs.SizeMode=TabSizeMode.Fixed;tabs.ItemSize=new Size(52,157);
                tabs.DrawMode=TabDrawMode.OwnerDrawFixed;
                tabs.DrawItem+=(sender,e)=>{
                    if(e.Index<0||e.Index>=tabs.TabCount)return;
                    bool active=e.Index==tabs.SelectedIndex;
                    var area=tabs.GetTabRect(e.Index);
                    using(var background=new SolidBrush(Paper))e.Graphics.FillRectangle(background,area);
                    area.Inflate(-5,-4);
                    if(active){
                        using(var paint=new SolidBrush(Color.FromArgb(217,239,231)))e.Graphics.FillRectangle(paint,area);
                        using(var paint=new SolidBrush(Green))e.Graphics.FillRectangle(paint,area.Left,area.Top+9,4,area.Height-18);
                    }
                    TextRenderer.DrawText(e.Graphics,tabs.TabPages[e.Index].Text,Font,area,active?Green:Ink,
                        TextFormatFlags.VerticalCenter|TextFormatFlags.HorizontalCenter|TextFormatFlags.EndEllipsis|TextFormatFlags.SingleLine);
                    if(active&&tabs.Focused)ControlPaint.DrawFocusRectangle(e.Graphics,area);
                };
                tabs.GotFocus+=(s,e)=>tabs.Invalidate();tabs.LostFocus+=(s,e)=>tabs.Invalidate();
            }
            string[] help={"查看当前资源用量和硬盘状态","查看已配对设备和访问权限","管理维护时间和传输速度","查看核验结果和任务进度","查看主库使用的扩展硬盘","安装补丁或回退程序版本"};
            Action describe=()=>{
                int i=tabs.SelectedIndex;if(i<0)return;
                title.Text=tabs.SelectedTab.Text;hint.Text=i<help.Length?help[i]:"";tabs.Invalidate();
            };
            tabs.SelectedIndexChanged+=(s,e)=>describe();
            LoadTab(tabs,"性能与硬盘",Metrics);
            LoadTab(tabs,"主库设备",DevicesTab);
            LoadTab(tabs,"计划与限速",SettingsTab);
            LoadTab(tabs,"副本检查",ReplicaTab);
            LoadTab(tabs,"扩展盘",PoolTab);
            LoadTab(tabs,"服务端升级",PatchTab);
            describe();win.ShowDialog(this);
        }
    }
}

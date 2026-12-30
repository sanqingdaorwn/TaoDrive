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
        TabPage p=new TabPage(text){BackColor=Color.White,AutoScroll=true};tabs.TabPages.Add(p);return p;
    }
    NumericUpDown Number(Control panel,string text,int y,int value,int low,int high){
        TextAt(panel,text,24,y,495,32,10,Ink,false);
        NumericUpDown n=new NumericUpDown{Minimum=low,Maximum=high,Value=Math.Max(low,Math.Min(high,value)),Bounds=new Rectangle(530,y+2,120,30)};
        panel.Controls.Add(n);return n;
    }
    void SettingsTab(TabPage p){
        string file=Path.Combine(home,"Policy.json");
        var config=new Dictionary<string,int>();
        try{if(File.Exists(file))config=json.Deserialize<Dictionary<string,int>>(File.ReadAllText(file));}catch{}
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
        TextAt(p,"在 Updates 中放置 TaoDrive-版本号.apk 或以数字版本号命名的 Windows 更新文件夹。下次打开管理中心自动检查。仅使用自己信任的安装包。",24,401,687,62,9,Grey,false);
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
                var d=(Dictionary<string,object>)o;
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
    void PoolTab(TabPage p){
        TextAt(p,"扩展存储池",22,22,620,40,15,Ink,true);
        var storage=Map(latest,"Storage");
        var drives=new ComboBox{DropDownStyle=ComboBoxStyle.DropDownList,Bounds=new Rectangle(22,94,627,36)};
        p.Controls.Add(drives);
        if(storage.ContainsKey("Choices"))foreach(object o in (object[])storage["Choices"]){
            var v=(Dictionary<string,object>)o;
            if(S(v,"Format")=="NTFS"&&(Map(storage,"Target").Count==0||N(v,"Disk")!=N(Map(storage,"Target"),"Disk")))drives.Items.Add(S(v,"Letter")+":   "+S(v,"Label")+"   磁盘 "+S(v,"Disk")+"   可用 "+Unit(N(v,"Free")));
        }
        string disks="";
        if(storage.ContainsKey("Pool"))foreach(object o in (object[])storage["Pool"])disks+=S((Dictionary<string,object>)o,"Letter")+":  ";
        TextAt(p,"已加入   "+(disks==""?"无":disks),22,145,660,35,10,Ink,true);
        TextAt(p,"主盘剩余空间不足以同时容纳新文件和 4 GiB 余量时，新文件会优先放到独立的扩展盘。原有文件不会搬迁。必须同时保留主盘上的 TaoVault 和扩展盘的 TaoDrivePool。请勿将备份盘用作扩展盘。",22,193,660,109,11,Grey,false);
        Btn(p,"加入扩展盘",22,326,160,()=>{
            if(drives.SelectedIndex<0)return;
            string l=drives.Text.Substring(0,1);
            if(MessageBox.Show("确认加入 "+drives.Text+" ？配置后请保持硬盘连接。","扩展空间",MessageBoxButtons.YesNo)==DialogResult.Yes){Send("expand "+l);MessageBox.Show("请求已发送，结果请看运行记录。");}
        },true);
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
    void Advanced(){
        using(var win=new Form{Text="管理与维护 · "+Port(),Size=new Size(774,585),StartPosition=FormStartPosition.CenterParent,Font=Font}){
            var tabs=new TabControl{Dock=DockStyle.Fill};win.Controls.Add(tabs);
            Metrics(Page(tabs,"性能与硬盘"));DevicesTab(Page(tabs,"主库设备"));SettingsTab(Page(tabs,"计划与限速"));PoolTab(Page(tabs,"扩展盘"));
            win.ShowDialog(this);
        }
    }
}

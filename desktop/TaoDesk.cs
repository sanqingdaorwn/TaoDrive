using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Text;
using System.Windows.Forms;
using System.Web.Script.Serialization;
using Microsoft.Win32;
using System.Threading;

partial class Desk:Form {
    static readonly Color Ink=SystemInformation.HighContrast?SystemColors.WindowText:Color.FromArgb(20,47,44),
        Green=SystemInformation.HighContrast?SystemColors.Highlight:Color.FromArgb(0,108,86),
        Blue=SystemInformation.HighContrast?SystemColors.WindowText:Color.FromArgb(39,92,153),
        Grey=SystemInformation.HighContrast?SystemColors.WindowText:Color.FromArgb(83,102,98),
        Paper=SystemInformation.HighContrast?SystemColors.Window:Color.FromArgb(243,245,246);
    readonly string home=AppDomain.CurrentDomain.BaseDirectory;
    Label state,volume,rate,activity,check,notice,overviewLine,encoderLine;
    Button startBackup;
    CheckBox weekly,boot;
    NotifyIcon tray;
    bool leaving,syncing,working;
    TextBox logs;
    Process server;
    Meter a,b;
    long rx,tx;
    DateTime previous;
    string previousWarning="";
    readonly JavaScriptSerializer json=new JavaScriptSerializer();
    static Label TextAt(Control p,string s,int x,int y,int w,int h,int size,Color color,bool bold){
        Label l=new Label{Text=s,Bounds=new Rectangle(x,y,w,h),AutoEllipsis=true,UseMnemonic=false,TextAlign=ContentAlignment.MiddleLeft,ForeColor=color,Font=new Font("Microsoft YaHei UI",size,bold?FontStyle.Bold:FontStyle.Regular)};
        p.Controls.Add(l);return l;
    }
    Button Btn(Control p,string s,int x,int y,int w,Action click,bool primary=false){
        Button c=new Button{Text=s,Bounds=new Rectangle(x,y,w,37),FlatStyle=FlatStyle.Flat,BackColor=primary?Green:Color.FromArgb(224,243,235),ForeColor=primary?Color.White:Green,Cursor=Cursors.Hand};
        if(SystemInformation.HighContrast){c.FlatStyle=FlatStyle.System;c.UseVisualStyleBackColor=true;}
        else{
            c.FlatAppearance.BorderSize=0;
            c.FlatAppearance.MouseOverBackColor=primary?Color.FromArgb(0,86,69):Color.FromArgb(205,234,223);
            c.FlatAppearance.MouseDownBackColor=primary?Color.FromArgb(0,69,55):Color.FromArgb(188,221,212);
            c.Enter+=(o,e)=>{c.FlatAppearance.BorderSize=2;c.FlatAppearance.BorderColor=Ink;};
            c.Leave+=(o,e)=>c.FlatAppearance.BorderSize=0;
        }
        c.Click+=(o,e)=>click();p.Controls.Add(c);return c;
    }
    Panel Box(int x,int y,int w,int h){
        var p=new Panel{Bounds=new Rectangle(x,y,w,h),BackColor=SystemInformation.HighContrast?SystemColors.Window:Color.White};Controls.Add(p);return p;
    }
    static string Unit(long n){
        return n>=(1L<<40)?(n/(double)(1L<<40)).ToString("0.00")+" TiB":(n/1073741824d).ToString("0.0")+" GiB";
    }
    static Dictionary<string,object> Map(Dictionary<string,object> d,string k){
        return (d!=null&&d.ContainsKey(k)?d[k] as Dictionary<string,object>:null)??new Dictionary<string,object>();
    }
    static string S(Dictionary<string,object>d,string k){return d.ContainsKey(k)?Convert.ToString(d[k]):"";}
    static long N(Dictionary<string,object>d,string k){return d.ContainsKey(k)?Convert.ToInt64(d[k]):0;}
    class Meter {
        Label name,value,sub;
        Panel fill,track;
        public Panel ParentPanel {get{return (Panel)track.Parent;}}
        string title;
        Color tint;
        public Meter(Panel p,string text,Color c){
            title=text;tint=c;
            name=TextAt(p,title,18,12,380,24,11,Ink,true);
            value=TextAt(p,"正在读取…",18,40,380,35,16,c,true);
            track=new Panel{Bounds=new Rectangle(19,85,369,7),BackColor=Color.FromArgb(224,230,229)};p.Controls.Add(track);
            fill=new Panel{BackColor=c,Height=7,Width=0};track.Controls.Add(fill);
            sub=TextAt(p,"",18,97,380,26,10,Grey,false);
            foreach(Control view in new Control[]{name,value,track,sub})view.Anchor=AnchorStyles.Top|AnchorStyles.Left|AnchorStyles.Right;
        }
        public void Show(Dictionary<string,object> d,string empty,bool risk){
            long total=N(d,"Size"),free=N(d,"Free");
            name.Text=title+(total>0?"    "+S(d,"Letter")+":  "+S(d,"Label"):"");
            value.Text=total>0?Unit(free)+" 可用":empty;
            int w=track.ClientSize.Width;
            fill.Width=total>0?(int)Math.Max(0,Math.Min(w,w*(double)(total-free)/total)):0;
            fill.BackColor=risk||total>0&&free<total*.05?Signal(true):tint;
            sub.ForeColor=risk?Signal(true):Grey;
            string health=S(d,"Health");
            sub.Text=total==0?"":"已用 "+Unit(total-free)+"  /  "+Unit(total)+"    "+(risk?"风险警告":health=="Healthy"?"Windows 报告正常":health=="Warning"||health=="Unhealthy"?"硬盘异常":"健康状态未知");
        }
    }
    void ShowWindow(){Show();WindowState=FormWindowState.Normal;Activate();}
    void Log(string s){
        if(String.IsNullOrEmpty(s))return;
        if(logs.TextLength>28000)logs.Clear();
        logs.AppendText(s+Environment.NewLine);
    }
    void Send(string command){
        try{if(server!=null&&!server.HasExited)server.StandardInput.WriteLine(command);else Log("服务未运行");}
        catch(Exception ex){Log(ex.Message);}
    }
    void BackupClick(){
        if(working||latest==null){MessageBox.Show("请等待当前任务结束或状态刷新。");return;}
        var health=Map(latest,"DiskHealth");
        var storage=Map(latest,"Storage");
        var dest=Map(storage,"Target");
        if(S(health,"Hold")!="True"||S(health,"BackupException")=="True"){Send("backup");return;}
        string drive=S(dest,"Letter"),serial=S(dest,"Serial");
        if(S(health,"TargetRisk")!="True"||S(health,"TargetOffline")=="True"||S(health,"MainRisk")=="True"||
           drive.Length!=1||serial.Length!=8||drive!=S(storage,"Letter")||serial!=S(storage,"Serial")){
            MessageBox.Show(this,S(health,"Warning")+" 请先检查主库和备份盘连接。","暂时不能备份");return;
        }
        string msg="仅本次向 "+drive+" 盘写入备份？\r\n"+S(health,"Target")+"\r\n\r\n磁盘存在风险，写入后仍可能丢失。每个新增文件将重新读回核对，发生错误停止。不会删除原件或关闭故障保护。";
        if(MessageBox.Show(this,msg,"风险盘单次备份",MessageBoxButtons.YesNo,MessageBoxIcon.Warning,MessageBoxDefaultButton.Button2)==DialogResult.Yes)
            Send("backup-once "+drive+" "+serial);
    }
    void ExitServer(){
        if(queuedPatch!=null){ShowWindow();MessageBox.Show("正在等待服务端升级，请稍候。");return;}
        if(working){ShowWindow();MessageBox.Show("当前备份、恢复或核验仍在进行，请结束后退出。");return;}
        if(server==null||server.HasExited){leaving=true;Close();return;}
        if(MessageBox.Show("退出后手机将无法访问归档，计划备份也会暂停。确认退出？","退出云盘",MessageBoxButtons.OKCancel)!=DialogResult.OK)return;
        leaving=true;Send("stop");state.Text="正在等待当前连接结束…";
    }
    void Dispatch(Action task){
        if(!IsHandleCreated||IsDisposed)return;
        try{BeginInvoke(task);}catch(InvalidOperationException){}
    }
    void UpdateInfo(string data){
        if(!data.StartsWith("{")){Log(data);return;}
        try{
            var d=json.Deserialize<Dictionary<string,object>>(data);
            var s=Map(d,"Storage");var main=Map(s,"Main");var dest=Map(s,"Target");
            latest=d;patchBoot=false;
            if(!leaving&&queuedPatch==null)state.Text="●  运行中  ·  "+S(d,"Port");
            var signal=Map(d,"DiskHealth");var view=Map(s,"Overview");
            a.Show(main,"暂时无法读取",S(signal,"MainRisk")=="True");
            b.Show(dest,S(s,"Letter")==""?"请在手机上选择硬盘":"暂时无法确认目标盘",S(signal,"TargetRisk")=="True");
            var now=DateTime.Now;double seconds=(now-previous).TotalSeconds;
            if(rx>=0&&seconds>.01)rate.Text=String.Format("接收  {0:0.0} MB/s      发送  {1:0.0} MB/s",(N(d,"Rx")-rx)/seconds/1e6,(N(d,"Tx")-tx)/seconds/1e6);
            rx=N(d,"Rx");tx=N(d,"Tx");previous=now;
            volume.Text=String.Format("主库  {0:N0} 个   ·   {1}",N(d,"Files"),Unit(N(d,"Bytes")));
            var job=Map(s,"Task");
            working=S(d,"Checking")=="True"||S(d,"Busy")=="True";
            bool busy=S(d,"Busy")=="True";
            bool allowedRisk=S(signal,"BackupException")=="True";
            bool blocked=S(signal,"Hold")=="True"&&!allowedRisk;
            string status=busy?FileProgress(job):blocked?"保护暂停":S(job,"Stage");
            string note=busy?Counts(job):IndexStatus(view)+(allowedRisk?"   ·   风险盘允许备份":"");
            activity.Text="备份  "+(status==""?"待命":status)+(note==""?"":"   ·   "+note);
            activity.ForeColor=busy?Green:blocked||S(job,"Stage")=="未完成"?Signal(true):Ink;
            overviewLine.Text=S(view,"PlanHint")+(N(Map(s,"Log"),"Next")>0?"   ·   "+TaskTime(N(Map(s,"Log"),"Next")):"");
            overviewLine.ForeColor=blocked?Signal(true):Grey;
            encoderLine.Text=S(d,"Encoder")=="True"?"本次已生成 "+N(d,"Covers")+" 张视频封面":"缺少视频组件";
            startBackup.Enabled=!working&&!leaving&&latest.ContainsKey("Build")&&queuedPatch==null&&dest.Count>0
                &&(!blocked||(S(signal,"TargetRisk")=="True"&&S(signal,"MainRisk")!="True"&&S(signal,"TargetOffline")!="True"));
            string result=S(d,"Audit");
            bool running=S(d,"Checking")=="True";
            bool alert=!running&&((result.Contains("异常")&&!result.Contains("异常 0"))||result.Contains("报告保存失败"));
            bool caution=!running&&result.Contains("提醒")&&!result.Contains("提醒 0");
            check.Text="完整性核验    "+(result==""?"尚未执行":result);
            check.ForeColor=alert||caution?Signal(true):Ink;
            syncing=true;weekly.Checked=S(d,"Weekly")=="True";syncing=false;
            string warn=(S(s,"Warning")+" "+S(d,"Alert")).Trim();
            if(S(signal,"Risk")=="True"){
                string cause=S(signal,"TargetRisk")=="True"?S(signal,"Target"):S(signal,"Main");
                warn=cause+(allowedRisk?" · 允许备份，请保留原件":busy&&S(job,"Kind")=="风险盘单次备份"?" · 本次写入不解除保护":" · 请保留原件");
            }else if(S(view,"State")=="missing"||S(view,"State")=="incomplete"||S(view,"State")=="changed"){
                warn=S(view,"Hint")+"  "+warn;
            }
            foreach(var drive in new[]{main,dest})if(N(drive,"Size")>0&&N(drive,"Free")<N(drive,"Size")*.05)warn+="  "+S(drive,"Letter")+": 可用空间低于 5%";
            if(S(job,"Stage")=="未完成")warn+="  "+S(job,"Note");
            if(alert)warn+="  请查看核验报告";
            notice.Text=warn!=""?warn:caution?"回收站或历史备份有风险，请打开核验报告查看详情。":"手机端可在「我的 → 存储与备份」选盘和设置备份计划。";
            notice.ForeColor=warn!=""||caution?Signal(true):Grey;
            notice.AccessibleDescription=notice.Text;
            if(warn!=""&&warn!=previousWarning)tray.ShowBalloonTip(6000,"桃夭云盘提醒",warn,ToolTipIcon.Warning);
            previousWarning=warn;
        }catch(Exception e){Log(e.Message);}
    }
    void StartServer(){
        string path=Path.Combine(home,"TaoDrive.exe");
        if(!File.Exists(path)){Log("请将 TaoDesk.exe 放在新版 TaoDrive.exe 旁边。");state.Text="未找到服务端";return;}
        server=new Process{StartInfo=new ProcessStartInfo(path,"--desktop"){
            WorkingDirectory=home,UseShellExecute=false,CreateNoWindow=true,RedirectStandardInput=true,RedirectStandardOutput=true,RedirectStandardError=true,StandardOutputEncoding=Encoding.UTF8,StandardErrorEncoding=Encoding.UTF8},EnableRaisingEvents=true};
        server.OutputDataReceived+=(s,e)=>{if(e.Data!=null)Dispatch(()=>UpdateInfo(e.Data));};
        server.ErrorDataReceived+=(s,e)=>{if(e.Data!=null)Dispatch(()=>OnServiceMessage(e.Data));};
        server.Exited+=(s,e)=>Dispatch(()=>OnServiceEnd((Process)s));
        try{server.Start();server.BeginOutputReadLine();server.BeginErrorReadLine();}
        catch(Exception ex){server=null;state.Text="启动失败";Log(ex.Message);if(patchBoot)Close();}
    }
    void Open(string path){
        if(!File.Exists(path)&&!Directory.Exists(path)){MessageBox.Show("暂未生成此文件。配对码启动后有效 10 分钟，已配对的手机无需再扫码。");return;}
        Process.Start(new ProcessStartInfo(path){UseShellExecute=true});
    }
    const string runKey=@"Software\Microsoft\Windows\CurrentVersion\Run";
    Desk(bool silent){
        Text="桃夭云盘 0.9.17  ·  管理中心";BackColor=Paper;Font=new Font("Microsoft YaHei UI",10);ForeColor=Ink;
        StartPosition=FormStartPosition.CenterScreen;AutoScaleMode=AutoScaleMode.Dpi;AutoScaleDimensions=new SizeF(96,96);
        ClientSize=new Size(890,716);MinimumSize=new Size(750,560);AutoScroll=true;
        AutoScrollMinSize=new Size(888,684);
        TextAt(this,"桃夭云盘",26,13,210,43,20,Ink,true);state=TextAt(this,"正在启动…",200,19,170,35,10,Green,true);
        Btn(this,"用户管理",373,19,105,Users);
        Btn(this,"管理与维护",488,19,102,Advanced);
        Btn(this,"主用户配对",600,19,120,Pair);
        Btn(this,"退出服务",732,19,130,ExitServer);
        var head=Box(26,72,836,68);
        volume=TextAt(head,"正在统计归档…",18,10,360,46,15,Ink,true);
        rate=TextAt(head,"接收  —      发送  —",394,10,432,46,13,Green,true);
        a=new Meter(Box(26,155,410,134),"主存储硬盘",Green);b=new Meter(Box(452,155,410,134),"备份硬盘",Blue);
        var ops=Box(26,304,836,201);
        activity=TextAt(ops,"备份",18,8,610,32,12,Ink,true);
        overviewLine=TextAt(ops,"正在读取备份计划…",18,42,610,26,10,Grey,false);
        check=TextAt(ops,"完整性核验",18,73,612,29,10,Ink,false);
        Btn(ops,"备份详情",655,10,160,BackupWindow,true);
        startBackup=Btn(ops,"立即备份",655,57,160,BackupClick);startBackup.Enabled=false;
        Btn(ops,"立即核验",655,104,160,()=>Send("audit"));
        Btn(ops,"核验报告",655,151,160,()=>{
            string report=Path.Combine(home,@"TaoVault\Integrity.txt");
            if(S(latest,"Checking")=="True"){MessageBox.Show("本轮核验尚未完成，完成后再打开报告。");return;}
            if(!File.Exists(report)){MessageBox.Show("还没有核验报告，请先点击「立即核验」。");return;}
            Open(report);
        });
        weekly=new CheckBox{Text="每周核验原件和备份",Bounds=new Rectangle(20,110,207,31)};ops.Controls.Add(weekly);
        weekly.CheckedChanged+=(s,e)=>{if(!syncing)Send(weekly.Checked?"weekly-on":"weekly-off");};
        boot=new CheckBox{Text="登录 Windows 后自动启动",Bounds=new Rectangle(234,110,236,31)};ops.Controls.Add(boot);
        using(var k=Registry.CurrentUser.OpenSubKey(runKey)){boot.Checked=k!=null&&k.GetValue(BootName())!=null;}
        boot.CheckedChanged+=(s,e)=>{try{using(var k=Registry.CurrentUser.CreateSubKey(runKey)){
            if(boot.Checked)k.SetValue(BootName(),"\""+Application.ExecutablePath+"\" --tray");else k.DeleteValue(BootName(),false);
        }}catch(Exception ex){Log(ex.Message);}};
        Btn(ops,"客户端更新管理",475,107,158,MobileUpdates);
        notice=TextAt(ops,"关闭窗口后继续在托盘运行。",18,146,612,48,10,Grey,false);
        TextAt(this,"运行记录",28,513,208,32,11,Ink,true);
        encoderLine=TextAt(this,"",420,513,440,32,10,Grey,false);
        encoderLine.TextAlign=ContentAlignment.MiddleRight;
        logs=new TextBox{Multiline=true,ScrollBars=ScrollBars.Vertical,Bounds=new Rectangle(26,551,836,111),ReadOnly=true,ForeColor=Ink,BackColor=SystemColors.Window,BorderStyle=BorderStyle.None,Font=new Font("Microsoft YaHei UI",10),AccessibleName="服务运行记录"};Controls.Add(logs);
        logs.Anchor=AnchorStyles.Top|AnchorStyles.Bottom|AnchorStyles.Left|AnchorStyles.Right;
        var foot=TextAt(this,"关闭窗口后，服务仍在托盘中运行。双击托盘图标可返回管理中心。",26,671,820,30,10,Grey,false);
        foot.Anchor=AnchorStyles.Bottom|AnchorStyles.Left|AnchorStyles.Right;
        encoderLine.Anchor=AnchorStyles.Right|AnchorStyles.Top;
        var leftPanel=a.ParentPanel;var rightPanel=b.ParentPanel;
        foreach(Control viewPart in new Control[]{head,ops,activity,overviewLine,check,notice})viewPart.Anchor=AnchorStyles.Top|AnchorStyles.Left|AnchorStyles.Right;
        foreach(Control ctl in Controls)if(ctl is Button)ctl.Anchor=AnchorStyles.Top|AnchorStyles.Right;
        foreach(Control ctl in ops.Controls)if(ctl is Button)ctl.Anchor=AnchorStyles.Top|AnchorStyles.Right;
        rate.Anchor=AnchorStyles.Top|AnchorStyles.Right;
        SizeChanged+=(sender,e)=>{
            int gap=leftPanel.Left;
            int space=Math.Max(8,head.Height/4);
            int width=Math.Max(1,(head.Width-space)/2);
            leftPanel.Width=width;
            rightPanel.SetBounds(gap+width+space,rightPanel.Top,width,rightPanel.Height);
        };
        tray=new NotifyIcon{Text="桃夭云盘",Icon=SystemIcons.Application,Visible=true};
        var menu=new ContextMenuStrip();menu.Items.Add("打开管理中心",null,(s,e)=>ShowWindow());menu.Items.Add("退出服务",null,(s,e)=>ExitServer());tray.ContextMenuStrip=menu;
        tray.DoubleClick+=(s,e)=>ShowWindow();
        FormClosing+=(o,e)=>{if(e.CloseReason==CloseReason.UserClosing&&!leaving&&server!=null&&!server.HasExited){e.Cancel=true;Hide();}};
        FormClosed+=(o,e)=>tray.Dispose();
        Shown+=(o,e)=>{if(silent)Hide();StartServer();};
    }
    [STAThread] static void Main(string[] args){
        Application.EnableVisualStyles();Application.SetCompatibleTextRenderingDefault(false);
        bool created;
        if(args.Length>0&&(args[0]=="--replace"||args[0]=="--recover")){Upgrade(args);return;}
        patchBoot=args.Length==1&&args[0]=="--patch-start";
        using(var mutex=new Mutex(true,@"Local\TaoDriveDesk09"+Port(),out created)){
            if(!created){MessageBox.Show("管理中心已打开，请双击任务栏托盘里的图标。");return;}
            if(Upgrade(args))return;
            Application.Run(new Desk(args.Length>0&&args[0]=="--tray"));
        }
    }
}

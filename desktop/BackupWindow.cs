using System;
using System.Drawing;
using System.Windows.Forms;
using System.Collections.Generic;
using System.Text;

partial class Desk {
    static string TaskTime(long at){
        if(at<=0)return "暂无记录";
        try{return new DateTime(1970,1,1,0,0,0,DateTimeKind.Utc).AddMilliseconds(at).ToLocalTime().ToString("yyyy.MM.dd  HH:mm");}
        catch(ArgumentOutOfRangeException){return "时间不可用";}
    }
    static string IndexStatus(Dictionary<string,object> view){
        switch(S(view,"State")){
            case "found":return "找到 "+N(view,"Versions")+" 个备份版本";
            case "empty":return "当前盘暂无备份";
            case "missing":return "原备份版本未找到";
            case "incomplete":return "备份目录不完整";
            case "changed":return "最新版本与记录不符";
            case "unset":return "未选择备份盘";
            case "offline":return "备份目标不可用";
            case "unknown":return "无法读取备份目录";
            default:return "正在读取备份信息";
        }
    }
    static string FileProgress(Dictionary<string,object> job){
        bool scan=S(job,"Phase")=="scan";
        long total=N(job,scan?"Count":"Pending"),done=N(job,scan?"Scanned":"Done");
        string stage=S(job,"Stage");
        if(scan||S(job,"Phase")=="copy"||S(job,"Phase")=="readback"){
            if(total>0)stage+=String.Format("   {0:N0} / {1:N0} 个",done,total);
        }
        return stage;
    }
    static string Counts(Dictionary<string,object> task){
        if(N(task,"Scanned")==0)return "";
        return String.Format("在库 {0:N0}    回收站 {1:N0}    复用 {2:N0}    新写入 {3:N0}",N(task,"Archive"),N(task,"Trash"),N(task,"Reused"),N(task,"Done"))+
            (N(task,"ReadBack")>0?"    回读 "+N(task,"ReadBack"):"");
    }
    static Color Signal(bool warn){
        return SystemInformation.HighContrast?SystemColors.WindowText:warn?Color.FromArgb(170,42,33):Green;
    }
    void BackupWindow(){
        using(var f=new Form{Text="备份详情",Font=Font,BackColor=Paper,ForeColor=Ink,StartPosition=FormStartPosition.CenterParent,
                AutoScaleMode=AutoScaleMode.Dpi,AutoScaleDimensions=new SizeF(96,96),ClientSize=new Size(720,650),MinimumSize=new Size(610,580),ShowInTaskbar=false}){
            var header=TextAt(f,"",22,14,678,40,17,Ink,true);
            var plan=TextAt(f,"",24,58,670,28,10,Grey,false);
            var health=TextAt(f,"",24,88,670,66,10,Ink,false);
            var box=new Panel{Bounds=new Rectangle(22,164,676,137),BackColor=SystemColors.Window};
            f.Controls.Add(box);
            var title=TextAt(box,"",14,8,640,29,11,Ink,true);
            var progress=new ProgressBar{Bounds=new Rectangle(16,45,642,10),Maximum=1000,AccessibleName="当前备份阶段进度"};
            box.Controls.Add(progress);
            var info=TextAt(box,"",14,58,640,31,10,Ink,false);
            var counts=TextAt(box,"",14,91,640,34,10,Grey,false);
            foreach(Control item in new Control[]{header,plan,health,box,title,progress,info,counts})
                item.Anchor=AnchorStyles.Top|AnchorStyles.Left|AnchorStyles.Right;
            TextAt(f,"任务记录",22,310,174,30,12,Ink,true);
            var history=new ListView{Bounds=new Rectangle(22,347,676,131),View=View.Details,FullRowSelect=true,MultiSelect=false,HideSelection=false,
                HeaderStyle=ColumnHeaderStyle.Nonclickable,AccessibleName="最近 50 次备份和恢复记录",BorderStyle=BorderStyle.None};
            history.Anchor=AnchorStyles.Top|AnchorStyles.Left|AnchorStyles.Right|AnchorStyles.Bottom;
            history.Columns.Add("完成时间",200);history.Columns.Add("任务",201);history.Columns.Add("结果",116);
            history.Columns.Add("用时",116);
            f.Controls.Add(history);
            var note=new TextBox{ReadOnly=true,Multiline=true,WordWrap=true,ScrollBars=ScrollBars.Vertical,BorderStyle=BorderStyle.None,
                Bounds=new Rectangle(22,490,676,87),Font=Font,BackColor=Paper,ForeColor=Ink,AccessibleName="所选任务的详情与处理建议"};
            note.Anchor=AnchorStyles.Bottom|AnchorStyles.Left|AnchorStyles.Right;f.Controls.Add(note);
            var close=Btn(f,"关闭",588,592,110,()=>f.Close(),true);close.Anchor=AnchorStyles.Bottom|AnchorStyles.Right;
            f.CancelButton=close;
            var policy=Btn(f,"备份盘风险设置",22,592,195,()=>{
                var s=Map(latest,"Storage");
                string letter=S(s,"Letter"),serial=S(s,"Serial");
                bool on=S(s,"IgnoreBackupRisk")=="True";
                string question=on?"恢复默认保护？有告警时将暂停新备份。":
                    "仅允许当前 "+letter+" 盘在告警时继续备份。已有到期计划可能立即执行。\\r\\n\\r\\n备份会回读校验，遇到读写错误会停止。风险盘仍可能丢失数据，请保留原件。";
                if(letter.Length!=1||serial.Length!=8||working)return;
                if(MessageBox.Show(f,question,on?"恢复保护":"忽略备份盘风险",MessageBoxButtons.YesNo,MessageBoxIcon.Warning,MessageBoxDefaultButton.Button2)==DialogResult.Yes)
                    Send("backup-risk "+letter+" "+serial+(on?" off":" on"));
            });
            policy.Anchor=AnchorStyles.Bottom|AnchorStyles.Left;
            var caption=TextAt(f,"",230,590,336,41,10,Grey,false);
            caption.Anchor=AnchorStyles.Left|AnchorStyles.Right|AnchorStyles.Bottom;
            history.SelectedIndexChanged+=(s,e)=>{
                if(history.SelectedItems.Count>0)note.Text=Convert.ToString(history.SelectedItems[0].Tag);
            };
            string marker=null;
            Action update=()=>{
                var storage=Map(latest,"Storage");
                var task=Map(storage,"Task");var v=Map(storage,"Overview");var log=Map(storage,"Log");
                var disk=Map(latest,"DiskHealth");
                bool busy=S(task,"Running")=="True";
                bool blocked=S(disk,"Hold")=="True"&&S(disk,"BackupException")!="True"||S(v,"Blocked")=="True";
                bool ignore=S(storage,"IgnoreBackupRisk")=="True";
                policy.Text=ignore?"忽略备份盘风险 · 开":"忽略备份盘风险 · 关";
                policy.Enabled=!working&&storage.ContainsKey("IgnoreBackupRisk")&&(ignore||Map(storage,"Target").Count>0);
                caption.Text=ignore?"开启后逐个回读，保留原件":"有风险时暂停新备份";
                string target=S(storage,"Letter");
                header.Text=(target==""?"":target+" 盘   ·   ")+IndexStatus(v);
                header.ForeColor=Signal(S(disk,"TargetRisk")=="True"||blocked||S(v,"State")!="found");
                plan.Text=S(v,"PlanHint")+(N(log,"Next")>0?"    ·    "+TaskTime(N(log,"Next")):"");
                string message=S(disk,"Target")+(S(disk,"Warning")==""?"":"\r\n"+S(disk,"Warning"));
                health.Text=message;health.AccessibleDescription=message;
                title.Text=busy?S(task,"Kind")+"   ·   "+FileProgress(task):"上次成功记录   "+TaskTime(N(log,"Last"))+
                    (N(log,"LastCount")>0?String.Format("   ·   {0:N0} 个文件",N(log,"LastCount")):"");
                bool scan=S(task,"Phase")=="scan";
                long current=N(task,scan?"Scanned":"Bytes"),total=N(task,scan?"Count":"Total");
                progress.Visible=busy&&total>0;
                if(progress.Visible){
                    progress.Value=(int)Math.Max(0,Math.Min(1000,1000d*current/total));
                    progress.AccessibleDescription=scan?"已盘点 "+current+" 个":"已写入 "+Unit(current);
                }
                info.Text=busy?(scan?"正在检查已有副本":
                    total>0?String.Format("写入 {0} / {1}    {2:0.0} MB/s",Unit(current),Unit(total),N(task,"Speed")/1e6):"等待任务数据"):S(v,"Hint");
                counts.Text=busy?Counts(task):"备份盘状态读取时间    "+TaskTime(N(v,"ReadAt"));
                object[] rows=Rows(log,"Records");
                string signature=target+"|"+S(storage,"Serial")+"|"+rows.Length+"|"+(rows.Length==0?"":S(rows[0] as Dictionary<string,object>??new Dictionary<string,object>(),"At"));
                if(marker==signature)return;
                marker=signature;history.BeginUpdate();
                try{
                    history.Items.Clear();
                    foreach(object item in rows){
                        var entry=item as Dictionary<string,object>;if(entry==null)continue;
                        var stat=Map(entry,"Summary");
                        bool ok=S(entry,"OK")=="True";
                        string duration="—";
                        long start=N(stat,"Started"),end=N(entry,"At");
                        if(start>0&&end>=start){
                            long sec=(end-start+999)/1000;
                            duration=sec<60?sec+" 秒":(sec/60)+" 分 "+sec%60+" 秒";
                        }
                        string summary=S(entry,"Text")+"\r\n"+Counts(stat)+(S(entry,"Hint")==""?"":"\r\n"+S(entry,"Hint"));
                        var row=new ListViewItem(new[]{TaskTime(end),S(entry,"Kind"),ok?"已完成":"未完成",duration}){Tag=summary,ForeColor=ok?SystemColors.WindowText:Signal(true)};
                        history.Items.Add(row);
                    }
                }finally{history.EndUpdate();}
                if(history.Items.Count>0){history.Items[0].Selected=true;note.Text=Convert.ToString(history.Items[0].Tag);}
                else note.Text="此备份盘还没有任务记录。"+S(v,"Hint");
            };
            using(var timer=new System.Windows.Forms.Timer{Interval=1100}){
                timer.Tick+=(s,e)=>update();update();timer.Start();f.ShowDialog(this);timer.Stop();
            }
        }
    }
}

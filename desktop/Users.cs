using System;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Text;
using System.Windows.Forms;

partial class Desk {
    static object[] Rows(Dictionary<string,object> source,string key){
        var items=source!=null&&source.ContainsKey(key)?source[key] as System.Collections.IList:null;
        if(items==null)return new object[0];
        var copy=new object[items.Count];items.CopyTo(copy,0);return copy;
    }
    sealed class UserRow {
        public string ID,Name;
        public bool Disabled;
        public object[] Devices;
        public override string ToString(){return "  "+Name+(Disabled?"    · 已停用":"");}
    }
    void Users(){
        using(var f=new Form{Text="桃夭云盘  ·  用户管理",StartPosition=FormStartPosition.CenterParent,ClientSize=new Size(806,600),
              FormBorderStyle=FormBorderStyle.FixedDialog,MaximizeBox=false,MinimizeBox=false,BackColor=Paper,ForeColor=Ink,Font=Font,AutoScroll=true})
        using(var clock=new System.Windows.Forms.Timer{Interval=600}){
            TextAt(f,"用户管理",22,12,165,45,17,Ink,true);
            TextAt(f,"同一个服务和端口，每位用户拥有独立的数据库和文件。",189,17,586,36,10,Grey,false);
            Panel left=new Panel{Bounds=new Rectangle(22,68,223,382),BackColor=Color.White};
            Panel right=new Panel{Bounds=new Rectangle(258,68,526,435),BackColor=Color.White};
            f.Controls.AddRange(new Control[]{left,right});
            var users=new ListBox{Bounds=new Rectangle(12,15,199,232),BorderStyle=BorderStyle.None,IntegralHeight=false,
                Font=new Font("Microsoft YaHei UI",11),ForeColor=Ink,HorizontalScrollbar=true};
            TextAt(left,"用户名称",14,253,190,23,9,Grey,false);
            var input=new TextBox{Bounds=new Rectangle(14,280,194,28),MaxLength=26};
            left.Controls.AddRange(new Control[]{users,input});
            var title=TextAt(right,"等候服务…",17,10,325,42,14,Ink,true);
            var hint=TextAt(right,"",18,55,494,46,9,Grey,false);
            var path=TextAt(right,"",18,103,495,25,9,Green,false);
            TextAt(right,"已配对设备",18,145,175,27,10,Ink,true);
            var devices=new ListBox{Bounds=new Rectangle(17,181,490,115),IntegralHeight=false,HorizontalScrollbar=true,BackColor=Paper,BorderStyle=BorderStyle.None,ForeColor=Ink};
            right.Controls.Add(devices);
            var status=TextAt(f,"输入新用户名称，点击「创建用户」。已有用户可直接选择。",22,506,758,46,10,Green,false);
            TextAt(f,"独立用户仅手动备份原件、回收站与文件记录。恢复到程序旁的新目录，不覆盖原库，不恢复设备凭据。",22,556,775,30,9,Grey,false);
            string pending="",op="",selected="",deviceTag="",fingerprint="";
            DateTime sent=DateTime.MinValue;
            Func<UserRow> current=()=>users.SelectedItem as UserRow;
            Action<string,string> request=(verb,device)=>{
                if(pending!="")return;
                UserRow row=current();
                if(verb!="create"&&row==null)return;
                if(server==null||server.HasExited){status.Text="服务未运行";return;}
                if((verb=="create"||verb=="rename")&&input.Text.Trim()==""){status.Text="请在左侧输入名称。";input.Focus();return;}
                pending=Guid.NewGuid().ToString("N");op=verb;sent=DateTime.Now;
                string data=json.Serialize(new {Op=op,Request=pending,ID=row==null?"":row.ID,Name=input.Text.Trim(),Device=device});
                status.Text="正在处理…";status.ForeColor=Green;
                Send("user "+Convert.ToBase64String(Encoding.UTF8.GetBytes(data)));
            };
            var create=Btn(left,"创建用户",14,325,97,()=>request("create",""),true);
            var rename=Btn(left,"改名",118,325,90,()=>request("rename",""));
            var invite=Btn(right,"生成配对码",358,14,145,()=>{
                var u=current();
                if(u!=null&&u.ID=="owner"&&MessageBox.Show(f,"主用户能访问原库和存储管理。确定要为主用户配对？","主用户配对",MessageBoxButtons.OKCancel,MessageBoxIcon.Warning,MessageBoxDefaultButton.Button2)!=DialogResult.OK)return;
                request("pair","");
            },true);
            var toggle=Btn(right,"停用用户",17,324,138,()=>{
                var u=current();if(u==null)return;
                if(!u.Disabled&&MessageBox.Show(f,"暂停「"+u.Name+"」所有设备的新请求？已保存的数据保留，启用后可继续访问。","停用用户",MessageBoxButtons.YesNo)!=DialogResult.Yes)return;
                request(u.Disabled?"enable":"disable","");
            });
            var revoke=Btn(right,"撤销所选设备",340,324,163,()=>{
                var u=current();int i=devices.SelectedIndex;
                if(u==null||i<0||i>=u.Devices.Length)return;
                string id=S((Dictionary<string,object>)u.Devices[i],"ID");
                if(MessageBox.Show(f,"撤销「"+u.Name+"」的设备 "+id+" ？重新连接需要新的配对码。","撤销设备",MessageBoxButtons.YesNo)!=DialogResult.Yes)return;
                request("revoke",id);
            });
            var backup=Btn(right,"备份此用户",17,377,188,()=>request("backup",""),true);
            var restore=Btn(right,"恢复最新副本",289,377,214,()=>{
                var u=current();if(u==null||u.ID=="owner")return;
                if(MessageBox.Show(f,"将「"+u.Name+"」的最新备份恢复到程序旁的新文件夹。原库不变，副本不会自动上线。继续吗？","恢复独立副本",MessageBoxButtons.OKCancel,MessageBoxIcon.Question)!=DialogResult.OK)return;
                request("restore","");
            });
            bool busy=false;
            Action paint=()=>{
                var row=current();
                if(row==null)return;
                bool owner=row.ID=="owner";
                selected=row.ID;
                title.Text=row.Name;
                hint.Text=row.Disabled?"已停用。启用后，原设备可继续访问。":owner?"主用户可管理硬盘，配对后可访问原有归档。":"该用户只能读写自己的文件。配对码仅用一次，10 分钟内有效。";
                path.Text=(owner?@"TaoVault":@"TaoUsers\"+row.ID)+@"\Catalog\Library.sqlite";
                string key=row.ID+json.Serialize(row.Devices);
                if(key!=deviceTag){
                    int save=devices.SelectedIndex;
                    string prior=devices.SelectedItem as string;
                    devices.BeginUpdate();devices.Items.Clear();
                    foreach(Dictionary<string,object> d in row.Devices){
                        long ms=N(d,"Seen");
                        string when=ms<=0?"尚无记录":new DateTime(1970,1,1,0,0,0,DateTimeKind.Utc).AddMilliseconds(ms).ToLocalTime().ToString("MM-dd HH:mm");
                        devices.Items.Add("  "+S(d,"Name")+"   "+S(d,"ID")+"    "+when+"    "+S(d,"Address"));
                    }
                    if(save>=0&&save<devices.Items.Count&&prior==devices.Items[save] as string)devices.SelectedIndex=save;
                    devices.EndUpdate();deviceTag=key;
                }
                toggle.Text=row.Disabled?"启用用户":"停用用户";
                backup.Enabled=restore.Enabled=toggle.Enabled=rename.Enabled=!owner&&!busy&&pending=="";
                invite.Enabled=!busy&&!row.Disabled&&pending=="";
                revoke.Enabled=!busy&&pending==""&&devices.SelectedIndex>=0;
                create.Enabled=!busy&&pending=="";
            };
            users.SelectedIndexChanged+=(s,e)=>{if(current()!=null){deviceTag="";paint();}};
            devices.SelectedIndexChanged+=(s,e)=>{revoke.Enabled=!busy&&pending==""&&devices.SelectedIndex>=0;};
            Action refresh=()=>{
                var a=Map(latest,"Accounts");
                if(!a.ContainsKey("Users")){status.Text="等待多用户服务启动，请确认两个服务端程序均已更新。";return;}
                var result=Map(a,"Result");
                busy=S(a,"Busy")=="True";
                if(busy){
                    status.Text="正在处理独立用户硬盘任务，请等待完成。";
                    status.ForeColor=Green;
                    sent=DateTime.Now;
                }else if(pending!=""&&pending==S(result,"Request")){
                    bool ok=S(result,"OK")=="True";pending="";
                    status.ForeColor=ok?Green:Color.Firebrick;
                    status.Text=S(result,"Message");
                    if(op=="backup"||op=="restore"){
                        string details=status.Text;
                        status.Text=ok?"操作成功，详细路径见运行记录。":"操作失败，详情见运行记录。";
                        clock.Stop();
                        MessageBox.Show(f,details,op=="backup"?"用户备份":"用户恢复",MessageBoxButtons.OK,ok?MessageBoxIcon.Information:MessageBoxIcon.Error);
                        clock.Start();
                    }
                    if(ok){
                        selected=S(result,"ID");fingerprint="";
                        if(op=="create"||op=="rename"){input.Clear();status.Text=op=="create"?"创建成功。点击「生成配对码」连接电脑或手机。":"名称已更新。";}
                        if(op=="pair"){
                            string dir=selected=="owner"?"TaoVault":Path.Combine("TaoUsers",selected);
                            try{Open(Path.Combine(home,dir,"Pair.html"));status.Text="配对页已打开，将页面中的配对串复制到电脑客户端。";}
                            catch(Exception ex){status.Text=ex.Message;}
                        }
                    }
                }else if(pending!=""&&(DateTime.Now-sent).TotalSeconds>20){
                    pending="";status.Text="服务尚未回应，请检查运行记录。";
                }else if(S(a,"Warning")!=""){status.Text=S(a,"Warning");status.ForeColor=Color.Firebrick;}
                object[] rows=Rows(a,"Users");
                string tag=json.Serialize(rows);
                if(fingerprint!=tag){
                    fingerprint=tag;
                    string wanted=selected;
                    int index=0;
                    users.BeginUpdate();users.Items.Clear();
                    foreach(Dictionary<string,object> x in rows){
                        if(S(x,"ID")==wanted)index=users.Items.Count;
                        users.Items.Add(new UserRow{ID=S(x,"ID"),Name=S(x,"Name"),Disabled=S(x,"Disabled")=="True",Devices=Rows(x,"Devices")});
                    }
                    if(users.Items.Count>0)users.SelectedIndex=index;
                    users.EndUpdate();
                }
                paint();
            };
            clock.Tick+=(s,e)=>refresh();refresh();clock.Start();f.ShowDialog(this);
        }
    }
}

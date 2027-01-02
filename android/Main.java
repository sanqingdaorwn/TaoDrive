package cn.taodrive;

import android.app.*;
import android.app.job.*;
import android.content.*;
import android.database.ContentObserver;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.provider.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;
import static cn.taodrive.Groups.*;

public class Main extends DriveUi {
    final Safety safety=new Safety(this);
    final Set<String> liveIds=new HashSet<>();
    final Extras extras=new Extras(this);
    final AlbumTools tools=new AlbumTools(this);
    final Handler ui=new Handler(Looper.getMainLooper());
    final ExecutorService scanner=Executors.newSingleThreadExecutor(), tasks=Executors.newSingleThreadExecutor(),
            network=Executors.newSingleThreadExecutor();
    final ThreadPoolExecutor thumbs=previewPool(3), covers=previewPool(2);
    static ThreadPoolExecutor previewPool(int workers){
        ThreadPoolExecutor pool=new ThreadPoolExecutor(workers,workers,25,TimeUnit.SECONDS,
            new LinkedBlockingQueue<Runnable>());
        pool.allowCoreThreadTimeOut(true);return pool;
    }
    String cloudRevision="";
    boolean suppressCached;
    SharedPreferences prefs;
    Link link;
    Library lib;
    List<Cloud> cloud=Collections.emptyList(),trash=Collections.emptyList();
    boolean supportsTrash,inTrash,selecting,changing;
    final Set<String> picked=new HashSet<>();
    TextView pickCount,pickAll,pickAction,pickDetails;
    long pickedSize;
    int page=0, filter=-1, epoch=0, connection=0, requestGeneration=0;
    boolean busy, online, checking, cloudTab, visible, observing, registering;
    String status="",networkError="",pending,album="",pendingPin="";
    long pendingSize;
    ProgressBar transferBar;
    TextView transferMetrics,transferPercent;
    ScrollView sc;
    LinearLayout root,body;
    TextView capacityStatus;
    PageMotion deck;
    PageMotion.Screen screen;
    final int[] scrollPositions=new int[4];
    int renderedPage=-1;
    static void keepScroll(ScrollView view,int y){
        if(y<=0)return;
        view.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener(){
            public boolean onPreDraw(){
                if(view.getViewTreeObserver().isAlive())view.getViewTreeObserver().removeOnPreDrawListener(this);
                view.scrollTo(0,y);
                return true;
            }
        });
    }
    TextView badge,report,summary,summarySize;
    Switch auto;
    Future<?> scanTask,transfer;
    Runnable rescan=()->scanLocal();
    ContentObserver observer=new ContentObserver(ui){
        public void onChange(boolean self){
            if(visible&&!registering){ui.removeCallbacks(rescan);ui.postDelayed(rescan,900);}
        }
    };
    boolean supportsCatalog=true;
    int pendingCatalog;
    final Runnable checkCatalog=()->{if(visible&&page==1&&cloudTab&&pendingCatalog>0)refreshCloud(true);};
    static final String UNKNOWN_DIR="原目录未知";
    static final String[] ORDER={"拍摄时间 ↓","拍摄时间 ↑","按地点","上传时间 ↓","文件名","大小 ↓","大小 ↑"};
    static final class Cloud {
        final String name,id,origin,place;
        final long size,time,uploaded,deletedAt,expiresAt;
        final int kind;
        final List<String> folders=new ArrayList<>();
        Cloud(JSONObject f)throws Exception{
            name=f.getString("Name");id=f.getString("ID");size=f.getLong("Size");uploaded=f.getLong("When");
            deletedAt=f.optLong("DeletedAt");expiresAt=f.optLong("ExpiresAt");
            int k=Arrays.asList(Catalog.KINDS).indexOf(f.optString("Media"));
            kind=k<0||k==FOLDER?typeOf(name):k;
            JSONArray a=f.optJSONArray("Folders");
            if(a!=null)for(int i=0;i<a.length();i++)folders.add(a.getString(i));
            if(folders.isEmpty())folders.add(UNKNOWN_DIR);
            long tag=f.optLong("Taken"),camera=f.optLong("Captured"),modified=f.optLong("Modified");
            String source=f.optString("Origin");
            if(tag>0&&source.equals("exif")){time=tag;origin="拍摄";}
            else if(camera>0){time=camera;origin="拍摄";}
            else if(tag>0){time=tag;origin=source.equals("video")?"录制":"文件名推算";}
            else if(modified>0){time=modified;origin="修改";}
            else{time=0;origin="归档";}
            JSONArray geo=f.optJSONArray("Place");
            if(geo==null)geo=f.optJSONArray("GPS");
            if(geo==null||geo.length()<2)place="";
            else{
                double x=geo.getDouble(0),y=geo.getDouble(1);
                place=String.format(Locale.US,"%.2f°%s  %.2f°%s",Math.abs(x),x<0?"S":"N",Math.abs(y),y<0?"W":"E");
            }
        }
        String location(){return place.isEmpty()?"无位置":place;}
        String folder(){return folders.get(0)+(folders.size()>1?" 等 "+folders.size()+" 个目录":"");}
        String stamp(){return origin+" · "+date(time==0?uploaded:time);}
        String description(){
            return stamp()+"  ·  "+location()+"\n"+android.text.TextUtils.join("、",folders);
        }
        static int compare(Cloud a,Cloud b,int sort){
            if(sort==5||sort==6){
                int n=sort==5?Long.compare(b.size,a.size):Long.compare(a.size,b.size);
                if(n!=0)return n;
            }
            if(sort==2){
                if(a.place.isEmpty()!=b.place.isEmpty())return a.place.isEmpty()?1:-1;
                int byPlace=a.place.compareTo(b.place);if(byPlace!=0)return byPlace;
            }
            if(sort==4){int byName=a.name.compareToIgnoreCase(b.name);if(byName!=0)return byName;}
            if(sort!=3&&sort!=4){
                if((a.time==0)!=(b.time==0))return a.time==0?1:-1;
                int t=sort==1?Long.compare(a.time,b.time):Long.compare(b.time,a.time);
                if(t!=0)return t;
            }
            int t=Long.compare(b.uploaded,a.uploaded);return t!=0?t:a.id.compareTo(b.id);
        }
    }
    boolean live(){return !isFinishing()&&!isDestroyed();}
    public void onCreate(Bundle state){
        super.onCreate(state);
        getWindow().getDecorView().setSystemUiVisibility(night?0:View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR |
                (Build.VERSION.SDK_INT>=27?View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR:0));
        getWindow().setStatusBarColor(PAPER);getWindow().setNavigationBarColor(WHITE);
        if(state==null)WindowMotion.launch(this);
        deck=new PageMotion(this,state==null);
        setContentView(deck);
        prefs=getSharedPreferences("vault",0);
        tools.period=prefs.getInt("period",2);
        if(state!=null)try{
            if(!new Link(this,null).pin.equals(state.getString("space")))state=null;
        }catch(Exception invalid){state=null;}
        if(state!=null){
            int f=state.getInt("smart",0);
            if(f>=0&&f<extras.filters.length)extras.filter=f;
            extras.person=state.getString("person","");
        }
        if(state!=null){tools.query=state.getString("query","");tools.stars=state.getBoolean("stars");}
        if(state!=null){pending=state.getString("pending");pendingSize=state.getLong("pendingSize");pendingPin=state.getString("pendingPin","");page=state.getInt("page");cloudTab=state.getBoolean("cloud");inTrash=cloudTab&&state.getBoolean("trash");filter=state.getInt("filter",-1);}
        if(state!=null){
            album=state.getString("album","");geoFilter=state.getString("place","");
            anchorId=state.getString("anchor","");anchorTop=state.getInt("top");anchorIndex=state.getInt("first");
            restorePhoto=state.getString("photo","");
            lastVideo=state.getString("lastVideo","");reveal=state.getString("reveal","");
        }
        open();
    }
    protected void onSaveInstanceState(Bundle out){
        captureAnchor();
        if(link!=null)out.putString("space",link.pin);
        out.putInt("smart",extras.filter);out.putString("person",extras.person);
        out.putString("query",tools.query);out.putBoolean("stars",tools.stars);
        out.putString("album",album);out.putString("place",geoFilter);
        out.putString("anchor",anchorId);out.putInt("first",anchorIndex);out.putInt("top",anchorTop);
        out.putString("photo",viewer!=null?viewer.currentId():restorePhoto);
        out.putString("lastVideo",lastVideo);out.putString("reveal",reveal);
        super.onSaveInstanceState(out);out.putString("pending",pending);out.putLong("pendingSize",pendingSize);out.putString("pendingPin",pendingPin);out.putInt("page",page);
        out.putBoolean("cloud",cloudTab);out.putBoolean("trash",inTrash);out.putInt("filter",filter);
    }
    void open(){
        if(prefs.contains("config")){
            try{link=new Link(this,null);}catch(Exception invalid){status="配对信息不可用，请重新扫码";link=null;}
        }
        registering=link!=null&&!prefs.getBoolean("intro2",false);
        render(page==1);
        if(link!=null&&!registering&&(extras.filter==1||extras.filter==2))extras.load();
    }
    protected void onResume(){
        super.onResume();visible=true;
        if(Privacy.enabled(this)&&((Privacy)getApplication()).locked)return;
        if(viewer!=null&&!viewer.isShowing())viewer.show();
        watchTransfer();safety.watch();restoreViewer();
        if(fromPlayer){
            fromPlayer=false;
            if(page==1&&cloudTab&&online&&!cloud.isEmpty()){
                if(pendingCatalog>0){ui.removeCallbacks(checkCatalog);ui.postDelayed(checkCatalog,7500);}
                return;
            }
        }
        if(link!=null&&!registering){
            if(lib!=null)for(int t=0;t<4;t++)if(lib.permission[t]!=Library.access(this,t)){
                lib=null;if(!cloudTab){album=geoFilter="";render(false);}break;
            }
            scanLocal();refreshCloud(false);updateStorage();
        }
    }
    protected void onPause(){
        if(deck!=null)deck.finishNow();
        captureAnchor();gestures.stop();visible=false;ui.removeCallbacks(safety.poll);ui.removeCallbacks(safety.originals.wake);ui.removeCallbacks(rescan);super.onPause();
    }
    protected void onStop(){
        if(viewer!=null&&Privacy.enabled(this))viewer.hide();
        super.onStop();
    }
    public void onTrimMemory(int level){
        super.onTrimMemory(level);
        if(level>=android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN){
            cache.trimToSize(3*1024*1024);
            VideoCovers.rendered.trimToSize(1);
        }
    }
    protected void onDestroy(){
        if(viewer!=null){PhotoView old=viewer;viewer=null;old.dismiss();old.dispose();}
        if(observing)getContentResolver().unregisterContentObserver(observer);
        ui.removeCallbacksAndMessages(null);safety.client.io.shutdownNow();storageReader.shutdownNow();scanner.shutdownNow();tasks.shutdownNow();network.shutdownNow();thumbs.shutdownNow();covers.shutdownNow();super.onDestroy();
    }
    public void onBackPressed(){
        if(page==1&&selecting){endPicking();render(true);return;}
        if(page==1&&focusGallery){focusGallery=false;render(true);return;}
        if(page==1&&inTrash){remote();return;}
        if(page!=0 && !registering){go(0);return;}
        if(busy){moveTaskToBack(true);return;}
        super.onBackPressed();
    }
    void scanLocal(){
        if(link==null||registering)return;
        if(!observing){
            try{getContentResolver().registerContentObserver(Uri.parse("content://media"),true,observer);observing=true;}
            catch(SecurityException ignored){}
        }
        if(scanTask!=null)scanTask.cancel(true);
        final int ticket=++epoch;
        scanTask=scanner.submit(()->{
            try {
                Library next=Library.scan(this,prefs,-1);
                safety.index(link,next);
                ui.post(()->{if(ticket==epoch&&live()&&!registering){lib=next;if(page==0||page==1&&!cloudTab||page==3)render(true);}});
            }catch(InterruptedException ignored){}
        });
    }
    void refreshCloud(boolean force){
        if(link==null||registering||changing||checking || (!force&&online&&SystemClock.elapsedRealtime()-lastCloud<20000))return;
        checking=true;paintBadge();
        final int ticket=++requestGeneration;
        final boolean loadCache=cloud.isEmpty()&&!suppressCached&&cloudRevision.isEmpty();
        final String previous=online?cloudRevision:"";
        final Link nas=link;
        network.execute(()->{
            List<Cloud> next=new ArrayList<>();
            try {
                Catalog cachedCatalog=null;
                List<Cloud> fromDisk=null;
                if(loadCache){
                    try{
                        Catalog local=Offline.browse(nas,true);
                        if(local!=null){
                            ArrayList<Cloud> cached=new ArrayList<>();
                            for(int i=0;i<local.items.length();i++)cached.add(new Cloud(local.items.getJSONObject(i)));
                            cachedCatalog=local;fromDisk=cached;
                            ui.post(()->{if(live()&&link==nas&&ticket==requestGeneration&&cloud.isEmpty()){
                                nas.offline=true;cloud=cached;setIds();if(page==1&&cloudTab)render(true);
                            }});
                        }
                    }catch(Exception ignored){}
                }
                Catalog update=Offline.browse(nas,false,cachedCatalog==null?previous:cachedCatalog.revision);
                if(update==null&&cachedCatalog==null){
                    ui.post(()->{
                        if(!live()||link!=nas||ticket!=requestGeneration)return;
                        lastCloud=SystemClock.elapsedRealtime();checking=false;online=true;nas.offline=false;
                        networkError="";paintBadge();
                        ui.removeCallbacks(checkCatalog);
                        if(visible&&pendingCatalog>0&&cloudTab&&page==1)ui.postDelayed(checkCatalog,7500);
                        safety.watch();
                    });
                    Spaces.refresh(nas);return;
                }
                final Catalog catalog=update==null?cachedCatalog:update;
                if(update==null)next.addAll(fromDisk);
                else for(int i=0;i<catalog.items.length();i++)next.add(new Cloud(catalog.items.getJSONObject(i)));
                List<Cloud> bin=new ArrayList<>();
                for(int i=0;i<catalog.trash.length();i++)bin.add(new Cloud(catalog.trash.getJSONObject(i)));
                ui.post(()->{
                    if(!live()||link!=nas||ticket!=requestGeneration)return;
                    suppressCached=false;cloudRevision=catalog.revision;
                    nas.offline=false;nas.posters=catalog.posters;supportsCatalog=catalog.supported;pendingCatalog=catalog.pending;
                    supportsTrash=catalog.hasTrash;trash=bin;
                    if(cloudTab&&!supportsTrash)endPicking();
                    ui.removeCallbacks(checkCatalog);
                    if(pendingCatalog>0&&cloudTab&&page==1)ui.postDelayed(checkCatalog,7500);
                    checking=false;online=true;cloud=next;setIds();networkError="";lastCloud=SystemClock.elapsedRealtime();safety.watch();
                    if(!registering){render(true);restoreViewer();}else paintBadge();
                });
                Spaces.refresh(nas);
            }catch(Exception e){
                ui.post(()->{
                    if(!live()||link!=nas||ticket!=requestGeneration)return;
                    checking=false;online=false;nas.offline=true;if(cloudTab)endPicking();trash=Collections.emptyList();networkError=reason(e);
                    cloudRevision="";
                    if(networkError.contains("401")||networkError.contains("403")||networkError.contains("重新配对")){
                        suppressCached=true;cloud=Collections.emptyList();setIds();
                    }
                    if(!registering)render(true);else paintBadge();
                });
            }
        });
    }
    void refreshBadges(){
        if(page!=1||listView==null||inTrash||!(listView.getAdapter() instanceof FilesAdapter))return;
        FilesAdapter rows=(FilesAdapter)listView.getAdapter();
        for(int i=0;i<listView.getChildCount();i++){
            int pos=listView.getFirstVisiblePosition()+i;if(pos<0||pos>=rows.getCount())continue;
            Object tag=listView.getChildAt(i).getTag();if(!(tag instanceof FilesAdapter.Holder))continue;
            Object obj=rows.getItem(pos);
            safety.badge(((FilesAdapter.Holder)tag).security,obj instanceof Cloud?(Cloud)obj:null,obj instanceof Library.Doc?(Library.Doc)obj:null,rows.grid);
        }
    }
    void setIds(){liveIds.clear();for(Cloud f:cloud)liveIds.add(f.id);}
    long lastCloud;
    void paintBadge(){
        if(badge==null)return;
        badge.setText(checking?"连接中":online?"●  已直连":"重试连接");
        badge.setTextColor(online||checking?GREEN:RED);
        badge.setContentDescription(checking?"正在连接 NAS":online?"已直连，打开 NAS 归档":"未连接，点按重新连接 NAS");
        badge.setBackground(new android.graphics.drawable.InsetDrawable(touch(online||checking?MINT:CAUTION,20),0,dp(6),0,dp(6)));
    }
    void go(int dest){
        if(dest!=1)focusGallery=false;
        if(dest==0||dest==3)updateStorage();
        endPicking();inTrash=false;page=dest;render(false);
        if(page!=0)refreshCloud(page==1&&cloudTab&&pendingCatalog>0);
    }
    void render(boolean keep){
        if(!live())return;
        if(renderedPage>=0&&sc!=null&&sc.isLaidOut())scrollPositions[renderedPage]=sc.getScrollY();
        int y=link!=null&&!registering&&(keep||renderedPage!=page)?scrollPositions[page]:0;
        String oldKey=activeAlbum;
        captureAnchor();
        activeAlbum=page==1&&link!=null&&!registering?albumKey():"";
        if(!keep||!oldKey.isEmpty()&&!oldKey.equals(activeAlbum)){
            anchorIndex=anchorTop=0;anchorId=reveal="";
            int[] point=points.get(activeAlbum);
            if(point!=null){anchorIndex=point[0];anchorTop=point[1];anchorId=anchors.getOrDefault(activeAlbum,"");}
        }
        thumbs.getQueue().clear();covers.getQueue().clear();
        screen=new PageMotion.Screen(this);root=screen;
        renderedPage=screen.section;
        galleryVersion++;
        sc=null;badge=report=summary=summarySize=thumbHint=capacityStatus=null;auto=null;listView=null;
        boolean intro=link==null||registering;
        if(!intro&&page!=1){
            LinearLayout head=row(root);pad(head,inset(),6);if(page==0)screen.brand=glyph(head,LEAF,GREEN,27);
            TextView label=bold(head,new String[]{"桃夭云盘","相册","传输","我的"}[page],26,INK);
            weight(label);titleRole(label);margins(label,page==0?8:0,0,4,0);
            badge=bold(head,"",13,GREEN);pad(badge,13,7);badge.setGravity(Gravity.CENTER);badge.setSingleLine();badge.setMinWidth(dp(100));badge.setMinHeight(dp(48));asButton(badge);paintBadge();
            badge.setOnClickListener(v->{if(online){cloudTab=true;filter=-1;album=geoFilter="";go(1);}else{refreshCloud(true);toast("正在重新连接 NAS");}});
        }
        if(!intro&&page==1){
            gallery();restoreAnchor();
        }else{
            sc=new ScrollView(this);sc.setFillViewport(true);sc.setVerticalScrollBarEnabled(false);
            root.addView(sc,params(MATCH,0));weight(sc);
            body=col(null);body.setPadding(dp(inset()),dp(6),dp(inset()),dp(24));sc.addView(body);
            if(intro)intro();
            else if(page==0)dashboard();
            else if(page==2)transfers();
            else settings();
            keepScroll(sc,y);
        }
        if(!intro){
            if(page==0)foot();
            if(page!=1||!focusGallery&&!selecting)navigation();
        }
        deck.show(screen);
    }
    void navigation(){
        LinearLayout footer=col(root);screen.footer=footer;
        line(footer);
        PageMotion.Track tabs=new PageMotion.Track(this,PageMotion.Track.NAV,page);
        screen.navigation=tabs;footer.addView(tabs,params(MATCH,WRAP));
        tabs.setBackgroundColor(WHITE);pad(tabs,4,4);
        String[] labels={"首页","相册","传输","我的"};
        for(int i=0;i<4;i++){
            int target=i;boolean on=page==i;
            LinearLayout tab=col(tabs);weight(tab);tab.setGravity(Gravity.CENTER);pad(tab,1,4);
            tab.setMinimumHeight(dp(52));tab.setBackground(touch(0,16));
            int ink=on?GREEN:MUTED;
            View mark=glyph(tab,HOME+i,ink,24);mark.setLayoutParams(params(50,30));
            pad(mark,14,4);gap(tab,1);
            TextView txt=txt(tab,labels[i],12,ink);txt.setGravity(Gravity.CENTER);
            if(on)txt.setTypeface(Typeface.DEFAULT_BOLD);
            tab.setSelected(on);tab.setContentDescription(labels[i]);asButton(tab);
            txt.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            tab.setOnClickListener(v->{
                if(page==target)return;
                if(target==1){extras.filter=0;cloudTab=false;filter=-1;album=geoFilter="";}
                go(target);
            });
        }
    }
    void intro(){
        gap(body,26);View brand=glyph(body,LEAF,GREEN,78);screen.brand=brand;pad(brand,14,14);
        brand.setBackground(bg(night?PALE:0xffffede4,24));gap(body,20);
        titleRole(bold(body,link==null?"桃夭云盘":"选择媒体访问范围",27,INK));
        gap(body,11);
        if(link==null){
            txt(body,"手机与 NAS 加密直连，原片存到自己的硬盘。",15,MUTED);
            gap(body,25);LinearLayout c=card(body);
            info(c,NAS,"启动 NAS 管理中心","双击「00-一键启动服务端.cmd」，保持服务运行",null);line(c);
            info(c,QR,"选择「主用户配对」","手机扫描管理中心生成的配对码，10 分钟内有效",null);
            gap(body,22);
            button(body,"扫码连接 NAS",v->scanQR());gap(body,10);
            action(body,"相机权限设置",v->systemSettings());
        }else{
            txt(body,"NAS 已配对。授权后在本机整理分类和统计，上传前由你选择备份范围。",15,MUTED);
            gap(body,24);LinearLayout c=card(body);
            info(c,PHOTO,"照片和视频","相机、截图、录屏及其他相册",null);line(c);
            info(c,AUDIO,"音乐和录音","读取系统媒体库中的音频文件",null);
            gap(body,20);
            button(body,"授权媒体并进入首页",v->ask(true,true));
            if(Build.VERSION.SDK_INT>=33)action(body,"只授权照片和视频",v->ask(true,false));
            action(body,"暂时跳过",v->finishIntro());
            gap(body,12);
            txt(body,"可在「我的」中调整授权。只选择部分照片时，仅统计已选内容。",13,MUTED);
        }
        report=txt(body,status,13,RED);
    }
    void finishIntro(){
        prefs.edit().putBoolean("intro2",true).apply();registering=false;page=0;render(false);
        scanLocal();refreshCloud(false);updateStorage();
    }
    void systemSettings(){
        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())));
    }
    void ask(boolean visual,boolean audio){
        requestPermissions(Library.requests(Build.VERSION.SDK_INT,visual,audio),8);
    }
    void scanQR(){
        if(busy||Transfers.running)return;
        if(!Library.granted(this,"android.permission.CAMERA"))requestPermissions(new String[]{"android.permission.CAMERA"},7);
        else startActivityForResult(new Intent(this,Scan.class),1);
    }
    @Override public void onRequestPermissionsResult(int code,String[] perms,int[] res){
        super.onRequestPermissionsResult(code,perms,res);
        if(code==7){
            if(res.length>0&&res[0]==0)scanQR();else toast("扫码需要相机权限");
        }else if(code==9){
            boolean allow=Library.granted(this,Catalog.PERMISSION);
            prefs.edit().putBoolean("photoGeo",allow).apply();
            toast(allow?"已允许读取所选照片中的拍摄地":"未获得照片位置权限");
            render(true);
        }else if(code==8){
            if(registering)finishIntro();else{lib=null;album="";render(true);scanLocal();}
            boolean any=false;for(int r:res)if(r==0)any=true;
            if(!any)toast("尚未授权，可在「我的」中打开系统权限设置");
        }
    }
    void choose(){
        if(!busy)startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(195),2);
    }
    String detail(int k){
        if(lib==null)return "扫描中…";
        if(lib.unavailable[k])return k==FOLDER?"重新选目录":"读取失败";
        if(lib.permission[k]==0)return k==FOLDER?"选择目录":"点击授权";
        return count(lib.number[k])+UNITS[k]+" · "+size(lib.volume[k]);
    }
    void tile(LinearLayout r,int k) {
        LinearLayout t=col(r);weight(t);pad(t,13,12);t.setBackground(touch(WHITE,17));
        if(k%2==0)margins(t,0,0,5,0);else margins(t,5,0,0,0);
        LinearLayout top=row(t);
        View icon=glyph(top,k,TINT[k],33);icon.setBackground(bg(Groups.PALE[k],11));pad(icon,6,6);
        TextView title=bold(top,TYPES[k],15,INK);weight(title);margins(title,9,0,1,0);glyph(top,ARROW,MUTED,15);
        gap(t,8);
        txt(t,detail(k),13,MUTED);
        asButton(t);t.setOnClickListener(v->{
            if(k==FOLDER && (!prefs.contains("folder")||(lib!=null&&lib.unavailable[k]))){choose();return;}
            if(k!=FOLDER && Library.access(this,k)==0){ask(k!=AUDIO,k==AUDIO);return;}
            filter=k;cloudTab=false;album=geoFilter="";go(1);
        });
    }
    void dashboard(){
        LinearLayout capacity=storage(body);
        gap(capacity,12);line(capacity);
        capacityRow(capacity,"NAS 存储与备份");
        gap(body,14);safety.panel(body);
        LinearLayout top=heading(body,"本机媒体");
        action(top,"重新扫描",v->{scanLocal();refreshCloud(true);toast("正在扫描本机媒体");});
        LinearLayout first=row(body);tile(first,PHOTO);tile(first,VIDEO);
        if(wide()){
            margins(first.getChildAt(1),5,0,5,0);tile(first,AUDIO);margins(first.getChildAt(2),5,0,5,0);tile(first,FOLDER);
        }else{gap(body,10);LinearLayout second=row(body);tile(second,AUDIO);tile(second,FOLDER);}
        if(Library.access(this,PHOTO)==1||Library.access(this,VIDEO)==1){
            action(body,"照片和视频为部分授权 · 调整范围",v->ask(true,false));
        }
        LinearLayout title=heading(body,"手机自动上传");
        auto=toggle(title,prefs.getBoolean("auto",false),"定期备份",this::enableAuto);
        txt(body,"仅在非计费网络上传。下方勾选的分类也用于立即同步。",14,MUTED);
        gap(body,10);
        LinearLayout shortcuts=strip(body);
        action(shortcuts,"选全部图片",v->selectType(PHOTO));
        action(shortcuts,"选全部视频",v->selectType(VIDEO));
        action(shortcuts,"选全部音频",v->selectType(AUDIO));
        LinearLayout c=card(body);
        for(int g=0;g<LABELS.length;g++){
            if(g>0)line(c);
            final int group=g;int k=KIND[g];
            boolean allowed=Library.access(this,k)>0&&(lib==null||!lib.unavailable[k]);
            LinearLayout r=row(c);r.setMinimumHeight(dp(55));
            View small=glyph(r,k,night?GREEN:TINT[k],19);margins(small,0,0,11,0);
            LinearLayout words=col(r);weight(words);txt(words,LABELS[g],15,INK);gap(words,3);
            txt(words,!allowed?detail(k):lib==null?"正在扫描":count(lib.count[g])+" "+UNITS[k]+" · "+size(lib.bytes[g]),12,MUTED);
            boolean chosen=selected(Library.mask(prefs),group);
            if(!allowed&&!chosen){
                action(r,k==FOLDER?"选择":"授权",v->{if(k==FOLDER)choose();else ask(k!=AUDIO,k==AUDIO);});
            }else{
                Switch s=toggle(r,chosen,LABELS[g],(v,on)->{
                    int mask=Library.mask(prefs);
                    if(busy||Transfers.running){v.setChecked(selected(mask,group));return;}
                    if(on==selected(mask,group))return;
                    setMask(on?mask|(1<<group):mask&~(1<<group));
                    if(!allowed)render(true);
                });
                s.setEnabled(!busy&&!Transfers.running);
                r.setOnClickListener(v->{if(s.isEnabled())s.toggle();});
            }
        }
        gap(body,8);action(body,prefs.contains("folder")?"更换自定义目录":"添加自定义目录",v->choose());
    }
    void foot(){
        LinearLayout tray=col(root);tray.setBackgroundColor(WHITE);pad(tray,inset(),8);
        LinearLayout bar=row(tray);LinearLayout text=col(bar);weight(text);
        summary=bold(text,"",14,INK);gap(text,3);summarySize=txt(text,"",12,MUTED);updateSummary();
        TextView b=button(bar,busy||Transfers.running?"查看进度":"立即同步",v->{if(busy||Transfers.running)go(2);else sync();});
        b.setMinWidth(dp(stacked()?105:128));b.setMinHeight(dp(50));
    }
    void updateSummary(){
        if(summary==null)return;
        int mask=Library.mask(prefs);
        summary.setText(mask==0?"请选择备份范围":lib==null?"正在扫描":"已选 "+count(lib.sum(mask,false))+" 个文件");
        summarySize.setText(mask==0?"默认保留手机原件":lib==null?"读取本机媒体库":size(lib.sum(mask,true))+" · 按内容去重");
    }

    void selectType(int k){
        if(busy)return;
        if(Library.access(this,k)==0){ask(k!=AUDIO,k==AUDIO);return;}
        int mask=Library.mask(prefs);
        for(int i=0;i<KIND.length;i++)if(KIND[i]==k)mask|=1<<i;
        if(mask!=Library.mask(prefs)){setMask(mask);render(true);}
        toast("已选中所有可访问的"+TYPES[k]+"分类，其他选项保留");
    }
    void setMask(int mask){
        if(prefs.getBoolean("auto",false)){
            schedule(false);
            toast("范围已变化，定期备份已暂停，请确认后重新开启");
            if(auto!=null)auto.setChecked(false);
        }
        prefs.edit().putInt("scope",mask).apply();updateSummary();
    }
    void schedule(boolean on){
        JobScheduler jobs=getSystemService(JobScheduler.class);jobs.cancel(28);
        if(on){
            JobInfo job=new JobInfo.Builder(28,new ComponentName(this,SyncJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).setPeriodic(3600000L).setPersisted(true).build();
            if(jobs.schedule(job)!=JobScheduler.RESULT_SUCCESS){toast("系统未允许定期任务");on=false;}
        }
        prefs.edit().putBoolean("auto",on).putInt("scheduledScope",on?Library.mask(prefs):0).apply();
    }
    void enableAuto(CompoundButton v,boolean on){
        if(on==prefs.getBoolean("auto",false))return;
        if(!on){schedule(false);return;}
        v.setChecked(false);
        int mask=Library.mask(prefs);
        if(!ready(mask,false))return;
        String scope=Groups.title(mask);
        new AlertDialog.Builder(this).setTitle("开启定期备份？")
          .setMessage(scope+"\n\n约每小时在非计费网络上检查一次，具体时间由安卓系统安排。授权范围内的现有和新增文件都将上传，手机原件保留。")
          .setPositiveButton("开启",(d,i)->{if(mask==Library.mask(prefs)){schedule(true);render(true);}})
          .setNegativeButton("取消",null).show();
    }
    boolean ready(int mask,boolean now){
        if(mask==0){toast("请先在首页勾选至少一类文件");return false;}
        if(lib==null){toast("正在扫描，请稍候");return false;}
        int missing=lib.missing(mask);
        if(missing>=0){toast("请重新授权"+TYPES[missing]+"或关闭对应类别");return false;}
        if(now&&lib.sum(mask,false)==0){toast("当前范围内没有可上传的文件");return false;}
        return true;
    }
    String reason(Exception e){
        if(e instanceof InterruptedException)return "已暂停，可再次同步继续";
        return e.getMessage()==null?"操作未完成，请重试":e.getMessage();
    }
    interface Work{String run()throws Exception;}
    void message(String s){
        ui.post(()->{if(live()){status=s;if(report!=null)report.setText(s);}});
    }
    void perform(String initial,Work w,boolean log){
        if(busy){toast("上一个任务仍在进行");return;}
        busy=true;status=initial;render(true);
        transfer=tasks.submit(()->{
            String result;
            boolean ok=false;
            try{result=w.run();ok=true;}
            catch(Exception e){result="未完成 · "+reason(e);}
            final String text=result;final boolean success=ok;
            if(log)prefs.edit().putString("report",text).putLong("reportTime",System.currentTimeMillis()).apply();
            ui.post(()->{
                if(!live())return;
                busy=false;status=text;
                if(!success||log||!text.isEmpty())toast(text);
                render(true);
                if(log){lastCloud=0;refreshCloud(true);scanLocal();}
            });
        });
    }
    void sync(){
        int mask=Library.mask(prefs);
        if(busy||Transfers.running||!ready(mask,true))return;
        new AlertDialog.Builder(this).setTitle("同步到已配对的 NAS？")
            .setMessage(Groups.title(mask)+"\n\n共 "+count(lib.sum(mask,false))+" 个文件，约 "+size(lib.sum(mask,true))
                +"。相同内容只存一份，保留手机原件。可能使用流量。上传时可在系统通知查看进度。")
            .setPositiveButton("开始同步",(d,i)->{
                page=2;
                Transfers.begin(this);
            }).setNegativeButton("取消",null).show();
    }
    final Runnable transferWatch=new Runnable(){
        boolean last;
        long shown=-1;
        public void run(){
            if(!live()||!visible)return;
            long stamp=prefs.getLong("reportTime",0);
            boolean changed=shown>=0&&stamp!=shown;shown=stamp;
            if(last!=Transfers.running||(!Transfers.running&&changed)){
                last=Transfers.running;
                if(!last){lastCloud=0;refreshCloud(true);scanLocal();}
                if(page==2||page==0||page==1)render(true);
            }
            if(last&&page==2&&report!=null){report.setText(Transfers.line);TransferRun.draw(transferBar,transferMetrics,transferPercent);}
            if(last||prefs.getString("manual","").equals("running"))ui.postDelayed(this,900);
        }
    };
    void watchTransfer(){ui.removeCallbacks(transferWatch);ui.postDelayed(transferWatch,450);}
    void transfers(){
        LinearLayout c=card(body);pad(c,18,17);
        long time=prefs.getLong("reportTime",0);
        boolean paused=!Transfers.running&&!busy&&"paused".equals(prefs.getString("manual",""));
        LinearLayout head=row(c);
        View emblem=glyph(head,SYNC,GREEN,42);emblem.setBackground(bg(MINT,14));pad(emblem,10,10);
        LinearLayout words=col(head);weight(words);margins(words,12,0,4,0);
        titleRole(bold(words,busy||Transfers.running?"正在传输":paused?"传输已暂停":time>0?"上次传输":"尚无传输记录",18,INK));
        gap(words,4);
        txt(words,!Transfers.running&&!busy&&time>0?date(time):"手机  →  NAS",13,MUTED);
        transferBar=null;transferMetrics=null;transferPercent=null;
        if(Transfers.running){
            transferPercent=bold(stacked()?c:head,"",25,GREEN);
            transferPercent.setFontFeatureSettings("tnum");
        }
        gap(c,14);
        report=txt(c,Transfers.running?Transfers.line:busy?status:prefs.getString("report","选择要归档的照片、视频或文件，开始第一次同步。"),15,INK);
        report.setLineSpacing(dp(4),1f);
        if(Transfers.running){
            gap(c,8);
            transferBar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
            transferBar.setIndeterminate(true);
            transferBar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(PALE));
            transferBar.setProgressTintList(android.content.res.ColorStateList.valueOf(GREEN));
            transferBar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(GREEN));
            c.addView(transferBar,params(MATCH,14));gap(c,7);
            transferMetrics=txt(c,"正在准备队列…",13,MUTED);
            TransferRun.draw(transferBar,transferMetrics,transferPercent);
        }
        Transfers.controls(this,c);
        TransferRun.issues(this,c);
        tools.retryButton(c);
        if(!Transfers.running&&!busy&&!paused){gap(c,12);button(c,"立即同步",v->sync());}
        heading(body,"传输设置");
        LinearLayout info=card(body);
        String scopes=Groups.title(Library.mask(prefs));
        info(info,LIB,"备份范围",scopes.isEmpty()?"去首页选择":scopes,v->go(0));separator(info);
        info(info,TIME,"定期备份",prefs.getBoolean("auto",false)?"已开启 · 仅非计费网络":"未开启",v->go(0));
        if(prefs.contains("periodicReport")){
            txt(info,"上次定期备份 · "+date(prefs.getLong("periodicTime",0)),12,MUTED);
            txt(info,prefs.getString("periodicReport",""),13,MUTED);
        }
        separator(info);
        info(info,CLOUD,"手动上传",prefs.getBoolean("manualUnmetered",false)?"仅非计费网络":"允许移动数据",v->{
            if(Transfers.running||busy){toast("请在传输结束后调整");return;}
            new AlertDialog.Builder(this).setTitle("手动上传使用的网络")
              .setItems(new String[]{"允许移动数据与 Wi-Fi","仅非计费网络"},(d,i)->{
                  prefs.edit().putBoolean("manualUnmetered",i==1).apply();render(true);
              }).show();
        });
        separator(info);info(info,NAS,"NAS 文件",online?cloud.size()+" 个归档":checking?"正在连接":networkError,v->remote());
        gap(body,18);
        if(Transfers.running||busy)txt(body,"上传由后台任务执行，中断后可续传已接收的分块。",13,MUTED);
        action(body,"刷新连接",v->refreshCloud(true));
    }
    String accessText(int k){
        int a=Library.access(this,k);return a==2?"全部授权":a==1?"部分授权，点此重新选择":"未授权";
    }
    String storageDetail="查看主盘、备份盘和任务进度";
    final ExecutorService storageReader=Executors.newSingleThreadExecutor();
    void capacityRow(LinearLayout parent,String name){
        info(parent,NAS,name,storageDetail,v->openStorage(),label->{
            capacityStatus=label;label.setMinLines(stacked()?3:2);
        });
    }
    void updateStorage(){
        final Link current=link;
        if(current==null||registering)return;
        if(!current.member.isEmpty()){storageDetail="可在 NAS 管理中心手动独立备份个人库，手机端不支持清理原件";return;}
        storageReader.execute(()->{
            String detail;
            try{detail=Storage.summary(new JSONObject(current.get("/storage")));}
            catch(Exception e){
                String msg=String.valueOf(e.getMessage());
                detail=(msg.startsWith("NAS HTTP 400")||msg.startsWith("NAS HTTP 404"))?"请升级 NAS 服务端到 0.6":"点击重新读取 NAS 存储信息";
            }
            final String result=detail;
            ui.post(()->{
                if(live()&&link==current&&!registering&&!result.equals(storageDetail)){
                    storageDetail=result;if(capacityStatus!=null)capacityStatus.setText(result);
                }
            });
        });
    }
    void openStorage(){if(link!=null&&!link.member.isEmpty()){toast("仅主用户可以设置存储与备份");return;}startActivity(new Intent(this,Storage.class));}
    void settings(){
        LinearLayout account=card(body);pad(account,16,12);
        LinearLayout hero=row(account);
        View mark=glyph(hero,LEAF,GREEN,52);pad(mark,9,9);mark.setBackground(bg(night?PALE:0xffffede4,18));
        LinearLayout words=col(hero);weight(words);margins(words,14,0,0,0);
        TextView role=bold(words,link.member.isEmpty()?"我的 NAS":"独立空间",20,INK);titleRole(role);gap(words,5);
        shortText(txt(words,online?link.route()+" · "+link.host:checking?"正在连接 NAS":networkError,14,online?GREEN:MUTED));
        hero.setMinimumHeight(dp(64));hero.setBackground(touch(0,12));asButton(hero);
        hero.setOnClickListener(v->refreshCloud(true));hero.setContentDescription(role.getText()+"，"+(online?"已直连":"未连接")+"，点按刷新");
        gap(account,10);separator(account);extras.updates(account);
        heading(body,"归档与备份");
        LinearLayout c=card(body);
        capacityRow(c,"存储与备份");separator(c);
        info(c,LIB,"NAS 文件","在线播放、另存到手机",v->remote());separator(c);
        info(c,QR,"更换配对设备","新配对会重置备份设置",v->{
            if(busy||Transfers.running){toast("请等待当前传输完成");return;}
            new AlertDialog.Builder(this).setTitle("重新扫码配对？").setMessage("成功后会重置本机备份范围与定期任务。")
                .setPositiveButton("扫码",(d,i)->scanQR()).setNegativeButton("取消",null).show();
        });
        extras.settings(body);
        heading(body,"媒体与目录");LinearLayout m=card(body);
        info(m,PHOTO,"照片 / 视频",accessText(PHOTO)+" / "+accessText(VIDEO),v->ask(true,false));separator(m);
        info(m,AUDIO,"音频",accessText(AUDIO),v->ask(false,true));separator(m);
        info(m,FOLDER,"自定义目录",Library.folderLabel(prefs)+" · 仅第一层",v->choose());separator(m);
        if(Build.VERSION.SDK_INT>=29){
            boolean geo=prefs.getBoolean("photoGeo",false)&&Library.granted(this,Catalog.PERMISSION);
            info(m,LOCATION,"从照片补充拍摄地",geo?"已启用 · 点击关闭":"未启用 · 仅在同步所选照片时读取",v->{
                if(geo){prefs.edit().putBoolean("photoGeo",false).apply();render(true);return;}
                new AlertDialog.Builder(this).setTitle("补充照片拍摄地？").setMessage("同步时读取照片中已有的经纬度，保留两位小数后直传已配对 NAS。不会获取手机实时位置，也不会上传到地图服务。关闭后不会清除已保存的拍摄地。")
                  .setPositiveButton("继续",(d,i)->{
                      if(Library.granted(this,Catalog.PERMISSION)){prefs.edit().putBoolean("photoGeo",true).apply();render(true);}
                      else requestPermissions(new String[]{Catalog.PERMISSION},9);
                  }).setNegativeButton("取消",null).show();
            });separator(m);
        }
        info(m,KEY,"系统权限设置","管理媒体授权和相机权限",v->systemSettings());
        gap(body,18);txt(body,"桃夭云盘 0.9.15   ·   P2P 直连",13,MUTED).setGravity(Gravity.CENTER);
        gap(body,8);report=txt(body,status,13,GREEN);
    }
    void remote(){tools.query="";tools.stars=false;cloudTab=true;filter=-1;album=geoFilter="";go(1);}
    protected void onActivityResult(int n,int result,Intent data){
        super.onActivityResult(n,result,data);
        if(extras.result(n,result,data))return;
        if(n==PLAY){
            fromPlayer=true;
            if(data!=null&&result==RESULT_OK&&data.hasExtra("played")){
                String id=data.getStringExtra("played");
                reveal=id;
                if(data.getBooleanExtra("video",false))lastVideo=id;
                showPlayed();
                if(data.getBooleanExtra("more",false))for(Cloud f:cloud)if(f.id.equals(id)){options(f);break;}
            }
            return;
        }
        if(n==62){if(result==RESULT_OK&&data!=null)tools.receive(data.getData());else tools.download=null;return;}
        if(n==4){if(result==RESULT_OK){toast("已移到系统回收站，NAS 归档保留");safety.reset();scanLocal();}return;}
        if(result!=RESULT_OK||data==null)return;
        if(n==1){
            if(Transfers.running||SyncJob.active.get()>0){toast("请等待当前任务结束后重新扫码");return;}
            perform("正在核对 NAS 证书…",()->{
                Link next=new Link(this,data.getStringExtra("qr"));
                synchronized(Link.lock){next.pair();}
                ui.post(()->{
                    if(!live())return;
                    schedule(false);Transfers.resetSpace();requestGeneration++;epoch++;recreate();
                });
                return "";
            },false);
        }else if(n==2){
            try{
                Uri u=data.getData();
                getContentResolver().takePersistableUriPermission(u,data.getFlags()&3);
                String prev=prefs.getString("folder",null);
                setMask(Library.mask(prefs)|CUSTOM_BIT);prefs.edit().putString("folder",u.toString()).apply();
                if(prev!=null&&!prev.equals(u.toString())){
                    try{getContentResolver().releasePersistableUriPermission(Uri.parse(prev),3);}catch(SecurityException ignored){}
                }
                lib=null;page=0;render(false);scanLocal();
            }catch(Exception e){toast("无法获得此目录的长期权限");}
        }else if(n==3&&pending!=null){
            String id=pending;pending=null;
            Link nas=link;long length=pendingSize;
            if(nas==null||!nas.pin.equals(pendingPin)||length<=0){toast("归档已改变，请重新选择");return;}
            Uri target=data.getData();page=2;
            perform("正在下载…",()->nas.receive(id,length,target,this::message),true);
        }
    }

    PhotoView viewer;
    String restorePhoto="";
    AbsListView listView;
    static final int PLAY=47;
    boolean fromPlayer;
    int anchorIndex,anchorTop;
    String anchorId="",lastVideo="",reveal="";
    String activeAlbum="";
    final LinkedHashMap<String,int[]> points=new LinkedHashMap<>();
    final HashMap<String,String> anchors=new HashMap<>();
    String albumKey(){
        // Keep independent positions for each source, type, sort and filter.
        return new JSONArray(Arrays.asList(link.pin,cloudTab,inTrash,filter,album,
            cloudTab?prefs.getInt("cloudOrder",0):prefs.getInt("localOrder",0),
            cloudTab?geoFilter:"",cloudTab?tools.query:"",cloudTab&&tools.stars,
            cloudTab?extras.filter:0,cloudTab&&extras.filter==9?extras.person:"")).toString();
    }
    void captureAnchor(){
        if(listView==null||listView.getChildCount()==0||!reveal.isEmpty())return;
        int i=listView.getFirstVisiblePosition();
        if(i<0||i>=listView.getCount())return;
        Object row=listView.getItemAtPosition(i);
        anchorId=pickKey(row);
        anchorIndex=i;anchorTop=listView.getChildAt(0).getTop()-listView.getPaddingTop();
        if(!activeAlbum.isEmpty()){
            points.remove(activeAlbum);
            points.put(activeAlbum,new int[]{anchorIndex,anchorTop});anchors.put(activeAlbum,anchorId);
            if(points.size()>36){String oldest=points.keySet().iterator().next();points.remove(oldest);anchors.remove(oldest);}
        }
    }
    int indexOf(AbsListView view,String id){
        if(!id.isEmpty())for(int i=0;i<view.getCount();i++){
            Object o=view.getItemAtPosition(i);
            if(id.equals(pickKey(o)))return i;
        }
        return -1;
    }
    void restoreAnchor(){
        final AbsListView view=listView;
        if(view==null||view.getCount()==0)return;
        int pos=indexOf(view,anchorId);
        if(pos<0)pos=Math.min(anchorIndex,view.getCount()-1);
        view.setSelectionFromTop(pos-pos%columns(),anchorTop);
        showPlayed();
    }
    void showPlayed(){
        final AbsListView view=listView;
        if(view==null||view.getCount()==0||reveal.isEmpty()||!cloudTab||inTrash)return;
        view.post(()->{
            if(!live()||view!=listView||reveal.isEmpty())return;
            int pos=indexOf(view,reveal);
            if(pos<0){if(!checking&&online)reveal="";return;}
            int child=pos-view.getFirstVisiblePosition();
            View cell=child>=0&&child<view.getChildCount()?view.getChildAt(child):null;
            if(cell==null||cell.getBottom()<=0||cell.getTop()>=view.getHeight()){
                anchorIndex=pos-pos%columns();anchorTop=Math.max(0,view.getHeight()/3);
                anchorId=pickKey(view.getItemAtPosition(anchorIndex));
                view.setSelectionFromTop(anchorIndex,anchorTop);
            }
            reveal="";
            markVisibleVideos();
        });
    }
    void markVisibleVideos(){
        if(listView==null||!(listView.getAdapter() instanceof FilesAdapter))return;
        FilesAdapter a=(FilesAdapter)listView.getAdapter();
        a.history=PlaybackHistory.load(this,link);
        for(int i=0;i<listView.getChildCount();i++){
            View cell=listView.getChildAt(i);
            Object row=listView.getItemAtPosition(i+listView.getFirstVisiblePosition());
            if(row instanceof Cloud&&cell.getTag() instanceof FilesAdapter.Holder){
                Cloud f=(Cloud)row;
                if(f.kind==VIDEO)a.videoBadge((FilesAdapter.Holder)cell.getTag(),f);
            }
        }
    }
    List<Object> currentRows(){
        if(listView!=null&&listView.getAdapter() instanceof FilesAdapter)return ((FilesAdapter)listView.getAdapter()).items;
        return new ArrayList<Object>(cloud);
    }
    void play(Cloud first){
        if(link==null||first.expiresAt>0)return;
        captureAnchor();
        if(selecting){endPicking();render(true);}
        Player.open(this,currentRows(),first,PLAY);
    }
    final android.util.LruCache<String,Bitmap> cache=new android.util.LruCache<String,Bitmap>(12*1024*1024){
        protected int sizeOf(String k, Bitmap bm){return bm.getAllocationByteCount();}
    };
    volatile int galleryVersion;
    boolean oldNas;
    TextView thumbHint;
    final GalleryGestures gestures=new GalleryGestures(this);
    public boolean dispatchTouchEvent(MotionEvent e){return gestures.consume(e)||super.dispatchTouchEvent(e);}
    void cancelListTouch(MotionEvent e){
        MotionEvent cancel=MotionEvent.obtain(e);cancel.setAction(MotionEvent.ACTION_CANCEL);
        super.dispatchTouchEvent(cancel);cancel.recycle();
    }
    String columnKey(){return inTrash?"trashColumns":cloudTab?"cloudColumns":"localColumns";}
    int columns(){return Math.max(1,Math.min(5,prefs.getInt(columnKey(),inTrash?1:3)));}
    String layoutName(){int n=columns();return (n==1?"列表":n==3?"九宫格":n+" 列")+"  ▾";}
    void layoutColumns(int n){
        if(n==columns()||n<1||n>5)return;
        prefs.edit().putInt(columnKey(),n).apply();
        render(true);
    }
    void chooseLayout(){
        String[] choices={"文件列表","两列大图","九宫格 · 三列","四列小图","五列紧凑"};
        choices(inTrash?"回收站排布":cloudTab?"NAS 归档排布":"手机相册排布",choices,columns()-1,true,i->layoutColumns(i+1));
    }
    final class Square extends FrameLayout {
        Square(){super(Main.this);}
        protected void onMeasure(int w,int h){
            int d=MeasureSpec.getSize(w);
            super.onMeasure(MeasureSpec.makeMeasureSpec(d,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(d,MeasureSpec.EXACTLY));
        }
    }
    void updateHint(){
        if(thumbHint!=null&&!selecting){
            boolean warn=cloudTab&&oldNas||!galleryNotice.isEmpty();
            thumbHint.setText(cloudTab&&oldNas?"缩略图暂不可用":warn?galleryNotice:galleryCount);
            thumbHint.setTextColor(warn?RED:MUTED);
            thumbHint.setContentDescription(thumbHint.getText().toString()+(warn?"，"+galleryCount:""));
        }
    }
    String geoFilter="";
    void pickGroup(Map<String,Integer> groups,boolean geo){
        List<String> keys=new ArrayList<>(groups.keySet());
        List<String> display=new ArrayList<>();
        display.add(geo?"全部地点":"全部目录");
        for(String key:keys)display.add(key+"  ·  "+count(groups.get(key)));
        new AlertDialog.Builder(this).setTitle(geo?"按拍摄地点查看":"按手机原目录查看")
            .setItems(display.toArray(new String[0]),(d,i)->{
                String choice=i==0?"":keys.get(i-1);
                endPicking();if(geo)geoFilter=choice;else{album=choice;geoFilter="";}
                render(false);
            }).show();
    }
    void endPicking(){
        selecting=false;picked.clear();pickedSize=0;
    }
    static String pickKey(Object f){return f instanceof Cloud?((Cloud)f).id:((Library.Doc)f).uri.toString();}
    static long pickBytes(Object f){return f instanceof Cloud?((Cloud)f).size:((Library.Doc)f).size;}
    void startPicking(Object first){
        if(busy){toast("请等待当前任务结束");return;}
        endPicking();selecting=true;
        if(first!=null)picked.add(pickKey(first));
        render(true);
    }
    List<Cloud> pickedFiles(List<Object> rows){
        List<Cloud> files=new ArrayList<>();
        for(Object row:rows)if(picked.contains(((Cloud)row).id))files.add((Cloud)row);
        return files;
    }
    void togglePicked(List<Object> rows,Object f){
        if(picked.add(pickKey(f)))pickedSize+=pickBytes(f);
        else{picked.remove(pickKey(f));pickedSize-=pickBytes(f);}
        updatePicked(rows);
    }
    void pickControls(LinearLayout sub,List<Object> rows){
        Set<String> visibleIds=new HashSet<>();pickedSize=0;
        for(Object o:rows){
            String key=pickKey(o);visibleIds.add(key);
            if(picked.contains(key))pickedSize+=pickBytes(o);
        }
        picked.retainAll(visibleIds);
        pickAll=action(sub,"全选",v->{
            boolean all=picked.size()==rows.size();picked.clear();pickedSize=0;
            if(!all)for(Object o:rows)if(picked.add(pickKey(o)))pickedSize+=pickBytes(o);
            updatePicked(rows);
        });
        pickAll.setMinWidth(Math.max(dp(66),(int)Math.ceil(pickAll.getPaint().measureText("全不选"))+dp(14)));
        action(sub,"取消",v->{endPicking();render(true);});
    }
    void uploadSelection(List<Object> rows){
        if(busy||Transfers.running||link==null||!online){toast("请先连接 NAS，等待当前传输结束");return;}
        List<Library.Doc> files=new ArrayList<>();
        for(Object obj:rows)if(picked.contains(pickKey(obj)))files.add((Library.Doc)obj);
        if(files.isEmpty())return;
        final Link nas=link;
        new AlertDialog.Builder(this).setTitle("上传选中的 "+files.size()+" 项？")
            .setMessage("本次只上传所选文件，共 "+size(pickedSize)+"。保留手机原件，不改变自动备份范围。可能使用手机流量。")
            .setNegativeButton("取消",null).setPositiveButton("上传",(d,i)->{
                if(link!=nas||!live()||busy||Transfers.running)return;
                endPicking();Transfers.selected(this,files);
            }).show();
    }
    void updatePicked(List<Object> rows){
        int n=picked.size();
        pickCount.setText("已选 "+count(n)+" 个 · "+size(pickedSize));
        pickAll.setText(n>0&&n==rows.size()?"全不选":"全选");
        pickAction.setEnabled(n>0&&!busy);pickAction.setAlpha(pickAction.isEnabled()?1f:0.45f);
        if(cloudTab&&pickDetails!=null){
            if(inTrash)pickDetails.setVisibility(View.GONE);
            else{pickDetails.setEnabled(n==1);pickDetails.setTextColor(n==1?GREEN:MUTED);}
        }
        if(listView!=null)for(int i=0;i<listView.getChildCount();i++){
            int pos=listView.getFirstVisiblePosition()+i;if(pos<0||pos>=rows.size())continue;
            Object tag=listView.getChildAt(i).getTag();if(!(tag instanceof FilesAdapter.Holder))continue;
            TextView t=((FilesAdapter.Holder)tag).tick;
            boolean on=picked.contains(pickKey(rows.get(pos)));
            t.setText(on?"✓":"○");t.setBackground(bg(on?GREEN:0x9b23312d,14));
        }
    }
    void confirmChanges(List<Cloud> files,boolean restore){
        if(files.isEmpty())return;
        if(busy||!online||!supportsTrash){toast("请等待任务结束并刷新 NAS 连接");return;}
        long bytes=0;int shared=0;
        for(Cloud f:files){bytes+=f.size;if(f.folders.size()>1)shared++;}
        String title=restore?"恢复到 NAS 归档？":"移入 NAS 回收站？";
        String line=count(files.size())+" 个文件 · "+size(bytes);
        if(files.size()==1){
            Cloud f=files.get(0);
            line=f.name+"\n"+line;
            if(restore)line+="\n"+f.folder()+"\n移入时间  "+date(f.deletedAt)+"\n到期时间  "+date(f.expiresAt);
        }
        String detail=restore?"恢复后会重新出现在原来的 NAS 目录中，不下载到手机。":
            "只移走 NAS 上的文件，手机原件保留。可在 30 天内恢复，到期后永久删除，期间仍占用 NAS 空间。";
        if(shared>0&&!restore)detail+="\n其中 "+shared+" 个文件同时归在多个目录，将从所有相关目录移走。";
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(title).setMessage(line+"\n\n"+detail)
            .setNegativeButton("取消",null).setPositiveButton(restore?"恢复":"移入回收站",(d,i)->changeFiles(files,restore)).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(restore?GREEN:RED);
    }
    void changeFiles(List<Cloud> files,boolean restore){
        if(busy||!online||!supportsTrash||link==null)return;
        final Link nas=link;
        final String verb=restore?"恢复":"移入回收站";
        endPicking();changing=busy=true;
        requestGeneration++;checking=false;ui.removeCallbacks(checkCatalog);
        status="正在"+verb+"…";render(true);
        transfer=tasks.submit(()->{
            int changed=0,failed=0;
            boolean interrupted=false;
            try{
                for(int start=0;start<files.size();start+=100){
                    Library.check();
                    int end=Math.min(files.size(),start+100);
                    JSONArray batch=new JSONArray();
                    for(int i=start;i<end;i++){
                        Cloud f=files.get(i);
                        batch.put(new JSONObject().put("ID",f.id).put("When",f.uploaded).put("DeletedAt",f.deletedAt));
                    }
                    byte[] response=nas.request(restore?"/restore":"/trash",batch.toString().getBytes("UTF-8"),0,0);
                    JSONObject result=new JSONObject(new String(response,"UTF-8"));
                    int ok=result.getInt("Changed"),bad=result.getJSONArray("Failed").length();
                    if(ok<0||ok+bad!=batch.length())throw new IOException("NAS 响应异常");
                    changed+=ok;failed+=bad;
                    message("正在"+verb+" · "+count(end)+" / "+count(files.size()));
                }
            }catch(Exception e){interrupted=true;}
            final boolean partial=interrupted||failed>0;
            final String summaryText="已"+verb+" "+count(changed)+" 个"+
                (failed>0?"，未处理 "+count(failed)+" 个":"")+
                (interrupted?"。部分操作未收到确认，请查看刷新后的两个列表。":failed>0?"。请刷新后查看文件状态和到期时间。":"");
            ui.post(()->{
                if(!live()||link!=nas)return;
                busy=changing=false;status=summaryText;lastCloud=0;
                captureAnchor();
                suppressCached=true;cloudRevision="";cloud=trash=Collections.emptyList();setIds();
                refreshCloud(true);render(true);
                if(partial)new AlertDialog.Builder(this).setTitle("操作结果").setMessage(summaryText).setPositiveButton("知道了",null).show();
                else toast(summaryText);
            });
        });
    }

    void retryVisible(){
        if(listView!=null&&listView.getAdapter() instanceof FilesAdapter){
            FilesAdapter ad=(FilesAdapter)listView.getAdapter();
            ad.notifyDataSetChanged();
        }
    }
    boolean focusGallery;
    String galleryNotice="";
    String galleryCount="";
    void toolbarNotice(String text){
        if(text!=null&&!text.isEmpty())galleryNotice=galleryNotice.isEmpty()?text:galleryNotice+" · "+text;
    }
    void refreshGallery(){
        if(!cloudTab){scanLocal();toast("正在重新扫描手机相册");return;}
        oldNas=false;updateHint();VideoCovers.retry();refreshCloud(true);retryVisible();
    }
    void showGalleryNotice(){
        if(galleryNotice.isEmpty())return;
        new AlertDialog.Builder(this).setTitle("相册状态").setMessage(galleryNotice+"\n"+galleryCount)
            .setPositiveButton("知道了",null).show();
    }
    void gallery(){
        galleryNotice="";
        // Cap the filter area in landscape and at large system text sizes.
        ScrollView controlScroll=new ScrollView(this){
            @Override protected void onMeasure(int width,int height){
                int limit=dp(Math.max(96,Math.round(getResources().getConfiguration().screenHeightDp*.42f)));
                super.onMeasure(width,MeasureSpec.makeMeasureSpec(Math.min(MeasureSpec.getSize(height),limit),MeasureSpec.AT_MOST));
            }
        };
        root.addView(controlScroll,params(MATCH,WRAP));
        LinearLayout head=col(null);pad(head,14,4);controlScroll.addView(head);
        LinearLayout mast=row(head);gap(head,2);
        controlScroll.setVerticalScrollBarEnabled(true);
        PageMotion.Track segment=new PageMotion.Track(this,PageMotion.Track.SEGMENT,screen.source);
        screen.sources=segment;mast.addView(segment,params(0,WRAP));weight(segment);
        segment.setBackground(bg(PALE,16));pad(segment,3,3);
        iconAction(mast,GRID+2,"排布，当前"+layoutName(),false,v->chooseLayout());
        for(int i=0;i<3;i++){
            final int target=i;
            boolean active=target==(!cloudTab?0:inTrash?2:1);
            TextView b=bold(segment,new String[]{"手机相册","NAS 归档","回收站"}[i],14,active?GREEN:MUTED);
            b.setGravity(Gravity.CENTER);b.setMinHeight(dp(48));weight(b);b.setSelected(active);asButton(b);
            b.setBackground(touch(0,13));
            b.setTypeface(Typeface.DEFAULT_BOLD);
            b.setMaxLines(2);b.setEllipsize(android.text.TextUtils.TruncateAt.END);
            if(stacked())b.setMinLines(2);
            pad(b,1,5);
            b.setOnClickListener(v->{
                if(active){
                    if(listView!=null)listView.setSelectionFromTop(0,0);
                    return;
                }
                endPicking();extras.filter=0;cloudTab=target!=0;inTrash=target==2;filter=-1;album=geoFilter="";
                render(false);if(cloudTab)refreshCloud(false);else if(lib==null)scanLocal();
            });
        }
        gap(head,3);
        PageMotion.Track types=new PageMotion.Track(this,PageMotion.Track.TYPE,filter+1);
        screen.types=types;
        if(stacked()){
            HorizontalScrollView scroll=new HorizontalScrollView(this);scroll.setFillViewport(true);
            scroll.setHorizontalScrollBarEnabled(false);head.addView(scroll,params(MATCH,WRAP));
            scroll.addView(types,new FrameLayout.LayoutParams(WRAP,WRAP));
            final int tabIndex=filter+1;
            scroll.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
                View item=types.getChildAt(tabIndex);
                if(item!=null)scroll.scrollTo(Math.max(0,item.getLeft()-(scroll.getWidth()-item.getWidth())/2),0);
            });
        }else head.addView(types,params(MATCH,WRAP));
        for(int i=-1;i<4;i++){
            int k=i;TextView tab=txt(types,i<0?"全部":TYPES[i],14,i==filter?GREEN:MUTED);
            tab.setGravity(Gravity.CENTER);if(stacked()){tab.setMinWidth(dp(56));pad(tab,8,0);}else weight(tab);tab.setMinHeight(dp(48));tab.setSelected(i==filter);asButton(tab);tab.setBackground(touch(0,13));
            if(i==filter)tab.setTypeface(Typeface.DEFAULT_BOLD);
            tab.setOnClickListener(v->{
                if(k==filter&&listView!=null){listView.setSelectionFromTop(0,0);return;}
                endPicking();filter=k;album=geoFilter="";render(false);
            });
        }
        List<Object> selected=new ArrayList<>();
        SortedSet<String> names=new TreeSet<>();
        long bytes=0;
        if(cloudTab){
            if(!online&&!cloud.isEmpty())toolbarNotice("离线浏览 · 仅显示缓存");
            int order=prefs.getInt("cloudOrder",0);
            Map<String,Integer> dirs=new TreeMap<>();
            Map<String,Integer> places=new TreeMap<>();
            Set<String> saved=tools.stars?tools.favorites().getAll().keySet():Collections.emptySet();
            for(Cloud f:(inTrash?trash:cloud))if(filter<0||f.kind==filter){
                if(!inTrash&&(!tools.matches(f,saved)||!extras.matches(f)))continue;
                for(String path:f.folders)dirs.put(path,dirs.getOrDefault(path,0)+1);
                places.put(f.location(),places.getOrDefault(f.location(),0)+1);
                if(!album.isEmpty()&&!f.folders.contains(album))continue;
                if(order==2&&!geoFilter.isEmpty()&&!geoFilter.equals(f.location()))continue;
                selected.add(f);bytes+=f.size;
            }
            if(inTrash){
                selected.sort((x,y)->Long.compare(((Cloud)y).deletedAt,((Cloud)x).deletedAt));
                LinearLayout bar=row(head);bar.setMinimumHeight(dp(48));
                TextView hint=shortText(txt(bar,"移入 30 天后永久删除",14,MUTED));weight(hint);
                hint.setContentDescription("回收站仅保存在 NAS，移入 30 天后永久删除");
                glyph(bar,TIME,MUTED,20);
            }else{
                selected.sort((x,y)->Cloud.compare((Cloud)x,(Cloud)y,order));
                tools.toolbar(head,dirs,places,order);
                if(!supportsCatalog&&online)toolbarNotice("请升级服务端以读取拍摄时间与目录");
                else if(pendingCatalog>0)toolbarNotice("正在读取文件信息 · 还剩 "+count(pendingCatalog)+" 个");
                if(online&&!supportsTrash&&supportsCatalog)toolbarNotice("多选删除需要新版服务端");
            }
        }else if(lib!=null){
            for(Library.Doc f:lib.docs)if(filter<0||f.type()==filter){
                names.add(f.album);if(!album.isEmpty()&&!album.equals(f.album))continue;
                selected.add(f);bytes+=f.size;
            }
        }
        if(!cloudTab){
            int order=prefs.getInt("localOrder",0);
            String[] titles={"拍摄时间 ↓","拍摄时间 ↑","大小 ↓","大小 ↑"};
            LinearLayout bar=row(head);bar.setMinimumHeight(dp(48));
            boolean partial=Library.access(this,PHOTO)==1||Library.access(this,VIDEO)==1;
            boolean access=filter>=0&&filter!=FOLDER&&Library.access(this,filter)==0;
            String menu=filter==FOLDER?"选择目录":access?"授权":album.isEmpty()?"全部相册  ▾":album+"  ▾";
            TextView chooseAlbum=shortText(action(bar,menu,v->{
                if(filter==FOLDER){choose();return;}
                if(access){ask(filter!=AUDIO,filter==AUDIO);return;}
                List<String> choices=new ArrayList<>(names);choices.add(0,"全部相册");
                if(partial)choices.add("重新选择授权内容");
                new AlertDialog.Builder(this).setTitle("按相册查看").setItems(choices.toArray(new String[0]),(d,i)->{
                    if(partial&&i==choices.size()-1){ask(true,false);return;}
                    album=i==0?"":choices.get(i);render(false);
                }).show();
            }));
            chooseAlbum.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);weight(chooseAlbum);
            if(partial)toolbarNotice("仅显示部分授权内容");
            iconAction(bar,SORT,"本机排序，当前"+titles[order],order!=0,v->choices("本机排序",
                new String[]{"拍摄时间 · 最新在前","拍摄时间 · 最早在前","大小 · 从大到小","大小 · 从小到大"},
                order,false,i->{prefs.edit().putInt("localOrder",i).apply();render(false);}));

            selected.sort((x,y)->{
                Library.Doc a=(Library.Doc)x,b=(Library.Doc)y;
                if(order>=2){
                    int sizeOrder=order==2?Long.compare(b.size,a.size):Long.compare(a.size,b.size);
                    if(sizeOrder!=0)return sizeOrder;
                }
                long l=a.captured>0?a.captured:a.modified,r=b.captured>0?b.captured:b.modified;
                if((l==0)!=(r==0))return l==0?1:-1;
                return order==1?Long.compare(l,r):Long.compare(r,l);
            });
        }
        if(selected.isEmpty()&&selecting)endPicking();
        boolean focused=focusGallery;
        if(focused)controlScroll.setVisibility(View.GONE);
        // The three sources share one two-line caption and fixed action slots,
        // including while loading, empty, offline, or entering selection mode.
        LinearLayout sub=row(root);pad(sub,12,3);sub.setMinimumHeight(dp(54));
        LinearLayout caption=col(sub);weight(caption);
        int currentSort=prefs.getInt(cloudTab?"cloudOrder":"localOrder",0);
        boolean dated=!inTrash&&!selecting&&!selected.isEmpty()&&(currentSort<2||cloudTab&&currentSort==3);
        String source=inTrash?"回收站":cloudTab?"NAS 归档":"手机相册";
        TextView dateLine=shortText(bold(caption,selecting?"已选择":source,17,INK));
        titleRole(dateLine);gap(caption,2);
        galleryCount=count(selected.size())+" 个 · "+size(bytes);
        pickCount=shortText(txt(caption,galleryCount,13,selecting?INK:MUTED));
        if(selecting){
            pickControls(sub,selected);
        }else{
            thumbHint=pickCount;updateHint();
            if(!galleryNotice.isEmpty()||cloudTab&&oldNas){
                caption.setOnClickListener(v->{if(cloudTab&&oldNas)toast("缩略图暂不可用，请刷新或检查服务端");else showGalleryNotice();});asButton(caption);
            }
            if(focused)iconAction(sub,GRID+2,"选择排布",false,v->chooseLayout());
            if(!focused)iconAction(sub,REFRESH,"刷新"+source,false,v->refreshGallery());
            iconAction(sub,focused?COLLAPSE:EXPAND,focused?"退出专注浏览":"专注浏览",focused,v->{focusGallery=!focused;render(true);});
            TextView select=shortText(action(sub,"多选",v->startPicking(null)));
            boolean allowed=!selected.isEmpty()&&(!cloudTab||supportsTrash&&online);
            select.setEnabled(allowed);select.setTextColor(allowed?GREEN:MUTED);
        }
        if(selected.isEmpty()){
            String empty=cloudTab?(checking?"正在连接 NAS…":online?(inTrash?(supportsTrash?"回收站里没有这类文件":"请升级 NAS 服务端到 0.5"):"还没有该分类的归档"):networkError)
                    :lib==null?"正在扫描本机…":filter>=0&&lib.unavailable[filter]?"读取失败，请检查访问权限":
                    filter==FOLDER&&Library.access(this,FOLDER)==0?"请先选择一个目录":
                    filter>=0&&Library.access(this,filter)==0?"尚未授权访问"+TYPES[filter]:
                    filter<0&&Library.access(this,PHOTO)+Library.access(this,VIDEO)+Library.access(this,AUDIO)==0?
                    "尚未授权媒体访问，请前往「我的」设置":"这个范围内还没有文件";
            boolean filtered=cloudTab&&!inTrash&&(!tools.query.isEmpty()||tools.stars||!album.isEmpty()||!geoFilter.isEmpty()||extras.filter>0);
            if(filtered&&online&&!checking)empty="没有符合这些条件的归档";
            LinearLayout placeholder=col(root);screen.media=placeholder;weight(placeholder);placeholder.setGravity(Gravity.CENTER);pad(placeholder,24,8);
            ScrollView messages=new ScrollView(this);placeholder.addView(messages,params(MATCH,WRAP));
            LinearLayout center=col(null);messages.addView(center);center.setGravity(Gravity.CENTER);
            View art=glyph(center,filtered?FIND:inTrash?FOLDER:cloudTab?CLOUD:LIB,GREEN,62);
            pad(art,16,16);art.setBackground(bg(MINT,21));gap(center,14);
            TextView t=bold(center,empty,17,INK);t.setGravity(Gravity.CENTER);pad(t,8,6);
            if(filtered)action(center,"清除搜索和筛选",v->tools.clear());
            else if(cloudTab&&!online&&!checking)action(center,"重新连接",v->refreshCloud(true));
        }
        if(columns()>1){
            GridView grid=new GridView(this);grid.setNumColumns(columns());
            grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
            grid.setHorizontalSpacing(dp(2));grid.setVerticalSpacing(dp(2));grid.setPadding(dp(2),0,dp(2),dp(12));
            listView=grid;
        }else{
            ListView rows=new ListView(this);rows.setDivider(null);rows.setPadding(dp(16),0,dp(16),dp(12));
            listView=rows;
        }
        listView.setBackgroundColor(PAPER);listView.setClipToPadding(false);root.addView(listView,params(MATCH,0));weight(listView);
        if(selected.isEmpty())listView.setVisibility(View.GONE);else screen.media=listView;
        FilesAdapter adapter=new FilesAdapter(selected);
        listView.setRecyclerListener(v->{
            if(v.getTag() instanceof FilesAdapter.Holder){
                FilesAdapter.Holder h=(FilesAdapter.Holder)v.getTag();
                h.cancel();h.img.setTag(null);h.img.setImageDrawable(null);
            }
        });
        listView.setAdapter(adapter);
        if(adapter.dates.labels.length>0){
            listView.setFastScrollEnabled(selected.size()>24);
            listView.setVerticalScrollbarPosition(View.SCROLLBAR_POSITION_RIGHT);
            listView.setOnScrollListener(new AbsListView.OnScrollListener(){
                int lastGroup=-1;
                public void onScrollStateChanged(AbsListView v,int state){}
                public void onScroll(AbsListView v,int start,int shown,int total){
                    if(v==listView&&!selecting&&start>=0&&start<adapter.dates.groups.length){
                        int group=adapter.dates.groups[start];
                        if(lastGroup!=group){
                            lastGroup=group;
                            if(dated)dateLine.setText(adapter.dates.labels[group]);
                        }
                    }
                }
            });
        }
        listView.setOnItemClickListener((p,v,pos,id)->{
            Object obj=selected.get(pos);
            if(obj instanceof Cloud){
                Cloud f=(Cloud)obj;
                if(selecting)togglePicked(selected,f);
                else if(!online)extras.cached(f);
                else if(inTrash)confirmChanges(Collections.singletonList(f),true);
                else if(f.kind==PHOTO)openPhotos(selected,f);
                else if(f.kind==VIDEO)play(f);
                else options(f);
            }
            else if(selecting)togglePicked(selected,obj);else local((Library.Doc)obj);
        });
        listView.setOnItemLongClickListener((p,v,pos,id)->{
            Object obj=selected.get(pos);
            if(selecting)togglePicked(selected,obj);
            else if(!cloudTab||supportsTrash)startPicking(obj);
            else options((Cloud)obj);
            if(selecting)gestures.begin(pos,picked.contains(pickKey(obj)));
            return true;
        });
        if(selecting&&!cloudTab){
            LinearLayout bar=row(root);bar.setMinimumHeight(dp(62));pad(bar,12,5);bar.setBackgroundColor(WHITE);
            weight(txt(bar,"长按并滑动可连续选择",12,MUTED));
            pickAction=action(bar,"上传所选",v->uploadSelection(selected));
            pickAction.setBackground(touch(MINT,12));pad(pickAction,14,6);
            updatePicked(selected);
        }else if(selecting){
            LinearLayout bar=strip(root);bar.setMinimumHeight(dp(62));pad(bar,7,5);bar.setBackgroundColor(WHITE);
            pickDetails=action(bar,"更多",v->{
                List<Cloud> files=pickedFiles(selected);
                if(files.size()==1)options(files.get(0));
            });
            if(!inTrash){
                action(bar,"整理",v->extras.organize(pickedFiles(selected)));
                action(bar,"收藏",v->tools.mark(pickedFiles(selected)));
                action(bar,"下载",v->tools.choose(pickedFiles(selected)));
            }
            weight(txt(bar,"",12,MUTED));
            pickAction=action(bar,inTrash?"恢复到 NAS 归档":"回收站",v->confirmChanges(pickedFiles(selected),inTrash));
            pickAction.setTextColor(inTrash?GREEN:RED);
            pickAction.setBackground(touch(inTrash?MINT:CAUTION,12));pad(pickAction,8,5);
            updatePicked(selected);
        }
        report=shortText(txt(root,busy?status:"",13,GREEN));if(busy)pad(report,16,7);else report.setVisibility(View.GONE);
    }
    final class FilesAdapter extends BaseAdapter implements SectionIndexer {
        final List<Object> items;
        final int version=galleryVersion;
        final Link source=link;
        final boolean grid=columns()>1;
        final boolean keepLabel=inTrash|| (cloudTab?(prefs.getInt("cloudOrder",0)==2||prefs.getInt("cloudOrder",0)>=5):prefs.getInt("localOrder",0)>=2);
        final AlbumTools.Dates dates;
        Map<String,PlaybackHistory.Mark> history=cloudTab&&!inTrash?PlaybackHistory.load(Main.this,link):Collections.emptyMap();
        FilesAdapter(List<Object> files){
            items=files;
            int order=prefs.getInt(cloudTab?"cloudOrder":"localOrder",0);
            dates=new AlbumTools.Dates(files,order,cloudTab?tools.period:2,!inTrash&&(cloudTab||order<2));
        }
        public Object[] getSections(){return dates.labels;}
        public int getPositionForSection(int n){return n>=0&&n<dates.starts.length?dates.starts[n]:0;}
        public int getSectionForPosition(int pos){return pos>=0&&pos<dates.groups.length?dates.groups[pos]:0;}
        public int getCount(){return items.size();}
        public Object getItem(int i){return items.get(i);}
        public long getItemId(int i){return i;}
        class Holder {
            TextView title,info,when,tick,video,watched,security;
            ProgressBar watchedBar;
            FrameLayout slot;
            ImageView img;
            View symbol;
            Future<?> load;
            ThreadPoolExecutor loader;
            android.os.CancellationSignal signal;
            void cancel(){
                if(signal!=null){signal.cancel();signal=null;}
                if(load!=null){
                    load.cancel(true);
                    if(load instanceof Runnable&&loader!=null)loader.remove((Runnable)load);
                    load=null;
                }
            }
        }
        void imageLoaded(Holder h){
            if(!grid||keepLabel)return;
            h.title.setVisibility(View.GONE);
            FrameLayout.LayoutParams params=(FrameLayout.LayoutParams)h.security.getLayoutParams();
            if(params.bottomMargin!=dp(6)){params.bottomMargin=dp(6);h.security.setLayoutParams(params);}
        }
        void videoBadge(Holder h,Cloud f){
            String key=source.pin+"-"+f.id;
            String duration=VideoCovers.duration(key);
            Bitmap fallback=VideoCovers.rendered.get(key);
            if(fallback!=null&&h.img.getTag()==f){
                cache.put(key,fallback);h.img.setImageBitmap(fallback);h.symbol.setVisibility(View.INVISIBLE);
                imageLoaded(h);
            }
            h.video.setText(grid&&!selecting&&columns()<5?"▶"+(duration.isEmpty()?"":" "+duration):"▶");
            h.video.setVisibility(View.VISIBLE);
            PlaybackHistory.Mark mark=history.get(f.id);
            boolean seen=f.id.equals(lastVideo)&&!inTrash;
            if(mark!=null&&mark.total>0){
                if(h.watchedBar==null){
                    h.watchedBar=new ProgressBar(Main.this,null,android.R.attr.progressBarStyleHorizontal);
                    h.watchedBar.setMax(1000);h.watchedBar.setPadding(0,0,0,0);
                    h.watchedBar.setProgressTintList(android.content.res.ColorStateList.valueOf(0xff53dbac));
                    h.watchedBar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x80213130));
                    h.slot.addView(h.watchedBar,new FrameLayout.LayoutParams(MATCH,dp(5),Gravity.BOTTOM));
                }
                h.watchedBar.setProgress(mark.fraction());
                h.watchedBar.setContentDescription("播放至 "+mark.label());
                h.watchedBar.setVisibility(View.VISIBLE);
            }else if(h.watchedBar!=null)h.watchedBar.setVisibility(View.GONE);
            boolean room=grid&&columns()<=2&&!stacked();
            h.watched.setVisibility(seen&&room&&!selecting?View.VISIBLE:View.GONE);
            if(seen&&!room&&!selecting){h.video.setBackground(bg(FILL,6));h.video.setContentDescription("刚看过 "+duration);}
            if(!grid&&f.expiresAt==0){
                String at=prefs.getInt("cloudOrder",0)==3?"上传 · "+date(f.uploaded):f.stamp();
                h.when.setText(mark!=null?"已播 "+mark.label()+"  ·  "+at:(duration.isEmpty()?"":duration+"  ·  ")+at);
            }
        }
        public View getView(int pos,View old,ViewGroup container){
            Holder h;
            if(old==null){
                h=new Holder();
                if(grid){
                    h.slot=new Square();old=h.slot;
                    old.setLayoutParams(new AbsListView.LayoutParams(MATCH,WRAP));
                }else{
                    LinearLayout wrap=col(null);old=wrap;
                    LinearLayout r=row(wrap);pad(r,10,9);r.setBackground(touch(WHITE,17));gap(wrap,5);
                    h.slot=new FrameLayout(Main.this);r.addView(h.slot,params(70,70));
                    LinearLayout words=col(r);weight(words);margins(words,12,0,4,0);
                    h.title=shortText(bold(words,"",15,INK));gap(words,4);
                    h.info=shortText(txt(words,"",13,MUTED));gap(words,2);h.when=shortText(txt(words,"",12,MUTED));
                    glyph(r,ARROW,MUTED,15);
                }
                old.setTag(h);
                h.img=new ImageView(Main.this);h.img.setScaleType(ImageView.ScaleType.CENTER_CROP);
                h.slot.addView(h.img,new FrameLayout.LayoutParams(MATCH,MATCH));
                h.slot.setClipToOutline(true);
                h.video=bold(null,"▶",11,Color.WHITE);h.video.setSingleLine();h.video.setBackground(bg(0xb01b2626,6));pad(h.video,5,3);
                FrameLayout.LayoutParams badge=new FrameLayout.LayoutParams(WRAP,WRAP,Gravity.TOP|Gravity.START);
                badge.setMargins(dp(3),dp(3),0,0);h.slot.addView(h.video,badge);
                h.tick=bold(null,"",15,Color.WHITE);h.tick.setGravity(Gravity.CENTER);
                FrameLayout.LayoutParams corner=new FrameLayout.LayoutParams(dp(24),dp(24),Gravity.TOP|Gravity.END);
                corner.setMargins(dp(3),dp(3),dp(3),dp(3));h.slot.addView(h.tick,corner);
                if(grid){
                    h.title=shortText(txt(null,"",11,INK));h.title.setGravity(Gravity.CENTER);
                    h.title.setTextColor(Color.WHITE);h.title.setBackgroundColor(0xc112201e);pad(h.title,4,5);
                    h.slot.addView(h.title,new FrameLayout.LayoutParams(MATCH,WRAP,Gravity.BOTTOM));
                }
                h.security=bold(null,"",11,Color.WHITE);h.security.setSingleLine();pad(h.security,4,2);
                FrameLayout.LayoutParams sec=new FrameLayout.LayoutParams(WRAP,WRAP,Gravity.BOTTOM|Gravity.START);
                sec.setMargins(dp(2),0,0,dp(grid&&keepLabel?28:6));h.slot.addView(h.security,sec);
                h.watched=bold(null,"刚看过",11,Color.WHITE);pad(h.watched,5,3);h.watched.setBackground(bg(FILL,6));
                FrameLayout.LayoutParams mark=new FrameLayout.LayoutParams(WRAP,WRAP,Gravity.TOP|Gravity.END);
                mark.setMargins(0,dp(3),dp(3),0);h.slot.addView(h.watched,mark);
            }else h=(Holder)old.getTag();
            Object o=items.get(pos);
            Library.Doc doc=o instanceof Library.Doc?(Library.Doc)o:null;
            Cloud f=doc==null?(Cloud)o:null;
            String name=f==null?doc.name:f.name;
            int kind=doc==null?f.kind:doc.type()==FOLDER?typeOf(name):doc.type();
            long time=f==null?(doc.captured>0?doc.captured:doc.modified):f.time;
            boolean checked=selecting&&picked.contains(pickKey(o));
            FrameLayout.LayoutParams placement=(FrameLayout.LayoutParams)h.security.getLayoutParams();
            placement.bottomMargin=dp(grid&&(keepLabel||kind>=AUDIO||columns()<=3&&!stacked()&&!selecting)?28:6);
            h.security.setLayoutParams(placement);
            safety.badge(h.security,f,doc,grid);
            h.slot.setContentDescription(name+"，"+size(f==null?doc.size:f.size)+(selecting?(checked?"，已选":"，未选"):
                h.security.getVisibility()==View.VISIBLE?"，"+h.security.getContentDescription():""));
            h.tick.setVisibility(selecting?View.VISIBLE:View.GONE);
            if(selecting){h.tick.setText(checked?"✓":"○");h.tick.setBackground(bg(checked?FILL:0xbc23312d,14));}
            boolean starred=f!=null&&!inTrash&&tools.favorites().contains(f.id);
            h.title.setText((starred?"★  ":"")+name);
            if(grid){
                h.title.setVisibility(keepLabel||kind>=AUDIO||columns()<=3&&!stacked()&&!selecting?View.VISIBLE:View.GONE);
                if(f!=null&&prefs.getInt("cloudOrder",0)==2)h.title.setText(f.location());
                if(f!=null&&prefs.getInt("cloudOrder",0)>=5)h.title.setText(size(f.size));
                if(doc!=null&&keepLabel)h.title.setText(size(doc.size));
                if(inTrash&&f!=null&&f.expiresAt>0){
                    long days=Math.max(0,(f.expiresAt-System.currentTimeMillis()+86399999L)/86400000L);
                    h.title.setText(days==0?"即将到期":"剩 "+days+" 天");
                    h.title.setContentDescription(f.name+"，到期时间 "+date(f.expiresAt));
                }
            }
            else if(f!=null&&f.expiresAt>0){
                h.info.setText(size(f.size)+"  ·  "+f.folder());
                h.when.setText("到期  "+date(f.expiresAt));h.when.setTextColor(RED);
            }
            else {
                h.info.setText((f==null?doc.album:prefs.getInt("cloudOrder",0)==2?f.location():f.folder())+"   ·   "+size(f==null?doc.size:f.size));
            h.when.setText(f==null?(time>0?date(time):""):prefs.getInt("cloudOrder",0)==3?"上传 · "+date(f.uploaded):f.stamp());
            }
            h.video.setBackground(bg(0xc6131a1d,6));h.video.setContentDescription(null);
            h.video.setVisibility(View.GONE);h.watched.setVisibility(View.GONE);
            if(h.watchedBar!=null)h.watchedBar.setVisibility(View.GONE);
            final boolean movie=f!=null&&kind==VIDEO&&f.expiresAt==0;
            if(movie)videoBadge(h,f);
            else if(doc!=null&&kind==VIDEO){
                String length=doc.duration>0?VideoCovers.time(doc.duration):"";
                h.video.setText(grid&&!selecting&&columns()<5&&!length.isEmpty()?"▶ "+length:"▶");h.video.setVisibility(View.VISIBLE);
                if(!grid&&!length.isEmpty())h.when.setText(length+"  ·  "+h.when.getText());
            }
            h.slot.setBackground(bg(night?PALE:Groups.PALE[kind],grid?2:13));
            if(h.symbol==null||!Integer.valueOf(kind).equals(h.symbol.getTag())){
                if(h.symbol!=null)h.slot.removeView(h.symbol);
                h.symbol=new Glyph(kind,night?GREEN:TINT[kind]);h.symbol.setTag(kind);
                h.slot.addView(h.symbol,0,new FrameLayout.LayoutParams(dp(24),dp(24),Gravity.CENTER));
            }else h.symbol.setVisibility(View.VISIBLE);
            h.img.setImageDrawable(null);h.img.setTag(o);
            if(!grid&&f!=null&&f.expiresAt==0)h.when.setTextColor(MUTED);
            h.cancel();
            if(((doc!=null&&kind<=VIDEO)||(f!=null&&kind==PHOTO)||movie)&&!thumbs.isShutdown()){
                String key=f!=null?source.pin+"-"+f.id:doc.uri+"|"+doc.modified+"|"+doc.size;
                Bitmap hit=cache.get(key);
                if(hit==null&&movie)hit=VideoCovers.rendered.get(key);
                if(hit!=null){h.img.setImageBitmap(hit);h.symbol.setVisibility(View.INVISIBLE);imageLoaded(h);}
                else {
                    final android.os.CancellationSignal signal=new android.os.CancellationSignal();
                    h.signal=signal;h.loader=movie?covers:thumbs;
                    h.load=h.loader.submit(()->{
                    if(Thread.currentThread().isInterrupted()||version!=galleryVersion)return;
                    try{
                        Bitmap bm;
                        if(movie)bm=VideoCovers.load(Main.this,source,f);
                        else if(f!=null)bm=CloudThumbs.load(Main.this,source,f.id,f.expiresAt>0);
                        else if(Build.VERSION.SDK_INT>=29)bm=getContentResolver().loadThumbnail(doc.uri,new android.util.Size(grid?320:160,grid?320:160),signal);
                        else if(doc.type()==PHOTO)bm=MediaStore.Images.Thumbnails.getThumbnail(getContentResolver(),
                            ContentUris.parseId(doc.uri),MediaStore.Images.Thumbnails.MICRO_KIND,null);
                        else if(doc.type()==VIDEO)bm=MediaStore.Video.Thumbnails.getThumbnail(getContentResolver(),
                            ContentUris.parseId(doc.uri),MediaStore.Video.Thumbnails.MICRO_KIND,null);
                        else return;
                        if(bm!=null&&!Thread.currentThread().isInterrupted()){
                            cache.put(key,bm);
                            ui.post(()->{
                                if(live()&&version==galleryVersion&&h.img.getTag()==o&&!signal.isCanceled()){
                                    h.img.setImageBitmap(bm);h.symbol.setVisibility(View.INVISIBLE);
                                    if(movie)videoBadge(h,f);
                                    imageLoaded(h);
                                }
                            });
                        }
                    }catch(IllegalStateException err){
                        if(f!=null&&f.expiresAt==0&&"NAS HTTP 404".equals(err.getMessage()))ui.post(()->{
                            if(live()&&version==galleryVersion&&!oldNas){oldNas=true;updateHint();}
                        });
                    }catch(Exception|OutOfMemoryError ignored){}
                    });
                }
            }
            return old;
        }
    }
    void local(Library.Doc d){
        try{
            String mime=getContentResolver().getType(d.uri);
            if(mime==null)mime="*/*";
            startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(d.uri,mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        }catch(Exception e){toast("没有可预览此文件的应用");}
    }
    void options(Cloud f){
        if(busy){toast("请等待传输结束");return;}
        List<Library.Doc> matches=new ArrayList<>();
        if(lib!=null)for(Library.Doc d:lib.docs)
            if(d.name.equals(f.name)&&d.size==f.size&&(d.type()==FOLDER||Build.VERSION.SDK_INT>=30))matches.add(d);
        boolean canClean=link!=null&&link.member.isEmpty()&&matches.size()==1&&matches.get(0).type()!=FOLDER&&Build.VERSION.SDK_INT>=30;
        String[] actions=canClean?new String[]{"在线查看","另存到手机","文件信息","校验并清理本地"}:
            new String[]{"在线查看","另存到手机","文件信息"};
        final int moveIndex=actions.length;
        if(supportsTrash){actions=Arrays.copyOf(actions,moveIndex+1);actions[moveIndex]="从 NAS 移入回收站";}
        final int starIndex=actions.length;
        actions=Arrays.copyOf(actions,starIndex+1);
        actions[starIndex]=tools.favorites().contains(f.id)?"取消收藏":"加入收藏";
        choices(f.name,actions,-1,false,i->{
            if(i==starIndex){tools.mark(Collections.singletonList(f));return;}
            if(i==moveIndex&&i!=starIndex){confirmChanges(Collections.singletonList(f),false);return;}
            if(i==0)preview(f);
            if(i==1){
                if(link==null||!online){toast("请先连接 NAS");return;}
                pending=f.id;pendingSize=f.size;pendingPin=link.pin;
                startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream")
                    .putExtra(Intent.EXTRA_TITLE,f.name),3);
            }
            if(i==2)new AlertDialog.Builder(this).setTitle(f.name).setMessage(f.description()+"\n上传 · "+date(f.uploaded)+"\n"+size(f.size)+safety.fileDetail(f.id)).setPositiveButton("关闭",null).show();
            if(i==3)clean(f,matches.get(0));
        });
    }
    void clean(Cloud f,Library.Doc doc){
        if(!f.id.equals(safety.matches().get(doc.uri.toString()))){
            toast("请先在首页检查副本，双盘通过后再释放");return;
        }
        safety.recheck(Collections.singletonList(doc));
    }
    void restoreViewer(){
        if(!visible||Privacy.enabled(this)&&((Privacy)getApplication()).locked||restorePhoto.isEmpty()||page!=1||!online||viewer!=null||inTrash||!cloudTab)return;
        String id=restorePhoto;restorePhoto="";
        for(Cloud f:cloud)if(f.id.equals(id)&&f.kind==PHOTO){preview(f);return;}
    }
    void openPhotos(List<Object> selected,Cloud first){
        if(viewer!=null||first.expiresAt>0||!live())return;
        captureAnchor();
        viewer=new PhotoView(this,selected,first);
    }
    void preview(Cloud f){
        int k=f.kind;
        if(k==PHOTO){
            List<Object> rows=currentRows();
            for(Object row:rows)if(row instanceof Cloud&&((Cloud)row).id.equals(f.id)){openPhotos(rows,(Cloud)row);return;}
            openPhotos(Collections.singletonList(f),f);
        }else if(k==VIDEO||k==AUDIO){
            play(f);
        }else toast("请另存到手机后打开");
    }
}

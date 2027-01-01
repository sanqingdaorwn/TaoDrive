package cn.taodrive;

import android.app.Activity;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import android.text.TextUtils;
import java.util.Locale;

/** Shared native Android views. All dimensions below are in dp. */
abstract class DriveUi extends Activity {
    static int INK=0xff142f2c, GREEN=0xff006c56, MUTED=0xff536662,
            PAPER=0xfff3f5f6, LINE=0xffdce3e1, MINT=0xffe0f3eb, WHITE=Color.WHITE,
            RED=0xffb32e25, PALE=0xffe7eceb, CAUTION=0xfffff0ed, BLUE=0xff275c99;
    static final int FILL=0xff00745c;
    boolean night;
    boolean stacked(){return getResources().getConfiguration().fontScale>=1.28f||getResources().getConfiguration().screenWidthDp<350;}
    boolean wide(){return getResources().getConfiguration().screenWidthDp>=640&&!stacked();}
    int inset(){return Math.max(16,(getResources().getConfiguration().screenWidthDp-720)/2);}
    void titleRole(TextView t){
        if(Build.VERSION.SDK_INT>=28)t.setAccessibilityHeading(true);
    }
    void asButton(View t){
        t.setFocusable(true);
        t.setAccessibilityDelegate(new View.AccessibilityDelegate(){
            @Override public void onInitializeAccessibilityNodeInfo(View v,android.view.accessibility.AccessibilityNodeInfo info){
                super.onInitializeAccessibilityNodeInfo(v,info);info.setClassName(Button.class.getName());
            }
        });
    }
    LinearLayout strip(LinearLayout p){
        HorizontalScrollView h=new HorizontalScrollView(this);
        h.setFillViewport(true);h.setHorizontalScrollBarEnabled(false);
        p.addView(h,params(MATCH,WRAP));
        LinearLayout l=row(null);h.addView(l,new FrameLayout.LayoutParams(WRAP,WRAP));return l;
    }
    static final int HOME=4, LIB=5, SYNC=6, ME=7, ARROW=8, NAS=9, LEAF=10,
            REFRESH=11, KEY=12, CHECK=13, QR=14, BACK=15;
    static final int MATCH=-1, WRAP=-2;
    protected void onCreate(Bundle state){
        int theme=Privacy.prefs(this).getInt("theme",0);
        boolean dark=theme==2||theme==0&&(getResources().getConfiguration().uiMode&48)==32;
        setTheme(dark?android.R.style.Theme_Material_NoActionBar:android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(state);
        night=dark;
        INK=dark?0xffeaf4f1:0xff142f2c;GREEN=dark?0xff65ddc0:0xff006c56;
        MUTED=dark?0xffb2c5c0:0xff536662;PAPER=dark?0xff101617:0xfff3f5f6;
        LINE=dark?0xff384846:0xffdce3e1;MINT=dark?0xff193d34:0xffe0f3eb;
        WHITE=dark?0xff1c2425:Color.WHITE;RED=dark?0xffffa99f:0xffb32e25;
        PALE=dark?0xff2b3b3c:0xffe7eceb;CAUTION=dark?0xff472625:0xfffff0ed;
        BLUE=dark?0xff99caff:0xff275c99;
        if(dark)getWindow().getDecorView().post(()->getWindow().getDecorView().setSystemUiVisibility(0));
    }
    int dp(float value){return Math.round(value*getResources().getDisplayMetrics().density);}
    int dim(int value){return value<0?value:dp(value);}
    LinearLayout.LayoutParams params(int w,int h){return new LinearLayout.LayoutParams(dim(w),dim(h));}
    void margins(View v,int l,int t,int r,int b){
        ViewGroup.MarginLayoutParams p=(ViewGroup.MarginLayoutParams)v.getLayoutParams();
        p.setMargins(dp(l),dp(t),dp(r),dp(b));v.setLayoutParams(p);
    }
    void pad(View v,int h,int y){v.setPadding(dp(h),dp(y),dp(h),dp(y));}
    void weight(View view){
        LinearLayout.LayoutParams p=(LinearLayout.LayoutParams)view.getLayoutParams();
        if(((LinearLayout)view.getParent()).getOrientation()==LinearLayout.VERTICAL)p.height=0;
        else p.width=0;
        p.weight=1;view.setLayoutParams(p);
    }
    GradientDrawable bg(int color,int radius){
        GradientDrawable g=new GradientDrawable();g.setColor(color);g.setCornerRadius(dp(radius));return g;
    }
    Drawable touch(int color,int r){
        return new RippleDrawable(ColorStateList.valueOf(night?0x407ee5cc:0x26006753),bg(color,r),bg(WHITE,r));
    }
    LinearLayout layout(LinearLayout parent,boolean horizontal){
        LinearLayout l=new LinearLayout(this);
        l.setOrientation(horizontal?0:1);
        if(horizontal)l.setGravity(Gravity.CENTER_VERTICAL);
        if(parent!=null)parent.addView(l,params(MATCH,WRAP));return l;
    }
    LinearLayout row(LinearLayout p){return layout(p,true);}
    LinearLayout col(LinearLayout p){return layout(p,false);}
    LinearLayout card(LinearLayout p){
        LinearLayout l=col(p);l.setBackground(bg(WHITE,17));pad(l,16,4);return l;
    }
    void gap(LinearLayout p,int height){p.addView(new Space(this),params(1,height));}
    void line(LinearLayout p){View v=new View(this);v.setBackgroundColor(LINE);p.addView(v,new LinearLayout.LayoutParams(MATCH,Math.max(1,dp(.6f))));}
    TextView txt(LinearLayout p,String s,float size,int color){
        TextView v=new TextView(this);v.setTextColor(color);v.setTextSize(size);
        v.setIncludeFontPadding(false);v.setText(s);
        v.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
        v.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        if(size>=13)v.setLineSpacing(dp(2),1);
        if(p!=null)p.addView(v,params(p.getOrientation()==0?WRAP:MATCH,WRAP));
        return v;
    }
    TextView bold(LinearLayout p,String s,float size,int color){
        TextView v=txt(p,s,size,color);v.setTypeface(Typeface.DEFAULT_BOLD);return v;
    }
    TextView shortText(TextView t){t.setSingleLine();t.setEllipsize(TextUtils.TruncateAt.END);return t;}
    TextView action(LinearLayout p,String s,View.OnClickListener f){
        TextView t=bold(p,s,14,GREEN);t.setGravity(Gravity.CENTER);t.setMinHeight(dp(48));t.setMinWidth(dp(48));asButton(t);
        t.setBackground(touch(0,12));pad(t,5,4);t.setOnClickListener(f);return t;
    }
    TextView button(LinearLayout p,String s,View.OnClickListener f){
        TextView t=bold(p,s,16,Color.WHITE);t.setBackground(touch(FILL,15));t.setMinHeight(dp(50));asButton(t);
        t.setGravity(Gravity.CENTER);pad(t,10,9);t.setOnClickListener(f);return t;
    }
    LinearLayout heading(LinearLayout p,String title){
        LinearLayout h=row(p);h.setMinimumHeight(dp(52));TextView t=bold(h,title,18,INK);titleRole(t);weight(t);return h;
    }
    Switch toggle(LinearLayout p,boolean on,String label,CompoundButton.OnCheckedChangeListener f){
        Switch sw=new Switch(this);sw.setChecked(on);sw.setShowText(false);sw.setContentDescription(label);
        int[][] states={{android.R.attr.state_checked},{}};
        sw.setThumbTintList(new ColorStateList(states,new int[]{Color.WHITE,0xfff5f7f6}));
        sw.setTrackTintList(new ColorStateList(states,new int[]{FILL,night?0xff556663:0xff8b9b97}));
        sw.setSwitchMinWidth(dp(50));sw.setMinHeight(dp(48));sw.setMinWidth(dp(48));sw.setGravity(Gravity.CENTER);
        p.addView(sw,params(WRAP,WRAP));sw.setOnCheckedChangeListener(f);return sw;
    }
    LinearLayout info(LinearLayout parent,int icon,String title,String detail,View.OnClickListener click){
        LinearLayout r=row(parent);r.setMinimumHeight(dp(60));pad(r,0,9);
        if(icon>=0){glyph(r,icon,GREEN,21);margins(r.getChildAt(0),0,0,12,0);}
        LinearLayout words=col(r);weight(words);txt(words,title,16,INK);
        if(!detail.isEmpty()){gap(words,3);txt(words,detail,14,MUTED);}
        if(click!=null){glyph(r,ARROW,MUTED,17);r.setBackground(touch(0,12));r.setOnClickListener(click);asButton(r);}
        return r;
    }
    static String size(long n){
        if(n<1024)return n+" B";
        if(n<1048576)return String.format(Locale.CHINA,"%.0f KB",n/1024d);
        if(n<1073741824)return String.format(Locale.CHINA,"%.1f MB",n/1048576d);
        return String.format(Locale.CHINA,"%.1f GB",n/1073741824d);
    }
    static String count(long n){return String.format(Locale.US,"%,d",n);}
    static String date(long time){
        return new java.text.SimpleDateFormat("yyyy.MM.dd  HH:mm",Locale.CHINA).format(new java.util.Date(time));
    }
    void toast(String text){Toast.makeText(this,text,Toast.LENGTH_SHORT).show();}
    View glyph(LinearLayout p,int type,int color,int n){
        View v=new Glyph(type,color);p.addView(v,params(n,n));return v;
    }
    final class Glyph extends View {
        final int type,color; final Paint a=new Paint(3); final Path path=new Path();
        Glyph(int t,int c){super(DriveUi.this);type=t;color=c;setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
        void shape(Canvas c,float...xy){
            path.reset();path.moveTo(xy[0],xy[1]);
            for(int j=2;j<xy.length;j+=2)path.lineTo(xy[j],xy[j+1]);c.drawPath(path,a);
        }
        protected void onDraw(Canvas c){
            c.translate(getPaddingLeft(),getPaddingTop());c.scale((getWidth()-getPaddingLeft()-getPaddingRight())/24f,(getHeight()-getPaddingTop()-getPaddingBottom())/24f);a.setStrokeCap(Paint.Cap.ROUND);a.setStrokeJoin(Paint.Join.ROUND);
            a.setStyle(Paint.Style.STROKE);a.setStrokeWidth(1.9f);a.setColor(color);
            switch(type){
                case 0:c.drawRoundRect(2.5f,3,21.5f,21,4,4,a);c.drawCircle(8,9,1.6f,a);
                    shape(c,3,18,9,13,12,16,17,11,21,15);break;
                case 1:c.drawRoundRect(2,4,22,20,4,4,a);shape(c,10,9,15,12,10,15,10,9);break;
                case 2:shape(c,8,17,8,6,20,3,20,15);c.drawOval(2,15,8,20,a);c.drawOval(14,13,20,18,a);break;
                case 3:shape(c,3,9,3,5,10,5,12,8,21,8,21,19,3,19,3,9,10,9);break;
                case HOME:shape(c,3,10,12,3,21,10,21,21,15,21,15,14,9,14,9,21,3,21,3,10);break;
                case LIB:c.drawRoundRect(3,6,21,21,3,3,a);shape(c,6,2.5f,18,2.5f);shape(c,3,18,9,12,12,15,16,11,21,16);break;
                case SYNC:shape(c,3,7,20,7,16,3);shape(c,21,17,4,17,8,21);break;
                case ME:c.drawCircle(12,7,4,a);c.drawArc(4,14,20,27,181,178,false,a);break;
                case ARROW:shape(c,9,6,15,12,9,18);break;
                case BACK:shape(c,15,5,8,12,15,19);break;
                case NAS:c.drawRoundRect(3,4,21,20,3,3,a);shape(c,3,12,21,12);c.drawPoint(7,8,a);c.drawPoint(7,16,a);break;
                case LEAF:
                    a.setStyle(Paint.Style.FILL);a.setColor(0xffffa588);path.reset();
                    path.moveTo(12,22);path.cubicTo(-4,18,1,4,11,8);path.cubicTo(23,3,29,17,12,22);c.drawPath(path,a);
                    a.setColor(GREEN);path.reset();path.moveTo(11,6);path.quadTo(12,0,20,1);path.quadTo(17,7,11,6);c.drawPath(path,a);break;
                case REFRESH:c.drawArc(4,4,20,20,-15,315,false,a);shape(c,14,7,20,7,20,1);break;
                case KEY:c.drawRoundRect(4,10,20,21,3,3,a);c.drawArc(7,2,17,17,180,180,false,a);shape(c,12,14,12,17);break;
                case CHECK:shape(c,4,12,10,18,20,6);break;
                case QR:
                    c.drawRect(3,3,9,9,a);c.drawRect(15,3,21,9,a);c.drawRect(3,15,9,21,a);shape(c,15,15,15,19,21,19,21,21);c.drawPoint(20,15,a);
            }
        }
    }
    // Local phone and remote disk free space must never share a denominator.
    LinearLayout storage(LinearLayout p){
        StatFs stat=new StatFs(Environment.getDataDirectory().getPath());
        long total=stat.getTotalBytes(),free=stat.getAvailableBytes(),used=Math.max(0,total-free);
        int percent=(int)Math.min(100,Math.round(used*100d/Math.max(1,total)));
        LinearLayout panel=card(p);pad(panel,18,15);
        LinearLayout head=row(panel);
        TextView label=bold(head,"手机可用空间",15,INK);titleRole(label);weight(label);
        txt(head,"已用 "+percent+"%",13,percent>=95?RED:MUTED);
        gap(panel,5);
        TextView amount=bold(panel,size(free),30,INK);amount.setFontFeatureSettings("tnum");
        gap(panel,10);
        ProgressBar gauge=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        gauge.setProgressBackgroundTintList(ColorStateList.valueOf(PALE));
        gauge.setProgressTintList(ColorStateList.valueOf(percent>=95?RED:GREEN));
        gauge.setProgress(percent);gauge.setContentDescription("手机已用 "+percent+"%");
        panel.addView(gauge,params(MATCH,12));
        gap(panel,5);
        txt(panel,"已用 "+size(used)+"  /  共 "+size(total),13,MUTED);
        return panel;
    }
}

package com.pcmonitor.app;

import android.app.*;
import android.os.*;
import android.content.*;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import com.pcmonitor.lanshare.LanSharePanel;

public class MainActivity extends Activity {
 final Handler ui=new Handler(Looper.getMainLooper());
 final ExecutorService io=Executors.newSingleThreadExecutor();
 final LinkedHashMap<String,JSONObject> catalog=new LinkedHashMap<>();
 final LinkedHashMap<String,TextView> values=new LinkedHashMap<>();
 final LinkedHashMap<String,Meter> meters=new LinkedHashMap<>();
 final Map<String,Trend> trends=new HashMap<>();
 final Map<String,ArrayDeque<Sample>> history=new HashMap<>();
 boolean showTrends=false;
 static final String DISPLAY_MODE_KEY="display_mode";
 boolean simpleMode=false;
 final Map<String,TextView> simpleValues=new LinkedHashMap<>();
 final Map<String,Meter> simpleMeters=new LinkedHashMap<>();
 final Map<String,TextView> simpleHardwareLabels=new LinkedHashMap<>();
 static class Sample { final long time; final double value; Sample(long t,double v){time=t;value=v;} }
 final boolean cover=BuildConfig.COVER_EDITION;
 boolean dataValid=false; int renderedColumns=0, renderedHeight=0; boolean renderedLandscape=false;
 static final String ORIENTATION_KEY="screen_orientation";
 static final String[] ORIENTATION_NAMES={"跟随系统","固定竖屏","固定横屏"};
 boolean layoutRefreshQueued=false;
 ScrollView scroll;
 AmbientPages ambient,wallAmbient; LanSharePanel sharePage; FrameLayout pager; LinearLayout monitorPage;
 View[] pages; int page=0,pageTransitionGeneration=0,dragTarget=-1,dragDirection=0;
 float swipeX,swipeY,dragOffset; boolean swiping=false,swipeTracking=false,activityResumed=false;
 android.animation.ValueAnimator pageAnimator; android.view.VelocityTracker swipeVelocity;
 Set<String> selected=new HashSet<>();
 LinearLayout root, cards, top; TextView status; Gear gear;
 android.content.SharedPreferences prefs;
 volatile String host="",token=""; volatile boolean active=false; boolean busy=false, configured=false; int generation=0; long lastStamp=-1,lastChange=0;
 final Runnable tick=new Runnable(){public void run(){if(!active||page!=0)return;if(!busy&&!token.isEmpty())poll();ui.postDelayed(this,1000);}};
 int dp(float n){return Math.round(n*getResources().getDisplayMetrics().density);}
 TextView label(String s,int size,int color){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);return t;}
 GradientDrawable bg(int c){GradientDrawable d=new GradientDrawable();d.setColor(c);d.setCornerRadius(dp(12));return d;}
 Button button(String s,Runnable r){Button b=new Button(this);b.setText(s);b.setAllCaps(false);b.setTextSize(13);b.setOnClickListener(v->r.run());return b;}
 @Override public void onCreate(Bundle b){super.onCreate(b);prefs=getSharedPreferences("monitor",MODE_PRIVATE);showTrends=prefs.getBoolean("show_trends",false);simpleMode=prefs.getBoolean(DISPLAY_MODE_KEY,cover);host=prefs.getString("host","");token=prefs.getString("token","");configured=prefs.contains("selected");selected=new HashSet<>(prefs.getStringSet("selected",Collections.emptySet()));getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
 root=new LinearLayout(this);root.setOrientation(1);root.setBackgroundColor(0xff10151d);
 getWindow().setDecorFitsSystemWindows(false);
 updateRootPadding(null);
 root.setOnApplyWindowInsetsListener((v,i)->{updateRootPadding(i);return i;});
 setContentView(root);
 pager=new FrameLayout(this);pager.setClipChildren(true);pager.setClipToPadding(true);root.addView(pager,new LinearLayout.LayoutParams(-1,0,1));
 monitorPage=new LinearLayout(this);monitorPage.setOrientation(1);monitorPage.setBackgroundColor(0xff10151d);pager.addView(monitorPage,new FrameLayout.LayoutParams(-1,-1));
 top=new LinearLayout(this);top.setGravity(Gravity.CENTER_VERTICAL);
 status=label("尚未连接电脑",cover?10:12,0xffa7b9cb);status.setSingleLine(true);status.setEllipsize(android.text.TextUtils.TruncateAt.END);status.setOnClickListener(v->new AlertDialog.Builder(this).setTitle("连接状态").setMessage(status.getText()).setPositiveButton("确定",null).show());
 top.addView(status,new LinearLayout.LayoutParams(0,-2,1));
 gear=new Gear(this);gear.setContentDescription("设置");gear.setOnClickListener(v->menu());top.addView(gear,new LinearLayout.LayoutParams(dp(44),dp(cover?40:44)));monitorPage.addView(top);
 scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setClipToPadding(false);cards=new LinearLayout(this);cards.setOrientation(1);scroll.addView(cards);monitorPage.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
 root.addOnLayoutChangeListener((v,l,t,r,bot,ol,ot,orr,ob)->scheduleLayoutRefresh());
 scroll.addOnLayoutChangeListener((v,l,t,r,bot,ol,ot,orr,ob)->scheduleLayoutRefresh());
 ambient=new AmbientPages(this);wallAmbient=new AmbientPages(this);
 ambient.show(1);wallAmbient.show(2);
 pager.addView(ambient.frame,new FrameLayout.LayoutParams(-1,-1));pager.addView(wallAmbient.frame,new FrameLayout.LayoutParams(-1,-1));
 sharePage=new LanSharePanel(this,cover);pager.addView(sharePage,new FrameLayout.LayoutParams(-1,-1));
 pages=cover?new View[]{monitorPage,ambient.frame,wallAmbient.frame,sharePage}:new View[]{monitorPage,ambient.frame,wallAmbient.frame};
 sharePage.setVisibility(View.GONE);
 pager.addOnLayoutChangeListener((v,l,t,rr,bb,ol,ot,orr,ob)->{if(rr-l!=orr-ol||bb-t!=ob-ot){cancelPageAnimation();settlePages();}});
 settlePages();
 updateHeader(); render(); applyOrientation(); root.requestApplyInsets();
 if(token.isEmpty()&&!cover)connection();}
 int orientationMode(){int mode=prefs.getInt(ORIENTATION_KEY,0);return mode>=0&&mode<ORIENTATION_NAMES.length?mode:0;}
 void applyOrientation(){int mode=orientationMode();int request=mode==1?ActivityInfo.SCREEN_ORIENTATION_PORTRAIT:mode==2?ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE:ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;if(getRequestedOrientation()!=request)setRequestedOrientation(request);}
 void orientationDialog(){
  new AlertDialog.Builder(this).setTitle("屏幕方向").setSingleChoiceItems(ORIENTATION_NAMES,orientationMode(),(d,w)->{
   prefs.edit().putInt(ORIENTATION_KEY,w).apply();d.dismiss();applyOrientation();scheduleLayoutRefresh();
  }).setNegativeButton("取消",null).show();
 }
 void scheduleLayoutRefresh(){if(root==null||page!=0||layoutRefreshQueued)return;layoutRefreshQueued=true;root.post(()->{layoutRefreshQueued=false;if(isDestroyed()||isFinishing()||page!=0)return;if(columns()!=renderedColumns||landscapeLayout()!=renderedLandscape||tileHeight(columns())!=renderedHeight)render();});}
 // Fullscreen follows the actual window orientation, not just the selected preference.
 void updateRootPadding(WindowInsets insets){
  if(root==null)return;
  boolean wide=landscapeLayout();int horizontal=wide?4:(cover?4:8),vertical=wide?2:(cover?4:8);
  android.graphics.Insets safe=insets==null?android.graphics.Insets.NONE:insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
  int l=dp(horizontal)+safe.left,t=dp(vertical)+safe.top,r=dp(horizontal)+safe.right,b=dp(vertical)+safe.bottom;
  if(root.getPaddingLeft()!=l||root.getPaddingTop()!=t||root.getPaddingRight()!=r||root.getPaddingBottom()!=b)root.setPadding(l,t,r,b);
 }
 void updateHeader(){
  if(top==null||gear==null)return;
  boolean wide=landscapeLayout();int h=wide?32:(cover?40:44);
  LinearLayout.LayoutParams p=(LinearLayout.LayoutParams)gear.getLayoutParams();
  int w=dp(wide?48:44);if(p.width!=w||p.height!=dp(h)){p.width=w;p.height=dp(h);gear.setLayoutParams(p);}
  status.setTextSize(wide?11:(cover?10:12));gear.invalidate();
 }
 void applySystemBars(){
  WindowInsetsController controller=getWindow().getInsetsController();if(controller==null)return;
  if(landscapeLayout()||page!=0){
   controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
   controller.hide(WindowInsets.Type.statusBars()|WindowInsets.Type.navigationBars());
  }else{
   controller.setSystemBarsBehavior(Build.VERSION.SDK_INT>=31?WindowInsetsController.BEHAVIOR_DEFAULT:WindowInsetsController.BEHAVIOR_SHOW_BARS_BY_SWIPE);
   controller.show(WindowInsets.Type.statusBars()|WindowInsets.Type.navigationBars());
  }
 }
 @Override public void onWindowFocusChanged(boolean hasFocus){super.onWindowFocusChanged(hasFocus);if(hasFocus)applySystemBars();}
 @Override protected void onResume(){super.onResume();activityResumed=true;applySystemBars();if(pages!=null)settlePages();}
 @Override protected void onPause(){activityResumed=false;cancelPageAnimation();if(pages!=null)settlePages();if(ambient!=null)ambient.pause();if(wallAmbient!=null)wallAmbient.pause();if(sharePage!=null)sharePage.pause();super.onPause();}
 @Override public void onConfigurationChanged(Configuration config){super.onConfigurationChanged(config);if(root!=null){updateHeader();applySystemBars();updateRootPadding(root.getRootWindowInsets());root.requestApplyInsets();scheduleLayoutRefresh();if(ambient!=null)ambient.resize();if(wallAmbient!=null)wallAmbient.resize();}}
 void menu(){String[] menuItems=cover?new String[]{"连接电脑","选择监控项目","显示模式 · "+(simpleMode?"简洁":"详细"),"屏幕方向 · "+ORIENTATION_NAMES[orientationMode()],"恢复推荐项目","波动图 · "+(showTrends?"开启":"关闭"),"时钟与天气设置","动态壁纸设置","切换页面","简洁模式传感器绑定诊断","使用说明","局域网文件共享"}:new String[]{"连接电脑","选择监控项目","显示模式 · "+(simpleMode?"简洁":"详细"),"屏幕方向 · "+ORIENTATION_NAMES[orientationMode()],"恢复推荐项目","波动图 · "+(showTrends?"开启":"关闭"),"时钟与天气设置","动态壁纸设置","切换页面","简洁模式传感器绑定诊断","使用说明"};new AlertDialog.Builder(this).setTitle(cover?"PC Monitor · Z Flip5 外屏版":"PC Monitor · 主屏版").setItems(menuItems,(d,w)->{
 if(w==0)connection();else if(w==1)settings();else if(w==2)displayModeDialog();else if(w==3)orientationDialog();else if(w==4){if(catalog.isEmpty()){status.setText("请先连接电脑");return;}new AlertDialog.Builder(this).setMessage("将当前选择替换为推荐监控项目？").setPositiveButton("恢复",(a,b)->{selectRecommended();render();}).setNegativeButton("取消",null).show();}
 else if(w==5){showTrends=!showTrends;prefs.edit().putBoolean("show_trends",showTrends).apply();render();}
 else if(w==6)ambient.clockSettings();else if(w==7)wallAmbient.backgroundSettings(2);else if(w==8){String[] pages=cover?new String[]{"硬件监控","时间日期天气","动态壁纸","局域网文件共享"}:new String[]{"硬件监控","时间日期天气","动态壁纸"};new AlertDialog.Builder(this).setTitle("切换页面").setItems(pages,(a,b)->showPage(b)).show();}else if(w==9)bindingDiagnostics();
 else if(w==10)new AlertDialog.Builder(this).setTitle("PC Monitor 2.1.4").setMessage("显示模式可在简洁和详细之间切换。简洁模式固定显示 CPU、独立显卡 GPU、RAM 三栏；CPU 温度绑定 HWiNFO DTS 分类中的 CPU 封装读数；CPU 功耗仅匹配 CPU Package Power，GPU 功耗仅匹配整卡 Total Board Power / Board Power，不以核心或 ASIC 功耗代替；GPU 显存使用量绑定 GPU D3D 专用显存。RAM 温度显示为 °C。简洁模式十个监控项目标题及读数已放大，并使用自动缩放避免重叠。核显不会出现在 GPU 栏或详细监控列表中。右划：硬件监控 → 时间天气 → 动态壁纸"+(cover?" → 局域网文件共享":"")+" → 硬件监控；左划反向。两个背景可独立设置。外屏版默认简洁模式，按显示安全区域适配 720×748 级别窄屏三栏布局。").setPositiveButton("确定",null).show();
 else if(w==11&&cover)showPage(3);
 }).show();}
void displayModeDialog(){String[] options={"简洁模式（CPU / 独显 GPU / RAM 三栏）","详细模式（可选择全部传感器）"};new AlertDialog.Builder(this).setTitle("硬件监控显示模式").setSingleChoiceItems(options,simpleMode?0:1,(d,w)->{boolean next=w==0;if(simpleMode!=next){simpleMode=next;prefs.edit().putBoolean(DISPLAY_MODE_KEY,simpleMode).apply();render();}d.dismiss();}).setNegativeButton("取消",null).show();}

 int pageWidth(){return Math.max(1,pager.getWidth());}
 AmbientPages ambientFor(int p){return p==1?ambient:p==2?wallAmbient:null;}
 void preparePage(int p){
  View v=pages[p];v.setVisibility(View.VISIBLE);
  v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
  AmbientPages media=ambientFor(p);
  if(media!=null&&activityResumed)media.resume();
 }
 void settlePages(){
  if(pages==null)return;
  int width=pageWidth();
  for(int i=0;i<pages.length;i++){
   View v=pages[i];v.animate().cancel();v.setAlpha(1f);
   boolean current=i==page;
   AmbientPages media=ambientFor(i);
   if(current){v.setVisibility(View.VISIBLE);v.setTranslationX(0);v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);if(media!=null&&activityResumed)media.resume();}
   else {
    // Keep independent ambient views attached outside the clipped viewport: cached images and paused texture frames survive swipes.
    v.setTranslationX(width+1f);v.setVisibility(media!=null?View.VISIBLE:View.GONE);
    v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    if(media!=null)media.deactivate();
   }
  }
  pages[page].bringToFront();
  if(page==3&&activityResumed)sharePage.resume();else sharePage.pause();
  ui.removeCallbacks(tick);if(page==0&&active&&activityResumed)ui.post(tick);
  if(page==0){updateHeader();scheduleLayoutRefresh();}
  dragTarget=-1;dragDirection=0;dragOffset=0;
 }
 void cancelPageAnimation(){
  pageTransitionGeneration++;
  if(pageAnimator!=null){pageAnimator.cancel();pageAnimator=null;}
  swiping=false;swipeTracking=false;
  if(swipeVelocity!=null){swipeVelocity.recycle();swipeVelocity=null;}
 }
 void beginDrag(int target,int direction){
  if(dragTarget>=0&&dragTarget!=target){
   AmbientPages old=ambientFor(dragTarget);if(old!=null)old.deactivate();
   pages[dragTarget].setTranslationX(pageWidth()+1f);pages[dragTarget].setVisibility(old!=null?View.VISIBLE:View.GONE);
  }
  dragTarget=target;dragDirection=direction;
  preparePage(target);
  pages[target].setTranslationX(-direction*pageWidth());
  pages[page].bringToFront();
 }
 void drawDrag(float offset){
  dragOffset=offset;
  pages[page].setTranslationX(offset);
  if(dragTarget>=0)pages[dragTarget].setTranslationX(offset-dragDirection*pageWidth());
 }
 void finishDrag(boolean commit,float velocity){
  if(dragTarget<0){settlePages();return;}
  int target=dragTarget,gen=++pageTransitionGeneration;
  float end=commit?dragDirection*pageWidth():0f;
  float distance=Math.abs(end-dragOffset);
  long duration=(long)Math.max(100,Math.min(280,Math.abs(velocity)>200?distance/Math.abs(velocity)*1000:220*distance/pageWidth()+70));
  android.animation.ValueAnimator anim=android.animation.ValueAnimator.ofFloat(dragOffset,end);
  pageAnimator=anim;anim.setDuration(duration);
  anim.setInterpolator(new android.view.animation.DecelerateInterpolator(1.5f));
  anim.addUpdateListener(v->{if(gen==pageTransitionGeneration)drawDrag((Float)v.getAnimatedValue());});
  anim.addListener(new android.animation.AnimatorListenerAdapter(){
   @Override public void onAnimationEnd(android.animation.Animator animation){
    if(gen!=pageTransitionGeneration)return;
    pageAnimator=null;if(commit)page=target;
    settlePages();applySystemBars();root.requestApplyInsets();
   }
  });anim.start();
 }
 void showPage(int next){
  if(pages==null||next<0||next>=pages.length)return;
  cancelPageAnimation();settlePages();
  if(next==page){AmbientPages m=ambientFor(next);if(m!=null&&activityResumed)m.resume();return;}
  // Preserve the existing right-swipe advances / left-swipe goes back convention and wraparound.
  int direction=next==(page+1)%pages.length?1:next==(page+pages.length-1)%pages.length?-1:next>page?1:-1;
  beginDrag(next,direction);drawDrag(0);finishDrag(true,0);
 }
 @Override public boolean dispatchTouchEvent(MotionEvent e){
  if(pages==null)return super.dispatchTouchEvent(e);
  int action=e.getActionMasked();
  if(action==MotionEvent.ACTION_DOWN){
   if(pageAnimator!=null){cancelPageAnimation();settlePages();}
   swipeX=e.getX();swipeY=e.getY();swiping=false;swipeTracking=true;
   if(swipeVelocity!=null)swipeVelocity.recycle();swipeVelocity=VelocityTracker.obtain();
  }
  if(swipeVelocity!=null)swipeVelocity.addMovement(e);
  if(action==MotionEvent.ACTION_POINTER_DOWN){
   swipeTracking=false;if(swiping){swiping=false;finishDrag(false,0);return true;}
  }
  if(action==MotionEvent.ACTION_MOVE&&swipeTracking){
   float dx=e.getX()-swipeX,dy=e.getY()-swipeY;
   if(!swiping){
    int slop=ViewConfiguration.get(this).getScaledTouchSlop();
    if(Math.abs(dy)>slop&&Math.abs(dy)>Math.abs(dx)*1.2f)swipeTracking=false;
    else if(Math.abs(dx)>slop&&Math.abs(dx)>Math.abs(dy)*1.3f){
     MotionEvent cancel=MotionEvent.obtain(e);cancel.setAction(MotionEvent.ACTION_CANCEL);super.dispatchTouchEvent(cancel);cancel.recycle();
     swiping=true;
    }
   }
   if(swiping){
    int direction=dx>=0?1:-1;
    int target=(page+(direction>0?1:pages.length-1))%pages.length;
    if(dragTarget!=target)beginDrag(target,direction);
    drawDrag(Math.max(-pageWidth(),Math.min(pageWidth(),dx)));
    return true;
   }
  }
  if(swiping){
   if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
    float speed=0;
    if(swipeVelocity!=null){swipeVelocity.computeCurrentVelocity(1000);speed=swipeVelocity.getXVelocity();swipeVelocity.recycle();swipeVelocity=null;}
    boolean commit=action==MotionEvent.ACTION_UP&&swipeTracking&&(Math.abs(dragOffset)>=pageWidth()*.28f||(Math.abs(dragOffset)>dp(16)&&speed*dragDirection>dp(500)));
    swiping=false;swipeTracking=false;finishDrag(commit,speed);
   }
   return true;
  }
  if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){swipeTracking=false;if(swipeVelocity!=null){swipeVelocity.recycle();swipeVelocity=null;}}
  return super.dispatchTouchEvent(e);
 }

 @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);if(sharePage!=null)sharePage.onActivityResult(request,result,data);if(request==AmbientPages.PICK_CLOCK&&ambient!=null)ambient.result(request,result,data);else if(request==AmbientPages.PICK_WALL&&wallAmbient!=null)wallAmbient.result(request,result,data);}
 @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){super.onRequestPermissionsResult(request,permissions,results);if(sharePage!=null)sharePage.onRequestPermissionsResult(request,permissions,results);}
 class Gear extends View {final Paint p=new Paint(3);Gear(Context c){super(c);setClickable(true);setFocusable(true);} @Override protected void onDraw(Canvas c){super.onDraw(c);c.save();c.translate(getWidth()/2f,getHeight()/2f);if(landscapeLayout())c.scale(.84f,.84f);p.setColor(0xffb9c9d9);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(dp(2));c.drawCircle(0,0,dp(9),p);c.drawCircle(0,0,dp(3),p);p.setStrokeCap(Paint.Cap.ROUND);for(int k=0;k<8;k++){c.drawLine(0,-dp(9),0,-dp(12),p);c.rotate(45);}c.restore();}}
 @Override protected void onStart(){super.onStart();active=true;ui.removeCallbacks(tick);if(page==0)ui.post(tick);}
 @Override protected void onStop(){active=false;ui.removeCallbacks(tick);super.onStop();}
 @Override protected void onDestroy(){active=false;cancelPageAnimation();if(ambient!=null)ambient.destroy();if(wallAmbient!=null)wallAmbient.destroy();if(sharePage!=null)sharePage.destroy();ui.removeCallbacksAndMessages(null);io.shutdownNow();super.onDestroy();}
 void connection(){String[] options={"自动搜索电脑","手动输入电脑 IP","断开连接"};new AlertDialog.Builder(this).setTitle("连接 Windows 电脑").setItems(options,(d,w)->{if(w==0)discover();else if(w==1)pairDialog(host);else disconnect();}).show();}
 void disconnect(){generation++;token="";host="";prefs.edit().remove("token").remove("host").apply();catalog.clear();history.clear();dataValid=false;render();status.setText("已断开连接");}
 void discover(){if(busy){status.setText("正在通信，请稍后重试");return;}busy=true;status.setText("正在搜索局域网电脑…");int g=generation;io.execute(()->{LinkedHashMap<String,String> found=new LinkedHashMap<>();try(DatagramSocket s=new DatagramSocket()){s.setBroadcast(true);s.setSoTimeout(300);byte[] bytes="PCMONITOR_DISCOVER_V1".getBytes(StandardCharsets.UTF_8);Set<InetAddress> targets=new HashSet<>();targets.add(InetAddress.getByName("255.255.255.255"));Enumeration<NetworkInterface> all=NetworkInterface.getNetworkInterfaces();while(all.hasMoreElements()){for(InterfaceAddress a:all.nextElement().getInterfaceAddresses())if(a.getBroadcast()!=null)targets.add(a.getBroadcast());}for(InetAddress a:targets)try{s.send(new DatagramPacket(bytes,bytes.length,a,8766));}catch(Exception ignored){}long until=SystemClock.elapsedRealtime()+2500;while(SystemClock.elapsedRealtime()<until){try{byte[] buf=new byte[2048];DatagramPacket p=new DatagramPacket(buf,buf.length);s.receive(p);JSONObject j=new JSONObject(new String(p.getData(),0,p.getLength(),StandardCharsets.UTF_8));if(j.optString("service").equals("PCMONITOR_V1"))found.put(p.getAddress().getHostAddress(),j.optString("name","PC"));}catch(SocketTimeoutException ignored){}catch(JSONException ignored){}}}catch(Exception ignored){}ui.post(()->{busy=false;if(g!=generation||isFinishing()||isDestroyed())return;status.setText(found.isEmpty()?"未发现电脑，请检查防火墙或输入 IP":"发现 "+found.size()+" 台电脑");if(found.isEmpty()){pairDialog(host);return;}String[] ips=found.keySet().toArray(new String[0]);String[] names=new String[ips.length];for(int i=0;i<ips.length;i++)names[i]=found.get(ips[i])+"  "+ips[i];new AlertDialog.Builder(this).setTitle("选择电脑").setItems(names,(d,w)->pairDialog(ips[w])).setNegativeButton("取消",null).show();});});}
 void pairDialog(String initial){LinearLayout fields=new LinearLayout(this);fields.setOrientation(1);fields.setPadding(dp(20),dp(8),dp(20),0);EditText ip=new EditText(this);ip.setSingleLine();ip.setHint("电脑 IPv4 地址");ip.setText(initial);fields.addView(ip);EditText pin=new EditText(this);pin.setHint("电脑端 6 位配对码");pin.setInputType(2);pin.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(6)});fields.addView(pin);new AlertDialog.Builder(this).setTitle("配对电脑").setView(fields).setPositiveButton("配对",(d,w)->pair(ip.getText().toString().trim(),pin.getText().toString())).setNegativeButton("取消",null).show();}
 boolean validIP(String s){String[] parts=s.split("\\.",-1);if(parts.length!=4)return false;for(String x:parts)try{if(!x.matches("[0-9]{1,3}")||Integer.parseInt(x)>255)return false;}catch(Exception e){return false;}return true;}
 void pair(String ip,String pin){if(!validIP(ip)||!pin.matches("[0-9]{6}")){status.setText("请输入有效 IPv4 地址及 6 位配对码");return;}if(busy){status.setText("正在通信，请重新配对");return;}busy=true;status.setText("正在配对…");int g=++generation;io.execute(()->{try{JSONObject j=request(ip,"/pair",null,pin);String t=j.getString("token");ui.post(()->{busy=false;if(g!=generation||isDestroyed())return;host=ip;token=t;lastStamp=-1;catalog.clear();history.clear();dataValid=false;render();prefs.edit().putString("host",ip).putString("token",t).apply();status.setText("配对成功，读取数据中…");if(active&&page==0)poll();});}catch(Exception e){ui.post(()->{busy=false;if(g==generation)status.setText("配对失败："+e.getMessage());});}});}
 static class HttpError extends IOException {final int code;HttpError(int c){super("HTTP "+c);code=c;}}
 JSONObject request(String ip,String path,String t,String pin)throws Exception{HttpURLConnection c=(HttpURLConnection)new URL("http://"+ip+":8765"+path).openConnection();c.setConnectTimeout(2500);c.setReadTimeout(2500);c.setInstanceFollowRedirects(false);c.setUseCaches(false);try{if(pin!=null){c.setRequestMethod("POST");c.setRequestProperty("X-Pair-Code",pin);c.setDoOutput(true);c.setFixedLengthStreamingMode(0);try(OutputStream out=c.getOutputStream()){} }if(t!=null)c.setRequestProperty("Authorization","Bearer "+t);int code=c.getResponseCode();if(code!=200)throw new HttpError(code);try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] b=new byte[4096];int n;while((n=in.read(b))!=-1){if(out.size()+n>2_000_000)throw new IOException("响应过大");out.write(b,0,n);}return new JSONObject(out.toString("UTF-8"));}}finally{c.disconnect();}}
 void poll(){if(busy||token.isEmpty())return;busy=true;String h=host,t=token;int g=generation;io.execute(()->{try{JSONObject j=request(h,"/metrics",t,null);ui.post(()->{busy=false;if(g!=generation||isDestroyed()||page!=0)return;apply(j);});}catch(Exception e){ui.post(()->{busy=false;if(g!=generation||isDestroyed()||page!=0)return;if(e instanceof HttpError&&((HttpError)e).code==401){token="";prefs.edit().remove("token").apply();status.setText("配对已失效，请重新配对");}else status.setText("连接中断，自动重试…");clearReadings();});}});}
 void apply(JSONObject j){if(!j.optBoolean("ready")){status.setText("电脑采集未就绪 "+j.optString("error"));clearReadings();return;}long stamp=j.optLong("time",-1),now=SystemClock.elapsedRealtime();if(stamp!=lastStamp){lastStamp=stamp;lastChange=now;}if(now-lastChange>5000){status.setText("电脑采集数据已过期");clearReadings();return;}JSONArray a=j.optJSONArray("metrics");if(a==null){status.setText("电脑返回的数据格式不正确");clearReadings();return;}LinkedHashMap<String,JSONObject> fresh=new LinkedHashMap<>();for(int i=0;i<a.length();i++){JSONObject m=a.optJSONObject(i);if(m!=null)fresh.put(m.optString("id"),m);}boolean changed=!catalog.keySet().equals(fresh.keySet());catalog.clear();catalog.putAll(fresh);if(!configured&&!catalog.isEmpty()){selectRecommended();changed=true;}if(migrateCpuPackageTemperatureSelection())changed=true;if(migrateTemperatureBindingsV215())changed=true;dataValid=true;recordHistory();if(changed)render();for(Map.Entry<String,TextView> e:values.entrySet())updateTile(e.getKey());if(simpleMode)updateSimple();JSONArray errors=j.optJSONArray("errors");status.setText("● 已连接  "+host+"  ·  "+catalog.size()+" 个传感器"+(errors!=null&&errors.length()>0?" · 部分采集异常":""));}
 void clearReadings(){dataValid=false;history.clear();for(String id:values.keySet())updateTile(id);if(simpleMode)updateSimple();}
 int rank(JSONObject m){String n=m.optString("name").toLowerCase(Locale.ROOT),t=m.optString("type");boolean gpu=isDiscreteGpuSensor(m),cpu=isCpuSensor(m);
 if(t.equals("Temperature")&&cpu&&isCpuPackageTemperature(m))return 0;
 if(t.equals("Load")&&cpu&&isCpuTotalUsage(m))return 1;
 if(t.equals("Power")&&cpu&&isCpuPackagePower(m))return 2;
 if(t.equals("Load")&&gpu&&isGpuLoad(m))return 3;
 if(t.equals("Power")&&gpu&&isGpuBoardPower(m))return 4;
 if((t.equals("Data")||t.equals("SmallData"))&&gpu&&isGpuMemoryUsed(m))return 5;
 if(isRamLoad(m))return 6;
 if(isRamTemperature(m)){JSONObject first=ramTemperatureForModule(0),second=ramTemperatureForModule(1);String id=m.optString("id");if(first!=null&&id.equals(first.optString("id")))return 7;if(second!=null&&id.equals(second.optString("id")))return 8;return 9;}
 if(isVirtualMemoryLoad(m))return 9;
 if(t.equals("Temperature")&&gpu&&n.equals("gpu core"))return 10;
 if(t.equals("Temperature")&&gpu&&(n.contains("hot spot")||n.contains("hotspot")))return 11;
 if(t.equals("Temperature")&&gpu&&n.contains("memory"))return 12;
 if(t.equals("Fan")&&(!isGpuSensor(m)||gpu))return 13;
 if(t.equals("Voltage")&&(n.contains("vcore")||n.contains("core voltage")||(cpu&&n.contains("vid"))))return 14;
 if(t.equals("Temperature")&&cpu&&n.contains("average"))return 15;
 return 100;}
 List<JSONObject> ordered(){List<JSONObject> list=new ArrayList<>(catalog.values());list.sort(Comparator.comparingInt(this::rank));return list;}
 boolean migrateCpuPackageTemperatureSelection(){if(prefs.getBoolean("cpu_package_temperature_selected_v214",false))return false;for(JSONObject m:catalog.values()){if(isCpuSensor(m)&&metricTypeOrUnit(m,"Temperature","°C","℃","C")&&isCpuPackageTemperature(m)){boolean added=selected.add(m.optString("id"));if(added)save();prefs.edit().putBoolean("cpu_package_temperature_selected_v214",true).apply();return added;}}return false;}
boolean migrateTemperatureBindingsV215(){Set<String> migrated=new HashSet<>(prefs.getStringSet("temperature_bindings_v215",Collections.emptySet()));boolean changed=false,prefsChanged=false;for(JSONObject m:catalog.values()){boolean cpu=isCpuSensor(m)&&isCpuPackageTemperature(m),ram=isSpdHubTemperature(m);if(!cpu&&!ram)continue;String id=m.optString("id");if(id.isEmpty()||migrated.contains(id))continue;migrated.add(id);prefsChanged=true;if(selected.add(id))changed=true;}if(prefsChanged)prefs.edit().putStringSet("temperature_bindings_v215",migrated).apply();if(changed)save();return changed;}
 void selectRecommended(){selected.clear();Set<Integer> seen=new HashSet<>();for(JSONObject m:ordered()){if(isGpuSensor(m)&&!isDiscreteGpuSensor(m))continue;int r=rank(m);if(r==100)continue;if(!seen.add(r))continue;selected.add(m.optString("id"));if(selected.size()>=(cover?9:12))break;}if(!cover&&selected.size()<12)for(JSONObject m:ordered()){if(isGpuSensor(m)&&!isDiscreteGpuSensor(m))continue;if(rank(m)==7||rank(m)==8)selected.add(m.optString("id"));if(selected.size()>=12)break;}if(selected.isEmpty())for(JSONObject m:ordered()){if(isGpuSensor(m)&&!isDiscreteGpuSensor(m))continue;selected.add(m.optString("id"));if(selected.size()>=(cover?6:10))break;}configured=true;save();}
 // Display conversion only; incoming data, IDs, history and stored scale remain unchanged.
 double displayFactor(JSONObject m){String u=m.optString("unit");if(u.equalsIgnoreCase("MB"))return 1000.0;if(u.equalsIgnoreCase("MiB"))return 1024.0;if(u.equalsIgnoreCase("KB"))return 1000000.0;if(u.equalsIgnoreCase("KiB"))return 1048576.0;return 1.0;}
 String displayUnit(JSONObject m){String u=m.optString("unit");if(m.optString("type").equalsIgnoreCase("Temperature")||u.equals("℃")||u.equalsIgnoreCase("C"))return "°C";return u.equalsIgnoreCase("MB")||u.equalsIgnoreCase("KB")?"GB":u.equalsIgnoreCase("MiB")||u.equalsIgnoreCase("KiB")?"GiB":u;}
 String format(JSONObject m){double v=m.optDouble("value",Double.NaN);if(!Double.isFinite(v))return "—";String u=displayUnit(m);return String.format(Locale.US,u.equals("V")?"%.3f %s":u.equals("RPM")?"%.0f %s":"%.1f %s",v/displayFactor(m),u);}
String formatSimple(String key,JSONObject m){if(!key.equals("gpu_vram"))return format(m);double v=m.optDouble("value",Double.NaN);if(!Double.isFinite(v))return "—";String u=m.optString("unit");double gb;switch(u.toUpperCase(Locale.ROOT)){case "GB":gb=v;break;case "GIB":gb=v*1.073741824;break;case "MB":gb=v/1000.0;break;case "MIB":gb=v*0.001048576;break;case "KB":gb=v/1000000.0;break;case "KIB":gb=v*0.000001024;break;case "B":gb=v/1000000000.0;break;default:return format(m);}return String.format(Locale.US,"%.1f GB",gb);}
 String name(JSONObject m){String n=m.optString("name"),t=m.optString("type"),h=m.optString("hardware").toLowerCase(Locale.ROOT);String lower=n.toLowerCase(Locale.ROOT);if(t.equals("Temperature")&&isCpuSensor(m)&&isCpuPackageTemperature(m))return "CPU 温度";if(t.equals("Load")&&(h.contains("virtual memory")))return "虚拟内存占用";if(t.equals("Load")&&(h.equals("total memory")||lower.equals("memory")))return "内存占用";switch(lower){case "cpu package":return t.equals("Temperature")?"CPU 温度":"CPU 封装 · "+typeName(t);case "cpu total":return "CPU 占用";case "gpu core":return t.equals("Load")?"GPU 占用":t.equals("Temperature")?"GPU 温度":"GPU 核心 · "+typeName(t);case "gpu hot spot":case "gpu hotspot":return "GPU 热点";case "gpu memory junction":case "gpu memory":return t.equals("Temperature")?"显存温度":"GPU 显存 · "+typeName(t);case "gpu fan":return "GPU 风扇";default:return n+" · "+typeName(t);}}
 String typeName(String t){switch(t){case "Load":return "占用";case "Temperature":return "温度";case "Fan":return "转速";case "Voltage":return "电压";case "Power":return "功耗";case "Clock":return "频率";case "Data":case "SmallData":return "容量";default:return t;}}
 boolean landscapeLayout(){return getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE;}
 int columns(){int width=root.getWidth()-root.getPaddingLeft()-root.getPaddingRight();float w=width>0?width/getResources().getDisplayMetrics().density:getResources().getConfiguration().screenWidthDp;if(landscapeLayout())return w>=600?4:w>=420?3:w>=260?2:1;return w>=740?4:w>=540?3:w>=260?2:1;}
 int tileHeight(int count){if(!landscapeLayout())return showTrends?152:100;int visible=0;for(JSONObject m:catalog.values())if(selected.contains(m.optString("id"))&&!(isGpuSensor(m)&&!isDiscreteGpuSensor(m)))visible++;int rows=Math.max(1,(visible+count-1)/count);int viewport=scroll==null?0:scroll.getHeight();if(viewport<=0)return 84;int cellPixels=viewport/rows-2*dp(2);int fit=(int)Math.floor(cellPixels/getResources().getDisplayMetrics().density);return Math.max(showTrends?108:64,fit);}
 double scale(JSONObject m){String u=m.optString("unit");if(u.equals("%"))return 100;double def;switch(u){case "°C":def=100;break;case "RPM":def=3000;break;case "V":def=2;break;case "W":def=350;break;case "MHz":def=6000;break;default:def=0;}return prefs.getFloat("scale_"+m.optString("id"),(float)def);}
 void editScale(JSONObject m){if(m.optString("unit").equals("%")){new AlertDialog.Builder(this).setMessage("占用率横条固定为 0–100%。").setPositiveButton("确定",null).show();return;}EditText field=new EditText(this);field.setInputType(android.text.InputType.TYPE_CLASS_NUMBER|android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);field.setText(Double.toString(scale(m)/displayFactor(m)));AlertDialog d=new AlertDialog.Builder(this).setTitle(name(m)+" · 参考上限 ("+displayUnit(m)+")").setMessage("输入正数；0 表示不显示填充。仅用于横条长度，不是安全上限。").setView(field).setPositiveButton("保存",null).setNegativeButton("取消",null).create();d.setOnShowListener(v->d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(w->{try{float x=(float)(Double.parseDouble(field.getText().toString())*displayFactor(m));if(!Float.isFinite(x)||x<0)throw new NumberFormatException();prefs.edit().putFloat("scale_"+m.optString("id"),x).apply();updateTile(m.optString("id"));d.dismiss();}catch(Exception e){field.setError("请输入非负数字");}}));d.show();}
 int meterColor(JSONObject m,float f){String u=m.optString("unit");if(u.equals("%")||u.equals("°C"))return f>=.85f?0xfffa7378:f>=.65f?0xffffc36c:0xff55dec1;return f>=.75f?0xffbd9bfa:f>=.4f?0xff78aaff:0xff55c8da;}
 class Meter extends View{final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);float fraction=0;int color=0xff55dec1;boolean known=false;Meter(Context c){super(c);setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);}void reading(float f,int col,boolean valid){fraction=f;color=col;known=valid;invalidate();}@Override protected void onDraw(Canvas c){float w=getWidth(),h=getHeight(),r=h/2;p.setColor(0xff344352);c.drawRoundRect(new RectF(0,0,w,h),r,r,p);if(known&&fraction>0){float fill=w*fraction;p.setColor(color);c.drawRoundRect(new RectF(0,0,fill,h),Math.min(r,fill/2),r,p);}}}
 void updateTile(String id){TextView v=values.get(id);Meter bar=meters.get(id);JSONObject m=catalog.get(id);if(v==null||bar==null)return;double n=m==null?Double.NaN:m.optDouble("value",Double.NaN);boolean valid=dataValid&&Double.isFinite(n);double max=m==null?0:scale(m);float f=valid&&max>0?(float)Math.max(0,Math.min(1,n/max)):0;int color=valid?meterColor(m,f):0xff8495a7;v.setText(valid?format(m):"—");v.setTextColor(color);bar.reading(f,color,valid&&max>0);bar.setVisibility(max>0?View.VISIBLE:View.INVISIBLE);Trend graph=trends.get(id);if(graph!=null)graph.invalidate();}
 void render(){if(simpleMode){renderSimple();return;}cards.removeAllViews();values.clear();meters.clear();trends.clear();int count=columns();renderedColumns=count;LinearLayout row=null;int index=0;boolean landscape=landscapeLayout();int height=tileHeight(count);renderedHeight=height;renderedLandscape=landscape;for(JSONObject m:ordered()){if(isGpuSensor(m)&&!isDiscreteGpuSensor(m))continue;String id=m.optString("id");if(!selected.contains(id))continue;if(index%count==0){row=new LinearLayout(this);cards.addView(row,new LinearLayout.LayoutParams(-1,-2));}LinearLayout tile=new LinearLayout(this);tile.setOrientation(1);tile.setGravity(Gravity.CENTER_VERTICAL);tile.setBackground(bg(0xff202b39));int pad=landscape?8:10;tile.setPadding(dp(pad),dp(landscape?3:4),dp(pad),dp(landscape?3:4));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(height),1);int margin=dp(landscape?2:(cover?2:3));lp.setMargins(margin,margin,margin,margin);row.addView(tile,lp);TextView title=label(name(m),cover?10:12,0xffb6c5d5);title.setSingleLine(true);title.setEllipsize(android.text.TextUtils.TruncateAt.END);tile.addView(title,new LinearLayout.LayoutParams(-1,dp(landscape?(height<72?14:16):18)));TextView v=label("—",cover?18:25,0xff55dec1);v.setTypeface(null,Typeface.BOLD);v.setSingleLine(true);v.setAutoSizeTextTypeUniformWithConfiguration(cover?10:13,cover?18:25,1,android.util.TypedValue.COMPLEX_UNIT_SP);tile.addView(v,new LinearLayout.LayoutParams(-1,dp(landscape?(height<72?26:30):36)));Meter meter=new Meter(this);LinearLayout.LayoutParams bp=new LinearLayout.LayoutParams(-1,dp(landscape?6:7));bp.topMargin=dp(3);tile.addView(meter,bp);if(showTrends){Trend graph=new Trend(this,id);LinearLayout.LayoutParams gp=new LinearLayout.LayoutParams(-1,0,1);gp.topMargin=dp(4);tile.addView(graph,gp);trends.put(id,graph);}tile.setOnLongClickListener(w->{editScale(m);return true;});tile.setContentDescription(name(m));values.put(id,v);meters.put(id,meter);updateTile(id);index++;}if(index%count!=0&&row!=null)for(int i=index%count;i<count;i++){View spacer=new View(this);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,1,1);int margin=dp(landscape?2:(cover?2:3));lp.setMargins(margin,0,margin,0);row.addView(spacer,lp);}if(index==0)cards.addView(label(catalog.isEmpty()?"点击齿轮连接电脑":"点击齿轮选择监控项目",14,0xffa9bbce));}
 String normalizedSensorName(JSONObject m){return normalizedSensorName(m.optString("name"));}
String normalizedSensorName(String raw){return raw.toLowerCase(Locale.ROOT).replace("\u00a0","").replace("\u200b","").replace("\ufeff","").replaceAll("[\\s\\p{Punct}·：，。；（）()\\[\\]【】_-]+","");}
boolean metricTypeOrUnit(JSONObject m,String type,String... units){if(m.optString("type").equalsIgnoreCase(type))return true;String u=m.optString("unit");for(String candidate:units)if(u.equalsIgnoreCase(candidate))return true;return false;}
boolean isCpuSensor(JSONObject m){String id=m.optString("id").toLowerCase(Locale.ROOT),h=m.optString("hardware").toLowerCase(Locale.ROOT);return id.contains("/cpu/")||id.startsWith("cpu/")||h.startsWith("cpu");}
boolean isGpuSensor(JSONObject m){String id=m.optString("id").toLowerCase(Locale.ROOT),h=m.optString("hardware").toLowerCase(Locale.ROOT);return id.contains("/gpu/")||id.startsWith("gpu/")||h.startsWith("gpu")||h.contains("radeon")||h.contains("geforce")||h.contains("nvidia")||h.contains("intel uhd")||h.contains("intel graphics")||h.contains("iris")||h.contains("arc graphics");}
boolean isDiscreteGpuSensor(JSONObject m){if(!isGpuSensor(m))return false;String h=m.optString("hardware").toLowerCase(Locale.ROOT);int p=h.indexOf(": ");if(p>=0)h=h.substring(p+2);if(h.contains("intel uhd")||h.contains("intel graphics")||h.contains("iris")||h.contains("radeon graphics")||h.contains("780m")||h.contains("880m")||h.contains("890m")||h.contains("860m")||h.contains("840m"))return false;return h.contains("radeon rx")||h.contains("radeon pro")||h.contains("geforce")||h.contains("nvidia")||h.contains("rtx")||h.contains("gtx")||h.contains("quadro")||h.contains("tesla")||h.contains("arc a")||h.contains("arc b");}
boolean isRamModuleSensor(JSONObject m){String id=m.optString("id").toLowerCase(Locale.ROOT),h=m.optString("hardware").toLowerCase(Locale.ROOT),n=normalizedSensorName(m);return !isGpuSensor(m)&&!isCpuSensor(m)&&(id.contains("/ram/")||h.contains("dimm")||h.contains("ddr")||h.contains("memory module")||h.contains("spd hub")||h.startsWith("ram")||n.contains("spdhub"));}
boolean isRamUsageName(String raw){String n=normalizedSensorName(raw);return n.contains("物理内存使用率")||n.contains("physicalmemoryload")||n.contains("physicalmemoryusage")||n.contains("physicalmemoryutilization")||n.contains("虚拟内存使用率")||n.contains("virtualmemoryload")||n.contains("virtualmemoryusage")||n.contains("virtualmemoryutilization");}
boolean isRamSensor(JSONObject m){String id=m.optString("id").toLowerCase(Locale.ROOT),h=m.optString("hardware").toLowerCase(Locale.ROOT),n=normalizedSensorName(m);if(isGpuSensor(m)||isCpuSensor(m))return false;return id.contains("/ram/")||h.contains("physical memory")||h.contains("total memory")||isRamModuleSensor(m)||h.equals("memory")||h.equals("ram")||isRamUsageName(n)||n.contains("dram")||n.contains("dimm")||n.contains("spdhub")||n.contains("ddr");}
boolean isCpuPackageTemperature(JSONObject m){if(!metricTypeOrUnit(m,"Temperature","°C","℃","C"))return false;String n=normalizedSensorName(m);return n.contains("cpu封装")||n.contains("cpupackage")||n.equals("cputemperature")||n.equals("cpu温度");}
boolean isCpuTotalUsage(JSONObject m){String n=normalizedSensorName(m);return n.equals("cputotal")||n.contains("cputotalusage")||n.contains("totalcpuusage")||n.contains("cpu总使用率")||n.contains("总cpu使用率")||n.contains("cpu总利用率");}
boolean isCpuPackagePower(JSONObject m){String n=normalizedSensorName(m);return n.contains("cpu封装功率")||n.contains("cpupackagepower")||n.contains("packagepower");}
boolean isRamLoad(JSONObject m){return metricTypeOrUnit(m,"Load","%")&&isPhysicalMemoryLoadName(m);}
boolean isPhysicalMemoryLoadName(JSONObject m){String n=normalizedSensorName(m);return n.contains("物理内存使用率")||n.contains("physicalmemoryload")||n.contains("physicalmemoryusage")||n.contains("physicalmemoryutilization");}
boolean isVirtualMemoryLoad(JSONObject m){if(!metricTypeOrUnit(m,"Load","%"))return false;String n=normalizedSensorName(m);return n.contains("虚拟内存使用率")||n.contains("virtualmemoryload")||n.contains("virtualmemoryusage")||n.contains("virtualmemoryutilization");}
boolean isSpdHubTemperature(JSONObject m){if(!metricTypeOrUnit(m,"Temperature","°C","℃","C")||!isRamModuleSensor(m))return false;String n=normalizedSensorName(m),h=normalizedSensorName(m.optString("hardware"));return n.contains("spdhub")||(h.contains("spdhub")&&(n.equals("temperature")||n.contains("温度")));}
boolean isRamTemperature(JSONObject m){return isSpdHubTemperature(m);}
int ramTemperaturePriority(JSONObject m){String n=normalizedSensorName(m);if(n.contains("spdhub"))return 0;if(n.contains("dimmtemperature"))return 1;if(n.contains("dramtemperature"))return 2;if(n.contains("memorymoduletemperature"))return 3;if(n.contains("pmictemperature"))return 4;return 5;}
boolean isGpuLoad(JSONObject m){if(!metricTypeOrUnit(m,"Load","%"))return false;String n=normalizedSensorName(m);return n.contains("gpu使用率")||n.equals("gpucore")||n.contains("gpucoreload")||n.contains("gpuutilization")||n.equals("gpuload");}
boolean isGpuBoardPower(JSONObject m){if(!metricTypeOrUnit(m,"Power","W"))return false;String n=normalizedSensorName(m);if(n.contains("core")||n.contains("asic")||n.contains("soc")||n.contains("memory")||n.contains("显存")||n.contains("vddcr")||n.contains("vddci"))return false;return n.contains("totalboardpower")||n.equals("boardpower")||n.contains("gpuboardpower")||n.contains("totalgpupower")||n.contains("totalgraphicspower")||n.contains("graphicscardpower");}
boolean isGpuMemoryUsed(JSONObject m){if(!metricTypeOrUnit(m,"Data","GB","GiB")&&!metricTypeOrUnit(m,"SmallData","MB","MiB","KB","KiB"))return false;String n=normalizedSensorName(m);return n.contains("gpud3d专用显存")||n.contains("gpud3ddedicatedmemory")||n.contains("d3ddedicatedmemory");}
List<JSONObject> ramModuleSensors(){LinkedHashMap<String,JSONObject> unique=new LinkedHashMap<>();for(JSONObject m:catalog.values())if(isRamModuleSensor(m))unique.putIfAbsent(m.optString("hardware"),m);List<JSONObject> result=new ArrayList<>(unique.values());result.sort(this::compareRamModules);return result;}
List<JSONObject> ramTemperatureSensors(){LinkedHashMap<String,JSONObject> unique=new LinkedHashMap<>();for(JSONObject m:catalog.values())if(isRamTemperature(m)){String h=m.optString("hardware");JSONObject old=unique.get(h);if(old==null||ramTemperaturePriority(m)<ramTemperaturePriority(old))unique.put(h,m);}List<JSONObject> result=new ArrayList<>(unique.values());result.sort(this::compareRamModules);return result;}
int ramModuleIndex(JSONObject m){String h=m.optString("hardware");int p=h.indexOf("[#"),q=h.indexOf("]",p);if(p<0||q<=p+2)return Integer.MAX_VALUE;try{return Integer.parseInt(h.substring(p+2,q));}catch(Exception e){return Integer.MAX_VALUE;}}
int compareRamModules(JSONObject a,JSONObject b){int c=Integer.compare(ramModuleIndex(a),ramModuleIndex(b));return c!=0?c:a.optString("hardware").compareToIgnoreCase(b.optString("hardware"));}
JSONObject ramTemperatureForModule(int moduleIndex){List<JSONObject> modules=ramModuleSensors();if(moduleIndex<0||moduleIndex>=modules.size())return null;String hardware=modules.get(moduleIndex).optString("hardware");JSONObject best=null;for(JSONObject m:catalog.values())if(isRamTemperature(m)&&m.optString("hardware").equalsIgnoreCase(hardware)&&(best==null||ramTemperaturePriority(m)<ramTemperaturePriority(best)))best=m;return best;}
JSONObject simpleMetric(String key){
 if(key.equals("ram1_temp"))return ramTemperatureForModule(0);
 if(key.equals("ram2_temp"))return ramTemperatureForModule(1);
 for(JSONObject m:catalog.values()){
  boolean match=false;
  if(key.equals("cpu_temp"))match=isCpuSensor(m)&&metricTypeOrUnit(m,"Temperature","°C","℃","C")&&isCpuPackageTemperature(m);
  else if(key.equals("cpu_load"))match=isCpuSensor(m)&&metricTypeOrUnit(m,"Load","%")&&isCpuTotalUsage(m);
  else if(key.equals("cpu_power"))match=isCpuSensor(m)&&metricTypeOrUnit(m,"Power","W")&&isCpuPackagePower(m);
  else if(key.equals("gpu_load"))match=isDiscreteGpuSensor(m)&&isGpuLoad(m);
  else if(key.equals("gpu_power"))match=isDiscreteGpuSensor(m)&&isGpuBoardPower(m);
  else if(key.equals("gpu_vram"))match=isDiscreteGpuSensor(m)&&isGpuMemoryUsed(m);
  else if(key.equals("ram_load"))match=isRamLoad(m);
  else if(key.equals("virtual_load"))match=isVirtualMemoryLoad(m);
  if(match)return m;
 }
 return null;
}
String shortHardware(String raw,String category){String h=raw==null?"":raw.trim(),lower=h.toLowerCase(Locale.ROOT);int p=h.indexOf(": ");if(p>=0&&(lower.startsWith("cpu [")||lower.startsWith("gpu [")||lower.startsWith("dimm [")||lower.startsWith("memory [")||lower.contains("dimm")))h=h.substring(p+2);lower=h.toLowerCase(Locale.ROOT);for(String suffix:new String[]{": enhanced",": dts",": c-state",": performance limit reasons"}){int at=lower.indexOf(suffix);if(at>=0){h=h.substring(0,at).trim();lower=h.toLowerCase(Locale.ROOT);}}if(h.isEmpty())return category.equals("GPU")?"未检测到独显型号":category.equals("RAM")?"未提供内存型号":"未识别 CPU 型号";if(h.equalsIgnoreCase("physical memory")||h.equalsIgnoreCase("memory")||h.equalsIgnoreCase("ram"))return "物理内存";return h;}
String hardwareFor(String category){if(category.equals("RAM")){List<JSONObject> modules=ramModuleSensors();if(!modules.isEmpty()){List<String> models=new ArrayList<>();for(JSONObject m:modules){String model=shortHardware(m.optString("hardware"),category);if(!models.contains(model))models.add(model);}return models.size()==1?models.get(0)+(modules.size()>1?" ×"+modules.size():""):String.join(" / ",models);}}for(JSONObject m:catalog.values()){if(category.equals("CPU")&&isCpuSensor(m))return shortHardware(m.optString("hardware"),category);if(category.equals("GPU")&&isDiscreteGpuSensor(m))return shortHardware(m.optString("hardware"),category);}if(category.equals("RAM"))for(JSONObject m:catalog.values())if(isRamSensor(m))return shortHardware(m.optString("hardware"),category);return category.equals("GPU")?"未检测到独显":category.equals("RAM")?"未提供内存型号":"未识别 CPU 型号";}
String simpleLabel(String key){switch(key){case "cpu_temp":return "CPU 温度";case "cpu_load":return "CPU 占用率";case "cpu_power":return "CPU 功耗 · 封装";case "gpu_load":return "GPU 占用率";case "gpu_power":return "GPU 功耗 · 整卡";case "gpu_vram":return "GPU 显存使用量";case "ram_load":return "RAM 占用率";case "ram1_temp":return "RAM1 温度";case "ram2_temp":return "RAM2 温度";case "virtual_load":return "虚拟内存使用率";default:return key;}}
void renderSimple(){cards.removeAllViews();values.clear();meters.clear();trends.clear();simpleValues.clear();simpleMeters.clear();simpleHardwareLabels.clear();
 String[][] groups={{"CPU","cpu_temp","cpu_load","cpu_power"},{"GPU","gpu_load","gpu_power","gpu_vram"},{"RAM","ram_load","ram1_temp","ram2_temp","virtual_load"}};LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);row.setGravity(Gravity.TOP);cards.addView(row,new LinearLayout.LayoutParams(-1,-1));
 for(String[] group:groups){String category=group[0];LinearLayout col=new LinearLayout(this);col.setOrientation(LinearLayout.VERTICAL);col.setBackground(bg(0xff1b2632));col.setPadding(dp(4),dp(5),dp(4),dp(5));LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(0,-1,1);cp.setMargins(dp(2),dp(2),dp(2),dp(2));row.addView(col,cp);
  TextView heading=label(category,cover?12:14,0xffeaf2fb);heading.setTypeface(null,Typeface.BOLD);heading.setGravity(Gravity.CENTER);col.addView(heading,new LinearLayout.LayoutParams(-1,dp(22)));
  TextView model=label(hardwareFor(category),cover?8:10,0xffa7b9cb);model.setGravity(Gravity.CENTER);model.setMaxLines(2);model.setEllipsize(android.text.TextUtils.TruncateAt.END);model.setAutoSizeTextTypeUniformWithConfiguration(7,cover?9:11,1,android.util.TypedValue.COMPLEX_UNIT_SP);col.addView(model,new LinearLayout.LayoutParams(-1,dp(cover?32:38)));simpleHardwareLabels.put(category,model);
  View divider=new View(this);divider.setBackgroundColor(0xff405064);col.addView(divider,new LinearLayout.LayoutParams(-1,dp(1)));
  for(int i=1;i<group.length;i++){String key=group[i];LinearLayout item=new LinearLayout(this);item.setOrientation(LinearLayout.VERTICAL);item.setGravity(Gravity.CENTER_VERTICAL);item.setBackground(bg(0xff263443));item.setPadding(dp(4),dp(4),dp(4),dp(4));LinearLayout.LayoutParams ip=new LinearLayout.LayoutParams(-1,0,1);ip.topMargin=dp(4);col.addView(item,ip);
   TextView caption=label(simpleLabel(key),cover?16:20,0xffb6c5d5);caption.setMaxLines(2);caption.setEllipsize(android.text.TextUtils.TruncateAt.END);caption.setIncludeFontPadding(false);caption.setGravity(Gravity.CENTER_VERTICAL);caption.setAutoSizeTextTypeUniformWithConfiguration(cover?13:16,cover?18:22,1,android.util.TypedValue.COMPLEX_UNIT_SP);item.addView(caption,new LinearLayout.LayoutParams(-1,dp(cover?44:52)));
   TextView value=label("—",cover?24:30,0xff55dec1);value.setTypeface(null,Typeface.BOLD);value.setSingleLine(true);value.setEllipsize(android.text.TextUtils.TruncateAt.END);value.setIncludeFontPadding(false);value.setGravity(Gravity.CENTER_VERTICAL);value.setAutoSizeTextTypeUniformWithConfiguration(cover?18:22,cover?24:30,1,android.util.TypedValue.COMPLEX_UNIT_SP);item.addView(value,new LinearLayout.LayoutParams(-1,0,1));simpleValues.put(key,value);
   if(key.endsWith("_load")){Meter bar=new Meter(this);LinearLayout.LayoutParams bp=new LinearLayout.LayoutParams(-1,dp(cover?4:6));bp.topMargin=dp(3);item.addView(bar,bp);simpleMeters.put(key,bar);}
  }
 }
 updateSimple();
}
void updateSimple(){for(Map.Entry<String,TextView> e:simpleHardwareLabels.entrySet()){String model=hardwareFor(e.getKey());if(!model.contentEquals(e.getValue().getText()))e.getValue().setText(model);}for(Map.Entry<String,TextView> e:simpleValues.entrySet()){String key=e.getKey();JSONObject m=simpleMetric(key);boolean valid=dataValid&&m!=null&&Double.isFinite(m.optDouble("value",Double.NaN));TextView value=e.getValue();value.setText(valid?formatSimple(key,m):"—");int color=valid?0xff55dec1:0xff8495a7;if(valid&&m.optString("unit").equals("%")){double f=Math.max(0,Math.min(1,m.optDouble("value",0)/100.0));color=meterColor(m,(float)f);}value.setTextColor(color);Meter bar=simpleMeters.get(key);if(bar!=null){boolean percent=valid&&m.optString("unit").equals("%");bar.setVisibility(percent?View.VISIBLE:View.INVISIBLE);if(percent){float f=(float)Math.max(0,Math.min(1,m.optDouble("value",0)/100.0));bar.reading(f,color,true);}}}}

 void bindingDiagnostics(){String[][] entries={{"CPU 温度","cpu_temp"},{"CPU 占用率","cpu_load"},{"CPU 功耗（封装）","cpu_power"},{"GPU 占用率","gpu_load"},{"GPU 功耗（整卡）","gpu_power"},{"GPU D3D 专用显存","gpu_vram"},{"RAM 占用率","ram_load"},{"RAM1 温度","ram1_temp"},{"RAM2 温度","ram2_temp"},{"虚拟内存使用率","virtual_load"}};StringBuilder out=new StringBuilder("当前采集到 ").append(catalog.size()).append(" 个传感器\n\n");for(String[] entry:entries){JSONObject m=simpleMetric(entry[1]);out.append(entry[0]).append("：");if(m==null)out.append("未匹配");else out.append(m.optString("name")).append(" / ").append(m.optString("hardware")).append("\n类型=").append(m.optString("type")).append("，单位=").append(m.optString("unit")).append("，当前值=").append(m.optString("value"));out.append("\n\n");}out.append("Windows 端传入的 CPU / DIMM 温度读数：\n");int temperatures=0;for(JSONObject m:catalog.values())if(m.optString("type").equals("Temperature")&&(isCpuSensor(m)||isRamModuleSensor(m))){temperatures++;if(temperatures<=20)out.append(group(m)).append(" / ").append(m.optString("hardware")).append(" / ").append(m.optString("name")).append(" = ").append(m.optString("value")).append(" ").append(m.optString("unit")).append("\n");}if(temperatures==0)out.append("未收到 CPU 或 DIMM 温度读数\n");out.append("CPU / DIMM 温度读数共 ").append(temperatures).append(" 项\n\nGPU D3D 显存候选：\n");int gpuCandidates=0;for(JSONObject m:catalog.values())if(isGpuSensor(m)&&(m.optString("type").equals("Data")||m.optString("type").equals("SmallData"))&&normalizedSensorName(m).contains("d3d")){gpuCandidates++;out.append(m.optString("name")).append(" / ").append(m.optString("hardware")).append(" = ").append(m.optString("value")).append(" ").append(m.optString("unit")).append("\n");}if(gpuCandidates==0)out.append("未收到 GPU D3D 显存读数\n");new AlertDialog.Builder(this).setTitle("简洁模式传感器绑定诊断").setMessage(out.toString()).setPositiveButton("关闭",null).setNeutralButton("复制诊断信息",(d,w)->{android.content.ClipboardManager cm=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);cm.setPrimaryClip(android.content.ClipData.newPlainText("PC Monitor sensor bindings",out.toString()));Toast.makeText(this,"诊断信息已复制",Toast.LENGTH_SHORT).show();}).show();}void save(){prefs.edit().putStringSet("selected",new HashSet<>(selected)).apply();}
 void recordHistory(){long now=SystemClock.elapsedRealtime();history.keySet().retainAll(catalog.keySet());for(JSONObject m:catalog.values()){String id=m.optString("id");ArrayDeque<Sample> q=history.computeIfAbsent(id,k->new ArrayDeque<>());while(!q.isEmpty()&&(q.peekFirst().time<now-60000||q.size()>=120))q.removeFirst();q.addLast(new Sample(now,m.optDouble("value",Double.NaN)));}}
 class Trend extends View {
  final String id;final Paint p=new Paint(3);Trend(Context c,String key){super(c);id=key;setContentDescription("最近60秒实时曲线");}
  @Override protected void onDraw(Canvas c){super.onDraw(c);float w=getWidth(),h=getHeight();if(w<2||h<2)return;float bottom=h-dp(13);if(bottom<3)return;p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1);p.setColor(0xff344352);for(int i=0;i<=4;i++){c.drawLine(w*i/4,0,w*i/4,bottom,p);c.drawLine(0,bottom*i/4,w,bottom*i/4,p);}ArrayDeque<Sample> q=history.get(id);JSONObject m=catalog.get(id);double lo=0,hi=m==null?0:scale(m);if(q!=null)for(Sample a:q)if(Double.isFinite(a.value)){lo=Math.min(lo,a.value);hi=Math.max(hi,a.value);}if(hi<=lo)hi=lo+1;long now=SystemClock.elapsedRealtime();if(dataValid&&q!=null){android.graphics.Path path=new android.graphics.Path();boolean started=false;long prev=0;for(Sample a:q){if(a.time<now-60000||!Double.isFinite(a.value)){started=false;continue;}float x=w*(a.time-now+60000)/60000f,y=(float)(bottom*(1-(a.value-lo)/(hi-lo)));if(!started||a.time-prev>3500)path.moveTo(x,y);else path.lineTo(x,y);started=true;prev=a.time;}p.setColor(0xff78daca);p.setStrokeWidth(dp(1.5f));c.drawPath(path,p);}p.setStyle(Paint.Style.FILL);p.setTextSize(dp(9));p.setColor(0xffa7b9cb);c.drawText("60秒",0,h-dp(2),p);double factor=m==null?1:displayFactor(m);String range=String.format(Locale.US,factor==1?"%.3g–%.3g %s":"%.1f–%.1f %s",lo/factor,hi/factor,m==null?"":displayUnit(m));c.drawText(range,Math.max(0,w-p.measureText(range)),h-dp(2),p);}
 }
 String group(JSONObject m){String id=m.optString("id").toLowerCase(Locale.ROOT),h=m.optString("hardware").toLowerCase(Locale.ROOT);if(isGpuSensor(m))return isDiscreteGpuSensor(m)?"GPU":"其他";if(isRamSensor(m))return "内存";if(isCpuSensor(m))return "CPU";if(id.contains("/storage")||h.contains("nvme")||h.contains("ssd")||h.contains("s.m.a.r.t"))return "存储";if(id.contains("/mainboard")||id.contains("/lpc")||h.contains("motherboard")||h.contains("z890")||h.contains("nuvoton")||h.contains("主板"))return "主板";return "其他";}
 String subgroup(JSONObject m){String t=m.optString("type"),n=m.optString("name").toLowerCase(Locale.ROOT);if(t.equals("Load")&&(n.contains("c-state")||n.contains("residency")||n.contains("驻留")))return "状态驻留率";if(t.equals("Current")||m.optString("unit").equalsIgnoreCase("A"))return "电流";return typeName(t);}
 void settings(){if(catalog.isEmpty()){status.setText("请先连接电脑并等待传感器数据");return;}Set<String> draft=new HashSet<>(selected);List<JSONObject> snapshot=new ArrayList<>();for(JSONObject m:catalog.values())if(!(isGpuSensor(m)&&!isDiscreteGpuSensor(m)))snapshot.add(m);Set<String> expanded=new HashSet<>();LinearLayout panel=new LinearLayout(this);panel.setOrientation(1);panel.setPadding(dp(12),0,dp(12),0);EditText search=new EditText(this);search.setSingleLine(true);search.setHint("搜索名称、硬件或类型");search.setTextSize(14);panel.addView(search);TextView summary=label("",12,0xffa7b9cb);panel.addView(summary);ScrollView sc=new ScrollView(this);LinearLayout tree=new LinearLayout(this);tree.setOrientation(1);sc.addView(tree);panel.addView(sc,new LinearLayout.LayoutParams(-1,0,1));
 List<Runnable> counters=new ArrayList<>();Runnable[] refresh=new Runnable[1];refresh[0]=()->{tree.removeAllViews();counters.clear();summary.setText("已选 "+draft.size()+" 项 · 点击分类展开");String query=search.getText().toString().trim().toLowerCase(Locale.ROOT);Map<String,Map<String,List<JSONObject>>> groups=new LinkedHashMap<>();for(String g:new String[]{"CPU","GPU","内存","主板","存储","其他"})groups.put(g,new TreeMap<>());for(JSONObject m:snapshot){String g=group(m),sub=subgroup(m);if(!query.isEmpty()&&!(name(m)+" "+m.optString("hardware")+" "+g+" "+sub).toLowerCase(Locale.ROOT).contains(query))continue;groups.get(g).computeIfAbsent(sub,k->new ArrayList<>()).add(m);}for(Map.Entry<String,Map<String,List<JSONObject>>> ge:groups.entrySet()){if(ge.getValue().isEmpty())continue;String g=ge.getKey();int total=0,checked=0;for(List<JSONObject> list:ge.getValue().values())for(JSONObject m:list){total++;if(draft.contains(m.optString("id")))checked++;}boolean open=!query.isEmpty()||expanded.contains(g);TextView header=label((open?"▾ ":"▸ ")+g+"  ("+checked+"/"+total+")",16,0xffe0e8f0);header.setPadding(dp(8),dp(10),dp(8),dp(10));tree.addView(header);counters.add(()->{int a=0,b=0;for(List<JSONObject> items:ge.getValue().values())for(JSONObject item:items){b++;if(draft.contains(item.optString("id")))a++;}header.setText((open?"▾ ":"▸ ")+g+"  ("+a+"/"+b+")");});header.setOnClickListener(v->{if(!expanded.add(g))expanded.remove(g);refresh[0].run();});if(!open)continue;for(Map.Entry<String,List<JSONObject>> se:ge.getValue().entrySet()){String sub=se.getKey(),key=g+"/"+sub;boolean subOpen=!query.isEmpty()||expanded.contains(key);int chosen=0;for(JSONObject m:se.getValue())if(draft.contains(m.optString("id")))chosen++;TextView sh=label((subOpen?"▾ ":"▸ ")+sub+"  ("+chosen+"/"+se.getValue().size()+")",14,0xffa7b9cb);sh.setPadding(dp(22),dp(8),0,dp(8));tree.addView(sh);counters.add(()->{int a=0;for(JSONObject item:se.getValue())if(draft.contains(item.optString("id")))a++;sh.setText((subOpen?"▾ ":"▸ ")+sub+"  ("+a+"/"+se.getValue().size()+")");});sh.setOnClickListener(v->{if(!expanded.add(key))expanded.remove(key);refresh[0].run();});if(!subOpen)continue;for(JSONObject m:se.getValue()){String id=m.optString("id");CheckBox cb=new CheckBox(this);cb.setText(name(m)+"\n"+m.optString("hardware"));cb.setTextSize(12);cb.setPadding(dp(32),0,0,0);cb.setChecked(draft.contains(id));tree.addView(cb);cb.setOnCheckedChangeListener((v,on)->{if(on)draft.add(id);else draft.remove(id);for(Runnable counter:counters)counter.run();summary.setText("已选 "+draft.size()+" 项 · 点击分类展开");});}}}};
 search.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void onTextChanged(CharSequence s,int start,int before,int count){refresh[0].run();}public void afterTextChanged(android.text.Editable e){}});refresh[0].run();AlertDialog dialog=new AlertDialog.Builder(this).setTitle("选择监控项目").setView(panel).setPositiveButton("保存",(d,w)->{selected=draft;configured=true;save();render();}).setNegativeButton("取消",null).create();dialog.show();dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN|WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);dialog.getWindow().setLayout(-1,(int)(getResources().getDisplayMetrics().heightPixels*.85));}
}

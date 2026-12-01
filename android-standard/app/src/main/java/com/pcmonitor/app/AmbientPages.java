package com.pcmonitor.app;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;

/** In-app clock and wallpaper pages. No changes to PC network protocol. */
final class AmbientPages {
    final MainActivity a;
    final SharedPreferences prefs;
    final FrameLayout frame, media;
    final LinearLayout clock;
    final TextView time, date, weather, detail, notice;
    final View gear;
    final ExecutorService weatherIo=Executors.newSingleThreadExecutor(), mediaIo=Executors.newSingleThreadExecutor();
    int page=0, mediaGeneration=0, cityGeneration=0, searchGeneration=0;
    boolean resumed=false, destroyed=false, weatherBusy=false, weatherFailed=false;
    long nextWeather=0;
    MediaPlayer player;
    Surface surface;
    TextureView texture;
    int videoW=0,videoH=0;
    String loadedSource="",loadedKind="";
    boolean playerPrepared=false,mediaReady=false;
    static final int PICK_CLOCK=6001,PICK_WALL=6002;
    static final long WEATHER_INTERVAL=15*60*1000L, WEATHER_RETRY=60*1000L;
    final Runnable tick=new Runnable(){public void run(){if(destroyed||!resumed||page!=1)return;updateClock();maybeWeather(false);a.ui.postDelayed(this,1000);}};
    AmbientPages(MainActivity activity){
        a=activity;prefs=a.prefs;
        frame=new FrameLayout(a);frame.setBackgroundColor(0xff10151d);
        media=new FrameLayout(a);media.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{0xff10151d,0xff233b4a,0xff10151d}));frame.addView(media,new FrameLayout.LayoutParams(-1,-1));
        clock=new LinearLayout(a);clock.setOrientation(LinearLayout.VERTICAL);clock.setGravity(Gravity.CENTER);clock.setPadding(a.dp(10),a.dp(16),a.dp(10),a.dp(16));frame.addView(clock,new FrameLayout.LayoutParams(-1,-1));
        time=clockLine(true);date=clockLine(false);weather=clockLine(false);detail=clockLine(false);
        notice=a.label("",12,0xffe1eaf4);notice.setGravity(Gravity.CENTER);notice.setPadding(a.dp(8),a.dp(4),a.dp(8),a.dp(4));notice.setBackgroundColor(0x77000000);FrameLayout.LayoutParams np=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);np.bottomMargin=a.dp(8);frame.addView(notice,np);notice.setVisibility(View.GONE);
        gear=a.new Gear(a);gear.setContentDescription("设置");gear.setBackground(a.bg(0x55202b39));gear.setOnClickListener(v->a.menu());FrameLayout.LayoutParams gp=new FrameLayout.LayoutParams(a.dp(44),a.dp(44),Gravity.TOP|Gravity.RIGHT);gp.setMargins(0,a.dp(3),a.dp(3),0);frame.addView(gear,gp);
        frame.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,orr,ob)->{if(r-l!=orr-ol||b-t!=ob-ot)resize();});
        media.setOnClickListener(v->{if(page==2)gear.setVisibility(gear.getVisibility()==View.VISIBLE?View.INVISIBLE:View.VISIBLE);});
        clock.setVisibility(View.GONE);
    }
    TextView clockLine(boolean bold){TextView t=a.label("",20,Color.WHITE);t.setGravity(Gravity.CENTER);t.setSingleLine(true);t.setEllipsize(android.text.TextUtils.TruncateAt.END);t.setIncludeFontPadding(false);if(bold)t.setTypeface(Typeface.create("sans-serif-light",Typeface.NORMAL));clock.addView(t,new LinearLayout.LayoutParams(-1,-2));return t;}
    String key(int p){return p==1?"clock":"wall";}
    void show(int p){
        page=p;gear.setVisibility(View.VISIBLE);clock.setVisibility(p==1?View.VISIBLE:View.GONE);
        if(p==1){updateClock();resize();}if(resumed)resume();
    }
    void resume(){
        if(destroyed||page==0)return;
        boolean wasResumed=resumed;resumed=true;
        String source=prefs.getString(key(page)+"_uri",""),kind=prefs.getString(key(page)+"_kind","image");
        if(!source.equals(loadedSource)||!kind.equals(loadedKind)||(!source.isEmpty()&&!mediaReady&&texture==null&&media.getChildCount()==0))loadMedia();
        else if(kind.equals("video")&&!source.isEmpty()){
            if(player==null&&texture!=null&&texture.isAvailable())startVideo(Uri.parse(source),texture.getSurfaceTexture(),mediaGeneration);
            else if(playerPrepared&&player!=null){try{if(!player.isPlaying())player.start();}catch(Exception e){loadMedia();}}
        }
        if(page==1&&!wasResumed){a.ui.removeCallbacks(tick);a.ui.post(tick);}
    }
    void deactivate(){
        resumed=false;a.ui.removeCallbacks(tick);
        if(playerPrepared&&player!=null)try{if(player.isPlaying())player.pause();}catch(Exception ignored){}
    }
    void pause(){
        deactivate();
        // Release decoders only when the entire Activity leaves foreground, not on page swipes.
        if(texture!=null)releaseMedia();
    }
    void destroy(){destroyed=true;deactivate();releaseMedia();weatherIo.shutdownNow();mediaIo.shutdownNow();}
    void resize(){if(page==1){int h=frame.getHeight(),w=frame.getWidth();float hd=h>0?h/a.getResources().getDisplayMetrics().density:a.getResources().getConfiguration().screenHeightDp;float wd=w>0?w/a.getResources().getDisplayMetrics().density:a.getResources().getConfiguration().screenWidthDp;int percent=prefs.getInt("clock_size",100);float scale=percent/100f;float base=Math.max(12,Math.min(84,Math.min(hd*.24f,wd*.19f)));base=Math.min(base,Math.max(12,(hd-40)/(2.01f*1.28f*scale)));setLine(time,base*scale);setLine(date,base*.36f*scale);setLine(weather,base*.43f*scale);setLine(detail,base*.22f*scale);int rgb=prefs.getInt("clock_color",Color.WHITE);int alpha=Math.round(255*prefs.getInt("clock_opacity",100)/100f);for(TextView t:new TextView[]{time,date,weather,detail})t.setTextColor((rgb&0xffffff)|(alpha<<24));}cropVideo();}
    void setLine(TextView t,float size){int sp=Math.max(8,Math.round(size));t.setTextSize(sp);t.setAutoSizeTextTypeUniformWithConfiguration(Math.min(8,sp),sp,1,android.util.TypedValue.COMPLEX_UNIT_SP);t.setLayoutParams(new LinearLayout.LayoutParams(-1,a.dp(sp*1.28f)));}
    void setTextIfChanged(TextView view,String value){if(!android.text.TextUtils.equals(view.getText(),value))view.setText(value);}
    void updateClock(){Date now=new Date();setTextIfChanged(time,new SimpleDateFormat("HH:mm:ss",Locale.CHINA).format(now));setTextIfChanged(date,new SimpleDateFormat("yyyy年M月d日 EEEE",Locale.CHINA).format(now));String city=prefs.getString("weather_city","");String cached=prefs.getString("weather_summary","");long saved=prefs.getLong("weather_at",0);if(city.isEmpty()){setTextIfChanged(weather,"请设置天气城市");setTextIfChanged(detail,"齿轮 → 时钟与天气设置");}else if(cached.isEmpty()){setTextIfChanged(weather,weatherFailed?"天气暂不可用":"正在获取天气…");setTextIfChanged(detail,city+" · Open-Meteo");}else{setTextIfChanged(weather,cached);boolean stale=weatherFailed||System.currentTimeMillis()-saved>30*60*1000L;setTextIfChanged(detail,city+" · "+(stale?"缓存 ":"更新 ")+new SimpleDateFormat("HH:mm",Locale.CHINA).format(new Date(saved))+" · Open-Meteo");}}
    void maybeWeather(boolean force){String city=prefs.getString("weather_city","");if(city.isEmpty()||weatherBusy||destroyed||(!force&&SystemClock.elapsedRealtime()<nextWeather))return;String lat=prefs.getString("weather_lat",""),lon=prefs.getString("weather_lon","");int gen=cityGeneration;weatherBusy=true;nextWeather=SystemClock.elapsedRealtime()+WEATHER_INTERVAL;weatherIo.execute(()->{String result=null;try{JSONObject j=getJson("https://api.open-meteo.com/v1/forecast?latitude="+enc(lat)+"&longitude="+enc(lon)+"&current=temperature_2m,weather_code&temperature_unit=celsius&timezone=auto").getJSONObject("current");double t=j.getDouble("temperature_2m");int code=j.getInt("weather_code");if(!Double.isFinite(t))throw new IOException("temperature missing");result=description(code)+"  "+String.format(Locale.US,"%.1f °C",t);}catch(Exception ignored){}final String value=result;a.ui.post(()->{weatherBusy=false;if(destroyed||a.isFinishing())return;if(gen!=cityGeneration){nextWeather=0;if(resumed&&page==1)maybeWeather(true);return;}weatherFailed=value==null;if(value!=null)prefs.edit().putString("weather_summary",value).putLong("weather_at",System.currentTimeMillis()).apply();else nextWeather=SystemClock.elapsedRealtime()+WEATHER_RETRY;if(page==1)updateClock();});});}
    static String description(int c){switch(c){case 0:return "晴";case 1:return "大致晴朗";case 2:return "局部多云";case 3:return "阴";case 45:case 48:return "雾";case 51:case 53:case 55:return "毛毛雨";case 56:case 57:return "冻毛毛雨";case 61:case 63:case 65:return "雨";case 66:case 67:return "冻雨";case 71:case 73:case 75:case 77:return "雪";case 80:case 81:case 82:return "阵雨";case 85:case 86:return "阵雪";case 95:return "雷雨";case 96:case 99:return "雷雨伴冰雹";default:return "天气未知";}}
    static String enc(String s)throws Exception{return URLEncoder.encode(s,"UTF-8");}
    static JSONObject getJson(String url)throws Exception{HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();c.setConnectTimeout(8000);c.setReadTimeout(8000);c.setInstanceFollowRedirects(false);try{if(c.getResponseCode()!=200)throw new IOException("weather HTTP "+c.getResponseCode());try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] b=new byte[4096];int n;while((n=in.read(b))!=-1){if(out.size()+n>1_000_000)throw new IOException("response too large");out.write(b,0,n);}return new JSONObject(out.toString("UTF-8"));}}finally{c.disconnect();}}
    void clockSettings(){new AlertDialog.Builder(a).setTitle("时钟与天气设置").setItems(new String[]{"设置时钟背景（图片 / 视频）","字体颜色、透明度、大小","选择天气城市","立即刷新天气","打开时钟天气页"},(d,w)->{if(w==0)backgroundSettings(1);else if(w==1)fontSettings();else if(w==2)cityDialog();else if(w==3){if(prefs.getString("weather_city","").isEmpty())cityDialog();else{maybeWeather(true);Toast.makeText(a,"正在刷新天气",Toast.LENGTH_SHORT).show();}}else a.showPage(1);}).setNegativeButton("返回",null).show();}
    void cityDialog(){EditText input=new EditText(a);input.setSingleLine();input.setHint("城市名，例如 Tokyo / Shanghai");new AlertDialog.Builder(a).setTitle("搜索天气城市").setMessage("通过 Open-Meteo 查询城市，不读取手机定位。仅向天气服务发送搜索词及选定城市坐标。") .setView(input).setPositiveButton("搜索",(d,w)->{String q=input.getText().toString().trim();if(q.length()<2){Toast.makeText(a,"请输入至少两个字符",Toast.LENGTH_SHORT).show();return;}searchCity(q);}).setNegativeButton("取消",null).show();}
    void searchCity(String q){int request=++searchGeneration;ProgressDialog progress=new ProgressDialog(a);progress.setMessage("正在搜索城市…");progress.setCancelable(true);progress.setOnCancelListener(d->{if(searchGeneration==request)searchGeneration++;});progress.show();weatherIo.execute(()->{JSONArray found=null;try{found=getJson("https://geocoding-api.open-meteo.com/v1/search?name="+enc(q)+"&count=15&language=zh&format=json").optJSONArray("results");}catch(Exception ignored){}final JSONArray list=found;a.ui.post(()->{if(destroyed||a.isFinishing())return;progress.dismiss();if(request!=searchGeneration||!a.activityResumed)return;if(list==null||list.length()==0){new AlertDialog.Builder(a).setMessage("没有找到城市，或天气服务无法连接。可尝试英文、拼音或检查网络。").setPositiveButton("重试",(d,w)->cityDialog()).setNegativeButton("取消",null).show();return;}ArrayList<JSONObject> cities=new ArrayList<>();ArrayList<String> labels=new ArrayList<>();for(int i=0;i<list.length();i++){JSONObject j=list.optJSONObject(i);if(j==null||!Double.isFinite(j.optDouble("latitude"))||!Double.isFinite(j.optDouble("longitude")))continue;cities.add(j);labels.add(j.optString("name")+" · "+j.optString("admin1")+" · "+j.optString("country"));}if(cities.isEmpty())return;new AlertDialog.Builder(a).setTitle("选择城市").setItems(labels.toArray(new String[0]),(d,w)->{JSONObject j=cities.get(w);cityGeneration++;weatherFailed=false;nextWeather=0;prefs.edit().putString("weather_city",j.optString("name")).putString("weather_lat",j.optString("latitude")).putString("weather_lon",j.optString("longitude")).remove("weather_summary").remove("weather_at").apply();if(page==1)updateClock();maybeWeather(true);}).setNegativeButton("取消",null).show();});});}
    void fontSettings(){ScrollView scroll=new ScrollView(a);LinearLayout panel=new LinearLayout(a);panel.setOrientation(1);panel.setPadding(a.dp(18),a.dp(8),a.dp(18),a.dp(12));scroll.addView(panel);int initial=prefs.getInt("clock_color",Color.WHITE);EditText color=new EditText(a);color.setSingleLine(true);color.setText(String.format(Locale.US,"#%06X",initial&0xffffff));color.setHint("#RRGGBB");panel.addView(a.label("字体颜色（十六进制）",14,0xffc9d6e2));panel.addView(color);LinearLayout presets=new LinearLayout(a);for(int c:new int[]{Color.WHITE,0xff55dec1,0xff91afff,0xffffc36c,0xffff8ba4,Color.BLACK}){Button b=new Button(a);b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(c));b.setContentDescription(String.format(Locale.US,"颜色 #%06X",c&0xffffff));b.setOnClickListener(v->color.setText(String.format(Locale.US,"#%06X",c&0xffffff)));presets.addView(b,new LinearLayout.LayoutParams(0,a.dp(40),1));}panel.addView(presets);TextView opacityLabel=a.label("",14,0xffc9d6e2),sizeLabel=a.label("",14,0xffc9d6e2);SeekBar opacity=new SeekBar(a),size=new SeekBar(a);opacity.setMax(100);opacity.setProgress(prefs.getInt("clock_opacity",100));size.setMax(100);size.setProgress(prefs.getInt("clock_size",100)-50);panel.addView(opacityLabel);panel.addView(opacity);panel.addView(sizeLabel);panel.addView(size);TextView preview=a.label("12:34  晴  23.5°C",26,Color.WHITE);preview.setGravity(Gravity.CENTER);preview.setBackgroundColor(0xff334455);panel.addView(preview,new LinearLayout.LayoutParams(-1,a.dp(75)));Runnable update=()->{opacityLabel.setText("文字不透明度："+opacity.getProgress()+"%（0% 完全透明）");sizeLabel.setText("字体大小："+(size.getProgress()+50)+"%");try{int c=Color.parseColor(color.getText().toString().trim());preview.setTextColor((c&0xffffff)|(Math.round(opacity.getProgress()*2.55f)<<24));}catch(Exception ignored){}preview.setTextSize(26*(size.getProgress()+50)/100f);};SeekBar.OnSeekBarChangeListener listener=new SeekBar.OnSeekBarChangeListener(){public void onProgressChanged(SeekBar b,int n,boolean user){update.run();}public void onStartTrackingTouch(SeekBar b){}public void onStopTrackingTouch(SeekBar b){}};opacity.setOnSeekBarChangeListener(listener);size.setOnSeekBarChangeListener(listener);color.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int c,int af){}public void onTextChanged(CharSequence s,int st,int before,int count){update.run();}public void afterTextChanged(android.text.Editable e){}});update.run();AlertDialog dialog=new AlertDialog.Builder(a).setTitle("时钟字体设置").setView(scroll).setPositiveButton("保存",null).setNeutralButton("恢复默认",null).setNegativeButton("取消",null).create();dialog.setOnShowListener(d->{dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{try{String hex=color.getText().toString().trim();if(!hex.matches("#[0-9a-fA-F]{6}"))throw new IllegalArgumentException();prefs.edit().putInt("clock_color",Color.parseColor(hex)).putInt("clock_opacity",opacity.getProgress()).putInt("clock_size",size.getProgress()+50).apply();resize();dialog.dismiss();}catch(Exception e){color.setError("请输入 #RRGGBB");}});dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{color.setText("#FFFFFF");opacity.setProgress(100);size.setProgress(50);});});dialog.show();}
    void backgroundSettings(int p){new AlertDialog.Builder(a).setTitle(p==1?"时钟背景":"动态壁纸").setItems(new String[]{"选择图片","选择视频（静音循环）","恢复默认背景","打开此页面"},(d,w)->{if(w==0||w==1)pick(p,w==1);else if(w==2){String old=prefs.getString(key(p)+"_uri","");prefs.edit().remove(key(p)+"_uri").remove(key(p)+"_kind").commit();releaseGrant(old);if(page==p&&resumed)loadMedia();else releaseMedia();}else a.showPage(p);}).setNegativeButton("返回",null).show();}
    void pick(int p,boolean video){Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.addCategory(Intent.CATEGORY_OPENABLE);i.setType(video?"video/*":"image/*");i.putExtra(Intent.EXTRA_LOCAL_ONLY,true);i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);try{a.startActivityForResult(i,p==1?PICK_CLOCK:PICK_WALL);}catch(ActivityNotFoundException e){Toast.makeText(a,"没有可用的文件选择器",Toast.LENGTH_LONG).show();}}
    void result(int request,int result,Intent data){
        if((request!=PICK_CLOCK&&request!=PICK_WALL)||result!=Activity.RESULT_OK||data==null||data.getData()==null)return;
        final Uri selected=data.getData(); final int p=request==PICK_CLOCK?1:2;
        final String old=prefs.getString(key(p)+"_uri","");
        mediaIo.execute(()->{
            Uri stable=null; String kind="image"; String failure=null;
            try{
                String mime=a.getContentResolver().getType(selected);
                if(mime==null||(!mime.startsWith("video/")&&!mime.startsWith("image/")))throw new IOException("不支持的文件类型");
                kind=mime.startsWith("video/")?"video":"image";
                int flags=data.getFlags()&(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                if((flags&Intent.FLAG_GRANT_READ_URI_PERMISSION)==0)flags|=Intent.FLAG_GRANT_READ_URI_PERMISSION;
                try{a.getContentResolver().takePersistableUriPermission(selected,flags);}catch(Exception ignored){}
                if(hasPersistedReadPermission(selected))stable=selected;
                else stable=copyToPrivateStorage(selected,p,kind);
                if(stable==null)throw new IOException("无法保存背景文件");
            }catch(Exception e){failure=e.getMessage();}
            final Uri saved=stable; final String savedKind=kind, error=failure;
            a.ui.post(()->{
                if(destroyed||a.isFinishing())return;
                if(saved==null){Toast.makeText(a,"背景保存失败："+(error==null?"请重新选择文件":error),Toast.LENGTH_LONG).show();return;}
                boolean ok=prefs.edit().putString(key(p)+"_uri",saved.toString()).putString(key(p)+"_kind",savedKind).commit();
                if(!ok){Toast.makeText(a,"背景设置未能写入本地配置，请检查存储空间。",Toast.LENGTH_LONG).show();return;}
                releaseGrant(old);
                a.showPage(p);
                Toast.makeText(a,"背景已保存，重启后将自动恢复",Toast.LENGTH_SHORT).show();
            });
        });
    }
    boolean hasPersistedReadPermission(Uri uri){
        if(!"content".equalsIgnoreCase(uri.getScheme()))return true;
        try{for(android.content.UriPermission permission:a.getContentResolver().getPersistedUriPermissions())
            if(permission.getUri().equals(uri)&&permission.isReadPermission())return true;}catch(Exception ignored){}
        return false;
    }
    Uri copyToPrivateStorage(Uri source,int p,String kind){
        File directory=new File(a.getFilesDir(),"ambient-backgrounds");
        if(!directory.exists()&&!directory.mkdirs())return null;
        String extension=kind.equals("video")?".mp4":".img";
        File temporary=new File(directory,key(p)+"-"+System.currentTimeMillis()+".tmp");
        File destination=new File(directory,key(p)+"-"+System.currentTimeMillis()+extension);
        try(InputStream in=a.getContentResolver().openInputStream(source);OutputStream out=new FileOutputStream(temporary)){
            if(in==null)throw new IOException("无法读取所选文件");
            byte[] buffer=new byte[128*1024];int n;
            while((n=in.read(buffer))!=-1)out.write(buffer,0,n);
            out.flush();
            if(!temporary.renameTo(destination)){temporary.delete();return null;}
            return Uri.fromFile(destination);
        }catch(Exception e){try{temporary.delete();}catch(Exception ignored){}return null;}
    }
    void releaseGrant(String old){
        if(old.isEmpty()||old.equals(prefs.getString("clock_uri",""))||old.equals(prefs.getString("wall_uri","")))return;
        try{Uri uri=Uri.parse(old);if("content".equalsIgnoreCase(uri.getScheme()))a.getContentResolver().releasePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(Exception ignored){}
    }
    void error(String message){notice.setText(message);notice.setVisibility(View.VISIBLE);}
    void releaseMedia(){mediaGeneration++;releasePlayer();media.removeAllViews();texture=null;videoW=videoH=0;loadedSource="";loadedKind="";mediaReady=false;}
    void releasePlayer(){playerPrepared=false;if(player!=null){try{player.release();}catch(Exception ignored){}player=null;}if(surface!=null){surface.release();surface=null;}}
    void loadMedia(){releaseMedia();notice.setVisibility(View.GONE);if(page==0||!resumed||destroyed)return;String stored=prefs.getString(key(page)+"_uri","");loadedSource=stored;loadedKind=prefs.getString(key(page)+"_kind","image");if(stored.isEmpty()){if(page==2)error("点击齿轮选择壁纸 · 右划返回监控");return;}Uri uri=Uri.parse(stored);if(!hasPersistedReadPermission(uri)){error("背景文件访问权限已失效，请重新选择图片或视频");return;}int gen=mediaGeneration;String kind=prefs.getString(key(page)+"_kind","image");if(kind.equals("video")){TextureView tv=new TextureView(a);texture=tv;tv.setSurfaceTextureListener(new TextureView.SurfaceTextureListener(){public void onSurfaceTextureAvailable(SurfaceTexture t,int w,int h){if(gen==mediaGeneration&&resumed)startVideo(uri,t,gen);}public void onSurfaceTextureSizeChanged(SurfaceTexture t,int w,int h){cropVideo();}public boolean onSurfaceTextureDestroyed(SurfaceTexture t){if(gen==mediaGeneration)releasePlayer();return true;}public void onSurfaceTextureUpdated(SurfaceTexture t){}});media.addView(tv,new FrameLayout.LayoutParams(-1,-1));tv.setOnClickListener(v->{if(page==2)gear.setVisibility(gear.getVisibility()==View.VISIBLE?View.INVISIBLE:View.VISIBLE);});}else{ImageView image=new ImageView(a);image.setScaleType(ImageView.ScaleType.CENTER_CROP);media.addView(image,new FrameLayout.LayoutParams(-1,-1));image.setOnClickListener(v->{if(page==2)gear.setVisibility(gear.getVisibility()==View.VISIBLE?View.INVISIBLE:View.VISIBLE);});int target=Math.min(2400,Math.max(1080,Math.max(a.getResources().getDisplayMetrics().widthPixels,a.getResources().getDisplayMetrics().heightPixels)));mediaIo.execute(()->{Bitmap bmp=null;try{bmp=ImageDecoder.decodeBitmap(("file".equalsIgnoreCase(uri.getScheme())?ImageDecoder.createSource(new File(uri.getPath())):ImageDecoder.createSource(a.getContentResolver(),uri)),(decoder,info,source)->{int w=info.getSize().getWidth(),h=info.getSize().getHeight();float factor=Math.min(1f,target/(float)Math.max(w,h));decoder.setTargetSize(Math.max(1,Math.round(w*factor)),Math.max(1,Math.round(h*factor)));});}catch(Exception ignored){}final Bitmap decoded=bmp;a.ui.post(()->{if(destroyed||gen!=mediaGeneration)return;if(decoded==null){media.removeView(image);error("图片无法读取，请重新选择");}else{image.setImageBitmap(decoded);mediaReady=true;}});});}}
    void startVideo(Uri uri,SurfaceTexture t,int gen){releasePlayer();try{surface=new Surface(t);MediaPlayer mp=new MediaPlayer();player=mp;mp.setDataSource(a,uri);mp.setSurface(surface);mp.setLooping(true);mp.setVolume(0,0);mp.setOnVideoSizeChangedListener((p,w,h)->{if(p==player){videoW=w;videoH=h;cropVideo();}});mp.setOnPreparedListener(p->{if(p==player&&gen==mediaGeneration){playerPrepared=true;mediaReady=true;videoW=p.getVideoWidth();videoH=p.getVideoHeight();cropVideo();if(resumed)p.start();}});mp.setOnErrorListener((p,w,e)->{if(p==player){releasePlayer();mediaReady=false;error("视频无法播放，请尝试 MP4 / H.264 文件");}return true;});mp.prepareAsync();}catch(Exception e){releasePlayer();error("视频无法读取，请重新选择");}}
    void cropVideo(){if(texture==null||videoW<=0||videoH<=0)return;float w=texture.getWidth(),h=texture.getHeight();if(w<=0||h<=0)return;float fit=Math.max(w/videoW,h/videoH);Matrix matrix=new Matrix();matrix.setScale(videoW*fit/w,videoH*fit/h,w/2,h/2);texture.setTransform(matrix);}
}

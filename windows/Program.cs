using System.Net;
using System.Net.Sockets;
using System.Net.NetworkInformation;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
#if !WINDOWS7_LEGACY
using LibreHardwareMonitor.Hardware;
#endif
using System.Diagnostics;
using System.Collections.Concurrent;

namespace PCMonitor;
static class Program {
 [STAThread] static void Main(){ ApplicationConfiguration.Initialize(); Application.Run(new MainForm()); }
}
record Metric(string id,string name,string hardware,string type,string unit,double value);
sealed partial class MainForm:Form {
 readonly Label status=new(){AutoSize=true,MaximumSize=new Size(540,0)};
 readonly Label pinLabel=new(){AutoSize=true,Font=new Font("Segoe UI",26,FontStyle.Bold)};
 readonly CancellationTokenSource stop=new();
 readonly Label sourceStatus=new(){AutoSize=true,MaximumSize=new Size(540,0)};
 readonly Label shareStatus=new(){AutoSize=true,MaximumSize=new Size(540,0)};
 int sourceMode=0;
 readonly ConcurrentDictionary<string,byte> tokens=new();
 readonly object pairLock=new();
 string pin=""; DateTime expires; DateTime nextAttempt=DateTime.MinValue; int failures;
 string snapshot="{\"ready\":false,\"metrics\":[]}";
 HttpListener? http; UdpClient? udp; Task? sampler;
 public MainForm(){
 Text="PC Monitor — 电脑端"; AutoScaleMode=AutoScaleMode.Dpi; AutoScaleDimensions=new SizeF(96,96);
 var area=Screen.FromPoint(Cursor.Position).WorkingArea;
 float scale=DeviceDpi/96f;
 Size=new Size(Math.Min(area.Width,1430),Math.Min(area.Height,711));
 MinimumSize=new Size(Math.Min(area.Width,(int)(1000*scale)),Math.Min(area.Height,(int)(560*scale)));
 StartPosition=FormStartPosition.CenterScreen;
 MinimizeBox=true; MaximizeBox=true; FormBorderStyle=FormBorderStyle.Sizable; ShowInTaskbar=true;
 var tabs=new TabControl(){Dock=DockStyle.Fill,Font=new Font("Microsoft YaHei UI",10,FontStyle.Regular)};
 var hardwareTab=new TabPage("局域网硬件监控");
 var shareTab=new TabPage("文件共享");
 var hardwarePanel=new FlowLayoutPanel(){Dock=DockStyle.Fill,FlowDirection=FlowDirection.TopDown,WrapContents=false,Padding=new Padding(24),AutoScroll=true};
 hardwarePanel.Controls.Add(new Label(){Text="PC Monitor · 局域网硬件监控",AutoSize=true,Font=new Font("Microsoft YaHei UI",20,FontStyle.Bold),Margin=new Padding(3,3,3,18)});
 var hardwareActions=new FlowLayoutPanel(){AutoSize=true,FlowDirection=FlowDirection.LeftToRight,WrapContents=true};
 var renew=new Button(){Text="生成新配对码 / 断开全部已配对设备",AutoSize=true}; renew.Click+=(_,_)=>{NewPin(true);MessageBox.Show(this,"已撤销全部已配对设备的访问令牌。下次连接需要重新输入配对码。","PC Monitor",MessageBoxButtons.OK,MessageBoxIcon.Information);}; hardwareActions.Controls.Add(renew);
 var fw=new Button(){Text="允许专用局域网防火墙访问",AutoSize=true}; fw.Click+=(_,_)=>Firewall(); hardwareActions.Controls.Add(fw);
 hardwarePanel.Controls.Add(hardwareActions);
 hardwarePanel.Controls.Add(new Label(){Text="手机或其他 PC 连接同一局域网后，可在“文件共享”页面发现此电脑。",AutoSize=true,Margin=new Padding(3,10,3,8)});
 hardwarePanel.Controls.Add(pinLabel);
 hardwarePanel.Controls.Add(new Label(){Text="配对码有效期 5 分钟；配对后连接保持有效，直到任一端主动断开或本程序退出。",AutoSize=true});
 hardwarePanel.Controls.Add(status);
#if WINDOWS7_LEGACY
 hardwarePanel.Controls.Add(new Label(){Text="传感器采集源：HWiNFO64 共享内存（Windows 7 兼容构建）",AutoSize=true,Margin=new Padding(3,18,3,4)});
 hardwarePanel.Controls.Add(sourceStatus);
#else
 hardwarePanel.Controls.Add(new Label(){Text="传感器采集源：",AutoSize=true,Margin=new Padding(3,18,3,4)});
 var source=new ComboBox(){DropDownStyle=ComboBoxStyle.DropDownList,Width=360};
 source.Items.AddRange(new object[]{"HWiNFO64 共享内存（推荐）","LibreHardwareMonitor（备用）"});
 source.SelectedIndex=0;
 source.SelectedIndexChanged+=(_,_)=>{Volatile.Write(ref sourceMode,source.SelectedIndex);};
 hardwarePanel.Controls.Add(source); hardwarePanel.Controls.Add(sourceStatus);
#endif
 hardwareTab.Controls.Add(hardwarePanel);
 BuildShareTab(shareTab);
 tabs.TabPages.Add(hardwareTab); tabs.TabPages.Add(shareTab);
 Controls.Add(tabs);
 NewPin(false);
 Shown+=(_,_)=>{
 var work=Screen.FromControl(this).WorkingArea;
 Size=new Size(Math.Min(work.Width,1430),Math.Min(work.Height,711));
 Location=new Point(work.Left+(work.Width-Width)/2,work.Top+(work.Height-Height)/2);
 Start();StartShareDeviceDiscovery();};
 FormClosing+=(_,_)=>{StopShareDeviceDiscovery();stop.Cancel();http?.Close();udp?.Dispose();};
 }
 void NewPin(bool revoke){lock(pairLock){pin=RandomNumberGenerator.GetInt32(0,1000000).ToString("D6");expires=DateTime.UtcNow.AddMinutes(5); failures=0;nextAttempt=DateTime.MinValue;if(revoke){tokens.Clear();PersistTrustedTokens();}pinLabel.Text="配对码："+pin;}}
 void SetStatus(string s){if(!IsDisposed&&IsHandleCreated)try{BeginInvoke((Action)(()=>status.Text=s));}catch{}}
 static string Addresses()=>string.Join(" / ",NetworkInterface.GetAllNetworkInterfaces().Where(n=>n.OperationalStatus==OperationalStatus.Up&&n.NetworkInterfaceType!=NetworkInterfaceType.Loopback).SelectMany(n=>n.GetIPProperties().UnicastAddresses).Where(a=>a.Address.AddressFamily==AddressFamily.InterNetwork).Select(a=>a.Address.ToString()));
 void Start(){try{LoadTrustedTokens();LoadShareRoot();http=new HttpListener();http.Prefixes.Add("http://+:8765/");http.Start();udp=new UdpClient(8766);_=Task.Run(Serve);_=Task.Run(Discover);sampler=Task.Run(Sample);SetStatus("地址："+Addresses()+"  | TCP 8765 / UDP 8766\n仅在可信专用局域网使用。若搜索失败可手动输入 IP。");}catch(Exception e){http?.Close();udp?.Dispose();SetStatus("启动失败："+e.Message);}}
 void Firewall(){try{foreach(var p in new[]{("TCP",8765),("UDP",8766)}){var name=$"PCMonitor-{p.Item1}-{p.Item2}";RunNetsh($"advfirewall firewall delete rule name=\"{name}\"");if(RunNetsh($"advfirewall firewall add rule name=\"{name}\" dir=in action=allow protocol={p.Item1} localport={p.Item2} remoteip=LocalSubnet profile=private")!=0)throw new Exception("无法添加 "+name);}MessageBox.Show("已允许专用网络中的本地子网访问。请确认当前网络为专用网络。");}catch(Exception e){MessageBox.Show(e.Message);}}
 static int RunNetsh(string args){using var p=Process.Start(new ProcessStartInfo("netsh",args){UseShellExecute=false,CreateNoWindow=true});p!.WaitForExit();return p.ExitCode;}
 async Task Discover(){while(!stop.IsCancellationRequested)try{var r=await udp!.ReceiveAsync(stop.Token);if(Encoding.UTF8.GetString(r.Buffer)!="PCMONITOR_DISCOVER_V1")continue;var b=JsonSerializer.SerializeToUtf8Bytes(new{service="PCMONITOR_V1",kind="windows",name=Environment.MachineName,port=8765,sharePort=8765,shareReady=Directory.Exists(GetShareRoot())});await udp.SendAsync(b,b.Length,r.RemoteEndPoint);}catch(OperationCanceledException){break;}catch(ObjectDisposedException){break;}catch{await Task.Delay(500);}}
 async Task Serve(){while(!stop.IsCancellationRequested)try{var c=await http!.GetContextAsync();_=Task.Run(()=>HandleHttpRequest(c));}catch{break;}}
 async Task HandleHttpRequest(HttpListenerContext c){try{var r=c.Request;var path=r.Url?.AbsolutePath; if(path=="/pair"&&r.HttpMethod=="POST"){
 string? code=r.Headers["X-Pair-Code"]; string? token=null;int error=403;lock(pairLock){var now=DateTime.UtcNow;if(now<nextAttempt)error=429;else if(now<=expires&&code==pin&&failures<10){token=Convert.ToHexString(RandomNumberGenerator.GetBytes(32));tokens.TryAdd(token,0);PersistTrustedTokens();failures=0;}else{failures++;nextAttempt=now.AddSeconds(2);}}
 if(token==null){await Reply(c,error,"{\"error\":\"pair_failed\"}");return;}await Reply(c,200,JsonSerializer.Serialize(new{token}));return;}
 if(path!=null&&path.StartsWith("/share/",StringComparison.Ordinal)){await HandleShareRequest(c,path);return;}
 if(path=="/metrics"&&r.HttpMethod=="GET"){var auth=r.Headers["Authorization"];if(auth==null||!auth.StartsWith("Bearer ")||!tokens.ContainsKey(auth[7..])){await Reply(c,401,"{}");return;}await Reply(c,200,Volatile.Read(ref snapshot));return;}await Reply(c,404,"{}");}catch{}finally{try{c.Response.Close();}catch{}}}
 static async Task Reply(HttpListenerContext c,int status,string json){var b=Encoding.UTF8.GetBytes(json);c.Response.StatusCode=status;c.Response.ContentType="application/json; charset=utf-8";c.Response.Headers["Cache-Control"]="no-store";c.Response.ContentLength64=b.Length;await c.Response.OutputStream.WriteAsync(b);}
 void SetSourceStatus(string text){if(!IsDisposed&&IsHandleCreated)try{BeginInvoke((Action)(()=>sourceStatus.Text=text));}catch{}}
#if WINDOWS7_LEGACY
 void Sample(){
 HwinfoSource? hwinfo=null;
 try{while(!stop.IsCancellationRequested){
 const string source="HWiNFO64";
 try{
 hwinfo??=new HwinfoSource();
 var metrics=hwinfo.Read();
 if(metrics.Count==0)throw new InvalidOperationException("没有可用传感器");
 Volatile.Write(ref snapshot,JsonSerializer.Serialize(new{ready=true,time=DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),metrics,errors=Array.Empty<string>(),source}));
 SetSourceStatus($"采集源：{source} | {metrics.Count} 个传感器");
 }catch(Exception e){Volatile.Write(ref snapshot,JsonSerializer.Serialize(new{ready=false,metrics=Array.Empty<Metric>(),error=e.Message,source}));SetSourceStatus($"{source}：{e.Message}");hwinfo?.Dispose();hwinfo=null;}
 if(stop.Token.WaitHandle.WaitOne(1000))break;
 }}finally{hwinfo?.Dispose();}
 }
#else
 void Sample(){
 HwinfoSource? hwinfo=null; Computer? computer=null; int active=-1;
 try{while(!stop.IsCancellationRequested){
 int mode=Volatile.Read(ref sourceMode); string source=mode==0?"HWiNFO64":"LibreHardwareMonitor";
 try{
 if(mode!=active){hwinfo?.Dispose();hwinfo=null;if(computer!=null){computer.Close();computer=null;}active=mode;}
 var errors=new List<string>(); List<Metric> metrics;
 if(mode==0){hwinfo??=new HwinfoSource(); metrics=hwinfo.Read();}
 else{if(computer==null){var next=new Computer(){IsCpuEnabled=true,IsGpuEnabled=true,IsMemoryEnabled=true,IsMotherboardEnabled=true,IsControllerEnabled=true};try{next.Open();computer=next;}catch{try{next.Close();}catch{}throw;}}metrics=new List<Metric>();foreach(var h in computer.Hardware)Visit(h,metrics,errors);}
 if(metrics.Count==0)throw new InvalidOperationException("没有可用传感器");
 Volatile.Write(ref snapshot,JsonSerializer.Serialize(new{ready=true,time=DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),metrics,errors,source}));
 SetSourceStatus($"采集源：{source} | {metrics.Count} 个传感器"+(errors.Count>0?" | 部分采集异常":""));
 }catch(Exception e){Volatile.Write(ref snapshot,JsonSerializer.Serialize(new{ready=false,metrics=Array.Empty<Metric>(),error=e.Message,source}));SetSourceStatus($"{source}：{e.Message}");if(mode==0){hwinfo?.Dispose();hwinfo=null;}}
 if(stop.Token.WaitHandle.WaitOne(1000))break;
 }}finally{hwinfo?.Dispose();try{computer?.Close();}catch{}}
 }
#endif
#if !WINDOWS7_LEGACY
 static void Visit(IHardware h,List<Metric> list,List<string> errors){try{h.Update();foreach(var s in h.Sensors){if(s.Value is not float v||!float.IsFinite(v))continue;var unit=s.SensorType.ToString() switch{"Temperature"=>"°C","Load"=>"%","Fan"=>"RPM","Voltage"=>"V","Data"=>"GB","SmallData"=>"MB","Power"=>"W","Clock"=>"MHz",_=>null};if(unit!=null)list.Add(new(s.Identifier.ToString(),s.Name,h.Name,s.SensorType.ToString(),unit,v));}}catch(Exception e){errors.Add(h.Name+": "+e.Message);}foreach(var child in h.SubHardware)Visit(child,list,errors);}
#endif
}

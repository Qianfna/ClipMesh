using System.Reflection;
using System.IO;
using System.Text;
using System.Text.Json;
using System.Security.Cryptography;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using ClipMesh.Windows;

internal static class Program
{
    static readonly Dictionary<string,bool> Results = new();
    static readonly string Output = Path.Combine(Environment.CurrentDirectory,"build","qa","about-054");
    static MainWindow Window = null!;
    [STAThread] static int Main()
    {
        try { Run(); return 0; } catch(Exception e) { Console.Error.WriteLine(e.ToString()); return 1; }
    }
    static void Run()
    {
        System.Windows.Media.RenderOptions.ProcessRenderMode=System.Windows.Interop.RenderMode.SoftwareOnly;
        var app = new Application { ShutdownMode = ShutdownMode.OnExplicitShutdown };
        var root=Path.Combine(Output,"profile-"+Guid.NewGuid().ToString("N")); Directory.CreateDirectory(root);
        var store=new ClipStore(root);
        for(int i=0;i<105;i++)store.Add(new("text","text/plain",Encoding.UTF8.GetBytes("较早的本机记录 "+i),DateTimeOffset.UtcNow.AddMinutes(-i-10)),false);
        var pixels=new byte[]{255,255,255,255,32,32,32,255,32,32,32,255,255,255,255,255};
        var image=BitmapSource.Create(2,2,96,96,PixelFormats.Bgra32,null,pixels,8);
        var encoder=new PngBitmapEncoder();encoder.Frames.Add(BitmapFrame.Create(image));using var stream=new MemoryStream();encoder.Save(stream);var png=stream.ToArray();
        store.Add(new("image","image/png",png,DateTimeOffset.UtcNow.AddSeconds(-2)),false);
        var fullText="明天的安排：10:00 确认设计，15:00 整理本周文件。\n"+string.Concat(Enumerable.Repeat("工作笔记和文档链接将在手机与电脑之间接续。",30))+"\n完整末行 retained";
        store.Add(new("text","text/plain;charset=utf-8",Encoding.UTF8.GetBytes(fullText),DateTimeOffset.UtcNow),false);
        ClipRecord? copied=null;
        Check(!ConsentDialog(() => LegalNotice.EnsureConsent(root), "不同意并退出", "同意并启用", false), "local_decline_before_enable");
        Check(!File.Exists(Path.Combine(root,"privacy-consent.txt")), "decline_writes_no_consent");
        Check(ConsentDialog(() => LegalNotice.EnsureConsent(root), "同意并启用", "同意并启用", true), "local_explicit_checkbox_consent");
        Check(LegalNotice.EnsureConsent(root), "local_saved_consent_no_dialog");
        Window=new MainWindow(root,previewMode:true,clipboardWriter:value=>copied=value);Window.Show();Pump();
        Check(Window.Icon is not null,"window_icon_present");
        Check(!Visible<TextBlock>().Any(t=>t.Text.Contains("接续复制") || t.Text=="手机与电脑的剪贴板同步"),"slogans_removed");
        Check(Visible<TextBlock>().Any(t=>t.Text=="登录 ClipMesh") && Visible<Button>().Any(b=>b.Content as string=="首页"),"home_login_and_navigation");
        Check(Visible<TextBlock>().Any(t=>t.Text=="局域网连接") && !Visible<Button>().Any(b=>b.Content as string=="连接手机"),"lan_below_login_collapsed");
        Shot("home");Click("登录");Check(Visible<TextBlock>().Any(t=>t.Text=="请输入用户名和密码"),"empty_login_validation");
        Click("使用邀请码注册");Check(Visible<TextBlock>().Any(t=>t.Text=="邀请码"),"invitation_only_in_registration");Click("已有账号，返回登录");
        Click("历史");Shot("history");
        Check(Visible<TextBlock>().Any(t=>t.Text=="历史最多保留最近 100 条，载荷容量上限 32 MiB。"),"history_retention_visible");
        Check(new ClipStore(root).History.Count==100,"retains_recent_100_after_restart");
        var textCopy=Visible<Button>().First(b=>b.Content as string=="复制" && b.DataContext is StoredClip {Kind:"text"});
        textCopy.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));Pump();
        Check(copied?.Kind=="text" && Encoding.UTF8.GetString(copied.Payload)==fullText,"full_text_to_isolated_clipboard_sink");
        Click("图片");
        var imageCopy=Visible<Button>().Single(b=>b.Content as string=="复制" && b.DataContext is StoredClip {Kind:"image"});
        imageCopy.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));Pump();
        Check(copied?.Kind=="image" && copied.Payload.SequenceEqual(png),"image_to_isolated_clipboard_sink");
        Check(Visible<Button>().Where(b=>b.DataContext is StoredClip).All(b=>((StoredClip)b.DataContext).Kind=="image"),"image_filter");Shot("history-image");
        Click("全部");
        Click("设置");Shot("settings");
        var groups=Visible<Expander>().ToArray();Check(groups.Length==4 && groups.All(g=>!g.IsExpanded),"settings_collapsed_by_default");
        var sync=groups.Single(g=>AutomationProperties.GetName(g)=="同步与后台");sync.IsExpanded=true;Pump();
        Check(Visible<Button>().Any(b=>b.Content as string=="暂停 / 恢复同步"),"expand_settings");
        Click("暂停 / 恢复同步");Click("首页");Check(Visible<Button>().Any(b=>b.Content as string=="恢复同步"),"pause_state_reflected_on_home");
        Click("恢复同步");
        Window.Width=720;Window.Height=620;Pump();Shot("home-compact");Check(new[]{"首页","历史","设置"}.All(t=>Visible<Button>().Any(b=>b.Content as string==t)),"compact_window_navigation");
        Window.Width=1360;Window.Height=900;Pump();Shot("home-wide");Click("历史");Shot("history-wide");
        Check(Visible<Button>().Count(b=>b.DataContext is StoredClip)<100,"history_recycling_virtualization");
        Click("设置");var about=Visible<Expander>().Single(g=>AutomationProperties.GetName(g)=="关于 ClipMesh");about.IsExpanded=true;Pump();
        Check(Visible<TextBlock>().Any(t=>t.Text=="作者：Qianfna"),"author_attribution");
        Check(Visible<Button>().Any(t=>t.Content as string=="github.com/Qianfna/ClipMesh ↗"),"repository_entry");
        Check(Visible<Button>().Any(t=>t.Content as string=="隐私政策"),"privacy_entry");
        Check(!Visible<TextBlock>().Any(t=>t.Text.Contains("历史最多保留")),"about_excludes_retention");
        Check(LegalNotice.PrivacyText.Contains("qianfan_work@outlook.com") && LegalNotice.PrivacyText.Contains("美国") && LegalNotice.PrivacyText.Contains("Instabox"),"embedded_policy_matches_contact_and_region");
        Check(LegalNotice.LicenseText.Contains("个人非商业") && LegalNotice.LicenseText.Contains("Qianfna"),"embedded_license");
        Check(!LegalNotice.HasCloudConsent(root,CloudRelay.DefaultEndpoint),"cloud_default_is_opt_out");
        File.WriteAllText(Path.Combine(root,"cloud-privacy-consent.txt"),LegalNotice.PolicyVersion+"|"+CloudRelay.DefaultEndpoint);
        Check(LegalNotice.HasCloudConsent(root,CloudRelay.DefaultEndpoint) && !LegalNotice.HasCloudConsent(root,"https://other.example"),"cloud_consent_endpoint_bound");
        foreach (var g in groups.Where(g=>g!=about)) g.IsExpanded=false;
        about.BringIntoView(); Pump();
        Check(!ConsentDialog(() => LegalNotice.EnsureCloudConsent(Window,root,"https://declined.example"), "暂不使用云端", "同意并使用云端", false), "cloud_decline_preserves_local");
        Check(ConsentDialog(() => LegalNotice.EnsureCloudConsent(Window,root,CloudRelay.DefaultEndpoint+"/"), "同意并使用云端", "同意并使用云端", true), "cloud_explicit_checkbox_consent");
        var timer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(150) };
        bool policyShown = false;
        timer.Tick += (_,_) => { var d=Application.Current.Windows.Cast<Window>().FirstOrDefault(w=>w.Title=="ClipMesh 隐私政策"); if(d is null)return; timer.Stop(); policyShown=Tree(d).OfType<TextBox>().Any(t=>t.Text.Contains("美国") && t.Text.Contains("qianfan_work@outlook.com")); d.Close(); };
        timer.Start(); Click("隐私政策"); Check(policyShown,"privacy_modal_opens_with_embedded_text");
        Shot("about"); Click("退出应用");
        Check(!Window.IsVisible,"normal_exit");
        File.WriteAllText(Path.Combine(Output,"ui-results.json"),JsonSerializer.Serialize(Results,new JsonSerializerOptions{WriteIndented=true}));
        Console.WriteLine(Results.Count+" native WPF UI checks passed; no system clipboard, account or peer connection used.");app.Shutdown();
    }
    static bool ConsentDialog(Func<bool> open, string action, string agree, bool select) {
        var timer=new DispatcherTimer { Interval=TimeSpan.FromMilliseconds(120) }; bool observed=false;
        timer.Tick+=(_,_)=> {
            var dialog=Application.Current.Windows.Cast<Window>().FirstOrDefault(w=>w.Title=="启用 ClipMesh 前" || w.Title=="可选云端 · 美国数据处理告知");
            if(dialog is null)return; timer.Stop();
            var nodes=Tree(dialog).ToArray();var enable=nodes.OfType<Button>().Single(b=>b.Content as string==agree);
            Check(!enable.IsEnabled,"checkbox_defaults_off_"+Results.Count);
            if(select)nodes.OfType<CheckBox>().Single().IsChecked=true;
            observed=true;nodes.OfType<Button>().Single(b=>b.Content as string==action).RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
        };
        timer.Start(); var result=open(); timer.Stop(); if(!observed)throw new Exception("consent dialog not shown"); return result;
    }
    static void Check(bool ok,string name){if(!ok)throw new Exception(name);Results[name]=true;Console.WriteLine("PASS "+name);}
    static void Pump(){Window.Dispatcher.Invoke(()=>{},DispatcherPriority.ApplicationIdle);Window.UpdateLayout();}
    static IEnumerable<DependencyObject> Tree(DependencyObject root){yield return root;for(int i=0;i<VisualTreeHelper.GetChildrenCount(root);i++)foreach(var child in Tree(VisualTreeHelper.GetChild(root,i)))yield return child;}
    static IEnumerable<T> Visible<T>()where T:FrameworkElement=>Tree(Window).OfType<T>().Where(x=>x.IsVisible);
    static void Click(string name){var button=Visible<Button>().First(b=>b.Content as string==name);button.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));Pump();}
    static void Shot(string name){
        var frame=new DispatcherFrame();var timer=new DispatcherTimer(DispatcherPriority.Render){Interval=TimeSpan.FromMilliseconds(230)};
        timer.Tick+=(_,_)=>{timer.Stop();frame.Continue=false;};timer.Start();Dispatcher.PushFrame(frame);Pump();var view=(FrameworkElement)Window.Content;var b=new RenderTargetBitmap((int)view.ActualWidth,(int)view.ActualHeight,96,96,PixelFormats.Pbgra32);b.Render(view);var e=new PngBitmapEncoder();e.Frames.Add(BitmapFrame.Create(b));using var f=File.Create(Path.Combine(Output,name+".png"));e.Save(f);}
}

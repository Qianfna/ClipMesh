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
    static readonly string Output = Environment.GetEnvironmentVariable("CLIPMESH_QA_OUTPUT") ?? Path.Combine(Environment.CurrentDirectory,"build","qa","home-ui-061");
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
        var drawing=new DrawingVisual();
        using(var dc=drawing.RenderOpen()) {
            dc.DrawRectangle(new SolidColorBrush(Color.FromRgb(233,239,244)),null,new Rect(0,0,960,540));
            dc.DrawRoundedRectangle(Brushes.White,null,new Rect(54,54,852,432),28,28);
            dc.DrawText(new FormattedText("ClipMesh · 图片预览",System.Globalization.CultureInfo.InvariantCulture,FlowDirection.LeftToRight,new Typeface("Microsoft YaHei UI"),42,Brushes.Black,1),new Point(92,92));
            dc.DrawText(new FormattedText("缩略图保留完整比例",System.Globalization.CultureInfo.InvariantCulture,FlowDirection.LeftToRight,new Typeface("Microsoft YaHei UI"),26,Brushes.DimGray,1),new Point(94,158));
            for(int x=0;x<4;x++) dc.DrawRoundedRectangle(new SolidColorBrush(new[]{Color.FromRgb(43,67,85),Color.FromRgb(82,127,151),Color.FromRgb(156,188,194),Color.FromRgb(224,191,137)}[x]),null,new Rect(94+x*194,240,170,190),16,16);
        }
        var image=new RenderTargetBitmap(960,540,96,96,PixelFormats.Pbgra32);image.Render(drawing);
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
        var options=Visible<Expander>().ToArray();
        Check(options.Length==2 && options.All(x=>!x.IsExpanded),"home_has_two_collapsed_options");
        var lanOption=options.Single(x=>AutomationProperties.GetName(x)=="局域网连接");
        var accountOption=options.Single(x=>AutomationProperties.GetName(x)=="账号登录");
        Rect Bounds(FrameworkElement e) => new(e.TransformToAncestor(Window).Transform(new Point()),new Size(e.ActualWidth,e.ActualHeight));
        Check(Bounds(lanOption).Top<Bounds(accountOption).Top,"lan_before_account_login");
        Check(!Visible<PasswordBox>().Any() && !Visible<TextBox>().Any(),"login_credentials_initially_hidden");
        Check(Visible<Button>().Any(b=>b.Content as string=="首页"),"home_navigation_available");
        Shot("home");
        Window.Width=720;Window.Height=620;Pump();
        Check(Bounds(accountOption).Bottom<Window.ActualHeight-70,"compact_home_both_options_fit");Shot("home-compact");
        Window.Width=980;Window.Height=800;Pump();
        var header=Tree(lanOption).OfType<System.Windows.Controls.Primitives.ToggleButton>().Single();
        Check(header.Content==lanOption.Header,"whole_option_header_is_clickable");
        var toggle=new System.Windows.Automation.Peers.ToggleButtonAutomationPeer(header);
        ((System.Windows.Automation.Provider.IToggleProvider)toggle.GetPattern(System.Windows.Automation.Peers.PatternInterface.Toggle)).Toggle();Pump();
        Check(lanOption.IsExpanded,"option_header_click_expands_body");
        Check(Visible<Button>().Any(b=>b.Content as string=="连接手机") && Visible<Button>().Any(b=>b.Content as string=="暂停同步"),"lan_expands_connection_and_sync_controls");
        Shot("lan-expanded");lanOption.IsExpanded=false;
        accountOption.IsExpanded=true;Pump();
        Check(!Visible<TextBlock>().Any(t=>t.Text.Contains("美国") || t.Text.Contains("Instabox")) && !Visible<Button>().Any(b=>(b.Content as string)?.Contains("美国")==true),"login_keeps_hosting_details_in_policy");
        var username=Visible<TextBox>().Single();var password=Visible<PasswordBox>().Single();
        var usernameLabel=(TextBlock)AutomationProperties.GetLabeledBy(username);
        var passwordLabel=(TextBlock)AutomationProperties.GetLabeledBy(password);
        Check(username.Text.Length==0 && password.Password.Length==0 && usernameLabel.Text=="账号" && passwordLabel.Text=="密码","real_labels_and_empty_inputs");
        username.Focus();Pump();
        Check(usernameLabel.Margin.Top==8 && usernameLabel.FontSize==12,"focused_empty_label_floats");
        username.Text="demo_account";password.Focus();Pump();
        Check(usernameLabel.Margin.Top==8,"filled_label_stays_floating_after_blur");
        Check(passwordLabel.Margin.Top==8,"password_label_floats_on_focus");
        password.Password="synthetic-ui-only";Shot("account-filled");
        accountOption.IsExpanded=false;Pump();
        Check(password.Password.Length==0,"collapse_clears_password");
        accountOption.IsExpanded=true;Pump();
        username.Clear();Visible<Button>().First(b=>b.Content as string=="首页").Focus();Pump();
        Check(usernameLabel.Margin.Top==23 && passwordLabel.Margin.Top==23,"empty_unfocused_labels_return_inside");
        Shot("account-empty");Click("登录");Check(Visible<TextBlock>().Any(t=>t.Text=="请输入用户名和密码"),"empty_login_validation");
        for(int i=0;i<3;i++) {
            Click("使用邀请码注册");
            Check(Visible<TextBlock>().Any(t=>t.Text=="邀请码"),"registration_label_"+i);
            Click("已有账号，返回登录");
        }
        Check(Visible<TextBox>().Count()==1 && Visible<PasswordBox>().Count()==1,"form_redraw_keeps_single_input_owners");
        Shot("account-login");
        var cloudRoot=Path.Combine(root,"synthetic-account");Directory.CreateDirectory(cloudRoot);
        var fixtureKey=Convert.ToBase64String(Enumerable.Repeat((byte)7,32).ToArray());
        var fixtureCloud=new CloudRelay(cloudRoot,new RelaySettings("ws://127.0.0.1:1","fixture","synthetic",fixtureKey,fixtureKey,""));
        typeof(CloudRelay).GetProperty(nameof(CloudRelay.Session))!.SetValue(fixtureCloud,new CloudSession("https://example.invalid","示例账号","synthetic-session"));
        typeof(MainWindow).GetField("_cloud",BindingFlags.NonPublic|BindingFlags.Instance)!.SetValue(Window,fixtureCloud);
        Click("历史");Click("首页");Pump();
        Check(Visible<Button>().Any(b=>b.Content as string=="管理账号与设备"),"signed_in_account_retained");Shot("account-signed-in");
        accountOption.IsExpanded=false;
        Click("历史");
        WaitUntil(()=>Visible<Image>().Any(x=>x.Source is not null && AutomationProperties.GetAutomationId(x)=="history-image-thumbnail"));
        Check(Visible<Image>().Any(x=>x.Source is not null && AutomationProperties.GetAutomationId(x)=="history-image-thumbnail"),"all_filter_displays_image_thumbnail");Shot("history");
        Check(Visible<TextBlock>().Any(t=>t.Text=="历史最多保留最近 100 条，载荷容量上限 32 MiB。"),"history_retention_visible");
        Check(new ClipStore(root).History.Count==100,"retains_recent_100_after_restart");
        var textCopy=Visible<Button>().First(b=>b.Content as string=="复制" && b.DataContext is StoredClip {Kind:"text"});
        textCopy.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));Pump();
        Check(copied?.Kind=="text" && Encoding.UTF8.GetString(copied.Payload)==fullText,"full_text_to_isolated_clipboard_sink");
        Click("图片");
        var imageCopy=Visible<Button>().Single(b=>b.Content as string=="复制" && b.DataContext is StoredClip {Kind:"image"});
        imageCopy.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));Pump();
        Check(copied?.Kind=="image" && copied.Payload.SequenceEqual(png),"image_to_isolated_clipboard_sink");
        Check(Visible<Button>().Where(b=>b.DataContext is StoredClip).All(b=>((StoredClip)b.DataContext).Kind=="image"),"image_filter");
        WaitUntil(()=>Visible<Image>().Any(x=>x.Source is not null && AutomationProperties.GetAutomationId(x)=="history-image-thumbnail"));
        var thumbnail=Visible<Image>().Single(x=>x.Source is not null && AutomationProperties.GetAutomationId(x)=="history-image-thumbnail");var bitmap=(BitmapSource)thumbnail.Source;
        Check(bitmap.PixelWidth<=352 && bitmap.PixelHeight<=224,"thumbnail_decode_is_bounded");
        Check(Math.Abs((double)bitmap.PixelWidth/bitmap.PixelHeight-960d/540)<.02,"thumbnail_preserves_aspect_ratio");
        var activeStore=(ClipStore)typeof(MainWindow).GetField("_store",BindingFlags.NonPublic|BindingFlags.Instance)!.GetValue(Window)!;
        var portraitDrawing=new DrawingVisual();using(var dc=portraitDrawing.RenderOpen()) {
            dc.DrawRectangle(new SolidColorBrush(Color.FromRgb(244,230,201)),null,new Rect(0,0,400,1600));
            for(int y=0;y<6;y++)dc.DrawRoundedRectangle(new SolidColorBrush(y%2==0?Color.FromRgb(43,67,85):Color.FromRgb(82,127,151)),null,new Rect(40,50+y*250,320,200),20,20);
        }
        var portraitBitmap=new RenderTargetBitmap(400,1600,96,96,PixelFormats.Pbgra32);portraitBitmap.Render(portraitDrawing);
        var portraitEncoder=new PngBitmapEncoder();portraitEncoder.Frames.Add(BitmapFrame.Create(portraitBitmap));using var portraitStream=new MemoryStream();portraitEncoder.Save(portraitStream);
        var portrait=activeStore.Add(new("image","image/png",portraitStream.ToArray(),DateTimeOffset.UtcNow.AddSeconds(1)),false);
        typeof(MainWindow).GetMethod("RefreshHistory",BindingFlags.NonPublic|BindingFlags.Instance)!.Invoke(Window,null);Pump();
        WaitUntil(()=>Visible<Image>().Any(x=>x.Source is not null && x.DataContext is StoredClip item && item.Id==portrait.Id));
        var portraitSource=(BitmapSource)Visible<Image>().Single(x=>x.Source is not null && x.DataContext is StoredClip item && item.Id==portrait.Id).Source;
        Check(portraitSource.PixelHeight<=224 && portraitSource.PixelWidth<=352 && Math.Abs((double)portraitSource.PixelWidth/portraitSource.PixelHeight-.25)<.02,"portrait_thumbnail_bounded_and_proportional");Shot("history-image");
        Click("文本");Check(!Visible<HistoryImagePreview>().Any(),"text_filter_has_no_thumbnail_slots");Click("图片");
        WaitUntil(()=>Visible<Image>().Any(x=>x.Source is not null && AutomationProperties.GetAutomationId(x)=="history-image-thumbnail"));
        Check(Visible<Image>().Any(x=>x.Source is not null && AutomationProperties.GetAutomationId(x)=="history-image-thumbnail"),"thumbnail_restores_after_filter_recycling");
        for(int i=0;i<5;i++) { Click("文本");Click("图片"); }
        WaitUntil(()=>Visible<Image>().Where(x=>AutomationProperties.GetAutomationId(x)=="history-image-thumbnail").All(x=>x.Source is not null));
        Check(Visible<Image>().Where(x=>AutomationProperties.GetAutomationId(x)=="history-image-thumbnail").All(x=>x.Source is not null && x.DataContext is StoredClip {Kind:"image"}),"rapid_filter_changes_do_not_keep_stale_thumbnails");
        activeStore.Add(new("image","image/png",Encoding.UTF8.GetBytes("invalid synthetic image fixture"),DateTimeOffset.UtcNow),false);
        typeof(MainWindow).GetMethod("RefreshHistory",BindingFlags.NonPublic|BindingFlags.Instance)!.Invoke(Window,null);Pump();
        WaitUntil(()=>Visible<TextBlock>().Any(x=>x.Text=="图片预览不可用"));
        Check(Visible<TextBlock>().Any(x=>x.Text=="图片预览不可用"),"corrupt_image_shows_fallback_without_crash");
        var tiny=BitmapSource.Create(1,1,96,96,PixelFormats.Bgra32,null,new byte[]{0,0,0,255},4);
        var animation=new GifBitmapEncoder();for(int i=0;i<1000;i++)animation.Frames.Add(BitmapFrame.Create(tiny));using var animationStream=new MemoryStream();animation.Save(animationStream);
        var animationItem=activeStore.Add(new("image","image/gif",animationStream.ToArray(),DateTimeOffset.UtcNow.AddSeconds(2)),false);
        typeof(MainWindow).GetMethod("RefreshHistory",BindingFlags.NonPublic|BindingFlags.Instance)!.Invoke(Window,null);Pump();
        WaitUntil(()=>Visible<TextBlock>().Any(x=>x.Text=="图片预览不可用" && x.DataContext is StoredClip item && item.Id==animationItem.Id));
        Check(Visible<TextBlock>().Any(x=>x.Text=="图片预览不可用" && x.DataContext is StoredClip item && item.Id==animationItem.Id),"multi_frame_image_rejected_before_frame_enumeration");
        Check(!Directory.EnumerateFiles(root,"*",SearchOption.AllDirectories).Any(x=>x.Contains("thumbnail",StringComparison.OrdinalIgnoreCase)),"no_thumbnail_files_written");
        Click("全部");
        Click("设置");Shot("settings");
        var groups=Visible<Expander>().ToArray();Check(groups.Length==4 && groups.All(g=>!g.IsExpanded),"settings_collapsed_by_default");
        var sync=groups.Single(g=>AutomationProperties.GetName(g)=="同步与后台");sync.IsExpanded=true;Pump();
        Check(Visible<Button>().Any(b=>b.Content as string=="暂停 / 恢复同步"),"expand_settings");
        Click("暂停 / 恢复同步");Click("首页");lanOption.IsExpanded=true;Pump();Check(Visible<Button>().Any(b=>b.Content as string=="恢复同步"),"pause_state_reflected_on_home");
        Click("恢复同步");lanOption.IsExpanded=false;Pump();
        Window.Width=720;Window.Height=620;Pump();Shot("home-compact");Check(new[]{"首页","历史","设置"}.All(t=>Visible<Button>().Any(b=>b.Content as string==t)),"compact_window_navigation");
        Window.Width=1360;Window.Height=900;Pump();Shot("home-wide");Click("历史");Shot("history-wide");
        Check(Visible<Button>().Count(b=>b.DataContext is StoredClip)<100,"history_recycling_virtualization");
        Click("设置");var about=Visible<Expander>().Single(g=>AutomationProperties.GetName(g)=="关于 ClipMesh");about.IsExpanded=true;Pump();
        Check(Visible<TextBlock>().Any(t=>t.Text=="作者：Qianfan"),"author_attribution");
        Check(Visible<Button>().Any(t=>t.Content as string=="github.com/Qianfna/ClipMesh ↗"),"repository_entry");
        Check(Visible<Button>().Any(t=>t.Content as string=="隐私政策"),"privacy_entry");
        Check(!Visible<TextBlock>().Any(t=>t.Text.Contains("历史最多保留")),"about_excludes_retention");
        Check(LegalNotice.PrivacyText.Contains("qianfan_work@outlook.com") && LegalNotice.PrivacyText.Contains("美国") && LegalNotice.PrivacyText.Contains("Instabox"),"embedded_policy_matches_contact_and_region");
        Check(LegalNotice.LicenseText.Contains("个人非商业") && LegalNotice.LicenseText.Contains("Qianfan"),"embedded_license");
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
    static void WaitUntil(Func<bool> ready) {
        var deadline=DateTime.UtcNow.AddSeconds(8);
        while(!ready()) {
            if(DateTime.UtcNow>deadline)throw new Exception("Timed out waiting for asynchronous thumbnail");
            var frame=new DispatcherFrame();var timer=new DispatcherTimer { Interval=TimeSpan.FromMilliseconds(30) };
            timer.Tick+=(_,_)=>{timer.Stop();frame.Continue=false;};timer.Start();Dispatcher.PushFrame(frame);Pump();
        }
    }
    static bool ConsentDialog(Func<bool> open, string action, string agree, bool select) {
        var timer=new DispatcherTimer { Interval=TimeSpan.FromMilliseconds(120) }; bool observed=false;
        timer.Tick+=(_,_)=> {
            var dialog=Application.Current.Windows.Cast<Window>().FirstOrDefault(w=>w.Title=="启用 ClipMesh 前" || w.Title=="使用云端服务前");
            if(dialog is null)return; timer.Stop();
            var nodes=Tree(dialog).ToArray();var enable=nodes.OfType<Button>().Single(b=>b.Content as string==agree);
            if (dialog.Title=="使用云端服务前") {
                Check(!nodes.OfType<TextBlock>().Any(t=>t.Text.Contains("美国") || t.Text.Contains("Instabox") || t.Text.Contains("服务地址：")),"cloud_notice_has_no_hosting_details_"+Results.Count);
                Check(nodes.OfType<CheckBox>().Single().Content.ToString()!.Contains("跨境传输"),"cloud_consent_remains_explicit_"+Results.Count);
            }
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

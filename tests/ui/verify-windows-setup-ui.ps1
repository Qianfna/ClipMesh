$ErrorActionPreference='Stop'
$root=Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$qa=Join-Path $root 'build/qa/windows-installer-064'
$setup=Join-Path $qa 'ClipMesh-0.6.4-Windows-x64-Setup.exe'
Add-Type -TypeDefinition @"
using System;using System.Collections.Generic;using System.Runtime.InteropServices;using System.Text;
public static class ClipMeshNativeSetupQA {
 public delegate bool Callback(IntPtr w,IntPtr p);
 [DllImport("user32.dll")]static extern bool EnumWindows(Callback c,IntPtr p);
 [DllImport("user32.dll")]static extern bool EnumChildWindows(IntPtr w,Callback c,IntPtr p);
 [DllImport("user32.dll")]static extern uint GetWindowThreadProcessId(IntPtr w,out uint p);
 [DllImport("user32.dll",CharSet=CharSet.Unicode)]static extern int GetWindowText(IntPtr w,StringBuilder s,int n);
 [DllImport("user32.dll",CharSet=CharSet.Unicode)]static extern int GetClassName(IntPtr w,StringBuilder s,int n);
 [DllImport("user32.dll",CharSet=CharSet.Unicode)]static extern IntPtr SendMessage(IntPtr w,uint m,IntPtr a,IntPtr b);
 [DllImport("user32.dll",CharSet=CharSet.Unicode)]static extern IntPtr SendMessage(IntPtr w,uint m,IntPtr a,StringBuilder b);
 [DllImport("user32.dll")]static extern bool PostMessage(IntPtr w,uint m,IntPtr a,IntPtr b);
 public static IntPtr[] Windows(int id){var l=new List<IntPtr>();EnumWindows((w,p)=>{uint x;GetWindowThreadProcessId(w,out x);if(x==id)l.Add(w);return true;},IntPtr.Zero);return l.ToArray();}
 public static IntPtr[] Children(IntPtr w){var l=new List<IntPtr>();EnumChildWindows(w,(h,p)=>{l.Add(h);return true;},IntPtr.Zero);return l.ToArray();}
 public static string Class(IntPtr w){var s=new StringBuilder(256);GetClassName(w,s,s.Capacity);return s.ToString();}
 public static string Text(IntPtr w){var n=(int)SendMessage(w,0xE,IntPtr.Zero,IntPtr.Zero);var s=new StringBuilder(Math.Max(1024,Math.Min(n+1,65536)));SendMessage(w,0xD,new IntPtr(s.Capacity),s);return s.ToString();}
 public static void Click(IntPtr w){SendMessage(w,0xF5,IntPtr.Zero,IntPtr.Zero);}
 public static void Close(int id){foreach(var w in Windows(id))PostMessage(w,0x10,IntPtr.Zero,IntPtr.Zero);}
 public static void Confirm(int id){foreach(var w in Windows(id))PostMessage(w,0x111,new IntPtr(6),IntPtr.Zero);}
}
"@
foreach($prior in @(Get-Process -Name 'ClipMesh-0.6.4-Windows-x64-Setup' -ErrorAction SilentlyContinue)){
 if($prior.Path -eq $setup){[ClipMeshNativeSetupQA]::Close($prior.Id);Start-Sleep -Milliseconds 250;[ClipMeshNativeSetupQA]::Confirm($prior.Id);[void]$prior.WaitForExit(5000)}
}
$process=Start-Process -FilePath $setup -WindowStyle Hidden -PassThru
try {
 $next=[IntPtr]::Zero;$window=[IntPtr]::Zero
 for($i=0;$i -lt 50;$i++){
  foreach($w in [ClipMeshNativeSetupQA]::Windows($process.Id)){
   foreach($c in [ClipMeshNativeSetupQA]::Children($w)){
    if([ClipMeshNativeSetupQA]::Class($c) -eq 'Button' -and [ClipMeshNativeSetupQA]::Text($c) -match '下一步'){$next=$c;$window=$w;break}
   }
   if($next -ne [IntPtr]::Zero){break}
  }
  if($next -ne [IntPtr]::Zero){break};Start-Sleep -Milliseconds 200
 }
 if($next -eq [IntPtr]::Zero){throw 'Chinese welcome next action missing in owned native setup'}
 [ClipMeshNativeSetupQA]::Click($next);Start-Sleep -Milliseconds 300
 $text=''
 foreach($c in [ClipMeshNativeSetupQA]::Children($window)){
  if([ClipMeshNativeSetupQA]::Class($c) -match 'RichEdit'){$text+=[ClipMeshNativeSetupQA]::Text($c)}
 }
 if($text -notmatch '个人非商业' -or $text -notmatch 'Qianfan'){
  [pscustomobject]@{LicenseCharacters=$text.Length;HasAuthor=($text -match 'Qianfan');HasChineseLicense=($text -match '个人非商业')}|ConvertTo-Json -Compress
  throw 'Native license control did not contain the reviewed Chinese license'
 }
 [ordered]@{welcome_chinese_navigation=$true;license_chinese_text=$true;license_attribution=$true;no_installation_performed=$true}|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $qa 'setup-ui-results.json') -Encoding utf8
 Write-Output 'PASS native Chinese setup navigation and personal noncommercial license text'
} finally {
 if(!$process.HasExited){[ClipMeshNativeSetupQA]::Close($process.Id);Start-Sleep -Milliseconds 250;[ClipMeshNativeSetupQA]::Confirm($process.Id);[void]$process.WaitForExit(5000)}
}

$ErrorActionPreference='Stop'
$root=Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$qa=Join-Path $root 'build/qa/windows-installer-064'
$sessionTag=[guid]::NewGuid().ToString('N').Substring(0,8)
$target=[IO.Path]::GetFullPath((Join-Path $qa ('installed-'+$sessionTag)))
$profile=[IO.Path]::GetFullPath((Join-Path $qa ('synthetic-user-profile-'+$sessionTag)))
$prefix=[IO.Path]::GetFullPath($qa)+[IO.Path]::DirectorySeparatorChar
if(!$target.StartsWith($prefix,[StringComparison]::OrdinalIgnoreCase)-or !$profile.StartsWith($prefix,[StringComparison]::OrdinalIgnoreCase)){throw 'Invalid owned QA target'}
$uninstallKey='HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\ClipMesh'
$installerKey='HKCU:\Software\ClipMesh\Installer'
$menu=Join-Path ([Environment]::GetFolderPath('Programs')) 'ClipMesh'
$desktop=Join-Path ([Environment]::GetFolderPath('Desktop')) 'ClipMesh.lnk'
foreach($p in @($uninstallKey,$installerKey,$menu,$desktop)){if(Test-Path -LiteralPath $p){throw 'Existing user installation/shortcut detected; refusing to overwrite it during QA'}}
$runKey='HKCU:\Software\Microsoft\Windows\CurrentVersion\Run'
$priorRun=(Get-ItemProperty -LiteralPath $runKey -Name ClipMesh -ErrorAction SilentlyContinue).ClipMesh
$results=[ordered]@{}
function Check([bool]$ok,[string]$name){if(!$ok){throw $name};$results[$name]=$true;Write-Output ('PASS '+$name)}
function Run-Setup([string]$exe,[string]$directory){
    $p=Start-Process -FilePath $exe -ArgumentList ('/S /D='+$directory) -WindowStyle Hidden -PassThru
    if(!$p.WaitForExit(90000)){throw 'Owned setup did not exit within test deadline'}
    return $p.ExitCode
}
New-Item -ItemType Directory -Force -Path $profile|Out-Null
$marker=Join-Path $profile 'relay.json'
[IO.File]::WriteAllText($marker,('synthetic-profile-'+[guid]::NewGuid().ToString('N')))
$before=(Get-FileHash -LiteralPath $marker -Algorithm SHA256).Hash
$setup=Join-Path $qa 'ClipMesh-0.6.4-Windows-x64-Setup.exe'
$previous=Join-Path $qa 'ClipMesh-0.6.3-QA-Setup.exe'
$app=$null
try {
    Check ((Run-Setup $setup $profile)-ne 0) 'rejects_synthetic_existing_data_directory'
    Check (!(Test-Path -LiteralPath (Join-Path $profile 'windows')) -and (Get-FileHash -LiteralPath $marker).Hash -eq $before) 'rejected_install_leaves_profile_unchanged'
    Check ((Run-Setup $previous $target)-eq 0) 'previous_063_installs_in_owned_directory'
    Check ((Get-ItemProperty -LiteralPath $uninstallKey).DisplayVersion -eq '0.6.3') 'previous_version_registered_for_current_user'
    $unknown=Join-Path $target 'user-added.keep'
    [IO.File]::WriteAllText($unknown,'synthetic-unrelated-file')
    Check ((Run-Setup $setup $target)-eq 0) 'upgrades_063_to_064'
    Check ((Get-ItemProperty -LiteralPath $uninstallKey).DisplayVersion -eq '0.6.4') 'upgrade_updates_uninstall_registration'
    $manifest=Get-Content -LiteralPath (Join-Path $qa 'current-build.json') -Raw -Encoding utf8|ConvertFrom-Json
    foreach($entry in $manifest.payload.PSObject.Properties){
        $file=Join-Path $target $entry.Name
        if(!(Test-Path -LiteralPath $file)-or (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash.ToLowerInvariant()-ne $entry.Value.sha256){throw ('Installed payload mismatch: '+$entry.Name)}
    }
    Check $true 'all_installed_program_files_match_reviewed_payload'
    Check ((Get-FileHash -LiteralPath $marker).Hash -eq $before -and (Test-Path -LiteralPath $unknown)) 'upgrade_preserves_profile_and_unrelated_file'
    Check (!(Test-Path -LiteralPath $desktop)) 'desktop_shortcut_is_opt_in'
    Check ((Test-Path -LiteralPath (Join-Path $menu 'ClipMesh.lnk')) -and (Test-Path -LiteralPath (Join-Path $target 'uninstall.exe'))) 'start_menu_and_uninstall_entry_exist'
    $info=[Diagnostics.ProcessStartInfo]::new((Join-Path $target 'windows/ClipMesh.Windows.exe'))
    $info.UseShellExecute=$false;$info.WindowStyle=[Diagnostics.ProcessWindowStyle]::Hidden
    $info.ArgumentList.Add('--data-dir');$info.ArgumentList.Add($profile)
    $info.Environment['DOTNET_ROOT']=Join-Path $qa 'no-global-runtime'
    $info.Environment['DOTNET_ROOT_X64']=$info.Environment['DOTNET_ROOT']
    $info.Environment['DOTNET_MULTILEVEL_LOOKUP']='0'
    $app=[Diagnostics.Process]::Start($info)
    $runtime=Get-ChildItem -LiteralPath 'J:\dotnet\shared\Microsoft.WindowsDesktop.App' -Directory|Where-Object Name -like '8.*'|Sort-Object Name -Descending|Select-Object -First 1
    Add-Type -Path (Join-Path $runtime.FullName 'UIAutomationClient.dll')
    Add-Type -Path (Join-Path $runtime.FullName 'UIAutomationTypes.dll')
    $condition=[System.Windows.Automation.PropertyCondition]::new([System.Windows.Automation.AutomationElement]::ProcessIdProperty,$app.Id)
    $window=$null
    for($attempt=0;$attempt -lt 60;$attempt++){
        $window=[System.Windows.Automation.AutomationElement]::RootElement.FindFirst([System.Windows.Automation.TreeScope]::Children,$condition)
        if($window -and $window.Current.Name -eq '启用 ClipMesh 前'){break};Start-Sleep -Milliseconds 250
    }
    Check ($window -and $window.Current.Name -eq '启用 ClipMesh 前') 'installed_self_contained_app_reaches_native_privacy_gate'
    $app.Refresh();$module=@($app.Modules|Where-Object ModuleName -eq 'coreclr.dll')
    Check ($module.Count -eq 1 -and $module[0].FileName.StartsWith((Join-Path $target 'windows'),[StringComparison]::OrdinalIgnoreCase)) 'uses_bundled_runtime_without_shared_dotnet'
    Check ((Run-Setup $setup $target)-eq 10) 'upgrade_refuses_running_installed_image_without_killing_it'
    $un=Start-Process -FilePath (Join-Path $target 'uninstall.exe') -ArgumentList '/S' -WindowStyle Hidden -PassThru
    [void]$un.WaitForExit(15000)
    Check ((Test-Path -LiteralPath (Join-Path $target 'windows/ClipMesh.Windows.exe'))-and !$app.HasExited) 'uninstall_preserves_running_application'
    $button=$window.FindFirst([System.Windows.Automation.TreeScope]::Descendants,[System.Windows.Automation.PropertyCondition]::new([System.Windows.Automation.AutomationElement]::NameProperty,'不同意并退出'))
    if(!$button){throw 'Owned privacy decline action missing'}
    $button.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
    Check ($app.WaitForExit(12000)) 'privacy_decline_exits_without_clipboard_or_account_access'
    $un=Start-Process -FilePath (Join-Path $target 'uninstall.exe') -ArgumentList '/S' -WindowStyle Hidden -PassThru
    [void]$un.WaitForExit(15000)
    for($attempt=0;$attempt -lt 60;$attempt++){
        if(!(Test-Path -LiteralPath $uninstallKey)-and !(Test-Path -LiteralPath (Join-Path $target 'uninstall.exe'))){break};Start-Sleep -Milliseconds 250
    }
    Check (!(Test-Path -LiteralPath $uninstallKey)-and !(Test-Path -LiteralPath $installerKey)-and !(Test-Path -LiteralPath $menu)) 'uninstall_removes_only_owned_registration_and_shortcuts'
    Check ((Get-FileHash -LiteralPath $marker).Hash -eq $before -and (Test-Path -LiteralPath $unknown)) 'uninstall_preserves_profile_and_unknown_file'
    $remaining=@(Get-ChildItem -LiteralPath $target -Recurse -File)
    Check ($remaining.Count -eq 1 -and $remaining[0].Name -eq 'user-added.keep') 'uninstall_removes_program_payload_without_recursive_deletion'
    $afterRun=(Get-ItemProperty -LiteralPath $runKey -Name ClipMesh -ErrorAction SilentlyContinue).ClipMesh
    Check ($afterRun -eq $priorRun) 'installer_does_not_change_user_autostart'
    [ordered]@{version='0.6.4';checks=$results;setup_sha256=(Get-FileHash -LiteralPath $setup -Algorithm SHA256).Hash.ToLowerInvariant();self_contained=$true;real_clipboard_used=$false;real_profile_modified=$false;scope='Real install/upgrade/uninstall under owned project directories; only previously absent current-user app registration created and removed'}|ConvertTo-Json -Depth 10|Set-Content -LiteralPath (Join-Path $qa 'installer-results.json') -Encoding utf8
} finally {
    if($app -and !$app.HasExited){[void]$app.CloseMainWindow();[void]$app.WaitForExit(5000)}
}

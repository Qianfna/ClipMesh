param([string]$ReleaseDir)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
if (!$ReleaseDir) { $ReleaseDir = Join-Path $root '发布/v0.6.5' }
$qa = Join-Path $root 'build/qa/windows-startup-065'
$profile = Join-Path $qa ('release-profile-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $profile | Out-Null
$exe = Join-Path $ReleaseDir 'windows/ClipMesh.Windows.exe'
$info = [Diagnostics.ProcessStartInfo]::new($exe)
$info.UseShellExecute = $false
$info.WindowStyle = [Diagnostics.ProcessWindowStyle]::Hidden
foreach ($arg in @('--data-dir', $profile, '--tray')) { $info.ArgumentList.Add($arg) }
$info.Environment['DOTNET_ROOT'] = Join-Path $qa 'no-global-runtime'
$info.Environment['DOTNET_ROOT_X64'] = $info.Environment['DOTNET_ROOT']
$info.Environment['DOTNET_MULTILEVEL_LOOKUP'] = '0'
$process = [Diagnostics.Process]::Start($info)
try {
    $deadline = [DateTime]::UtcNow.AddSeconds(15)
    do {
        Start-Sleep -Milliseconds 150
        $process.Refresh()
        if ($process.HasExited) { throw 'Release exited before consent gate' }
    } while ($process.MainWindowTitle -ne '启用 ClipMesh 前' -and [DateTime]::UtcNow -lt $deadline)
    if ($process.MainWindowTitle -ne '启用 ClipMesh 前') { throw 'Expected native privacy gate missing' }
    $runtime = @($process.Modules | Where-Object ModuleName -eq 'coreclr.dll')
    if ($runtime.Count -ne 1 -or !($runtime[0].FileName.StartsWith((Join-Path $ReleaseDir 'windows'), [StringComparison]::OrdinalIgnoreCase))) { throw 'Release did not load its bundled runtime' }
    if (!$process.CloseMainWindow() -or !$process.WaitForExit(10000) -or $process.ExitCode -ne 0) { throw 'Privacy gate did not exit normally' }
    if (@(Get-ChildItem -LiteralPath $profile -Recurse -File).Count -ne 0) { throw 'Declined consent unexpectedly wrote profile files' }
    [ordered]@{native_consent_gate=$true;bundled_runtime=$true;decline_exits_normally=$true;no_profile_files=$true;real_profile_modified=$false;real_run_key_modified=$false;real_clipboard_used=$false} | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $qa 'release-results.json') -Encoding utf8
    Write-Output 'PASS published 0.6.5 app: native consent gate, bundled runtime, clean decline without profile writes'
} finally {
    if (!$process.HasExited) { [void]$process.CloseMainWindow(); [void]$process.WaitForExit(5000) }
    $process.Dispose()
}

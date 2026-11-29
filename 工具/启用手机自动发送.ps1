param([string]$Adb, [string]$Serial)
$ErrorActionPreference = 'Stop'

if (!$Adb) {
    $command = Get-Command adb.exe -ErrorAction SilentlyContinue
    if ($command) { $Adb = $command.Source }
    else { $Adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe' }
}
if (!(Test-Path -LiteralPath $Adb -PathType Leaf)) { throw '未找到 ADB。普通模式可使用系统分享或前台发送；已有调试环境的用户可通过 -Adb 指定 adb.exe，此工具是可选方案。' }

$deviceLines = & $Adb devices
$online = @($deviceLines | Where-Object { $_ -match '^\S+\s+device$' } | ForEach-Object { ($_ -split '\s+')[0] })
if (!$Serial) {
    if ($online.Count -ne 1) { throw '请连接并授权一部手机，使 adb devices 显示 device；此操作不修改驱动。' }
    $Serial = $online[0]
}
if($Serial -notin $online) { throw '所选手机尚未通过 ADB 授权或不在线。' }
$versionLines = @(& $Adb -s $Serial shell dumpsys package com.clipmesh.android | Select-String 'versionCode=')
$versionText = $versionLines -join ' '
if($versionText -notmatch 'versionCode=(\d+)' -or [int]$Matches[1] -lt 7) {
    throw '请先更新手机 ClipMesh 至 0.4.3 或更新版；旧版桥接通道在此手机上被系统拒绝访问。'
}
$packagePath = (@(& $Adb -s $Serial shell pm path com.clipmesh.android | Select-Object -First 1) -join '').Trim()
if($packagePath -notmatch '^package:(/data/app/[A-Za-z0-9_./=+~\-]+/base\.apk)$') { throw '请先安装 ClipMesh 0.4.0 或更新版。' }
$apkPath = $Matches[1]
$userId = (@(& $Adb -s $Serial shell am get-current-user) -join '').Trim()
if($userId -notmatch '^\d+$') { throw 'Unable to verify Android user' }
$existing = (@(& $Adb -s $Serial shell pidof clipmesh-clipboard) -join ' ').Trim()
if($existing -match '^\d+( \d+)*$') { Write-Output '发现旧桥接，将重新建立授权连接并检查监听注册。' }
$random = [Security.Cryptography.RandomNumberGenerator]::Create()
try {
    $bytes = New-Object byte[] 32
    $random.GetBytes($bytes)
    $nonce = ([BitConverter]::ToString($bytes)).Replace('-', '').ToLowerInvariant()
    $portBytes = New-Object byte[] 2
    $random.GetBytes($portBytes)
    $port = 49152 + ([BitConverter]::ToUInt16($portBytes, 0) % 16384)
} finally { $random.Dispose() }
# The alias is protected by android.permission.DUMP: unrelated phone apps cannot
# provision their own bridge credentials through the ordinary exported launcher.
& $Adb -s $Serial shell am start --user $userId -n com.clipmesh.android/.AdbPrepareActivity --ez clipmesh_adb_prepare true --ei clipmesh_adb_port $port --es clipmesh_adb_nonce $nonce | Out-Null
if($LASTEXITCODE -ne 0) { throw '无法打开 ClipMesh 电脑授权入口，请检查手机应用版本。' }
Start-Sleep -Seconds 2
# Replacing the app-owned endpoint closes the previous helper's socket. Wait for
# that helper to exit itself; a process ID alone never proves a working listener.
for($attempt = 0; $attempt -lt 10; $attempt++) {
    $remaining = (@(& $Adb -s $Serial shell pidof clipmesh-clipboard) -join ' ').Trim()
    if($remaining -notmatch '^\d+( \d+)*$') { break }
    Start-Sleep -Milliseconds 500
}
if($remaining -match '^\d+( \d+)*$') {
    throw '旧桥接尚未退出，无法确认监听状态。请在手机停止同步，再重新运行授权；本工具不会强制结束进程。'
}
$runId = [Guid]::NewGuid().ToString('N')
$startupLog = '/data/local/tmp/clipmesh-adb-' + $userId + '-' + $runId + '.log'
try {
    $command = 'CLASSPATH=' + $apkPath + ' app_process /system/bin --nice-name=clipmesh-clipboard com.clipmesh.android.AdbClipboardMain ' + $userId + ' ' + $port + ' ' + $nonce + ' </dev/null >' + $startupLog + ' 2>&1 &'
    & $Adb -s $Serial shell $command | Out-Null
    if($LASTEXITCODE -ne 0) { throw '无法提交桥接启动命令。' }
    $ready = $false
    $failure = ''
    for($attempt = 0; $attempt -lt 12; $attempt++) {
        Start-Sleep -Milliseconds 500
        $lines = @(& $Adb -s $Serial shell ('test -f ' + $startupLog + ' && cat ' + $startupLog))
        $failure = @($lines | Where-Object { $_ -match '^CLIPMESH_ERROR stage=[a-z-]+ type=[A-Za-z0-9.$]+$' }) -join '; '
        if($failure) { break }
        $started = (@(& $Adb -s $Serial shell pidof clipmesh-clipboard) -join ' ').Trim()
        if($lines -contains 'CLIPMESH_READY' -and $started -match '^\d+( \d+)*$') { $ready = $true; break }
    }
    if(!$ready) {
        if($failure) { throw ('授权桥接启动失败：' + $failure + '；该信息不包含剪贴板内容。') }
        throw '授权桥接未完成认证或监听注册；请核对手机已配对并连接，或重试以重新选择本机端口。'
    }
} finally {
    & $Adb -s $Serial shell rm -f $startupLog | Out-Null
    $nonce = $null
    if($bytes) { [Array]::Clear($bytes, 0, $bytes.Length) }
}
Write-Output '电脑授权桥接进程已启动。请在另一应用复制一段测试文本，核对电脑实际接收。'
Write-Output '手机重启、停止同步或系统结束进程后，需连接电脑重新运行本脚本；未创建开机启动。'

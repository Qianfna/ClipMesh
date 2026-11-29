param([string[]]$Tasks = @('testDebugUnitTest', 'lintRelease', 'assembleDebug', 'assembleRelease'))
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$toolchain = Get-Content -LiteralPath (Join-Path $projectRoot 'build\android-tools\toolchain.json') -Encoding UTF8 -Raw | ConvertFrom-Json
$env:JAVA_HOME = $toolchain.JavaHome
$env:ANDROID_HOME = 'J:\Android studio-sdk'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:ANDROID_USER_HOME = Join-Path $projectRoot 'build\android-user'
$env:GRADLE_USER_HOME = Join-Path $projectRoot 'build\gradle-cache'
Remove-Item Env:JAVA_TOOL_OPTIONS -ErrorAction SilentlyContinue
if (!('ClipMeshBuildCodePage' -as [type])) {
    Add-Type -TypeDefinition 'using System.Runtime.InteropServices; public static class ClipMeshBuildCodePage { [DllImport("kernel32.dll")] public static extern uint GetACP(); }'
}
$nativeCodePage = [ClipMeshBuildCodePage]::GetACP()
$javaEncoding = if ($nativeCodePage -eq 65001) { 'UTF-8' } elseif ($nativeCodePage -eq 936) { 'GBK' } else { 'windows-' + $nativeCodePage }
# JDK 17 reads @argfiles with the Windows ANSI code page. Gradle must write its
# worker classpath using that same encoding when the project path contains Chinese.
& (Join-Path $toolchain.GradleHome 'bin\gradle.bat') -p (Join-Path $projectRoot 'android') @Tasks '-PpreviewSigning=true' ('-Duser.home=' + $env:ANDROID_USER_HOME) ('-Dorg.gradle.jvmargs=-Xmx2048m -Dfile.encoding=' + $javaEncoding) '--no-daemon' '--console=plain'
exit $LASTEXITCODE

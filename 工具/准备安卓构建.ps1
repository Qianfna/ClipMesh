$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$projectRoot = Split-Path -Parent $PSScriptRoot
$toolRoot = Join-Path $projectRoot 'build\android-tools'
New-Item -ItemType Directory -Path $toolRoot -Force | Out-Null

function Receive-VerifiedZip([string]$Uri, [string]$Name, [string]$Checksum) {
    $target = Join-Path $toolRoot $Name
    if (!(Test-Path -LiteralPath $target) -or (Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash -ne $Checksum) {
        Invoke-WebRequest -Uri $Uri -OutFile ($target + '.part') -TimeoutSec 300
        if ((Get-FileHash -LiteralPath ($target + '.part') -Algorithm SHA256).Hash -ne $Checksum) { throw 'Download checksum mismatch' }
        Move-Item -LiteralPath ($target + '.part') -Destination $target -Force
    }
    return $target
}

$gradleHome = Join-Path $toolRoot 'gradle-8.7'
if (!(Test-Path -LiteralPath (Join-Path $gradleHome 'bin\gradle.bat'))) {
    $checksum = ([string](Invoke-RestMethod -Uri 'https://services.gradle.org/distributions/gradle-8.7-bin.zip.sha256' -TimeoutSec 30)).Trim()
    if ($checksum -notmatch '^[0-9a-fA-F]{64}$') { throw 'Invalid Gradle checksum response' }
    $archive = Receive-VerifiedZip 'https://services.gradle.org/distributions/gradle-8.7-bin.zip' 'gradle-8.7-bin.zip' $checksum
    Expand-Archive -LiteralPath $archive -DestinationPath $toolRoot -Force
}

$javaHome = Get-ChildItem -LiteralPath $toolRoot -Directory | Where-Object Name -Like 'jdk-17*' | Select-Object -First 1 -ExpandProperty FullName
if (!$javaHome) {
    $assets = Invoke-RestMethod -Uri 'https://api.adoptium.net/v3/assets/latest/17/hotspot?architecture=x64&image_type=jdk&os=windows&vendor=eclipse' -TimeoutSec 30
    $package = $assets[0].binary.package
    $packageUri = [uri]$package.link
    if ($packageUri.Host -ne 'github.com' -or !$packageUri.AbsolutePath.StartsWith('/adoptium/temurin17-binaries/releases/download/')) { throw 'Unexpected JDK download origin' }
    if ($package.checksum -notmatch '^[0-9a-fA-F]{64}$') { throw 'Invalid JDK checksum response' }
    $archive = Receive-VerifiedZip $package.link $package.name $package.checksum
    Expand-Archive -LiteralPath $archive -DestinationPath $toolRoot -Force
    $javaHome = Get-ChildItem -LiteralPath $toolRoot -Directory | Where-Object Name -Like 'jdk-17*' | Select-Object -First 1 -ExpandProperty FullName
}
if (!$javaHome) { throw 'JDK 17 extraction failed' }
[ordered]@{JavaHome=$javaHome;GradleHome=$gradleHome;Source='Official Gradle distributions and Eclipse Adoptium API; SHA-256 verified'} |
    ConvertTo-Json | Set-Content -LiteralPath (Join-Path $toolRoot 'toolchain.json') -Encoding utf8
& (Join-Path $javaHome 'bin\java.exe') -version
Write-Output ('Gradle: ' + (Join-Path $gradleHome 'bin\gradle.bat'))

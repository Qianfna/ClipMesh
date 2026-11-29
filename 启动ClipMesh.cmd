@echo off
chcp 65001 >nul
setlocal
if exist "J:\dotnet\dotnet.exe" set "DOTNET_ROOT=J:\dotnet"
if not exist "%~dp0发布\v0.6.0\windows\ClipMesh.Windows.exe" (
  echo ClipMesh release files were not found. See README.md.
  pause
  exit /b 1
)
start "" /D "%~dp0发布\v0.6.0\windows" "%~dp0发布\v0.6.0\windows\ClipMesh.Windows.exe" %*

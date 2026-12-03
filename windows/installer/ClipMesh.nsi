Unicode true
!include "MUI2.nsh"
!include "LogicLib.nsh"
!include "FileFunc.nsh"
!include "x64.nsh"
Name "ClipMesh ${APP_VERSION}"
OutFile "${OUTPUT_FILE}"
InstallDir "$LOCALAPPDATA\Programs\ClipMesh"
InstallDirRegKey HKCU "Software\ClipMesh\Installer" "InstallDir"
RequestExecutionLevel user
ManifestDPIAware true
SetCompressor /SOLID lzma
SetCompressorDictSize 32
BrandingText "ClipMesh · Qianfan"
VIProductVersion "${APP_VERSION}.0"
VIAddVersionKey /LANG=2052 "ProductName" "ClipMesh"
VIAddVersionKey /LANG=2052 "CompanyName" "Qianfan"
VIAddVersionKey /LANG=2052 "FileDescription" "ClipMesh 当前用户安装程序"
VIAddVersionKey /LANG=2052 "FileVersion" "${APP_VERSION}"
VIAddVersionKey /LANG=2052 "LegalCopyright" "Copyright (c) 2026 Qianfan"
!define MUI_ICON "..\Assets\ClipMesh.ico"
!define MUI_UNICON "..\Assets\ClipMesh.ico"
!define MUI_ABORTWARNING
!define MUI_WELCOMEPAGE_TEXT "安装 Windows 64 位版本，包含所需 .NET 运行时。$\r$\n$\r$\n按当前用户安装，无需管理员权限。升级及卸载不会删除独立数据目录中的账号、配对和历史。$\r$\n$\r$\n升级前请从系统托盘正常退出旧版 ClipMesh。"
!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_LICENSE "${PAYLOAD_DIR}\setup-license.txt"
!insertmacro MUI_PAGE_COMPONENTS
!define MUI_DIRECTORYPAGE_TEXT_TOP "请选择程序安装目录，不要选择保存账号、配对或历史的数据目录。原数据目录保持不变。"
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!define MUI_FINISHPAGE_RUN "$INSTDIR\windows\ClipMesh.Windows.exe"
!define MUI_FINISHPAGE_RUN_TEXT "打开 ClipMesh"
!define MUI_FINISHPAGE_RUN_NOTCHECKED
!insertmacro MUI_PAGE_FINISH
!define MUI_UNCONFIRMPAGE_TEXT_TOP "仅移除程序文件、安装登记和快捷方式。账号、配对和历史保留，不会清理系统剪贴板。"
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "SimpChinese"

; Fail safely on a locked image: never kill a process or replace files on reboot.
!macro GuardImage Prefix
Function ${Prefix}EnsureClosed
  IfFileExists "$INSTDIR\windows\ClipMesh.Windows.exe" 0 done
  System::Call 'kernel32::CreateFileW(w "$INSTDIR\windows\ClipMesh.Windows.exe", i 0x40000000, i 0, p 0, i 3, i 0, p 0) p.r0'
  IntCmp $0 -1 locked acquired acquired
locked:
    MessageBox MB_OK|MB_ICONEXCLAMATION "安装目录中的 ClipMesh 正在使用，或该目录无法写入。请从系统托盘正常退出后重试；原设置和记录保持不变。" /SD IDOK
    SetErrorLevel 10
    Abort
acquired:
  System::Call 'kernel32::CloseHandle(p r0)'
done:
FunctionEnd
!macroend
!insertmacro GuardImage ""
!insertmacro GuardImage "un."

Function .onInit
  SetShellVarContext current
  SetRegView 64
  ${IfNot} ${RunningX64}
    MessageBox MB_OK|MB_ICONEXCLAMATION "此安装包适用于 Windows 10/11 64 位系统。" /SD IDOK
    SetErrorLevel 11
    Abort
  ${EndIf}
FunctionEnd

Function .onVerifyInstDir
  SetErrorLevel 12
  IfFileExists "$INSTDIR\relay.json" data_directory
  IfFileExists "$INSTDIR\storage-key.dpapi" data_directory
  IfFileExists "$INSTDIR\history-index.json" data_directory
  ; NSIS GetFullPathName requires an existing path. The Win32 function also
  ; canonicalizes a fresh installation directory without creating it first.
  System::Call 'kernel32::GetFullPathNameW(w "$INSTDIR", i ${NSIS_MAX_STRLEN}, w.r0, p 0) i.r4'
  ${If} $4 <= 0
  ${OrIf} $4 >= ${NSIS_MAX_STRLEN}
    Abort
  ${EndIf}
  StrCpy $INSTDIR $0
  StrLen $2 $0
  ${If} $2 <= 3
    Abort
  ${EndIf}
  StrCpy $1 "$LOCALAPPDATA\ClipMesh"
  StrLen $2 $1
  StrCpy $3 $0 $2
  ${If} $3 == $1
    Abort
  ${EndIf}
  ${GetRoot} "$0" $1
  ${If} $0 == $1
  ${OrIf} $0 == "$LOCALAPPDATA"
  ${OrIf} $0 == "$PROFILE"
  ${OrIf} $0 == "$WINDIR"
  ${OrIf} $0 == "$PROGRAMFILES"
    Abort
  ${EndIf}
  SetErrorLevel 0
  Return
data_directory:
  SetErrorLevel 12
  Abort
FunctionEnd

Section "ClipMesh 程序与运行时（必需）" SEC_CORE
  SectionIn RO
  Call .onVerifyInstDir
  Call EnsureClosed
  SetOutPath "$INSTDIR"
  SetOverwrite on
  File /r "${PAYLOAD_DIR}\*"
  WriteUninstaller "$INSTDIR\uninstall.exe"
  CreateDirectory "$SMPROGRAMS\ClipMesh"
  CreateShortCut "$SMPROGRAMS\ClipMesh\ClipMesh.lnk" "$INSTDIR\windows\ClipMesh.Windows.exe"
  CreateShortCut "$SMPROGRAMS\ClipMesh\卸载 ClipMesh.lnk" "$INSTDIR\uninstall.exe"
  WriteRegStr HKCU "Software\ClipMesh\Installer" "InstallDir" "$INSTDIR"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\ClipMesh" "DisplayName" "ClipMesh"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\ClipMesh" "DisplayVersion" "${APP_VERSION}"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\ClipMesh" "Publisher" "Qianfan"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\ClipMesh" "InstallLocation" "$INSTDIR"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\ClipMesh" "UninstallString" '"$INSTDIR\uninstall.exe"'
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\ClipMesh" "QuietUninstallString" '"$INSTDIR\uninstall.exe" /S'
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\ClipMesh" "DisplayIcon" "$INSTDIR\windows\ClipMesh.Windows.exe"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\ClipMesh" "URLInfoAbout" "https://github.com/Qianfna/ClipMesh"
  WriteRegDWORD HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\ClipMesh" "NoModify" 1
  WriteRegDWORD HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\ClipMesh" "NoRepair" 1
SectionEnd
Section /o "创建桌面快捷方式" SEC_DESKTOP
  CreateShortCut "$DESKTOP\ClipMesh.lnk" "$INSTDIR\windows\ClipMesh.Windows.exe"
  WriteRegDWORD HKCU "Software\ClipMesh\Installer" "DesktopShortcut" 1
SectionEnd
Function un.onInit
  SetShellVarContext current
  SetRegView 64
  Call un.EnsureClosed
FunctionEnd
Section "Uninstall"
  ; Remove only this installation's opt-in Run entry; preserve portable copies.
  ReadRegStr $0 HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "ClipMesh"
  StrCmp $0 '$\"$INSTDIR\windows\ClipMesh.Windows.exe$\" --tray' 0 +2
    DeleteRegValue HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "ClipMesh"
  ; Manifest-only removal: never recurse through the data directory or unknown files.
  !include "${DELETE_INCLUDE}"
  Delete "$INSTDIR\uninstall.exe"
  Delete "$SMPROGRAMS\ClipMesh\ClipMesh.lnk"
  Delete "$SMPROGRAMS\ClipMesh\卸载 ClipMesh.lnk"
  RMDir "$SMPROGRAMS\ClipMesh"
  ReadRegDWORD $0 HKCU "Software\ClipMesh\Installer" "DesktopShortcut"
  ${If} $0 == 1
    Delete "$DESKTOP\ClipMesh.lnk"
  ${EndIf}
  DeleteRegKey HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\ClipMesh"
  DeleteRegKey HKCU "Software\ClipMesh\Installer"
  RMDir "$INSTDIR"
SectionEnd

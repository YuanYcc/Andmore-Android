Unicode true
RequestExecutionLevel user
!include "MUI2.nsh"
!ifndef PRODUCT_VERSION
  !define PRODUCT_VERSION "1.2.2"
!endif

Name "Andmore AI"
OutFile "${INSTALLER_EXE}"
InstallDir "$LOCALAPPDATA\Programs\AndmoreAI"
VIProductVersion "${PRODUCT_VERSION}.0"
VIAddVersionKey "ProductName" "Andmore AI"
VIAddVersionKey "FileDescription" "Andmore AI Windows 安装程序"
VIAddVersionKey "FileVersion" "${PRODUCT_VERSION}"
VIAddVersionKey "LegalCopyright" "Andmore AI"
!define UNINSTALL_KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\AndmoreAI"
!define MUI_ABORTWARNING
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "SimpChinese"

Section "Andmore AI"
  SetShellVarContext current
  SetOutPath "$INSTDIR"
  IfFileExists "$INSTDIR\AndmoreAI.exe" 0 installFiles
waitExit:
  ClearErrors
  FileOpen $0 "$INSTDIR\AndmoreAI.exe" a
  IfErrors 0 canReplace
  MessageBox MB_RETRYCANCEL|MB_ICONEXCLAMATION "Andmore 正在运行或程序文件被占用。退出桌面应用后重试。" /SD IDCANCEL IDRETRY waitExit
  Abort
canReplace:
  FileClose $0
installFiles:
  SetOverwrite on
  ClearErrors
  File /oname=AndmoreAI.exe "${DESKTOP_EXE}"
  IfErrors 0 +2
  Abort
  WriteUninstaller "$INSTDIR\Uninstall.exe"
  CreateShortCut "$SMPROGRAMS\Andmore AI.lnk" "$INSTDIR\AndmoreAI.exe"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayName" "Andmore AI"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayVersion" "${PRODUCT_VERSION}"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "InstallLocation" "$INSTDIR"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayIcon" "$INSTDIR\AndmoreAI.exe"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "UninstallString" '$\"$INSTDIR\Uninstall.exe$\"'
  WriteRegDWORD HKCU "${UNINSTALL_KEY}" "NoModify" 1
  WriteRegDWORD HKCU "${UNINSTALL_KEY}" "NoRepair" 1
SectionEnd

Section "Uninstall"
  SetShellVarContext current
  ClearErrors
  Delete "$INSTDIR\AndmoreAI.exe"
  IfErrors 0 +3
  MessageBox MB_OK|MB_ICONEXCLAMATION "退出 Andmore 后重新运行卸载程序。" /SD IDOK
  Abort
  Delete "$SMPROGRAMS\Andmore AI.lnk"
  DeleteRegKey HKCU "${UNINSTALL_KEY}"
  Delete "$INSTDIR\Uninstall.exe"
  RMDir "$INSTDIR"
SectionEnd

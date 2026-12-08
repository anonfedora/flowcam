; FlowCam OBS plugin — Windows installer.
;
; Unlike the plain zip release (which bundles the Qt6/ffmpeg runtime DLLs it linked against,
; since that's simplest for a manual unzip-and-copy), this installer ships ONLY flowcam.dll and
; its data files. A real OBS install already has matching Qt6/ffmpeg DLLs — OBS itself can't run
; without them — so copying our own pinned copies over OBS's own risks replacing them with a
; different version. The zip's own release notes already flag this as a known risk; the
; installer is the version that avoids it.
;
; Built via `makensis installer.nsi` from a payload/ directory containing:
;   payload\obs-plugins\64bit\flowcam.dll
;   payload\data\obs-plugins\flowcam\...
; (see .github/workflows/obs-plugin.yml's windows job for how that's staged in CI).

!include "MUI2.nsh"
!include "LogicLib.nsh"

!ifndef VERSION
  !define VERSION "0.0.0"
!endif

Name "FlowCam OBS Plugin"
OutFile "FlowCam-OBS-Plugin-v${VERSION}-windows-x64-setup.exe"
InstallDir "$PROGRAMFILES64\obs-studio"
RequestExecutionLevel admin
Unicode true

!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"

; Pre-fill the directory page with OBS's own registered install path, if OBS's installer set
; one, instead of always defaulting to the generic Program Files guess — the directory page
; still lets the user correct it if their OBS lives somewhere nonstandard (a portable install,
; a different drive, etc).
Function .onInit
  ReadRegStr $INSTDIR HKLM "SOFTWARE\OBS Studio" "InstallPath"
  ${If} $INSTDIR == ""
    StrCpy $INSTDIR "$PROGRAMFILES64\obs-studio"
  ${EndIf}
FunctionEnd

Section "Install"
  SetOutPath "$INSTDIR\obs-plugins\64bit"
  File "payload\obs-plugins\64bit\flowcam.dll"

  SetOutPath "$INSTDIR\data\obs-plugins\flowcam"
  File /r "payload\data\obs-plugins\flowcam\*.*"

  WriteUninstaller "$INSTDIR\flowcam-uninstall.exe"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\FlowCamOBSPlugin" "DisplayName" "FlowCam OBS Plugin"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\FlowCamOBSPlugin" "UninstallString" "$INSTDIR\flowcam-uninstall.exe"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\FlowCamOBSPlugin" "InstallLocation" "$INSTDIR"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\FlowCamOBSPlugin" "DisplayVersion" "${VERSION}"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\FlowCamOBSPlugin" "Publisher" "FlowCam"
  WriteRegDWORD HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\FlowCamOBSPlugin" "NoModify" 1
  WriteRegDWORD HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\FlowCamOBSPlugin" "NoRepair" 1
SectionEnd

; Only removes files this installer itself placed — never the Qt6/ffmpeg runtime DLLs, since
; those belong to OBS's own install, not to us, even though the zip's payload happens to include
; same-named copies.
Section "Uninstall"
  Delete "$INSTDIR\obs-plugins\64bit\flowcam.dll"
  RMDir /r "$INSTDIR\data\obs-plugins\flowcam"
  Delete "$INSTDIR\flowcam-uninstall.exe"
  DeleteRegKey HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\FlowCamOBSPlugin"
SectionEnd

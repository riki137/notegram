!macro NSIS_HOOK_POSTINSTALL
  DetailPrint "Preparing Notegram so that it opens fast"
  ExecWait '"$INSTDIR\notegram.exe" --warm'
!macroend

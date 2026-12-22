; Additions to Tauri's installer template (bundle.windows.nsis.installerHooks).

!macro NSIS_HOOK_PREINSTALL
  ; A running game keeps the Lumora Loader open. Writing over it would break that game, so wait for the player.
  ; Renaming fails while the file is in use and changes nothing otherwise.
  lumora_check_game:
  ${If} ${FileExists} "$INSTDIR\bundled\lumora-loader.jar"
    ClearErrors
    Rename "$INSTDIR\bundled\lumora-loader.jar" "$INSTDIR\bundled\lumora-loader.jar.check"
    ${If} ${Errors}
      ${If} $LANGUAGE = 1031
        MessageBox MB_RETRYCANCEL|MB_ICONEXCLAMATION "Minecraft läuft noch. Beende das Spiel und wähle dann „Wiederholen“." /SD IDCANCEL IDRETRY lumora_check_game
      ${Else}
        MessageBox MB_RETRYCANCEL|MB_ICONEXCLAMATION "Minecraft is still running. Quit the game and then choose “Retry”." /SD IDCANCEL IDRETRY lumora_check_game
      ${EndIf}
      Abort
    ${EndIf}
    Rename "$INSTDIR\bundled\lumora-loader.jar.check" "$INSTDIR\bundled\lumora-loader.jar"
  ${EndIf}

  ; builds of versions the new launcher no longer ships
  Delete "$INSTDIR\bundled\lumora-*.jar"
!macroend

!macro NSIS_HOOK_POSTUNINSTALL
  ; "Mit Windows starten" (src/shell.rs), only when it starts this installation
  ${If} $UpdateMode <> 1
    ReadRegStr $R0 HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "LumoraLauncher"
    ${If} $R0 == '"$INSTDIR\lumora-launcher.exe" --tray'
      DeleteRegValue HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "LumoraLauncher"
    ${EndIf}
  ${EndIf}
!macroend

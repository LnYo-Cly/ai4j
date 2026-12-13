; NSIS installer hooks for AI4J Studio (Windows)
;
; Tauri's default NSIS installer terminates `ai4j-studio.exe`, but does not
; stop a background bundled daemon (`$INSTDIR\runtime\jre\bin\java.exe`) or
; bundled ripgrep (`$INSTDIR\runtime\bin\rg.exe`). Because Windows exclusively
; memory-maps `runtime\jre\lib\modules` while the bundled JRE is running,
; upgrading or uninstalling while the daemon is alive fails to replace
; `modules` and leaves a corrupted half-upgraded runtime.
;
; These hooks stop ONLY `java.exe` and `rg.exe` processes whose ExecutablePath
; starts with `$INSTDIR\runtime\`, leaving unrelated Java processes (IDEs,
; Maven, other apps) untouched.

!macro AI4J_STOP_BUNDLED_RUNTIME
  DetailPrint "Stopping bundled AI4J Studio runtime processes..."
  Push $0
  System::Call 'Kernel32::SetEnvironmentVariable(t "AI4J_NSIS_INSTDIR", t "$INSTDIR")'
  nsExec::ExecToLog /TIMEOUT=15000 `"$SYSDIR\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -NonInteractive -WindowStyle Hidden -Command "$$d=$$env:AI4J_NSIS_INSTDIR; if(-not $$d){exit 0}; $$r=Join-Path $$d 'runtime'; if(-not (Test-Path -LiteralPath $$r)){exit 0}; $$p=[IO.Path]::GetFullPath($$r).TrimEnd('\')+'\'; $$ids=@(); Get-CimInstance Win32_Process -Filter 'Name=''java.exe'' OR Name=''rg.exe''' -ErrorAction SilentlyContinue | ForEach-Object { $$e=$$_.ExecutablePath; if($$e -and $$e.StartsWith($$p,[StringComparison]::OrdinalIgnoreCase)){ Stop-Process -Id $$_.ProcessId -Force -ErrorAction SilentlyContinue; $$ids+=[int]$$_.ProcessId } }; if($$ids.Count -gt 0){ $$end=[DateTime]::UtcNow.AddSeconds(5); while([DateTime]::UtcNow -lt $$end -and ($$ids | Where-Object { Get-Process -Id $$_ -ErrorAction SilentlyContinue })){ Start-Sleep -Milliseconds 100 }; Start-Sleep -Milliseconds 500 }"`
  Pop $0
  System::Call 'Kernel32::SetEnvironmentVariable(t "AI4J_NSIS_INSTDIR", i 0)'
  Pop $0
!macroend

!macro NSIS_HOOK_PREINSTALL
  !insertmacro AI4J_STOP_BUNDLED_RUNTIME
!macroend

!macro NSIS_HOOK_PREUNINSTALL
  !insertmacro AI4J_STOP_BUNDLED_RUNTIME
!macroend

@echo off
setlocal
chcp 65001 >nul
cd /d "%~dp0"
if not exist ".venv\Scripts\python.exe" (
  where py >nul 2>nul
  if errorlevel 1 (
    python -m venv .venv
  ) else (
    py -3 -m venv .venv
  )
  if errorlevel 1 goto failed
)
".venv\Scripts\python.exe" -m pip install -r requirements.txt
if errorlevel 1 goto failed
".venv\Scripts\python.exe" start_personal.py
if errorlevel 1 goto failed
pause
exit /b 0
:failed
echo Proxy setup or launch failed. Check Python 3.11+ and SDK Platform-Tools.
pause
exit /b 1

@echo off
setlocal
cd /d "%~dp0"

echo ============================================
echo   OneScreen USB Second Display (Windows)
echo ============================================
echo.
python onescreen_host.py --list-displays
echo.
set /p DISP="Enter display number to stream (default 1, or 2 for virtual/extended monitor): "
if "%DISP%"=="" set DISP=1

echo Starting stream for Display %DISP% to OnePlus 3T over USB...
python onescreen_host.py --display %DISP% --fps 60 --bitrate 20M
pause

@echo off
cd /d "%~dp0"
call gradle -p android-standard :app:assembleDebug
if errorlevel 1 exit /b 1
if not exist dist mkdir dist
copy /y "android-standard\app\build\outputs\apk\debug\app-debug.apk" "dist\PCMonitor-Standard.apk"
if errorlevel 1 exit /b 1
echo Output: dist\PCMonitor-Standard.apk
pause

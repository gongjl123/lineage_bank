@echo off
setlocal
set "PYTHONUTF8=1"
if exist "%ProgramFiles%\Java\jdk-17\bin\javac.exe" set "JAVA_HOME=%ProgramFiles%\Java\jdk-17"
python "%~dp0launch_gauss.py" --open
if errorlevel 1 pause

@echo off
rem Double-click to play. Finds Java by itself.
setlocal
call "%~dp0find-java.bat" || (pause & exit /b 1)
start "" "%JAVA_BIN%\javaw.exe" -Xmx700m -jar "%~dp0JavaChess.jar"

@echo off
rem Add THIS file as a UCI engine in Arena, CuteChess, BanksiaGUI ...
setlocal
call "%~dp0find-java.bat" || exit /b 1
"%JAVA_BIN%\java.exe" -Xmx2500m -cp "%~dp0JavaChess.jar" UCI

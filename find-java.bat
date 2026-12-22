@echo off
rem Sets JAVA_BIN to a folder that contains java.exe (used by the other .bat files).
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "JAVA_BIN=%JAVA_HOME%\bin" & exit /b 0
for /d %%D in ("%ProgramFiles%\Java\*" "%ProgramFiles%\Eclipse Adoptium\*" "%ProgramFiles%\Microsoft\jdk*") do if exist "%%~D\bin\java.exe" set "JAVA_BIN=%%~D\bin" & exit /b 0
for %%J in (java.exe) do if not "%%~$PATH:J"=="" set "JAVA_BIN=%%~dp$PATH:J" & exit /b 0
echo Java was not found. Install it from https://adoptium.net and try again.
exit /b 1

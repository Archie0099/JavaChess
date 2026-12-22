@echo off
rem Compiles src\ into build\ and rebuilds JavaChess.jar. Needs a JDK (not just a JRE).
setlocal
call "%~dp0find-java.bat" || exit /b 1
cd /d "%~dp0"
if not exist build mkdir build
"%JAVA_BIN%\javac.exe" --release 8 -Xlint:-options -encoding UTF-8 -d build src\*.java || exit /b 1
copy /y src\openings.txt build >nul
copy /y src\book.txt build >nul
"%JAVA_BIN%\jar.exe" --create --file JavaChess.jar --main-class ChessGUI -C build . || exit /b 1
echo Built JavaChess.jar

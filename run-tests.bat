@echo off
rem Every test, one after another (about 3 minutes). Stops at the first failure.
setlocal
call "%~dp0find-java.bat" || exit /b 1
cd /d "%~dp0"
for %%T in ("Perft" "CrossCheck 60" "SANTest" "EngineTest rules" "EngineTest uci" "EngineTest tactics" "EngineTest mates" "GuiTest") do (
  echo === %%~T
  "%JAVA_BIN%\java.exe" -Xmx600m -cp JavaChess.jar %%~T || (echo FAILED: %%~T & exit /b 1)
)
echo ALL TESTS PASSED

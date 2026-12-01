@echo off
setlocal EnableExtensions DisableDelayedExpansion
set "RESULT=1"
pushd "%~dp0"
if errorlevel 1 goto directory_failed
echo Agricultural Connector - build
echo Log: "%CD%\logs\build.log"
echo.
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File "%~dp0build.ps1" %*
set "RESULT=%ERRORLEVEL%"
echo.
if "%RESULT%"=="0" (
    echo Build completed successfully.
) else (
    echo BUILD FAILED - exit code %RESULT%.
    echo See logs\build.log for details.
)
echo Log: "%CD%\logs\build.log"
popd
goto finish
:directory_failed
echo ERROR: Could not open the project directory.
:finish
if /i not "%AC_NO_PAUSE%"=="1" pause
endlocal & exit /b %RESULT%

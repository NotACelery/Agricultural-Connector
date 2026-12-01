@echo off
setlocal EnableExtensions DisableDelayedExpansion
set "RESULT=1"
pushd "%~dp0"
if errorlevel 1 goto directory_failed
if not exist "logs\" mkdir "logs"
if not exist "logs\" goto log_failed
set "BUILD_LOG=%CD%\logs\build.log"
set "PREVIOUS_LOG=%CD%\logs\build.previous.log"
if exist "%BUILD_LOG%" copy /y "%BUILD_LOG%" "%PREVIOUS_LOG%" >nul
> "%BUILD_LOG%" echo [AC] Build started: %DATE% %TIME%
if errorlevel 1 goto log_failed
>> "%BUILD_LOG%" echo [AC] Workspace: "%CD%"
echo Agricultural Connector - build
echo Log: "%BUILD_LOG%"
echo All output, including Java and Gradle setup, is being saved.
echo You can open the log during the build. Output is displayed when it finishes.
echo.
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File "%~dp0build.ps1" %* >> "%BUILD_LOG%" 2>&1
set "RESULT=%ERRORLEVEL%"
>> "%BUILD_LOG%" echo [AC] Build finished: %DATE% %TIME% - exit code %RESULT%
type "%BUILD_LOG%"
echo.
if "%RESULT%"=="0" (
    echo Build completed successfully.
) else (
    echo BUILD FAILED - exit code %RESULT%.
    echo See logs\build.log for details.
)
echo Log: "%BUILD_LOG%"
popd
goto finish
:directory_failed
echo ERROR: Could not open the project directory.
goto finish
:log_failed
echo ERROR: Could not create or write logs\build.log. Check folder permissions.
popd
:finish
if /i not "%AC_NO_PAUSE%"=="1" pause
endlocal & exit /b %RESULT%

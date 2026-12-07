@echo off
setlocal DisableDelayedExpansion
where python.exe >nul 2>&1
if errorlevel 1 goto launcher
python.exe -B "%~dp0tv-receivers\roku\live.py" --upload-prompt %*
exit /b %errorlevel%

:launcher
where py.exe >nul 2>&1
if errorlevel 1 (
    echo Python 3 is required to generate the Roku receiver ZIP. 1>&2
    exit /b 1
)
py.exe -3 -B "%~dp0tv-receivers\roku\live.py" --upload-prompt %*
exit /b %errorlevel%

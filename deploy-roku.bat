@echo off
setlocal DisableDelayedExpansion

py.exe -3 -c "import sys; sys.exit(sys.version_info.major != 3)" >nul 2>&1
if not errorlevel 1 goto launcher

python.exe -c "import sys; sys.exit(sys.version_info.major != 3)" >nul 2>&1
if not errorlevel 1 goto python

echo A working Python 3 installation is required to generate the Roku receiver ZIP. 1>&2
exit /b 1

:launcher
py.exe -3 -B "%~dp0tv-receivers\roku\live.py" --upload-prompt %*
exit /b %errorlevel%

:python
python.exe -B "%~dp0tv-receivers\roku\live.py" --upload-prompt %*
exit /b %errorlevel%

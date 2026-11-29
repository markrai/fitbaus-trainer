@echo off
setlocal
where node.exe >nul 2>&1
if errorlevel 1 (
    echo ERROR: Node.js 22 is required on PATH.
    exit /b 1
)
node "%~dp0scripts\ci.cjs" %*
exit /b %errorlevel%

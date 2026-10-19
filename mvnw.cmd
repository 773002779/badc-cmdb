@echo off
setlocal
set "ROOT=%~dp0"
if not exist "%ROOT%.tools\apache-maven-3.9.9\bin\mvn.cmd" (
  echo [mvnw] Maven 3.9.9 not found. Run: powershell -ExecutionPolicy Bypass -File scripts\setup-tools.ps1 1>&2
  exit /b 1
)
call "%ROOT%.tools\apache-maven-3.9.9\bin\mvn.cmd" %*
exit /b %ERRORLEVEL%

@echo off
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0sjtu-night-dns.ps1" -Action menu
if errorlevel 1 pause

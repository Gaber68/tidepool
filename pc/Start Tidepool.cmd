@echo off
title Tidepool
cd /d "%~dp0"
if not exist node_modules call npm ci --omit=dev --no-audit --no-fund || (pause & exit /b 1)
node server.js %* || pause

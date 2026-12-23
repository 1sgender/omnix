@echo off
chcp 65001 >nul
title OMNIX PC
where node >nul 2>nul || (echo Install Node.js: https://nodejs.org & start https://nodejs.org & pause & exit /b 1)
node "%~dp0omnix-pc.mjs"
if errorlevel 1 pause

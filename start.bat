@echo off
setlocal
cd /d "%~dp0" || exit /b 1
chcp 65001 >nul

set "jar=irc-client.jar"
if not exist "%jar%" set "jar=target\irc-client.jar"
if not exist "%jar%" (
    echo Не знайдено irc-client.jar.
    echo Перевірено: "%CD%\irc-client.jar" та "%CD%\target\irc-client.jar".
    pause
    exit /b 1
)

java -jar "%jar%" %*
set "result=%errorlevel%"
if not "%result%"=="0" pause
exit /b %result%

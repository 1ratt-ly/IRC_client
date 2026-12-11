@echo off
setlocal
cd /d "%~dp0" || exit /b 1
chcp 65001 >nul

if not exist "sql\schema.sql" (
    echo Не знайдено sql\schema.sql. Перевірте склад комплекту.
    exit /b 1
)

set "mysql=mysql.exe"
where mysql.exe >nul 2>&1
if errorlevel 1 (
    if not exist "%ProgramFiles%\MySQL\MySQL Server 8.4\bin\mysql.exe" (
        echo Не знайдено mysql.exe. Додайте каталог bin MySQL до PATH.
        exit /b 1
    )
    set "mysql=%ProgramFiles%\MySQL\MySQL Server 8.4\bin\mysql.exe"
)

set "admin=%~1"
if not defined admin set "admin=root"
set "port=%~2"
if not defined port set "port=3306"

"%mysql%" --host=127.0.0.1 --port="%port%" --user="%admin%" --password --default-character-set=utf8mb4 < "sql\schema.sql"
set "result=%errorlevel%"
if not "%result%"=="0" (
    echo Не вдалося підготувати схему irc_client. Перевірте, чи запущено MySQL і чи має обліковий запис права на створення схеми й таблиці.
    exit /b %result%
)

echo Схема irc_client готова. Налаштуйте config\database.properties і запустіть start.bat.
exit /b 0

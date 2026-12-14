@echo off
chcp 65001 >nul
cd /d "%~dp0"

where py >nul 2>nul
if errorlevel 1 (
    echo Python не найден. Установи Python 3.11 или новее.
    pause
    exit /b 1
)

if not exist .venv\Scripts\python.exe (
    echo Создаю виртуальное окружение...
    py -3 -m venv .venv
    if errorlevel 1 goto error
)

echo Устанавливаю пакеты...
.venv\Scripts\python.exe -m pip install --upgrade pip
.venv\Scripts\python.exe -m pip install -r requirements.txt
if errorlevel 1 goto error

echo.
echo Family Server: http://127.0.0.1:8765
echo Проверка: http://127.0.0.1:8765/health
echo API docs: http://127.0.0.1:8765/docs
echo Не закрывай это окно, пока сервер работает.
echo Остановка: Ctrl+C
echo.
.venv\Scripts\python.exe -m uvicorn server.main:app --host 127.0.0.1 --port 8765
if errorlevel 1 goto error
exit /b 0

:error
echo.
echo Ошибка установки или запуска. Проверь Python и интернет.
pause
exit /b 1

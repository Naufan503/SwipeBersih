@echo off
pip install pillow
set /p DRIVE=Drive SD card (contoh E:\): 
python "%~dp0pilah_server.py" %DRIVE%
pause

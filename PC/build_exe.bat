@echo off
echo Instalando dependencias...
pip install -r requirements.txt pyinstaller
echo.
echo Gerando CameraPC.exe (pode demorar alguns minutos)...
pyinstaller --noconsole --onefile --name CameraPC --collect-all pyvirtualcam receiver_gui.py
echo.
echo Pronto! O executavel esta em: dist\CameraPC.exe
pause

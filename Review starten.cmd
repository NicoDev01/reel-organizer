@echo off
rem Startet den Review-Feed und oeffnet ihn im Browser (Fenster offen lassen, zum Beenden schliessen).
cd /d "%~dp0"
".venv\Scripts\python.exe" review\server.py
pause

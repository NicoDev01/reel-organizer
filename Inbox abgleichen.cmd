@echo off
rem Holt neue Beitraege aus der Reel-Inbox-App und wertet sie aus (dasselbe wie der Knopf "Jetzt uebermitteln").
cd /d "%~dp0"
".venv\Scripts\python.exe" scripts\inbox_sync.py
pause

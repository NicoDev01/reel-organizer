"""Desktop-App „Reel-Inbox": startet bei Bedarf den lokalen Server (review/server.py) ohne Konsole
und öffnet die App als eigenes Fenster (Edge im App-Modus).

Läuft schon ein Server mit älterem Code (nach einem Update), wird er ersetzt – außer Claude antwortet gerade.
127.0.0.1 statt localhost: spart unter Windows bis zu 2 s, weil sonst zuerst IPv6 (::1) versucht wird."""

import json
import shutil
import socket
import subprocess
import time
import urllib.request
import webbrowser
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PORT = 8765
BASIS = f"http://127.0.0.1:{PORT}"
PY = ROOT / ".venv" / "Scripts" / "pythonw.exe"  # ohne Konsolenfenster
LOG = ROOT / "daten" / "desktop_app.log"


def laeuft():
    with socket.socket() as s:
        s.settimeout(0.3)
        return s.connect_ex(("127.0.0.1", PORT)) == 0


def anfrage(pfad, post=False):
    req = urllib.request.Request(BASIS + pfad, method="POST" if post else "GET")
    with urllib.request.urlopen(req, timeout=3) as r:
        return json.loads(r.read() or b"{}")


def veraltet():
    stand = int(max((ROOT / "review" / n).stat().st_mtime for n in ("server.py", "chat.py")))
    try:
        info = anfrage("/api/app/ping")
    except Exception:
        return False  # anderer Dienst auf dem Port oder hängt: nicht anfassen
    return info.get("stand") != stand and not info.get("chat_laeuft")


def warten(bis_an):
    for _ in range(80):
        if laeuft() == bis_an:
            return
        time.sleep(0.25)


def edge():
    for p in (shutil.which("msedge"),
              r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
              r"C:\Program Files\Microsoft\Edge\Application\msedge.exe"):
        if p and Path(p).exists():
            return p


if laeuft() and veraltet():
    try:
        anfrage("/api/app/beenden", post=True)
        warten(False)
    except Exception:
        pass

if not laeuft():
    LOG.parent.mkdir(exist_ok=True)
    with LOG.open("a", encoding="utf-8") as log:
        subprocess.Popen([str(PY), str(ROOT / "review" / "server.py"), "--no-browser", "--auto-stop"], cwd=ROOT,
                         stdout=log, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL,
                         creationflags=subprocess.CREATE_NO_WINDOW)
    warten(True)

e = edge()
if e:
    subprocess.Popen([e, f"--app={BASIS}/app", "--window-size=1500,920"])
else:
    webbrowser.open(f"{BASIS}/app")

"""Chat zu einem Fund in der Desktop-App: setzt die Claude-Sitzung der Auswertung fort.

Pro Fund entsteht beim ersten Chat ein eigener Zweig (--resume <Auswertung> --fork-session --session-id <neu>),
weil eine Auswertung oft mehrere Reels auf einmal bewertet hat. Danach wird genau dieser Zweig weitergeführt –
in der App und, über denselben Zweig, auch im Terminal (claude --resume).
Funde ohne bekannte Auswertungs-Sitzung bekommen eine neue Sitzung, die zuerst die Notiz liest.

daten/sitzungen.json   {shortcode: Sitzung der Auswertung}   (schreibt scripts/inbox_sync.py)
daten/chats/<id>.json  {sitzung, nachrichten: [{rolle, text, zeit}]}
"""

import json
import os
import queue
import re
import shutil
import subprocess
import tempfile
import threading
import time
import uuid
from pathlib import Path

from dotenv import load_dotenv

ROOT = Path(__file__).resolve().parent.parent
load_dotenv(ROOT / ".env")
DATEN = ROOT / "daten"
CHATS = DATEN / "chats"
SITZUNGEN = DATEN / "sitzungen.json"
PROJEKTE = Path(os.environ.get("PROJEKTE_ORDNER") or ROOT.parent)
TRANSKRIPTE = Path.home() / ".claude" / "projects" / re.sub(r"[^A-Za-z0-9]", "-", str(ROOT))
MODELL = os.environ.get("CLAUDE_MODELL") or "claude-sonnet-5-5"
# Wie die Auswertung: lesen, im Web prüfen, Notizen im Reel-Organizer anpassen – nichts anderes
WERKZEUGE = ["Read", "Glob", "Grep", "WebSearch", "WebFetch", "Edit", "Write",
             "Bash(.venv/Scripts/python:*)", "Bash(.venv/Scripts/python.exe:*)"]
OHNE_FENSTER = getattr(subprocess, "CREATE_NO_WINDOW", 0)

_live: dict[str, dict] = {}  # laufende Antworten: bisheriger Text, Werkzeug, Prozess
_index: dict[str, str] | None = None


def _claude():
    return shutil.which("claude") or str(Path.home() / ".local" / "bin" / "claude.exe")


def _transkript_index():
    """Ältere Auswertungen ohne Eintrag in sitzungen.json: Headless-Läufe „/reel-inbox app …“ in Claudes Protokollen.
    Älteste zuerst und nur der erste Treffer zählt – spätere Zweige (Forks) enthalten denselben Anfang."""
    global _index
    if _index is None:
        _index = {}
        for f in sorted(TRANSKRIPTE.glob("*.jsonl"), key=lambda p: p.stat().st_mtime):
            try:
                with f.open(encoding="utf-8", errors="replace") as h:
                    kopf = "".join(h.readline() for _ in range(15))
            except OSError:
                continue
            if '"entrypoint":"sdk-cli"' not in kopf:
                continue
            m = re.search(r"reel-inbox\W+(?:<[^>]*>)?\W*app ([A-Za-z0-9_ -]+)", kopf)
            if not m:
                continue
            for c in m.group(1).split():
                if c == "review":
                    break
                _index.setdefault(c, f.stem)
    return _index


def _existiert(sid):
    return bool(sid) and (TRANSKRIPTE / f"{sid}.jsonl").exists()


def basis_sitzung(code):
    s = json.loads(SITZUNGEN.read_text(encoding="utf-8")) if SITZUNGEN.exists() else {}
    sid = s.get(code) or _transkript_index().get(code)
    return sid if _existiert(sid) else None


def laden(code):
    f = CHATS / f"{code}.json"
    d = json.loads(f.read_text(encoding="utf-8")) if f.exists() else {"sitzung": None, "nachrichten": []}
    live = _live.get(code)
    return {**d, "basis": basis_sitzung(code), "laeuft": live is not None,
            "entwurf": live["text"] if live else "", "werkzeug": live["werkzeug"] if live else None,
            "schritte": live["schritte"] if live else []}


def _kurz(s, n=70):
    s = " ".join(str(s or "").split())
    return s if len(s) <= n else s[:n - 1] + "…"


def _schritt(name, inp):
    """Werkzeug-Aufruf als kurze, lesbare Zeile, z. B. „Sucht: nano banana pro preis“."""
    pfad = str(inp.get("file_path") or inp.get("path") or "").replace("\\", "/")
    datei = pfad.rsplit("/", 1)[-1]
    if name == "WebSearch":
        text = f"Sucht: {_kurz(inp.get('query'))}"
    elif name == "WebFetch":
        url = re.sub(r"^https?://(www\.)?", "", str(inp.get("url") or ""))
        text = f"Liest: {_kurz(url, 60)}"
    elif name == "Read":
        text = f"Liest {datei or 'eine Datei'}"
    elif name in ("Edit", "Write"):
        text = f"{'Ändert' if name == 'Edit' else 'Schreibt'} {datei or 'eine Datei'}"
    elif name in ("Grep", "Glob"):
        text = f"Durchsucht Dateien: {_kurz(inp.get('pattern'), 50)}"
    elif name == "Bash":
        text = f"Führt aus: {_kurz(inp.get('command'), 60)}"
    else:
        text = name or "Werkzeug"
    return {"name": name, "text": text, "notiz": name in ("Edit", "Write") and "/wissen/" in "/" + pfad.lower()}


def _speichern(code, d):
    CHATS.mkdir(parents=True, exist_ok=True)
    (CHATS / f"{code}.json").write_text(
        json.dumps({"sitzung": d["sitzung"], "nachrichten": d["nachrichten"]}, ensure_ascii=False, indent=2), encoding="utf-8")


def _sitzung_args(d, code, notiz):
    """Eigener Zweig vorhanden → fortsetzen, sonst von der Auswertung abzweigen, sonst neu.
    Die ID des neuen Zweigs wird vorher festgelegt, damit App und Terminal dieselbe Sitzung nutzen."""
    if _existiert(d["sitzung"]):
        return ["--resume", d["sitzung"]], ""
    d["sitzung"] = d["sitzung"] or str(uuid.uuid4())
    if d["basis"]:
        return (["--resume", d["basis"], "--fork-session", "--session-id", d["sitzung"]],
                f"(Ab hier geht es nur noch um den Fund {code}, Notiz: {notiz}. Nico stellt Rückfragen dazu. "
                f"Die Notiz kann inzwischen geändert sein – bei Bedarf neu lesen.)\n\n")
    return (["--session-id", d["sitzung"]],
            f"Nico hat Rückfragen zu einem Fund aus seiner Reel-Inbox. Die kritische Auswertung steht in {notiz}, "
            f"Rohdaten des Reels in medien/{code}/extract.json, sein Kontext in medien/{code}/nico.json (falls vorhanden). "
            f"Lies zuerst die Notiz. Regeln wie in CLAUDE.md: ehrlich, belegt, Unbelegtes als ungeprüft markieren.\n\n")


def _projekt_name(code):
    """Liest den validierten Projektnamen aus medien/<code>/nico.json, falls der Ordner lokal existiert."""
    f = ROOT / "medien" / code / "nico.json"
    if not f.exists():
        return None
    try:
        name = json.loads(f.read_text(encoding="utf-8")).get("projekt")
    except (OSError, ValueError):
        return None
    if not name or "/" in name or "\\" in name or ".." in name:
        return None
    ordner = (PROJEKTE / name).resolve()
    return name if ordner.is_dir() and ordner.parent == PROJEKTE.resolve() else None


def _projekt_ordner(code):
    name = _projekt_name(code)
    return (PROJEKTE / name).resolve() if name else None


def _nach_supabase_spiegeln(code, frage, antwort, modus="rueckfrage", meta=None):
    """Best-Effort: spiegelt Desktop-Chat nach Supabase `nachrichten`, damit er auch am Handy sichtbar ist."""
    url, key = os.environ.get("SUPABASE_URL"), os.environ.get("SUPABASE_SECRET_KEY")
    if not url or not key or not frage or not antwort:
        return
    try:
        from supabase import create_client
        sb = create_client(url, key)
        res = sb.table("items").select("id,owner").eq("shortcode", code).limit(1).execute().data
        if not res:
            return
        it = res[0]
        sb.table("nachrichten").insert([
            {"owner": it["owner"], "item_id": it["id"], "rolle": "nico", "modus": modus,
             "text": frage, "status": "fertig"},
            {"owner": it["owner"], "item_id": it["id"], "rolle": "claude", "modus": modus,
             "text": antwort, "status": "fertig", "ergebnis_meta": meta},
        ]).execute()
    except Exception:
        pass  # offline oder kein App-Eintrag: Desktop-Chat bleibt lokal voll funktionsfähig


def _lauf(code, d, args, prompt, q, frage_text=""):
    """Eigener Thread: Claude bis zum Ende lesen und speichern – auch wenn das Fenster inzwischen zu ist."""
    live = _live[code]
    err = tempfile.TemporaryFile(mode="w+", encoding="utf-8", errors="replace")
    env = {k: v for k, v in os.environ.items() if not (k == "CLAUDE_CODE_OAUTH_TOKEN" and not v)}
    teile, block_offen, fehler = [], False, None

    def raus(e):
        if live["zuhoerer"]:
            q.put(e)

    try:
        p = subprocess.Popen(args, cwd=ROOT, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=err,
                             text=True, encoding="utf-8", errors="replace", env=env, creationflags=OHNE_FENSTER)
        live["prozess"] = p
        p.stdin.write(prompt)
        p.stdin.close()
        for zeile in p.stdout:
            try:
                e = json.loads(zeile)
            except ValueError:
                continue
            t = e.get("type")
            if t == "assistant":  # fertiger Werkzeug-Aufruf mit Eingabe: als sichtbaren Schritt melden
                for block in (e.get("message") or {}).get("content") or []:
                    if block.get("type") == "tool_use":
                        s = _schritt(block.get("name"), block.get("input") or {})
                        live["schritte"].append(s)
                        raus({"typ": "schritt", **s})
                        if s["notiz"]:
                            raus({"typ": "notiz"})
            elif t == "stream_event":
                ev = e.get("event") or {}
                if ev.get("type") == "content_block_start":
                    block = ev.get("content_block") or {}
                    if block.get("type") == "tool_use":
                        live["werkzeug"] = block.get("name")
                        raus({"typ": "werkzeug", "name": block.get("name")})
                    elif block.get("type") == "text" and teile and not block_offen:
                        teile.append("\n\n")
                        raus({"typ": "text", "text": "\n\n"})
                    block_offen = block.get("type") == "text"
                elif ev.get("type") == "content_block_delta" and (ev.get("delta") or {}).get("type") == "text_delta":
                    teile.append(ev["delta"]["text"])
                    live["text"] = "".join(teile)
                    live["werkzeug"] = None
                    raus({"typ": "text", "text": ev["delta"]["text"]})
                elif ev.get("type") == "content_block_stop":
                    block_offen = False
            elif t == "result" and e.get("is_error"):
                fehler = str(e.get("result") or e.get("subtype") or "Fehler")
        p.wait()
        if p.returncode and not fehler and not live["gestoppt"]:
            err.seek(0)
            fehler = err.read().strip()[-400:] or f"Claude beendet mit Code {p.returncode}"
    except Exception as ex:  # z. B. claude nicht gefunden
        fehler = str(ex)
    finally:
        err.close()
        antwort = "".join(teile).strip()
        if antwort or live["schritte"]:
            n = {"rolle": "claude", "text": antwort or "(abgebrochen)", "zeit": time.strftime("%Y-%m-%dT%H:%M:%S")}
            if live["schritte"]:
                n["schritte"] = [{k: s[k] for k in ("name", "text")} for s in live["schritte"]]
            d["nachrichten"].append(n)
            _speichern(code, d)
            if antwort and not live["gestoppt"]:
                threading.Thread(target=_nach_supabase_spiegeln, args=(code, frage_text, antwort), daemon=True).start()
        _live.pop(code, None)
        if fehler and not live["gestoppt"]:
            if "authenticat" in fehler.lower() or "login" in fehler.lower():
                fehler = "Claude-Anmeldung am PC fehlt oder ist abgelaufen (claude setup-token)."
            raus({"typ": "fehler", "text": fehler})
        raus({"typ": "fertig", "sitzung": d["sitzung"]})


def _lauf_umsetzen(code, projekt, notiz, text, q):
    """Delegiert Projekt-Umsetzung aus der Desktop-App an inbox_sync.projekt_umsetzen (selbe Git-Worktree-Logik)."""
    live = _live[code]

    def raus(e):
        if live["zuhoerer"]:
            q.put(e)

    try:
        import sys
        scripts_dir = str(ROOT / "scripts")
        if scripts_dir not in sys.path:
            sys.path.insert(0, scripts_dir)
        import inbox_sync
        live["werkzeug"] = "Umsetzen"
        raus({"typ": "werkzeug", "name": "Umsetzen"})
        antwort, meta = inbox_sync.projekt_umsetzen(code, projekt, ROOT / notiz if notiz else None, text)
        live["text"] = antwort
        raus({"typ": "text", "text": antwort})
        if meta:
            raus({"typ": "meta", "meta": meta})
        threading.Thread(
            target=_nach_supabase_spiegeln, args=(code, text, antwort, "umsetzen", meta), daemon=True
        ).start()
    except Exception as ex:
        raus({"typ": "fehler", "text": str(ex)})
    finally:
        _live.pop(code, None)
        raus({"typ": "fertig", "sitzung": laden(code).get("sitzung")})


def senden(code, text, notiz, modus="rueckfrage"):
    """Generator: schickt `text` an Claude und liefert Ereignisse {typ: text|werkzeug|meta|fertig|fehler, ...}."""
    if code in _live:
        yield {"typ": "fehler", "text": "Claude antwortet hier noch."}
        return
    if modus == "umsetzen":
        projekt = _projekt_name(code)
        if not projekt:
            yield {"typ": "fehler", "text": "Für diesen Fund ist kein Projekt am PC zugeordnet."}
            return
        q = queue.Queue()
        _live[code] = {"text": "", "werkzeug": "Umsetzen", "schritte": [], "prozess": None, "gestoppt": False, "zuhoerer": True}
        threading.Thread(target=_lauf_umsetzen, args=(code, projekt, notiz, text, q), daemon=True).start()
        try:
            while True:
                e = q.get()
                yield e
                if e["typ"] == "fertig":
                    return
        finally:
            if code in _live:
                _live[code]["zuhoerer"] = False
        return

    d = laden(code)
    weiter, vorspann = _sitzung_args(d, code, notiz)
    args = [_claude(), "-p", "--model", MODELL, "--output-format", "stream-json", "--verbose",
            "--include-partial-messages", "--permission-mode", "acceptEdits", "--allowedTools", *WERKZEUGE, *weiter]
    projekt_dir = _projekt_ordner(code)
    if projekt_dir:
        regel = "//" + projekt_dir.drive[0].lower() + projekt_dir.as_posix()[2:] + "/**"
        args += ["--add-dir", str(projekt_dir), "--disallowedTools", f"Edit({regel})"]
    d["nachrichten"].append({"rolle": "nico", "text": text, "zeit": time.strftime("%Y-%m-%dT%H:%M:%S")})
    _speichern(code, d)

    q = queue.Queue()
    _live[code] = {"text": "", "werkzeug": None, "schritte": [], "prozess": None, "gestoppt": False, "zuhoerer": True}
    threading.Thread(target=_lauf, args=(code, d, args, vorspann + text, q, text), daemon=True).start()
    try:
        while True:
            e = q.get()
            yield e
            if e["typ"] == "fertig":
                return
    finally:  # Fenster zu oder Verbindung weg: Claude läuft im Thread weiter und speichert
        if code in _live:
            _live[code]["zuhoerer"] = False


def stoppen(code):
    live = _live.get(code)
    if live and live["prozess"]:
        live["gestoppt"] = True
        live["prozess"].kill()
    return bool(live)


def loeschen(code):
    """Neues Gespräch: nur den Verlauf in der App vergessen; Claudes Protokoll bleibt erhalten."""
    if code in _live:
        return False
    (CHATS / f"{code}.json").unlink(missing_ok=True)
    return True


def laeuft_irgendwo():
    return bool(_live)


def im_terminal(code, notiz):
    """Öffnet das Gespräch in Claude Code im Terminal. Gibt es noch keinen eigenen Zweig, wird er dort angelegt."""
    d = laden(code)
    if not d["sitzung"] and not d["basis"]:
        return None
    weiter, vorspann = _sitzung_args(d, code, notiz)
    _speichern(code, d)  # ID merken, damit die App danach im selben Zweig weiterredet
    befehl = subprocess.list2cmdline([_claude(), *weiter])
    if shutil.which("wt"):
        subprocess.Popen(["wt", "-d", str(ROOT), "cmd", "/k", befehl])
    else:
        subprocess.Popen(f'start "Claude" /d "{ROOT}" cmd /k {befehl}', shell=True)
    return d["sitzung"]

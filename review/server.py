"""Review-Feed: lokale Web-App zum Durchscrollen aller Funde (Reel/Screenshot links, Bewertung rechts).

Start:  .venv/Scripts/python review/server.py      -> http://localhost:8765
Speichert Entscheidungen und Kommentare in daten/review.json.
Sprachnotizen werden lokal mit faster-whisper (GPU) transkribiert.
"""

import glob
import json
import os
import re
import subprocess
import sys
import threading
import time
import webbrowser
from pathlib import Path

import yaml
from fastapi import FastAPI, HTTPException, Request
from fastapi.responses import FileResponse, JSONResponse, StreamingResponse
from fastapi.staticfiles import StaticFiles

sys.path.insert(0, str(Path(__file__).resolve().parent))
import chat  # noqa: E402

ROOT = Path(__file__).resolve().parent.parent
WISSEN = ROOT / "wissen"
REVIEW_FILE = ROOT / "daten" / "review.json"
HERE = Path(__file__).resolve().parent
VORSCHAU = ROOT / "daten" / "vorschau"
PORT = int(os.environ.get("REVIEW_PORT", "8765"))

# Verhindert Intel-Fortran-Abbruchmeldungen beim Schließen des Fensters
os.environ.setdefault("FOR_DISABLE_CONSOLE_CTRL_HANDLER", "1")

# CUDA-DLLs aus der venv (siehe scripts/extract.py)
for _d in glob.glob(os.path.join(sys.prefix, "Lib", "site-packages", "nvidia", "*", "bin")):
    os.add_dll_directory(_d)
    os.environ["PATH"] = _d + os.pathsep + os.environ["PATH"]

app = FastAPI()
_lock = threading.Lock()
_whisper_lock = threading.Lock()
_whisper = None
_whisper_ready = threading.Event()

IMG_RE = re.compile(r"medien/(?:screenshots/originale|[A-Za-z0-9_-]+/frames)/[^)\s\"']+\.(?:jpg|jpeg|png|webp)", re.I)
SECTION_RE = re.compile(r"^## +(.+?)\s*$", re.M)


# ---------- Daten ----------

def load_review():
    if REVIEW_FILE.exists():
        return json.loads(REVIEW_FILE.read_text(encoding="utf-8"))
    return {}


def sections(body):
    """Markdown-Body in {Überschrift: Text} zerlegen."""
    parts = SECTION_RE.split(body)
    out = {"_intro": parts[0].strip()}
    for i in range(1, len(parts) - 1, 2):
        out[parts[i].strip()] = parts[i + 1].strip()
    return out


def note_to_item(p):
    text = p.read_text(encoding="utf-8")
    if not text.startswith("---"):
        return None
    _, fm, body = text.split("---", 2)
    meta = yaml.safe_load(fm) or {}
    code = str(meta.get("shortcode") or p.stem)
    secs = sections(body)
    kurz = ""
    m = re.search(r"\*\*Kurz:\*\*\s*(.+)", body)
    if m:
        kurz = m.group(1).strip()

    video = None
    if not code.startswith("ss-") and (ROOT / "medien" / code / "video.mp4").exists():
        video = f"/medien/{code}/video.mp4"
    quellen = meta.get("quelle") if isinstance(meta.get("quelle"), list) else []
    imgs = []
    for x in quellen + IMG_RE.findall(body):
        x = str(x).replace("\\", "/")
        x = x[x.index("medien/"):] if "medien/" in x else x
        if x.startswith("medien/") and (ROOT / x).exists() and "/" + x not in imgs:
            imgs.append("/" + x)
    if video:  # Reel: eigene Frames nur als Fallback, weitere Screenshots zusätzlich zeigen
        imgs = [i for i in imgs if "/frames/" not in i]
    elif not imgs and (ROOT / "medien" / code / "sheet.jpg").exists():
        imgs = [f"/medien/{code}/sheet.jpg"]

    # Bildpfade im Markdown auf Server-Pfade umbiegen
    body_web = re.sub(r"\((?:\.\./)+medien/", "(/medien/", body)
    return {
        "id": code,
        "pfad": p.relative_to(ROOT).as_posix(),
        "thema": p.relative_to(WISSEN).parts[0],
        "quelle_typ": "Screenshot" if code.startswith("ss-") else ("Reel" if video else "Post"),
        "titel": meta.get("titel") or p.stem,
        "url": meta.get("quelle") if isinstance(meta.get("quelle"), str) else None,
        "creator": meta.get("creator"),
        "gespeichert": str(meta.get("gespeichert") or ""),
        "collection": meta.get("collection") or [],
        "wert": str(meta.get("wert") or "?").upper(),
        "urteil": meta.get("urteil"),
        "substanz": meta.get("substanz"),
        "nutzen": meta.get("nutzen"), "machbar": meta.get("machbar"), "aktuell": meta.get("aktuell"),
        "verkauf": [meta["verkauf"]] if isinstance(meta.get("verkauf"), str) else (meta.get("verkauf") or []),
        "fazit": meta.get("fazit") or "",
        "kosten": meta.get("kosten"), "aufwand": meta.get("aufwand"),
        "links": meta.get("links") or [],
        "repos": meta.get("repos") or [],
        "tags": meta.get("tags") or [],
        "kurz": kurz,
        "hype_check": secs.get("Hype-Check", ""),
        "fuer_nico": secs.get("Für Nico", ""),
        "body": body_web.strip(),
        "video": video,
        "bilder": imgs,
    }


_notiz_cache: dict[Path, tuple] = {}  # Pfad -> (mtime, Eintrag): nur geänderte Notizen neu einlesen


def all_items():
    items = []
    for p in sorted(WISSEN.rglob("*.md")):
        if p.name == "INDEX.md":
            continue
        mtime = p.stat().st_mtime
        alt = _notiz_cache.get(p)
        if alt and alt[0] == mtime:
            it = alt[1]
        else:
            try:
                it = note_to_item(p)
            except Exception as e:  # kaputte Notiz nicht den ganzen Feed blockieren lassen
                print(f"Fehler in {p}: {e}")
                continue
            _notiz_cache[p] = (mtime, it)
        if it:
            items.append(it)
    order = {"A": 0, "B": 1, "C": 2}
    items.sort(key=lambda i: (order.get(i["wert"], 3), i["thema"], -(int(i["substanz"] or 0))))
    return items


# ---------- API ----------

@app.get("/api/items")
def api_items():
    return {"items": all_items(), "review": load_review(), "whisper_bereit": _whisper_ready.is_set()}


@app.post("/api/review/{item_id}")
async def api_review(item_id: str, request: Request):
    data = await request.json()
    allowed = {"entscheidung", "kommentar", "wert_neu"}
    with _lock:
        rv = load_review()
        entry = rv.get(item_id, {})
        entry.update({k: v for k, v in data.items() if k in allowed})
        entry["zeit"] = time.strftime("%Y-%m-%dT%H:%M:%S")
        rv[item_id] = entry
        REVIEW_FILE.write_text(json.dumps(rv, ensure_ascii=False, indent=2), encoding="utf-8")
    return entry


def _load_whisper():
    global _whisper
    from faster_whisper import WhisperModel
    try:
        _whisper = WhisperModel("large-v3-turbo", device="cuda", compute_type="float16")
    except Exception as e:
        print(f"Whisper GPU nicht verfügbar ({e}), nutze CPU")
        _whisper = WhisperModel("small", device="cpu", compute_type="int8")
    import numpy as np  # Aufwärmen, damit die erste Sprachnotiz nicht 8 s dauert
    list(_whisper.transcribe(np.zeros(16000, dtype=np.float32), language="de")[0])
    _whisper_ready.set()
    print("Whisper bereit")


@app.post("/api/transcribe")
async def api_transcribe(request: Request):
    import numpy as np
    audio_bytes = await request.body()
    if not audio_bytes:
        raise HTTPException(400, "keine Audiodaten")
    if not _whisper_ready.wait(timeout=120):
        raise HTTPException(503, "Whisper lädt noch")
    r = subprocess.run(["ffmpeg", "-loglevel", "error", "-i", "pipe:0", "-f", "f32le", "-ac", "1", "-ar", "16000", "-"],
                       input=audio_bytes, capture_output=True, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    if r.returncode != 0:
        raise HTTPException(400, "Audio nicht lesbar: " + r.stderr.decode(errors="replace")[-300:])
    audio = np.frombuffer(r.stdout, dtype=np.float32)
    t = time.time()
    with _whisper_lock:
        segs, _ = _whisper.transcribe(audio, language="de", vad_filter=True,
                                      initial_prompt="Claude, GitHub, Repo, Prompt, Skill, App, Reel, Webdesign, UI.")
        text = " ".join(s.text.strip() for s in segs).strip()
    return JSONResponse({"text": text, "sekunden": round(time.time() - t, 2)})


@app.get("/")
def index():
    return FileResponse(HERE / "index.html", headers={"Cache-Control": "no-store"})


# ---------- Desktop-App: Funde ansehen und mit Claude weiterreden ----------

@app.get("/app")
def desktop_app():
    return FileResponse(HERE / "app.html", headers={"Cache-Control": "no-store"})


def _json(p):
    try:
        return json.loads(p.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None


def _vorschau(it):
    """Kleines Vorschaubild für die Liste (aus einem Frame bzw. dem ersten Bild), zwischengespeichert."""
    code = it["id"]
    frames = sorted((ROOT / "medien" / code / "frames").glob("*.jpg"))
    quelle = frames[len(frames) // 3] if frames else (ROOT / it["bilder"][0].lstrip("/") if it["bilder"] else None)
    if not quelle or not quelle.exists():
        return None
    ziel = VORSCHAU / f"{code}.jpg"
    if not ziel.exists() or ziel.stat().st_mtime < quelle.stat().st_mtime:
        try:
            from PIL import Image
            VORSCHAU.mkdir(parents=True, exist_ok=True)
            with Image.open(quelle) as im:
                im = im.convert("RGB")
                im.thumbnail((120, 160))
                im.save(ziel, quality=80)
        except Exception:
            return None
    return f"/vorschau/{code}.jpg?v={int(ziel.stat().st_mtime)}"


def _frage(nico):
    """Was Nico in der App zum Reel gesagt oder geschrieben hat."""
    teile = [nico.get("notiz_text") or ""] + [s.get("transkript") or "" for s in nico.get("sprachnotizen") or []]
    return "\n\n".join(t.strip() for t in teile if t and t.strip())


@app.get("/api/app/funde")
def api_funde():
    funde = []
    for it in all_items():
        code = it["id"]
        nico = _json(ROOT / "medien" / code / "nico.json") or {}
        projekt = nico.get("projekt")
        check = _json(ROOT / "daten" / "projekt_checks" / f"{code}--{projekt}.json") if projekt else None
        notiz = ROOT / it["pfad"]
        funde.append({
            **{k: it[k] for k in ("id", "pfad", "thema", "quelle_typ", "titel", "url", "creator", "gespeichert", "wert",
                                  "urteil", "substanz", "nutzen", "machbar", "aktuell", "verkauf", "fazit", "kosten",
                                  "aufwand", "links", "repos", "body", "video", "bilder")},
            "absicht": nico.get("absicht"), "analyse_modus": nico.get("analyse_modus") or "beides",
            "projekt": projekt, "projekt_check": check, "frage": _frage(nico),
            "aus_app": bool(nico), "chat": (ROOT / "daten" / "chats" / f"{code}.json").exists(),
            "vorschau": _vorschau(it), "geaendert": notiz.stat().st_mtime,
        })
    for f in funde:  # „unbekannt“ o. ä. nicht vor echte Daten sortieren
        if not re.match(r"\d{4}-\d\d-\d\d", f["gespeichert"]):
            f["gespeichert"] = ""
    funde.sort(key=lambda f: (f["gespeichert"], f["geaendert"]), reverse=True)
    return {"funde": funde, "review": load_review()}


def _notiz(fund_id):
    return next((i["pfad"] for i in all_items() if i["id"] == fund_id), None)


@app.get("/api/app/chat/{fund_id}")
def api_chat(fund_id: str):
    return chat.laden(fund_id)


@app.post("/api/app/chat/{fund_id}")
async def api_chat_senden(fund_id: str, request: Request):
    data = await request.json()
    text = (data.get("text") or "").strip()
    modus = data.get("modus") or "rueckfrage"
    if modus not in ("rueckfrage", "umsetzen"):
        modus = "rueckfrage"
    pfad = _notiz(fund_id)
    if not text or not pfad:
        raise HTTPException(400, "Text oder Fund fehlt")
    zeilen = (json.dumps(e, ensure_ascii=False) + "\n" for e in chat.senden(fund_id, text, pfad, modus=modus))
    return StreamingResponse(zeilen, media_type="application/x-ndjson", headers={"Cache-Control": "no-store"})


@app.delete("/api/app/chat/{fund_id}")
def api_chat_loeschen(fund_id: str):
    if not chat.loeschen(fund_id):
        raise HTTPException(409, "Claude antwortet gerade noch")
    return {"ok": True}


@app.post("/api/app/chat/{fund_id}/stopp")
def api_chat_stopp(fund_id: str):
    return {"gestoppt": chat.stoppen(fund_id)}


@app.post("/api/app/terminal/{fund_id}")
def api_terminal(fund_id: str):
    sid = chat.im_terminal(fund_id, _notiz(fund_id))
    if not sid:
        raise HTTPException(404, "Zu diesem Fund gibt es noch keine Claude-Sitzung")
    return {"sitzung": sid}


def code_stand():
    """Stand des Server-Codes; der Starter vergleicht ihn, um einen veralteten Server zu ersetzen."""
    return int(max((HERE / n).stat().st_mtime for n in ("server.py", "chat.py")))


STAND = code_stand()


@app.get("/api/app/ping")
def api_ping():
    return {"ok": True, "stand": STAND, "chat_laeuft": chat.laeuft_irgendwo()}


@app.post("/api/app/beenden")
def api_beenden():
    if chat.laeuft_irgendwo():
        raise HTTPException(409, "Claude antwortet gerade noch")
    threading.Timer(0.3, lambda: os._exit(0)).start()
    return {"ok": True}


# Von der Desktop-App gestartet (--auto-stop): Server beendet sich, wenn das Fenster länger zu ist
_zuletzt = time.time()


@app.middleware("http")
async def _merken(request: Request, call_next):
    global _zuletzt
    _zuletzt = time.time()
    return await call_next(request)


_zu = 0.0  # Zeitpunkt, an dem ein App-Fenster geschlossen wurde


@app.post("/api/app/zu")
def api_zu():
    """Fenster geschlossen (sendBeacon). Kommt danach nichts mehr, beendet _auto_stop den Server."""
    global _zu
    _zu = time.time()
    return {"ok": True}


def _auto_stop(minuten=15, nach_zu=75):
    """Beendet den Server, wenn er nicht mehr gebraucht wird – nie, solange Claude antwortet.
    Nach dem Schließen des Fensters schon nach 75 s (länger als der 60-s-Ping, damit ein zweites
    offenes Fenster oder ein Neuladen ihn am Leben hält), sonst nach 15 Min. ohne Anfrage."""
    while True:
        time.sleep(5)
        jetzt = time.time()
        zu_und_still = _zu and _zuletzt <= _zu and jetzt - _zu > nach_zu
        if (zu_und_still or jetzt - _zuletzt > minuten * 60) and not chat.laeuft_irgendwo():
            os._exit(0)


app.mount("/static", StaticFiles(directory=HERE), name="static")
VORSCHAU.mkdir(parents=True, exist_ok=True)
app.mount("/vorschau", StaticFiles(directory=VORSCHAU), name="vorschau")
app.mount("/medien", StaticFiles(directory=ROOT / "medien"), name="medien")


if __name__ == "__main__":
    import uvicorn
    threading.Thread(target=_load_whisper, daemon=True).start()
    if "--auto-stop" in sys.argv:
        threading.Thread(target=_auto_stop, daemon=True).start()
    if "--no-browser" not in sys.argv:
        seite = "app" if "--app" in sys.argv else ""
        threading.Timer(1.5, lambda: webbrowser.open(f"http://localhost:{PORT}/{seite}")).start()
    print(f"Review-Feed: http://localhost:{PORT}")
    uvicorn.run(app, host="127.0.0.1", port=PORT, log_level="warning")

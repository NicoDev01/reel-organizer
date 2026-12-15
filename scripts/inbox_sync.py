"""Abgleich Supabase-Inbox (Android-App) -> lokale Pipeline -> Ergebnis zurück.

Ablauf pro Lauf:
  1. Neue Beiträge (status=neu), geänderte Notizen und hängengebliebene (in_arbeit) bestimmen
  2. Sprachnotizen laden und mit faster-whisper transkribieren
  3. Einträge in daten/saved_items.json + Kontext in medien/<shortcode>/nico.json
  4. extract.py für noch nicht extrahierte Beiträge
  5. Review-Entscheidungen aus der App nach daten/review.json
  6. Auswertung per `claude -p "/reel-inbox app ..."` (abschaltbar: AUTO_AUSWERTEN=0 in .env)
  7. Ergebnis (Titel, Wert, Fazit ...) aus den Notizen zurück nach Supabase, build_index.py

Aufruf:
    .venv/Scripts/python scripts/inbox_sync.py [--auftraege ID ...] [--ohne-auswertung]
"""

import argparse
import datetime as dt
import json
import msvcrt
import os
import re
import shutil
import subprocess
import sys
import threading
import time
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))
sys.stdout.reconfigure(encoding="utf-8", errors="replace")

from dotenv import load_dotenv  # noqa: E402

load_dotenv(ROOT / ".env")

import yaml  # noqa: E402
from supabase import create_client  # noqa: E402

PY = ROOT / ".venv" / "Scripts" / "python.exe"
DATEN = ROOT / "daten"
MEDIEN = ROOT / "medien"
WISSEN = ROOT / "wissen"
ITEMS_FILE = DATEN / "saved_items.json"
REVIEW_FILE = DATEN / "review.json"
LOG = DATEN / "inbox.log"
CLAUDE_LOG = DATEN / "inbox_claude.log"
OHNE_FENSTER = subprocess.CREATE_NO_WINDOW
PROJEKTE = Path(os.environ.get("PROJEKTE_ORDNER") or ROOT.parent)  # Desktop/Projekte
CHECKS = DATEN / "projekt_checks"
MODELL = os.environ.get("CLAUDE_MODELL") or "claude-sonnet-5-5"


def _ordner_aktivitaet(d):
    """Neueste Änderungszeit im Ordner inkl. direkter Unterordner/Dateien (Windows ändert Root-mtime bei tieferen Edits nicht)."""
    best = d.stat().st_mtime
    try:
        for child in d.iterdir():
            if child.name.startswith(".") or child.name in ("node_modules", ".venv", "__pycache__", "build"):
                continue
            try:
                t = child.stat().st_mtime
                if t > best:
                    best = t
            except OSError:
                continue
    except OSError:
        pass
    return best


def projekte_liste():
    """Projektordner, die die App zur Auswahl anbietet (inkl. Reel-Organizer), zuletzt bearbeitete zuerst."""
    ordner = [d for d in PROJEKTE.iterdir() if d.is_dir() and not d.name.startswith(".")]
    return [d.name for d in sorted(ordner, key=_ordner_aktivitaet, reverse=True)]


def log(*a):
    line = f"{dt.datetime.now():%Y-%m-%d %H:%M:%S} " + " ".join(str(x) for x in a)
    print(line, flush=True)
    with LOG.open("a", encoding="utf-8") as f:
        f.write(line + "\n")


def jetzt():
    return dt.datetime.now(dt.timezone.utc).isoformat()


def ts(s):
    """ISO-Zeit als zeitzonenbewusstes datetime (ohne Zone = lokale Zeit, wie in review.json)."""
    if not s:
        return None
    d = dt.datetime.fromisoformat(s)
    return d if d.tzinfo else d.astimezone()


def client():
    return create_client(os.environ["SUPABASE_URL"], os.environ["SUPABASE_SECRET_KEY"])


# ---------- Notizen ----------

def notizen_nach_shortcode():
    out = {}
    for p in WISSEN.rglob("*.md"):
        if p.name == "INDEX.md":
            continue
        text = p.read_text(encoding="utf-8")
        if not text.startswith("---"):
            continue
        try:
            meta = yaml.safe_load(text.split("---", 2)[1]) or {}
        except yaml.YAMLError:
            continue
        if meta.get("shortcode"):
            out[str(meta["shortcode"])] = (p, meta)
    return out


def analyse_text(pfad):
    """Notiztext ohne Frontmatter, Titelzeile und Belege (Bilder liegen nur am PC) – für die Analyse in der App."""
    text = pfad.read_text(encoding="utf-8").split("---", 2)[2]
    text = re.split(r"^## Belege\s*$", text, flags=re.M)[0]
    text = re.sub(r"^# .*\n", "", text.strip() + "\n", count=1)
    return re.sub(r"!\[[^\]]*\]\([^)]*\)", "", text).strip()


def ergebnis(pfad, meta, projekt=None, video=None):
    check = CHECKS / f"{meta.get('shortcode')}--{projekt}.json"
    return {
        "projekt_check": json.loads(check.read_text(encoding="utf-8")) if projekt and check.exists() else None,
        "analyse": analyse_text(pfad),
        "video": video,
        "titel": meta.get("titel"),
        "wert": str(meta.get("wert") or "").upper() or None,
        "urteil": meta.get("urteil"),
        "kategorie": meta.get("kategorie"),
        "fazit": meta.get("fazit"),
        "substanz": meta.get("substanz"),
        "status": meta.get("status"),
        "pfad": pfad.relative_to(ROOT).as_posix(),
    }


# ---------- Sprachnotizen ----------

_whisper = None


def transkribieren(datei):
    global _whisper
    import extract  # setzt CUDA-DLL-Pfade, liefert load_audio
    from faster_whisper import WhisperModel
    if _whisper is None:
        try:
            _whisper = WhisperModel(extract.WHISPER_MODEL, device="cuda", compute_type="float16")
        except Exception as e:
            log(f"  Whisper GPU nicht verfügbar ({e}), nutze CPU")
            _whisper = WhisperModel("small", device="cpu", compute_type="int8")
    audio = extract.load_audio(datei)
    if audio.size == 0:
        return ""
    segs, _ = _whisper.transcribe(audio, language="de", vad_filter=True)
    return " ".join(s.text.strip() for s in segs).strip()


def sprachnotizen_verarbeiten(sb, voices, code_von_item):
    for v in voices:
        if v.get("transkript") is not None:
            continue
        code = code_von_item.get(v["item_id"])
        if not code:
            continue
        ziel = MEDIEN / code / "notizen" / f"{v['id']}.m4a"
        if not ziel.exists():
            ziel.parent.mkdir(parents=True, exist_ok=True)
            ziel.write_bytes(sb.storage.from_("voice").download(v["pfad"]))
        text = transkribieren(ziel)
        log(f"  Sprachnotiz {code}: {text[:80]!r}")
        sb.table("sprachnotizen").update({"transkript": text, "transkribiert_am": jetzt()}).eq("id", v["id"]).execute()
        v["transkript"] = text


# ---------- Video für die App ----------

def video_hochladen(sb, code, owner):
    """Verkleinert video.mp4 (max. 960 px hoch, ~2–4 MB) und legt es im privaten Bucket `videos` ab.
    Die fertige Datei video_app.mp4 dient zugleich als Merker, dass der Upload schon erledigt ist."""
    quelle, klein = MEDIEN / code / "video.mp4", MEDIEN / code / "video_app.mp4"
    pfad = f"{owner}/{code}.mp4"
    if klein.exists():
        return pfad
    if not quelle.exists():
        return None
    tmp = klein.with_suffix(".tmp.mp4")
    try:
        subprocess.run(
            ["ffmpeg", "-loglevel", "error", "-y", "-i", str(quelle), "-vf", "scale=-2:'min(960,ih)'",
             "-c:v", "libx264", "-crf", "28", "-preset", "medium", "-c:a", "aac", "-b:a", "96k",
             "-movflags", "+faststart", str(tmp)],
            check=True, capture_output=True, creationflags=OHNE_FENSTER,
        )
        sb.storage.from_("videos").upload(pfad, tmp.read_bytes(), {"content-type": "video/mp4", "upsert": "true"})
        tmp.replace(klein)
        log(f"  Video {code} hochgeladen ({klein.stat().st_size / 1e6:.1f} MB)")
        return pfad
    except Exception as e:
        log(f"  Video {code} nicht hochgeladen: {e}")
        tmp.unlink(missing_ok=True)
        return None


def verwaiste_videos_loeschen(sb, alle_items):
    """Entfernt Videos aus dem Supabase-Bucket `videos`, deren Beitrag aus der App-Inbox gelöscht wurde."""
    owner = os.environ.get("SUPABASE_USER_ID") or next((i["owner"] for i in alle_items if i.get("owner")), None)
    if not owner:
        return
    aktiv = {i["shortcode"] for i in alle_items}
    dateien = []
    offset = 0
    try:
        while True:
            teil = sb.storage.from_("videos").list(owner, {"limit": 1000, "offset": offset}) or []
            dateien.extend(teil)
            if len(teil) < 1000:
                break
            offset += len(teil)
    except Exception as e:
        log(f"  Video-Aufräumen übersprungen: {e}")
        return
    weg = []
    for d in dateien:
        name = d.get("name") or ""
        if not name.endswith(".mp4"):
            continue
        code = name[:-4]
        if code and code not in aktiv:
            weg.append((code, f"{owner}/{name}"))
    if not weg:
        return
    try:
        sb.storage.from_("videos").remove([pfad for _, pfad in weg])
        for code, _ in weg:
            # Upload-Merker löschen, damit ein später erneut geteiltes Reel sein Video wieder hochlädt
            (MEDIEN / code / "video_app.mp4").unlink(missing_ok=True)
        log(f"  Verwaiste App-Videos entfernt: {' '.join(c for c, _ in weg)}")
    except Exception as e:
        log(f"  Verwaiste App-Videos nicht entfernt: {e}")


def vorab_melden(sb, it):
    """Gleich nach dem Download: Video und Beschreibung des Creators in die App, die Bewertung folgt später.
    Ein schon vorhandenes Ergebnis (erneute Auswertung) bleibt stehen, nur das Video wird ergänzt."""
    c = it["shortcode"]
    video = video_hochladen(sb, c, it["owner"])
    if not video:
        return
    alt = it.get("ergebnis") or {}
    if alt.get("titel"):
        if alt.get("video") != video:
            sb.table("items").update({"ergebnis": {**alt, "video": video}}).eq("shortcode", c).execute()
        return
    info = MEDIEN / c / "video.info.json"
    caption = json.loads(info.read_text(encoding="utf-8")).get("description", "").strip() if info.exists() else ""
    vorab = {"video": video, "analyse": f"## Beschreibung des Creators\n\n{caption}" if caption else None}
    sb.table("items").update({"ergebnis": vorab}).eq("shortcode", c).execute()
    log(f"  {c}: Video vorab an die App")


# ---------- lokale Dateien ----------

def kontext_schreiben(it, voices):
    code = it["shortcode"]
    d = MEDIEN / code
    d.mkdir(parents=True, exist_ok=True)
    kontext = {
        "url": it["url"],
        "quelle": it["quelle"],
        "geteilt_am": it["geteilt_am"],
        "absicht": it.get("absicht"),
        "kategorie_hinweis": it.get("kategorie_hinweis"),
        "notiz_text": it.get("notiz_text"),
        "projekt": it.get("projekt"),
        "analyse_modus": it.get("analyse_modus") or "beides",
        "sprachnotizen": [
            {"aufgenommen_am": v["aufgenommen_am"], "dauer_s": v.get("dauer_s"), "transkript": v.get("transkript"),
             "datei": f"medien/{code}/notizen/{v['id']}.m4a"}
            for v in sorted(voices, key=lambda x: x["aufgenommen_am"])
        ],
    }
    (d / "nico.json").write_text(json.dumps(kontext, ensure_ascii=False, indent=2), encoding="utf-8")
    return kontext


def saved_items_ergaenzen(app_items, kontexte):
    items = json.loads(ITEMS_FILE.read_text(encoding="utf-8")) if ITEMS_FILE.exists() else []
    nach_code = {i["shortcode"]: i for i in items}
    for it in app_items:
        k = kontexte[it["shortcode"]]
        app = {"quelle": "app", "plattform": it["quelle"], "absicht": k["absicht"],
               "analyse_modus": k["analyse_modus"],
               "notiz": k["notiz_text"], "sprachnotizen": [v["transkript"] for v in k["sprachnotizen"] if v["transkript"]]}
        if it["shortcode"] in nach_code:
            nach_code[it["shortcode"]].update(app)
            continue
        neu = {
            "url": it["url"], "caption": "", "title": "", "hashtags": [], "owner": None,
            "saved_at": it["geteilt_am"],
            "collections": [it["kategorie_hinweis"]] if it.get("kategorie_hinweis") else [],
            "shortcode": it["shortcode"], "posted_at": None, "type": "reel", "status": "neu", **app,
        }
        items.append(neu)
        nach_code[it["shortcode"]] = neu
    ITEMS_FILE.write_text(json.dumps(items, ensure_ascii=False, indent=2), encoding="utf-8")


def muss_extrahieren(code, modus="beides"):
    """True, wenn noch kein gültiges extract.json existiert oder der gewählte Modus noch fehlt."""
    if download_fehler(code):
        return True
    try:
        data = json.loads((MEDIEN / code / "extract.json").read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return True
    alt = data.get("analyse_modus") or "beides"
    return not (alt == "beides" or alt == (modus or "beides"))


def extrahieren(codes, video_da, nebenbei=None, modi=None):
    """Startet extract.py und ruft video_da(code) auf, sobald das Video eines Beitrags heruntergeladen ist –
    noch während Frames, Transkript und OCR laufen (yt-dlp legt video.mp4 erst fertig zusammengesetzt an).
    nebenbei() läuft parallel in einem Thread (Sprachnotizen: der Whisper-Kaltstart fällt in die Download-Zeit)."""
    offen = [c for c in codes if muss_extrahieren(c, (modi or {}).get(c) or "beides")]
    gemeldet = set()

    def sicher():
        try:
            nebenbei()
        except Exception as e:
            log(f"  Sprachnotizen fehlgeschlagen: {e}")

    faden = threading.Thread(target=sicher) if nebenbei else None
    if faden:
        faden.start()

    def neue_videos():
        for c in codes:
            if c not in gemeldet and (MEDIEN / c / "video.mp4").exists():
                gemeldet.add(c)
                video_da(c)

    if offen:
        log(f"extract.py für {len(offen)}: {' '.join(offen)}")
        ausgabe = DATEN / ".extract_ausgabe.log"
        with ausgabe.open("w", encoding="utf-8") as f:
            p = subprocess.Popen([str(PY), "scripts/extract.py", "--nur", *offen], cwd=ROOT, stdout=f,
                                 stderr=subprocess.STDOUT, creationflags=OHNE_FENSTER)
            while p.poll() is None:
                neue_videos()
                time.sleep(2)
        for line in ausgabe.read_text(encoding="utf-8", errors="replace").splitlines():
            if "[RapidOCR]" not in line:  # Modell-Ladezeilen, ohne Aussagekraft
                log("  | " + line)
    neue_videos()
    if faden:
        faden.join()


def download_fehler(code):
    ex = MEDIEN / code / "extract.json"
    if not ex.exists():
        return "extract.py hat nichts erzeugt"
    data = json.loads(ex.read_text(encoding="utf-8"))
    if data.get("download_ok"):
        return None
    err = MEDIEN / code / "download_error.txt"
    letzte = err.read_text(encoding="utf-8").strip().splitlines()[-1:] if err.exists() else []
    roh = letzte[0] if letzte else ""
    bekannt = [
        ("empty media response", "Beitrag nicht abrufbar (privat, gelöscht oder Instagram blockt)"),
        ("login required", "Beitrag nur mit Instagram-Login abrufbar"),
        ("certain audiences", "Instagram zeigt dieses Reel nur angemeldet (Altersgrenze o. Ä.); "
                              "der PC lädt ohne Login, „Erneut versuchen“ hilft hier nicht"),
        ("Unsupported URL", "Link wird vom Downloader nicht unterstützt"),
        ("Video unavailable", "Video nicht verfügbar"),
        ("HTTP Error 429", "Zu viele Anfragen, später erneut versuchen"),
    ]
    for muster, text in bekannt:
        if muster.lower() in roh.lower():
            return f"Download fehlgeschlagen: {text}"
    # Sonst nur den ersten Satz der Meldung, ohne "ERROR: [Extractor] id:"-Präfix
    kurz = re.sub(r"^ERROR:\s*(\[[^\]]+\]\s*)?[^:]*:\s*", "", roh).split(". ")[0][:160]
    return "Download fehlgeschlagen" + (f": {kurz}" if kurz else "")


def reviews_uebernehmen(items):
    review = json.loads(REVIEW_FILE.read_text(encoding="utf-8")) if REVIEW_FILE.exists() else {}
    neu = []
    for it in items:
        if not it.get("review_am") or not (it.get("entscheidung") or it.get("wert_neu")):
            continue
        alt = review.get(it["shortcode"], {})
        if alt.get("zeit") and ts(alt["zeit"]) >= ts(it["review_am"]):
            continue
        eintrag = {**alt, "zeit": it["review_am"], "quelle": "app"}
        eintrag.setdefault("kommentar", "")
        for k in ("entscheidung", "wert_neu"):
            if it.get(k):
                eintrag[k] = it[k]
        review[it["shortcode"]] = eintrag
        neu.append(it["shortcode"])
    if neu:
        REVIEW_FILE.write_text(json.dumps(review, ensure_ascii=False, indent=2), encoding="utf-8")
        log(f"Review aus der App übernommen: {' '.join(neu)}")
    return neu


def claude_pfad():
    return shutil.which("claude") or str(Path.home() / ".local" / "bin" / "claude.exe")


def sitzungen_merken(codes, sitzung):
    """daten/sitzungen.json: {shortcode: Claude-Sitzung der letzten Auswertung} (für den Chat in der Desktop-App)."""
    f = DATEN / "sitzungen.json"
    alle = json.loads(f.read_text(encoding="utf-8")) if f.exists() else {}
    alle.update({c: sitzung for c in codes})
    f.write_text(json.dumps(alle, ensure_ascii=False, indent=2), encoding="utf-8")


def auswerten(codes, reviews, projekte=()):
    """Ein Claude-Lauf für Bewertung und (falls gewählt) Projekt-Check. Projektordner sind nur lesbar freigegeben."""
    teile = ["/reel-inbox app", *codes]
    if reviews:
        teile += ["review", *reviews]
    prompt = " ".join(teile)
    cmd = [claude_pfad(), "-p", prompt, "--model", MODELL, "--permission-mode", "acceptEdits",
           "--allowedTools", "Read", "Write", "Edit", "Glob", "Grep", "WebSearch", "WebFetch", "Task", "Agent",
           "Bash(.venv/Scripts/python:*)", "Bash(.venv/Scripts/python.exe:*)", "Bash(ls:*)"]
    for p in sorted(set(projekte)):
        ordner = (PROJEKTE / p).resolve()
        # Windows-Pfade werden als POSIX verglichen: C:\x -> //c/x/**; Edit-Regeln gelten auch für Write
        regel = "//" + ordner.drive[0].lower() + ordner.as_posix()[2:] + "/**"
        cmd += ["--add-dir", str(ordner), "--disallowedTools", f"Edit({regel})"]
    # Feste Sitzungs-ID, damit die Desktop-App das Gespräch zu jedem Fund später fortsetzen kann
    sitzung = str(uuid.uuid4())
    cmd += ["--session-id", sitzung]
    log(f"Auswertung: {prompt} (Sitzung {sitzung})")
    with CLAUDE_LOG.open("a", encoding="utf-8") as f:
        f.write(f"\n===== {dt.datetime.now():%Y-%m-%d %H:%M:%S} {prompt}\n")
        f.flush()
        env = {k: v for k, v in os.environ.items() if not (k == "CLAUDE_CODE_OAUTH_TOKEN" and not v)}
        r = subprocess.run(cmd, cwd=ROOT, stdout=f, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL,
                           timeout=90 * 60, creationflags=OHNE_FENSTER, env=env)
    log(f"Auswertung beendet (Exit {r.returncode}), Protokoll: {CLAUDE_LOG.relative_to(ROOT)}")
    if codes:
        sitzungen_merken(codes, sitzung)
    ende = CLAUDE_LOG.read_text(encoding="utf-8", errors="replace")[-600:]
    if "authenticat" in ende.lower() or "login" in ende.lower():
        return False, "Claude-Anmeldung am PC fehlt/abgelaufen: `claude setup-token` ausführen, Token als CLAUDE_CODE_OAUTH_TOKEN in .env"
    return r.returncode == 0, None


# ---------- Projekt-Check ----------

CHECK_SCHEMA = {
    "type": "object",
    "properties": {
        "passt": {"type": "string", "enum": ["ja", "teilweise", "nein"]},
        "kurz": {"type": "string", "description": "Ein einfacher Satz fürs Handy, max. 120 Zeichen"},
        "bericht": {"type": "string", "description": "Markdown, max. 4-5 kurze Stichpunkte (ca. 8 Zeilen), einfache Sprache"},
    },
    "required": ["passt", "kurz", "bericht"],
}


def projekt_fehler_speichern(code, projekt, kurz):
    erg = {"projekt": projekt, "passt": "fehler", "kurz": kurz[:200]}
    CHECKS.mkdir(exist_ok=True)
    (CHECKS / f"{code}--{projekt}.json").write_text(json.dumps(erg, ensure_ascii=False, indent=2), encoding="utf-8")
    return erg


def projekt_pruefen(code, projekt, notiz):
    """Prüft einen Fund gegen einen Projektordner. Nur lesen: claude darf im Projekt nichts ändern."""
    ordner = PROJEKTE / projekt
    if projekt not in projekte_liste():
        return projekt_fehler_speichern(code, projekt, f"Projektordner „{projekt}“ gibt es am PC nicht")
    prompt = f"""Prüfe einen Fund aus Nicos Reel-Inbox gegen sein Projekt „{projekt}“ (aktueller Ordner).

Fund (bereits kritisch ausgewertet): {notiz}
Rohdaten des Reels: {MEDIEN / code / 'extract.json'}
Warum Nico es gespeichert hat: {MEDIEN / code / 'nico.json'}

1. Verstehe das Projekt: README, CLAUDE.md, Abhängigkeiten (package.json, requirements, build.gradle …),
   Ordnerstruktur, aktueller Stand, Stack, was schon genutzt wird.
2. Prüfe konkret am echten Projekt: Löst es dort ein echtes Problem oder spart Zeit? Gibt es im Projekt schon
   etwas Gleichwertiges? Passt es zum Stack? Aufwand, Kosten, Risiken. Streng, im Zweifel „nein“.
3. Nur lesen. Nichts ändern, nichts installieren, nichts ausführen.

Antworte knapp und in einfacher Sprache:
- `kurz`: ein klarer Satz fürs Handy (max. 120 Zeichen), ohne „Ja/Nein“ am Anfang, konkret statt allgemein.
- `bericht`: höchstens 4–5 kurze Stichpunkte (ca. 8 Zeilen): wo im Projekt es ansetzt, Nutzen, größter Haken, nächster Schritt."""
    cmd = [claude_pfad(), "-p", prompt, "--model", MODELL, "--add-dir", str(ROOT), "--output-format", "json",
           "--json-schema", json.dumps(CHECK_SCHEMA), "--allowedTools", "Read", "Glob", "Grep", "WebSearch", "WebFetch"]
    log(f"Projekt-Check: {code} gegen {projekt}")
    env = {k: v for k, v in os.environ.items() if not (k == "CLAUDE_CODE_OAUTH_TOKEN" and not v)}
    try:
        r = subprocess.run(cmd, cwd=ordner, capture_output=True, text=True, encoding="utf-8", errors="replace",
                           stdin=subprocess.DEVNULL, timeout=30 * 60, creationflags=OHNE_FENSTER, env=env)
        with CLAUDE_LOG.open("a", encoding="utf-8") as f:
            f.write(f"\n===== {dt.datetime.now():%Y-%m-%d %H:%M:%S} Projekt-Check {code} {projekt}\n"
                    f"{r.stdout[-4000:]}\n{r.stderr[-2000:]}\n")
        aus = json.loads(r.stdout)
        daten = aus.get("structured_output") or json.loads(aus.get("result") or "{}")
        if daten.get("passt") not in ("ja", "teilweise", "nein"):
            raise ValueError(f"Ungültiges passt-Feld: {daten.get('passt')!r}")
    except Exception as e:
        log(f"  Projekt-Check fehlgeschlagen: {e}")
        return projekt_fehler_speichern(code, projekt, "Projekt-Check fehlgeschlagen, siehe daten/inbox_claude.log")
    return projekt_speichern(code, projekt, notiz, daten)


def projekt_aus_auswertung(code, projekt):
    """Projekt-Check, den der gemeinsame Claude-Lauf nach medien/<code>/projekt_check.json geschrieben hat."""
    f = MEDIEN / code / "projekt_check.json"
    try:
        daten = json.loads(f.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None
    if daten.get("passt") not in ("ja", "teilweise", "nein") or not daten.get("kurz"):
        return None
    return daten if daten.get("projekt", projekt) == projekt else None


def projekt_speichern(code, projekt, notiz, daten):
    erg = {"projekt": projekt, "passt": daten.get("passt"), "kurz": (daten.get("kurz") or "")[:200]}
    CHECKS.mkdir(exist_ok=True)
    (CHECKS / f"{code}--{projekt}.json").write_text(json.dumps(erg, ensure_ascii=False, indent=2), encoding="utf-8")
    abschnitt_setzen(notiz, f"Projekt-Check: {projekt}",
                     f"**Passt: {erg['passt']}** – {erg['kurz']}\n\n{daten.get('bericht', '').strip()}")
    log(f"  {projekt}: {erg['passt']} – {erg['kurz']}")
    return erg


def abschnitt_setzen(pfad, titel, inhalt):
    """Ersetzt den Abschnitt `## titel` in der Notiz oder fügt ihn vor `## Belege` ein."""
    text = pfad.read_text(encoding="utf-8")
    block = f"## {titel}\n\n{inhalt}\n\n"
    m = re.search(rf"^## {re.escape(titel)}\n.*?(?=^## |\Z)", text, flags=re.S | re.M)
    if m:
        text = text[:m.start()] + block + text[m.end():]
    elif (b := re.search(r"^## Belege", text, flags=re.M)):
        text = text[:b.start()] + block + text[b.start():]
    else:
        text = text.rstrip() + "\n\n" + block
    pfad.write_text(text, encoding="utf-8")


# ---------- Antworten & Projekt-Umsetzung aus der App ----------

WORKTREES = DATEN / "worktrees"


def _claude_json_ausgabe(stdout, stderr, returncode):
    """Liest die Text-Antwort aus `claude -p --output-format json`."""
    try:
        aus = json.loads(stdout)
    except ValueError:
        aus = None
    if isinstance(aus, dict):
        if aus.get("is_error"):
            raise RuntimeError(str(aus.get("result") or aus.get("subtype") or "Claude-Fehler"))
        text = str(aus.get("result") or "").strip()
        if text:
            return text
    if returncode:
        msg = (stderr or stdout or "").strip()[-400:]
        if "authenticat" in msg.lower() or "login" in msg.lower():
            raise RuntimeError("Claude-Anmeldung am PC fehlt/abgelaufen (claude setup-token)")
        raise RuntimeError(msg or f"Claude beendet mit Code {returncode}")
    return (stdout or "").strip()


def _chat_modul():
    pfad = str(ROOT / "review")
    if pfad not in sys.path:
        sys.path.insert(0, pfad)
    import chat
    return chat


def _git(ordner, *args, check=True):
    return subprocess.run(["git", *args], cwd=ordner, capture_output=True, text=True,
                          encoding="utf-8", errors="replace", check=check, creationflags=OHNE_FENSTER)


def _hat_git_head(ordner):
    if not (ordner / ".git").exists():
        return False
    return _git(ordner, "rev-parse", "--verify", "HEAD", check=False).returncode == 0


def rueckfrage_beantworten(code, projekt, notiz_pfad, frage):
    """Setzt die Claude-Sitzung des Reels fort (selber Zweig wie Desktop-Chat) und gibt eine knappe Antwort fürs Handy."""
    chat = _chat_modul()
    d = chat.laden(code)
    notiz_rel = notiz_pfad.relative_to(ROOT).as_posix() if notiz_pfad else f"medien/{code}/extract.json"
    weiter, vorspann = chat._sitzung_args(d, code, notiz_rel)
    cmd = [claude_pfad(), "-p", "--model", MODELL, "--output-format", "json", "--permission-mode", "acceptEdits",
           "--allowedTools", "Read", "Glob", "Grep", "WebSearch", "WebFetch", "Edit", "Write",
           "Bash(.venv/Scripts/python:*)", "Bash(.venv/Scripts/python.exe:*)", *weiter]
    if projekt and projekt in projekte_liste():
        ordner = (PROJEKTE / projekt).resolve()
        regel = "//" + ordner.drive[0].lower() + ordner.as_posix()[2:] + "/**"
        cmd += ["--add-dir", str(ordner), "--disallowedTools", f"Edit({regel})"]

    prompt = (
        f"{vorspann}Nico antwortet über die Handy-App auf die Analyse dieses Reels"
        + (f" (gewähltes Projekt: {projekt}, Ordner nur lesbar unter {PROJEKTE / projekt})" if projekt else "")
        + ":\n\n"
        f"{frage}\n\n"
        "Antworte kurz, konkret und einfach verständlich fürs Handy (max. 8–12 Zeilen, Stichpunkte statt Textwand)."
    )
    log(f"Rückfrage {code}: {frage[:80]!r}")
    env = {k: v for k, v in os.environ.items() if not (k == "CLAUDE_CODE_OAUTH_TOKEN" and not v)}
    r = subprocess.run(cmd, cwd=ROOT, input=prompt, capture_output=True, text=True, encoding="utf-8",
                       errors="replace", timeout=20 * 60, creationflags=OHNE_FENSTER, env=env)
    with CLAUDE_LOG.open("a", encoding="utf-8") as f:
        f.write(f"\n===== {dt.datetime.now():%Y-%m-%d %H:%M:%S} Rückfrage {code}\n"
                f"{r.stdout[-3000:]}\n{r.stderr[-1500:]}\n")
    antwort = _claude_json_ausgabe(r.stdout, r.stderr, r.returncode)
    jetzt_lokal = time.strftime("%Y-%m-%dT%H:%M:%S")
    d["nachrichten"].append({"rolle": "nico", "text": frage, "zeit": jetzt_lokal, "quelle": "app"})
    d["nachrichten"].append({"rolle": "claude", "text": antwort, "zeit": jetzt_lokal})
    chat._speichern(code, d)
    meta = {"projekt": projekt} if projekt else None
    return antwort, meta


def projekt_umsetzen(code, projekt, notiz_pfad, auftrag):
    """Setzt Nicos Auftrag im gewählten Projekt um. Bei Git-Repos isoliert in einem eigenen Branch reel/<code>
    über ein temporäres Worktree, damit der Arbeitsordner unangetastet bleibt. Ohne Bash-Tool."""
    if not projekt or projekt not in projekte_liste():
        raise RuntimeError(f"Projekt „{projekt or 'keins'}“ gibt es am PC nicht")
    ordner = (PROJEKTE / projekt).resolve()
    chat = _chat_modul()
    d = chat.laden(code)
    verlauf = "\n".join(f"- {n['rolle']}: {n['text'][:300]}" for n in d.get("nachrichten", [])[-6:])

    ist_git = _hat_git_head(ordner)
    branch = f"reel/{re.sub(r'[^A-Za-z0-9._-]', '-', code)}" if ist_git else None
    wt = WORKTREES / f"{re.sub(r'[^A-Za-z0-9._-]', '_', projekt)}--{code}" if ist_git else None
    arbeits_ordner = wt if ist_git else ordner

    if ist_git:
        WORKTREES.mkdir(parents=True, exist_ok=True)
        if wt.exists():
            _git(ordner, "worktree", "remove", "--force", str(wt), check=False)
            shutil.rmtree(wt, ignore_errors=True)
        _git(ordner, "worktree", "prune", check=False)
        existiert = _git(ordner, "rev-parse", "--verify", f"refs/heads/{branch}", check=False).returncode == 0
        if existiert:
            _git(ordner, "worktree", "add", str(wt), branch)
        else:
            _git(ordner, "worktree", "add", "-b", branch, str(wt), "HEAD")

    try:
        notiz_info = str(notiz_pfad) if notiz_pfad else "(keine Notizdatei)"
        hinweis_ort = (
            f"Du arbeitest in einem isolierten Git-Branch `{branch}` des Projekts „{projekt}“."
            if ist_git else
            f"Du arbeitest direkt im Projektordner „{projekt}“ (kein Git-Repo: nichts löschen, nur gezielte sichere Änderungen)."
        )
        prompt = f"""{hinweis_ort}

Reel-Auswertung: {notiz_info}
Reel-Rohdaten: {MEDIEN / code / 'extract.json'}
Nicos Kontext: {MEDIEN / code / 'nico.json'}
{f'Bisheriger Verlauf:{chr(10)}{verlauf}{chr(10)}' if verlauf else ''}
Nicos Auftrag aus der Handy-App:
{auftrag}

Regeln:
- Lies zuerst relevante Projektdateien, dann setze den Auftrag sauber und minimal um.
- Lösche keine bestehenden Dateien und baue nichts Ungefragtes um.
- Wenn etwas unklar oder unmöglich ist, erkläre es kurz und ehrlich statt zu raten.
- Antworte kurz und einfach verständlich fürs Handy (max. 8–10 Zeilen, Stichpunkte):
  1. Was konkret geändert/erstellt wurde (Dateinamen nennen)
  2. Was Nico als Nächstes prüfen oder testen sollte."""
        cmd = [claude_pfad(), "-p", "--model", MODELL, "--add-dir", str(ROOT),
               "--permission-mode", "acceptEdits", "--output-format", "json",
               "--allowedTools", "Read", "Glob", "Grep", "Edit", "Write", "WebSearch", "WebFetch"]
        log(f"Projekt-Umsetzung {code} in {projekt}" + (f" (Branch {branch})" if branch else " (ohne Git)"))
        env = {k: v for k, v in os.environ.items() if not (k == "CLAUDE_CODE_OAUTH_TOKEN" and not v)}
        r = subprocess.run(cmd, cwd=arbeits_ordner, input=prompt, capture_output=True, text=True,
                           encoding="utf-8", errors="replace", timeout=30 * 60, creationflags=OHNE_FENSTER, env=env)
        with CLAUDE_LOG.open("a", encoding="utf-8") as f:
            f.write(f"\n===== {dt.datetime.now():%Y-%m-%d %H:%M:%S} Umsetzung {code} {projekt}\n"
                    f"{r.stdout[-4000:]}\n{r.stderr[-2000:]}\n")
        antwort = _claude_json_ausgabe(r.stdout, r.stderr, r.returncode)

        dateien = []
        if ist_git:
            status = _git(wt, "status", "--porcelain", check=False).stdout.strip()
            if status:
                _git(wt, "add", "-A")
                kurz = " ".join(auftrag.split())[:60]
                _git(wt, "commit", "-m", f"Reel {code}: {kurz}")
                diff = _git(wt, "diff-tree", "--no-commit-id", "--name-only", "-r", "HEAD", check=False).stdout
                dateien = [z.strip() for z in diff.splitlines() if z.strip()][:20]
        meta = {"projekt": projekt, "branch": branch, "dateien": dateien, "git": ist_git}
    finally:
        if ist_git and wt and wt.exists():
            _git(ordner, "worktree", "remove", "--force", str(wt), check=False)
            shutil.rmtree(wt, ignore_errors=True)
            _git(ordner, "worktree", "prune", check=False)

    jetzt_lokal = time.strftime("%Y-%m-%dT%H:%M:%S")
    d["nachrichten"].append({"rolle": "nico", "text": f"[Umsetzen in {projekt}] {auftrag}", "zeit": jetzt_lokal, "quelle": "app"})
    d["nachrichten"].append({"rolle": "claude", "text": antwort, "zeit": jetzt_lokal, "meta": meta})
    chat._speichern(code, d)
    return antwort, meta


def nachrichten_verarbeiten(sb, alle_items, auto_auswerten, auftraege=()):
    """Bearbeitet offene Antworten/Aufträge aus der Handy-App (Text oder Sprachnachricht)."""
    offene = (
        sb.table("nachrichten").select("*")
        .eq("rolle", "nico").in_("status", ["offen", "in_arbeit"])
        .order("erstellt_am").execute().data
    )
    if not offene:
        return 0, 0
    item_von_id = {i["id"]: i for i in alle_items}
    notizen = notizen_nach_shortcode()
    ok, fehler_n = 0, 0

    for m in offene:
        it = item_von_id.get(m["item_id"])
        if not it:
            sb.table("nachrichten").update({"status": "fehler", "fehler": "Beitrag nicht mehr vorhanden"}).eq("id", m["id"]).execute()
            fehler_n += 1
            continue
        code = it["shortcode"]
        modus = m.get("modus") or "rueckfrage"
        projekt = it.get("projekt")
        text = (m.get("text") or "").strip()

        # Sprachantwort transkribieren, falls noch kein Text vorhanden
        if m.get("sprach_pfad") and not text:
            try:
                ziel = MEDIEN / code / "nachrichten" / f"{m['id']}.m4a"
                if not ziel.exists():
                    ziel.parent.mkdir(parents=True, exist_ok=True)
                    ziel.write_bytes(sb.storage.from_("voice").download(m["sprach_pfad"]))
                text = transkribieren(ziel).strip()
                log(f"  Sprachantwort {code}: {text[:80]!r}")
                sb.table("nachrichten").update({"text": text}).eq("id", m["id"]).execute()
            except Exception as e:
                log(f"  Sprachantwort {code} fehlgeschlagen: {e}")
                sb.table("nachrichten").update({"status": "fehler", "fehler": f"Transkription fehlgeschlagen: {e}"[:300]}).eq("id", m["id"]).execute()
                fehler_n += 1
                continue

        if not text:
            sb.table("nachrichten").update({"status": "fehler", "fehler": "Nachricht war leer oder unverständlich"}).eq("id", m["id"]).execute()
            fehler_n += 1
            continue

        if not auto_auswerten:
            continue

        sb.table("nachrichten").update({"status": "in_arbeit", "fehler": None}).eq("id", m["id"]).execute()
        notiz_pfad = notizen[code][0] if code in notizen else None
        try:
            if modus == "umsetzen":
                fortschritt(sb, auftraege, f"umsetzen:{projekt or ''}")
                antwort, meta = projekt_umsetzen(code, projekt, notiz_pfad, text)
            else:
                fortschritt(sb, auftraege, "antwort")
                antwort, meta = rueckfrage_beantworten(code, projekt, notiz_pfad, text)

            sb.table("nachrichten").insert({
                "owner": it["owner"],
                "item_id": it["id"],
                "rolle": "claude",
                "modus": modus,
                "text": antwort,
                "status": "fertig",
                "ergebnis_meta": meta,
            }).execute()
            sb.table("nachrichten").update({"status": "fertig", "fehler": None}).eq("id", m["id"]).execute()
            ok += 1
            log(f"  Antwort {code} ({modus}) fertig")
        except Exception as e:
            log(f"  Antwort {code} ({modus}) fehlgeschlagen: {e}")
            sb.table("nachrichten").update({"status": "fehler", "fehler": str(e)[:400]}).eq("id", m["id"]).execute()
            fehler_n += 1

    return ok, fehler_n


# ---------- Hauptlauf ----------

def fortschritt(sb, auftraege, schritt):
    """Zwischenstand für die App (sync_auftraege.meldung, solange status = laeuft): laden | auswerten | projekt:<name>"""
    if auftraege:
        try:
            sb.table("sync_auftraege").update({"meldung": schritt}).in_("id", auftraege).execute()
        except Exception as e:
            log(f"  Fortschritt nicht gemeldet: {e}")


def abgleich(sb, auto_auswerten, auftraege=()):
    items = sb.table("items").select("*").execute().data
    voices = sb.table("sprachnotizen").select("*").execute().data
    code_von_item = {i["id"]: i["shortcode"] for i in items}
    voices_von = {}
    for v in voices:
        voices_von.setdefault(v["item_id"], []).append(v)

    def geaendert(it):
        # Nicht über Zeitstempel: offline Aufgenommenes kommt oft erst nach der Auswertung hoch.
        if any(v.get("transkript") is None for v in voices_von.get(it["id"], [])):
            return True
        alt = MEDIEN / it["shortcode"] / "nico.json"
        if alt.exists():
            k = json.loads(alt.read_text(encoding="utf-8"))
            if any((k.get(f) or None) != (it.get(f) or None) for f in ("notiz_text", "absicht", "kategorie_hinweis", "projekt")):
                return True
            if (k.get("analyse_modus") or "beides") != (it.get("analyse_modus") or "beides"):
                return True
            return False
        fertig = ts(it.get("verarbeitet_am"))
        return bool(fertig and it.get("notiz_geaendert_am") and ts(it["notiz_geaendert_am"]) > fertig)

    # Fehlgeschlagene nur auf Wunsch erneut ("Erneut versuchen" in der App setzt erneut_am -> status neu)
    arbeit = [it for it in items
              if it["status"] in ("neu", "in_arbeit")
              or (it["status"] == "fertig" and geaendert(it))]
    codes = [it["shortcode"] for it in arbeit]
    reviews = reviews_uebernehmen(items)

    if codes:
        log(f"Zu verarbeiten: {len(codes)} ({' '.join(codes)})")
        sb.table("items").update({"status": "in_arbeit", "fehler": None}).in_("shortcode", codes).execute()
        fortschritt(sb, auftraege, "laden")
        def kontext_aktualisieren():
            kontexte = {it["shortcode"]: kontext_schreiben(it, voices_von.get(it["id"], [])) for it in arbeit}
            saved_items_ergaenzen(arbeit, kontexte)

        kontext_aktualisieren()  # extract.py braucht die Einträge in saved_items.json
        nach_code = {it["shortcode"]: it for it in arbeit}
        modi = {it["shortcode"]: it.get("analyse_modus") or "beides" for it in arbeit}
        offene_voices = [v for it in arbeit for v in voices_von.get(it["id"], [])]
        extrahieren(codes, lambda c: vorab_melden(sb, nach_code[c]),
                    nebenbei=lambda: sprachnotizen_verarbeiten(client(), offene_voices, code_von_item),
                    modi=modi)
        kontext_aktualisieren()  # jetzt mit Transkripten der Sprachnotizen

    auszuwerten = []
    for c in codes:
        fehler = download_fehler(c)
        if fehler:
            log(f"  {c}: {fehler}")
            sb.table("items").update({"status": "fehler", "fehler": fehler}).eq("shortcode", c).execute()
        else:
            auszuwerten.append(c)

    # Projekt-Check läuft im selben Claude-Lauf mit (nur vorhandene Projektordner)
    mit_projekt = {it["shortcode"]: it["projekt"] for it in arbeit
                   if it.get("projekt") and it["shortcode"] in auszuwerten and it["projekt"] in projekte_liste()}
    for c in mit_projekt:
        (MEDIEN / c / "projekt_check.json").unlink(missing_ok=True)

    lief, hinweis = False, None
    if auto_auswerten and (auszuwerten or reviews):
        fortschritt(sb, auftraege, "auswerten")
        lief, hinweis = auswerten(auszuwerten, reviews, mit_projekt.values())
        if hinweis:
            log(hinweis)
    elif auszuwerten:
        log("Auswertung abgeschaltet – warten auf manuelles /reel-inbox app " + " ".join(auszuwerten))

    notizen = notizen_nach_shortcode()
    if auto_auswerten:
        for it in arbeit:
            c, projekt = it["shortcode"], it.get("projekt")
            if projekt and c in auszuwerten and c in notizen:
                daten = projekt_aus_auswertung(c, projekt) if c in mit_projekt else None
                if daten:
                    projekt_speichern(c, projekt, notizen[c][0], daten)
                else:  # Rückfallebene: eigener Lauf
                    fortschritt(sb, auftraege, f"projekt:{projekt}")
                    projekt_pruefen(c, projekt, notizen[c][0])

    # Antworten & Projekt-Umsetzungen aus der Handy-App abarbeiten
    antworten_ok, antworten_fehler = nachrichten_verarbeiten(sb, items, auto_auswerten, auftraege=auftraege)

    # Ergebnisse zurückmelden (auch für manuell ausgewertete oder nachträglich geänderte Notizen)
    notizen = notizen_nach_shortcode()
    fertig, ohne = 0, []
    aktuelle_items = sb.table("items").select("shortcode,status,ergebnis,projekt,owner").execute().data
    for it in aktuelle_items:
        c = it["shortcode"]
        if c in auszuwerten and not auto_auswerten:
            continue  # wartet auf manuelle Auswertung, alte Notiz nicht als fertig melden
        if c in notizen:
            e = ergebnis(*notizen[c], projekt=it.get("projekt"), video=video_hochladen(sb, c, it["owner"]))
            neu_fertig = it["status"] == "in_arbeit"
            if neu_fertig or (it["status"] == "fertig" and it.get("ergebnis") != e):
                upd = {"ergebnis": e}
                if neu_fertig:
                    upd.update(status="fertig", fehler=None, verarbeitet_am=jetzt())
                    fertig += 1
                sb.table("items").update(upd).eq("shortcode", c).execute()
        elif c in auszuwerten and auto_auswerten:
            ohne.append(c)
            msg = hinweis or ("Keine Notiz erzeugt" + ("" if lief else " (Auswertung mit Fehler beendet)") +
                              " – siehe daten/inbox_claude.log")
            sb.table("items").update({"status": "fehler", "fehler": msg}).eq("shortcode", c).execute()

    verwaiste_videos_loeschen(sb, aktuelle_items)

    if codes or reviews or antworten_ok:
        subprocess.run([str(PY), "scripts/build_index.py"], cwd=ROOT, capture_output=True, creationflags=OHNE_FENSTER)
    teile = [f"{fertig} ausgewertet"] if codes else []
    if ohne:
        teile.append(f"{len(ohne)} ohne Notiz")
    fehlgeschlagen = len(codes) - len(auszuwerten)
    if fehlgeschlagen:
        teile.append(f"{fehlgeschlagen} Download-Fehler")
    if antworten_ok:
        teile.append(f"{antworten_ok} Antworten")
    if antworten_fehler:
        teile.append(f"{antworten_fehler} Antwort-Fehler")
    if reviews:
        teile.append(f"{len(reviews)} Reviews übernommen")
    if hinweis:
        teile.append(hinweis)
    return ", ".join(teile) or "nichts Neues"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--auftraege", nargs="*", type=int, default=[], help="IDs aus sync_auftraege (vom Dienst)")
    ap.add_argument("--ohne-auswertung", action="store_true")
    args = ap.parse_args()

    DATEN.mkdir(exist_ok=True)
    lock = (DATEN / ".inbox.lock").open("a")
    try:
        msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
    except OSError:
        log("Abgleich läuft schon, beende.")
        return 0

    sb = client()
    auto = os.environ.get("AUTO_AUSWERTEN", "1") != "0" and not args.ohne_auswertung
    if args.auftraege:
        sb.table("sync_auftraege").update({"status": "laeuft", "gestartet_am": jetzt()}).in_("id", args.auftraege).execute()
    try:
        meldung = abgleich(sb, auto, auftraege=args.auftraege)
        log(f"Fertig: {meldung}")
        status = "fertig"
    except Exception as e:
        meldung = f"{type(e).__name__}: {e}"
        log(f"FEHLER: {meldung}")
        status = "fehler"
    if args.auftraege:
        sb.table("sync_auftraege").update({"status": status, "beendet_am": jetzt(), "meldung": meldung[:500]}) \
            .in_("id", args.auftraege).execute()
    return 0 if status == "fertig" else 1


if __name__ == "__main__":
    sys.exit(main())

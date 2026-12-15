"""Stufe 1+2 der Pipeline (lokal, kostenlos): Download -> Frames -> OCR -> Transkript.

Pro Beitrag entsteht medien/<shortcode>/ mit:
    video.mp4, video.info.json   (yt-dlp, ohne Login)
    frames/                      (2 fps, Duplikate entfernt)
    sheet.jpg                    (Kontaktbogen aller eindeutigen Frames, für einen Blick)
    extract.json                 (Caption, Transkript, OCR-Text, Treffer, Top-Text-Frames)

Aufruf:
    .venv/Scripts/python scripts/extract.py [--nur SHORTCODE ...] [--fps 2] [--neu-berechnen]
"""

import argparse
import json
import random
import re
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MEDIEN = ROOT / "medien"
YTDLP = ROOT / ".venv" / "Scripts" / "yt-dlp.exe"

URL_RE = re.compile(r"(?:https?://)?(?:www\.)?[a-z0-9-]+(?:\.[a-z0-9-]+)*\.(?:com|io|ai|app|dev|so|co|org|net|me|sh|xyz|tools|tech|de)(?:/[^\s\"'<>]*)?", re.I)
GH_RE = re.compile(r"github\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)", re.I)
REPO_RE = re.compile(r"\b([A-Za-z0-9_-]{2,39})/([A-Za-z0-9_.-]{2,100})\b")
PKG_RE = re.compile(r"\b(?:npx|npm i(?:nstall)?|pip install|uvx|brew install|claude mcp add|git clone)\s+[^\s]+", re.I)

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

# CUDA-DLLs (cuBLAS aus nvidia-cublas-cu12) aus der venv für ctranslate2 sichtbar machen
import glob
import os
for _d in glob.glob(os.path.join(sys.prefix, "Lib", "site-packages", "nvidia", "*", "bin")):
    os.add_dll_directory(_d)
    os.environ["PATH"] = _d + os.pathsep + os.environ["PATH"]

WHISPER_MODEL = "large-v3-turbo"


def log(*a):
    print(*a, flush=True)


def download(item, d):
    if (d / "video.mp4").exists() or (d / "media.done").exists():
        return True
    d.mkdir(parents=True, exist_ok=True)
    # Instagram antwortet bei mehreren Abrufen hintereinander gern vorübergehend leer -> mit Pause wiederholen
    for pause in (20, 45, None):
        r = subprocess.run(
            [str(YTDLP), "--no-progress", "--quiet", "--no-warnings", "--write-info-json",
             "-o", str(d / "video.%(ext)s"), item["url"]],
            capture_output=True, text=True, encoding="utf-8", errors="replace")
        voruebergehend = any(m in r.stderr for m in ("empty media response", "HTTP Error 429", "timed out"))
        if r.returncode == 0 or not voruebergehend or pause is None:
            break
        log(f"  Instagram blockt vorübergehend, neuer Versuch in {pause} s")
        time.sleep(pause)
    if r.returncode != 0:
        (d / "download_error.txt").write_text(r.stderr[-3000:], encoding="utf-8")
        log(f"  Download fehlgeschlagen: {r.stderr.strip().splitlines()[-1] if r.stderr.strip() else '?'}")
        return False
    return (d / "video.mp4").exists()


def frames(d, fps):
    fdir = d / "frames"
    if fdir.exists() and any(fdir.iterdir()):
        return sorted(fdir.glob("*.jpg"))
    raw = d / "_raw"
    raw.mkdir(exist_ok=True)
    subprocess.run(["ffmpeg", "-loglevel", "error", "-i", str(d / "video.mp4"),
                    "-vf", f"fps={fps},scale='min(1080,iw)':-2", "-q:v", "3",
                    str(raw / "f_%04d.jpg")], check=True)
    import imagehash
    from PIL import Image
    fdir.mkdir(exist_ok=True)
    kept, last = [], None
    for f in sorted(raw.glob("*.jpg")):
        h = imagehash.phash(Image.open(f))
        if last is None or h - last > 6:  # deutlich anderes Bild
            t = (int(f.stem.split("_")[1]) - 1) / fps
            dest = fdir / f"t{t:06.1f}s.jpg"
            f.replace(dest)
            kept.append(dest)
            last = h
    for f in raw.glob("*.jpg"):
        f.unlink()
    raw.rmdir()
    return kept


def contact_sheet(d, frame_files, cols=4, w=270):
    from PIL import Image
    if not frame_files:
        return
    imgs = [Image.open(f) for f in frame_files[:24]]
    h = int(w * imgs[0].height / imgs[0].width)
    rows = (len(imgs) + cols - 1) // cols
    sheet = Image.new("RGB", (cols * w, rows * h), "white")
    for i, im in enumerate(imgs):
        sheet.paste(im.resize((w, h)), ((i % cols) * w, (i // cols) * h))
    sheet.save(d / "sheet.jpg", quality=80)


_ocr = None


def ocr(frame_files):
    global _ocr
    if _ocr is None:
        from rapidocr import RapidOCR
        import logging
        logging.getLogger("RapidOCR").setLevel(logging.WARNING)
        # Grafikkarte über DirectML (Paket onnxruntime-directml): gleicher Text, gut doppelt so schnell wie CPU
        try:
            _ocr = RapidOCR(params={"EngineConfig.onnxruntime.use_dml": True})
        except Exception as e:
            log(f"  OCR ohne Grafikkarte ({type(e).__name__})")
            _ocr = RapidOCR()
    out = []
    for f in frame_files:
        res = _ocr(str(f))
        lines = [t for t, s in zip(res.txts or [], res.scores or []) if s > 0.6]
        out.append({"frame": f.name, "text": "\n".join(lines)})
    return out


_whisper = None


def load_audio(path):
    """16-kHz-Mono über ffmpeg (faster-whispers PyAV-Decoder ist mit av 19 inkompatibel).
    Liefert leeres Array bei Videos ohne Tonspur statt den Lauf abzubrechen."""
    import numpy as np
    r = subprocess.run(["ffmpeg", "-loglevel", "error", "-i", str(path), "-f", "f32le",
                        "-ac", "1", "-ar", "16000", "-"], capture_output=True)
    if r.returncode != 0:
        err = r.stderr.decode("utf-8", errors="replace")
        if "does not contain any stream" in err or not r.stdout:
            log("  Keine Tonspur im Video, überspringe Transkript")
            return np.array([], dtype=np.float32)
        raise subprocess.CalledProcessError(r.returncode, r.args, r.stdout, r.stderr)
    return np.frombuffer(r.stdout, dtype=np.float32)


def transcribe(d):
    global _whisper
    from faster_whisper import WhisperModel
    audio = load_audio(d / "video.mp4")
    if audio.size == 0:
        return {"language": None, "text": ""}
    if _whisper is None:
        try:
            _whisper = WhisperModel(WHISPER_MODEL, device="cuda", compute_type="float16")
            log(f"  Whisper: {WHISPER_MODEL} auf GPU")
        except Exception as e:
            log(f"  Whisper GPU nicht verfügbar ({e}), nutze CPU")
            _whisper = WhisperModel("small", device="cpu", compute_type="int8")
    segs, info = _whisper.transcribe(audio, vad_filter=True)
    text = " ".join(s.text.strip() for s in segs)
    return {"language": info.language, "model": WHISPER_MODEL, "text": text}


def hits(text):
    return {
        "github": sorted({f"{o}/{r.rstrip('.,)')}" for o, r in GH_RE.findall(text)}),
        "urls": sorted({u.rstrip(".,)") for u in URL_RE.findall(text) if "instagram.com" not in u.lower()}),
        "repo_like": sorted({f"{o}/{r}" for o, r in REPO_RE.findall(text)
                             if not re.fullmatch(r"\d+", o) and "." not in o})[:30],
        "commands": sorted(set(PKG_RE.findall(text))),
    }


def _modus(item, d):
    """Auswertungs-Modus: beides (Standard), audio oder video."""
    m = item.get("analyse_modus")
    if not m and (d / "nico.json").exists():
        try:
            m = json.loads((d / "nico.json").read_text(encoding="utf-8")).get("analyse_modus")
        except (OSError, ValueError):
            m = None
    return m if m in ("beides", "audio", "video") else "beides"


def _modus_abgedeckt(vorhanden, ziel):
    """Prüft, ob eine vorhandene extract.json die für `ziel` nötigen Kanäle schon enthält."""
    if not vorhanden.get("download_ok", True):
        return False
    alt = vorhanden.get("analyse_modus") or "beides"
    if alt == "beides" or alt == ziel:
        return True
    return False


def process(item, fps, force):
    code = item["shortcode"]
    d = MEDIEN / code
    out = d / "extract.json"
    modus = _modus(item, d)
    if out.exists() and not force:
        try:
            alt = json.loads(out.read_text(encoding="utf-8"))
            if _modus_abgedeckt(alt, modus):
                return "vorhanden"
        except (OSError, ValueError):
            pass
    log(f"[{code}] ({modus}) {item['collections'] or ['-']} {item['url']}")
    ok = download(item, d) if item["type"] == "reel" else False
    info = {}
    if (d / "video.info.json").exists():
        info = json.loads((d / "video.info.json").read_text(encoding="utf-8"))
    # Aus der App geteilte Beiträge haben keine Export-Metadaten -> aus yt-dlp übernehmen
    owner = item.get("owner") or {"username": info.get("uploader_id") or info.get("channel"),
                                  "name": info.get("uploader"), "url": info.get("uploader_url")}
    caption = item.get("caption") or info.get("description") or ""
    result = {
        "shortcode": code, "url": item["url"], "type": item["type"], "analyse_modus": modus,
        "collections": item["collections"], "saved_at": item["saved_at"], "posted_at": item.get("posted_at"),
        "owner": owner, "caption": caption, "hashtags": item.get("hashtags") or [],
        "duration": info.get("duration"), "download_ok": ok,
        "transcript": None, "frames": [], "ocr_lines": [], "hits": {}, "top_text_frames": [],
    }
    if ok:
        if modus in ("beides", "video"):
            ff = frames(d, fps)
            contact_sheet(d, ff)
            result["frames"] = ocr(ff)
            ranked = sorted(result["frames"], key=lambda x: len(x["text"]), reverse=True)
            result["top_text_frames"] = [f["frame"] for f in ranked[:3] if len(f["text"]) > 20]
            # Eingeblendeter Text kompakt: jede Zeile nur einmal, mit erstem Auftauchen
            seen, lines = set(), []
            for f in result["frames"]:
                for ln in f["text"].splitlines():
                    key = re.sub(r"\W+", "", ln.lower())
                    if len(key) >= 3 and key not in seen:
                        seen.add(key)
                        lines.append(f"[{f['frame'][1:7]}] {ln}")
            result["ocr_lines"] = lines
        if modus in ("beides", "audio"):
            result["transcript"] = transcribe(d)
    all_text = "\n".join([caption, (result["transcript"] or {}).get("text", "")]
                         + [f["text"] for f in result["frames"]])
    result["hits"] = hits(all_text)
    d.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    log(f"  ok ({modus}): {len(result['frames'])} Frames, Transkript {len((result['transcript'] or {}).get('text', ''))} Zeichen, "
        f"GitHub {result['hits']['github']}, URLs {len(result['hits']['urls'])}")
    return "neu"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--nur", nargs="*")
    ap.add_argument("--fps", type=float, default=2)
    ap.add_argument("--neu-berechnen", action="store_true")
    args = ap.parse_args()
    items = json.loads((ROOT / "daten" / "saved_items.json").read_text(encoding="utf-8"))
    if args.nur:
        items = [i for i in items if i["shortcode"] in args.nur]
    for n, item in enumerate(items, 1):
        log(f"({n}/{len(items)})")
        try:
            status = process(item, args.fps, args.neu_berechnen)
        except Exception as e:
            log(f"  FEHLER {item['shortcode']}: {type(e).__name__}: {e}")
            continue
        if status == "neu" and n < len(items):
            time.sleep(random.uniform(4, 9))  # schonend gegenüber Instagram


if __name__ == "__main__":
    main()

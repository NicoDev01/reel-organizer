"""Screenshot-Backlog vorverarbeiten (lokal, kostenlos): Datum/App aus Dateiname, Duplikate, OCR, Vorfilter.

Android-Dateinamen enthalten Datum und Quell-App, z. B. Screenshot_20260312-101530_Instagram.jpg.
Screenshots aus privaten Apps (Chats, Banking, ...) werden NICHT ausgelesen und nie an ein LLM gegeben.

Aufruf:
    .venv/Scripts/python scripts/screenshots.py import/screenshots [--seit 2025-01-01]
Ausgabe:
    daten/screenshots.json                       eine Zeile pro Screenshot (Datum, App, Gruppe, OCR, Kategorie)
    medien/screenshots/bogen_NNN.jpg             nummerierte Kontaktbögen der Kandidaten (12 pro Bogen)
"""

import argparse
import json
import re
import sys
from datetime import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUT_DIR = ROOT / "medien" / "screenshots"
sys.stdout.reconfigure(encoding="utf-8", errors="replace")

# Screenshot_20260312-101530_Instagram.jpg  oder  Screenshot_2026-10-06-18-24-58-789_com.instagram.android-edit.jpg
NAME_RE = re.compile(r"(20\d{2})-?(\d{2})-?(\d{2})[-_ ]?(\d{2})-?(\d{2})-?(\d{2})?(?:-\d{3})?(?:[-_ ](.+))?", re.I)
APP_NAMES = {"com.instagram.android": "Instagram", "com.microsoft.emmx": "Edge", "com.android.chrome": "Chrome",
             "com.google.android.youtube": "YouTube", "com.facebook.katana": "Facebook",
             "com.twitter.android": "X", "com.zhiliaoapp.musically": "TikTok", "de.choosy.app": "Choosy"}
PRIVAT_APPS = re.compile(r"whatsapp|signal|telegram|messages|messaging|sms|mail|gmail|outlook|bank|sparkasse|"
                         r"paypal|n26|\bing\b|ingdiba|dkb|comdirect|trade.?republic|scalable|banking|authenticator|"
                         r"phone|dialer|contacts|kontakte|health|gesundheit|tinder|bumble|hinge", re.I)
SOCIAL_APPS = re.compile(r"instagram|youtube|tiktok|twitter|x\.com|threads|reddit|linkedin|chrome|firefox|"
                         r"browser|samsung.?internet|edge|github|discord|medium|facebook", re.I)
TECH = re.compile(r"github|repo|claude|chatgpt|gpt|gemini|openai|anthropic|prompt|mcp|skill|agent|npm|npx|pip |"
                  r"python|javascript|typescript|react|next\.?js|supabase|vercel|cursor|api|cli|terminal|"
                  r"\.com|\.ai|\.io|\.app|\.dev|figma|framer|webflow|lovable|bolt|n8n|ai |ki-|tool", re.I)


def parse_name(p):
    m = NAME_RE.search(p.stem)
    if not m:
        return datetime.fromtimestamp(p.stat().st_mtime), None
    y, mo, d, h, mi, s, app = m.groups()
    dt = datetime(int(y), int(mo), int(d), int(h), int(mi), int(s or 0))
    if app:
        app = re.sub(r"-edit$", "", app.strip())
        app = APP_NAMES.get(app, app.replace("_", " "))
    return dt, app


def sheet(paths, nums, dest, w=360):
    from PIL import Image, ImageDraw
    imgs = [Image.open(p).convert("RGB") for p in paths]
    h = max(int(w * im.height / im.width) for im in imgs)
    cols = 4
    rows = (len(imgs) + cols - 1) // cols
    canvas = Image.new("RGB", (cols * w, rows * h), "white")
    draw = ImageDraw.Draw(canvas)
    for i, (im, n) in enumerate(zip(imgs, nums)):
        x, y = (i % cols) * w, (i // cols) * h
        canvas.paste(im.resize((w, int(w * im.height / im.width))), (x, y))
        draw.rectangle([x, y, x + 70, y + 34], fill="black")
        draw.text((x + 6, y + 6), f"#{n}", fill="yellow", font_size=24)
    canvas.save(dest, quality=82)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("ordner", type=Path)
    ap.add_argument("--seit", default="2025-01-01")
    args = ap.parse_args()
    seit = datetime.fromisoformat(args.seit)

    import imagehash
    from PIL import Image
    import logging
    logging.getLogger("RapidOCR").setLevel(logging.WARNING)
    from rapidocr import RapidOCR
    ocr = RapidOCR()

    args.ordner = args.ordner.resolve()
    files = sorted(p for p in args.ordner.rglob("*") if p.suffix.lower() in {".jpg", ".jpeg", ".png", ".webp"})
    print(f"{len(files)} Bilddateien gefunden")
    rows, hashes = [], []
    for n, p in enumerate(files, 1):
        dt, app = parse_name(p)
        row = {"nr": n, "datei": p.relative_to(ROOT).as_posix() if p.is_relative_to(ROOT) else str(p),
               "datum": dt.isoformat(), "app": app, "gruppe": None, "ocr": "", "kategorie": None}
        if dt < seit:
            row["kategorie"] = "alt"
        elif app and PRIVAT_APPS.search(app):
            row["kategorie"] = "privat"  # nicht auslesen
        rows.append(row)
        if row["kategorie"]:
            continue
        h = imagehash.phash(Image.open(p))
        dup = next((r for r, hh in hashes if h - hh <= 4), None)
        if dup:
            row["gruppe"] = dup["nr"]
            row["kategorie"] = "duplikat"
            continue
        hashes.append((row, h))
        res = ocr(str(p))
        text = "\n".join(t for t, s in zip(res.txts or [], res.scores or []) if s > 0.6)
        row["ocr"] = text
        tech_hits = len(TECH.findall(text))
        social = bool(app and SOCIAL_APPS.search(app))
        row["tech_treffer"] = tech_hits
        row["kategorie"] = "kandidat" if tech_hits >= 2 or (social and tech_hits >= 1) else "unklar"
        if n % 25 == 0:
            print(f"  {n}/{len(files)}", flush=True)

    OUT_DIR.mkdir(parents=True, exist_ok=True)
    for old in OUT_DIR.glob("bogen_*.jpg"):
        old.unlink()
    pruefen = [r for r in rows if r["kategorie"] in ("kandidat", "unklar")]
    for i in range(0, len(pruefen), 12):
        chunk = pruefen[i:i + 12]
        dest = OUT_DIR / f"bogen_{i // 12 + 1:03d}.jpg"
        sheet([ROOT / r["datei"] if not Path(r["datei"]).is_absolute() else Path(r["datei"]) for r in chunk],
              [r["nr"] for r in chunk], dest)
        for r in chunk:
            r["bogen"] = dest.relative_to(ROOT).as_posix()

    dest = ROOT / "daten" / "screenshots.json"
    dest.write_text(json.dumps(rows, ensure_ascii=False, indent=2), encoding="utf-8")
    from collections import Counter
    print(f"-> {dest.relative_to(ROOT)}")
    print(dict(Counter(r["kategorie"] for r in rows)))
    print("Apps:", Counter(r["app"] or "?" for r in rows).most_common(12))


if __name__ == "__main__":
    main()

"""Instagram-Datenexport (JSON) -> eine flache Liste gespeicherter Beiträge.

Führt saved_posts.json (Speicherdatum) und saved_collections.json (Collection-Namen)
über die URL zusammen und repariert Metas kaputte Umlaute (UTF-8 als Latin-1 kodiert).

Aufruf:
    python scripts/parse_instagram_export.py <export-ordner> [--seit 2025-01-01]
Ausgabe:
    daten/saved_items.json
"""

import argparse
import json
import re
import sys
from collections import Counter, defaultdict
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def fix(s):
    """Meta schreibt UTF-8-Bytes als einzelne \\u00XX-Zeichen. Rückgängig machen."""
    if not isinstance(s, str):
        return s
    try:
        return s.encode("latin-1").decode("utf-8")
    except (UnicodeEncodeError, UnicodeDecodeError):
        return s


def parse_post(fields):
    """Liest die label/value-Liste eines Beitrags."""
    item = {"url": None, "caption": "", "title": "", "hashtags": [], "owner": None}
    for f in fields:
        label = fix(f.get("label", ""))
        title = fix(f.get("title", ""))
        if label == "URL":
            item["url"] = f.get("value")
        elif label == "Untertitel":
            item["caption"] = fix(f.get("value", ""))
        elif label == "Titel":
            item["title"] = fix(f.get("value", ""))
        elif title == "Hashtags":
            for h in f.get("dict", []):
                for kv in h.get("dict", []):
                    if kv.get("label") == "Name":
                        item["hashtags"].append(fix(kv.get("value")))
        elif title == "Eigentümer":
            for o in f.get("dict", []):
                owner = {fix(kv.get("label")): fix(kv.get("value")) for kv in o.get("dict", [])}
                item["owner"] = {
                    "name": owner.get("Name"),
                    "username": owner.get("Benutzername"),
                    "url": owner.get("URL"),
                }
    return item


def shortcode(url):
    m = re.search(r"instagram\.com/(?:reel|p|tv)/([^/?#]+)", url or "")
    return m.group(1) if m else None


B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
IG_EPOCH_MS = 1314220021721  # Instagram-Media-IDs: obere Bits = ms seit diesem Zeitpunkt


def posted_at(code):
    """Schätzt das Veröffentlichungsdatum aus dem Shortcode (inoffiziell, aber stabil)."""
    if not code or any(ch not in B64 for ch in code[:11]):
        return None
    n = 0
    for ch in code[:11]:
        n = n * 64 + B64.index(ch)
    return datetime.fromtimestamp(((n >> 23) + IG_EPOCH_MS) / 1000, tz=timezone.utc).isoformat()


def iso(ts):
    return datetime.fromtimestamp(ts, tz=timezone.utc).isoformat() if ts else None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("export_dir", type=Path)
    ap.add_argument("--seit", default=None, help="nur ab diesem Datum (YYYY-MM-DD) als aktiv markieren")
    args = ap.parse_args()

    saved_dir = next(args.export_dir.rglob("saved_posts.json")).parent
    posts = json.loads((saved_dir / "saved_posts.json").read_text(encoding="utf-8"))
    collections = json.loads((saved_dir / "saved_collections.json").read_text(encoding="utf-8"))

    items = {}
    for p in posts:
        it = parse_post(p.get("label_values", []))
        if not it["url"]:
            continue
        it["saved_at"] = iso(p.get("timestamp"))
        it["collections"] = []
        items[it["url"]] = it

    for c in collections:
        lv = c.get("label_values", [])
        name = next((fix(f.get("value")) for f in lv if f.get("label") == "Name"), "?")
        for f in lv:
            for entry in f.get("dict", []) if "dict" in f else []:
                post = parse_post(entry.get("dict", []))
                if not post["url"]:
                    continue
                it = items.setdefault(post["url"], {**post, "saved_at": None, "collections": []})
                if name not in it["collections"]:
                    it["collections"].append(name)

    seit = datetime.fromisoformat(args.seit).replace(tzinfo=timezone.utc) if args.seit else None
    out = []
    for it in items.values():
        it["shortcode"] = shortcode(it["url"])
        it["posted_at"] = posted_at(it["shortcode"])
        it["type"] = "reel" if "/reel/" in it["url"] else "post"
        # Ohne Speicherdatum (außerhalb des Export-Zeitraums) zählt das Veröffentlichungsdatum.
        ref = it["saved_at"] or it["posted_at"]
        ref = datetime.fromisoformat(ref) if ref else None
        it["status"] = "alt" if (seit and ref and ref < seit) else "neu"
        out.append(it)
    out.sort(key=lambda x: x["saved_at"] or "", reverse=True)

    dest = ROOT / "daten" / "saved_items.json"
    dest.parent.mkdir(parents=True, exist_ok=True)
    dest.write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")

    # Übersicht
    sys.stdout.reconfigure(encoding="utf-8")
    print(f"{len(out)} gespeicherte Beiträge -> {dest.relative_to(ROOT)}")
    print("ohne Speicherdatum:", sum(1 for i in out if not i["saved_at"]))
    print("\nNach Jahr:", dict(sorted(Counter((i["saved_at"] or "????")[:4] for i in out).items())))
    table = defaultdict(Counter)
    for i in out:
        for c in i["collections"] or ["(keine Collection)"]:
            table[c][(i["saved_at"] or "????")[:4]] += 1
    years = sorted({y for t in table.values() for y in t})
    print("\n" + "Collection".ljust(28) + "".join(y.rjust(7) for y in years) + "  gesamt")
    for c, t in sorted(table.items(), key=lambda kv: -sum(kv[1].values())):
        print(c[:27].ljust(28) + "".join(str(t.get(y, "")).rjust(7) for y in years) + str(sum(t.values())).rjust(8))
    if seit:
        print(f"\nAktiv ab {args.seit}: {sum(1 for i in out if i['status'] == 'neu')}, als 'alt' markiert: {sum(1 for i in out if i['status'] == 'alt')}")


if __name__ == "__main__":
    main()

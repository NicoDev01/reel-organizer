"""Erzeugt aus den Notizen:
    ENTSCHEIDUNGEN.md   nach Wert (A/B/C), innerhalb nach Thema - "was lohnt sich?"
    wissen/INDEX.md     nach Thema, mit Wert - "was habe ich zu Thema X?"

Aufruf: .venv/Scripts/python scripts/build_index.py
"""

import json
import sys
from collections import Counter, defaultdict
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parent.parent
WISSEN = ROOT / "wissen"
sys.stdout.reconfigure(encoding="utf-8")

WERT = {
    "A": ("A · Wirklich wertvoll", "Umsetzen. Nutzen hoch, machbar, aktuell, konkreter nächster Schritt."),
    "B": ("B · Brauchbar mit Haken", "Nachschlagen, wenn das Thema dran ist. Nicht aktiv verfolgen."),
    "C": ("C · Hype, Marketing oder irrelevant", "Kann weg. In Instagram aus der Collection entfernen."),
    "?": ("Noch nicht nach Raster bewertet", ""),
}
SYMBOL = {"ja": "✅", "eingeschraenkt": "⚠️", "teilweise": "⚠️", "nein": "❌", "ueberholt": "❌",
          "unklar": "❓", "hoch": "▲", "mittel": "■", "gering": "▼"}


def read_note(p):
    text = p.read_text(encoding="utf-8")
    if not text.startswith("---"):
        return None
    try:
        meta = yaml.safe_load(text.split("---", 2)[1]) or {}
    except yaml.YAMLError as e:
        print(f"YAML-Fehler in {p.relative_to(ROOT)}: {e}")
        return None
    meta["_pfad"] = p
    meta["_thema"] = p.relative_to(WISSEN).parts[0]  # ui-referenzen/<app>/README.md -> ui-referenzen
    meta["_quelle"] = "Screenshot" if str(meta.get("shortcode", "")).startswith("ss-") else "Reel"
    return meta


def s(v):
    v = "" if v is None else str(v)
    return f"{SYMBOL.get(v, '')} {v}".strip()


def verkauf(m):
    v = m.get("verkauf") or []
    v = v if isinstance(v, list) else [v]
    v = [x for x in v if x and x != "keiner"]
    return ", ".join(v) if v else "–"


def cell(x):
    return str(x or "").replace("|", "/").replace("\n", " ")


def link(m, rel_to):
    return f"[{cell(m.get('titel', '?'))}]({m['_pfad'].relative_to(rel_to).as_posix()})"


def main():
    notes = [n for p in sorted(WISSEN.rglob("*.md")) if p.name != "INDEX.md" and (n := read_note(p))]
    items = json.loads((ROOT / "daten" / "saved_items.json").read_text(encoding="utf-8"))
    done = {str(n.get("shortcode")) for n in notes}
    offen = [i for i in items if i["shortcode"] not in done]
    by_wert = defaultdict(list)
    for n in notes:
        w = str(n.get("wert", "?")).strip().upper()
        by_wert[w if w in WERT else "?"].append(n)

    # --- ENTSCHEIDUNGEN.md
    vk = Counter(x for n in notes for x in (n.get("verkauf") or []) if x != "keiner")
    out = ["# Entscheidungsliste", "",
           f"{len(notes)} Funde, streng bewertet: **{len(by_wert['A'])} A** · {len(by_wert['B'])} B · "
           f"{len(by_wert['C'])} C" + (f" · {len(by_wert['?'])} unbewertet" if by_wert["?"] else ""), "",
           "Wer verdient mit: " + (", ".join(f"{k} {v}×" for k, v in vk.most_common()) or "–"), "",
           "Legende: Nutzen ▲ hoch ■ mittel ▼ gering · ✅ ja ⚠️ eingeschränkt/teilweise ❌ nein/überholt ❓ unklar", ""]
    for w in ["A", "B", "C", "?"]:
        group = by_wert.get(w, [])
        if not group:
            continue
        titel, hint = WERT[w]
        out += [f"## {titel} ({len(group)})", ""] + ([f"_{hint}_", ""] if hint else [])
        out += ["| Fund | Thema | Quelle | Nutzen | So machbar | Aktuell | Verkauf | Fazit |",
                "|---|---|---|---|---|---|---|---|"]
        for n in sorted(group, key=lambda n: (n["_thema"], -int(n.get("substanz") or 0))):
            out.append(f"| {link(n, ROOT)} | {n['_thema']} | {n['_quelle']} | {s(n.get('nutzen'))} | {s(n.get('machbar'))} "
                       f"| {s(n.get('aktuell'))} | {verkauf(n)} | {cell(n.get('fazit'))} |")
        out.append("")
    if offen:
        out += [f"## Noch nicht ausgewertet ({len(offen)})", ""] + [f"- {i['url']}" for i in offen] + [""]
    (ROOT / "ENTSCHEIDUNGEN.md").write_text("\n".join(out), encoding="utf-8")

    # --- wissen/INDEX.md
    by_thema = defaultdict(list)
    for n in notes:
        by_thema[n["_thema"]].append(n)
    idx = ["# Wissens-Index nach Thema", "",
           "Pro Thema zuerst die wertvollen Funde. Jede Notiz hat im Frontmatter: quelle, links, repos, "
           "wert, nutzen, machbar, aktuell, verkauf, fazit, tags.", "",
           "| Thema | A | B | C |", "|---|---|---|---|"]
    for t in sorted(by_thema):
        c = Counter(str(n.get("wert", "?")).upper() for n in by_thema[t])
        idx.append(f"| [{t}](#{t}) | {c['A']} | {c['B']} | {c['C']} |")
    idx.append("")
    for t in sorted(by_thema):
        idx += [f"## {t}", ""]
        for n in sorted(by_thema[t], key=lambda n: (str(n.get("wert", "?")), -int(n.get("substanz") or 0))):
            idx.append(f"- **{n.get('wert', '?')}** {link(n, WISSEN)} – {cell(n.get('fazit'))}")
        idx.append("")
    (WISSEN / "INDEX.md").write_text("\n".join(idx), encoding="utf-8")

    print(f"{len(notes)} Notizen, {len(offen)} offen | " + " ".join(f"{w}:{len(v)}" for w, v in sorted(by_wert.items())))


if __name__ == "__main__":
    main()

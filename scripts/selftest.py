"""Kleiner Selbsttest für Pipeline-Logik, Modus-Wechsel, Fehler-Handling und Desktop-API.

Aufruf: .venv/Scripts/python scripts/selftest.py
"""

import json
import py_compile
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))
sys.path.insert(0, str(ROOT / "review"))

# 1. Alle zentralen Python-Dateien müssen fehlerfrei kompilieren
for rel in (
    "scripts/extract.py",
    "scripts/inbox_sync.py",
    "scripts/inbox_dienst.py",
    "scripts/github_check.py",
    "scripts/build_index.py",
    "review/server.py",
    "review/chat.py",
):
    py_compile.compile(str(ROOT / rel), doraise=True)

import extract  # noqa: E402
import inbox_sync  # noqa: E402
import server  # noqa: E402

# 2. Auswertungs-Modus-Abdeckung (beides / audio / video)
assert extract._modus_abgedeckt({"download_ok": True, "analyse_modus": "beides"}, "audio")
assert extract._modus_abgedeckt({"download_ok": True, "analyse_modus": "beides"}, "video")
assert extract._modus_abgedeckt({"download_ok": True, "analyse_modus": "audio"}, "audio")
assert not extract._modus_abgedeckt({"download_ok": True, "analyse_modus": "audio"}, "video")
assert not extract._modus_abgedeckt({"download_ok": True, "analyse_modus": "audio"}, "beides")
assert not extract._modus_abgedeckt({"download_ok": True, "analyse_modus": "video"}, "audio")
assert not extract._modus_abgedeckt({"download_ok": False, "analyse_modus": "beides"}, "beides")
# Legacy extract.json ohne analyse_modus gilt als 'beides'
assert extract._modus_abgedeckt({"download_ok": True}, "audio")
assert extract._modus_abgedeckt({"download_ok": True}, "video")

# 3. Claude-JSON-Ausgabe-Parser (Erfolg, Fehler, Auth-Fehler)
assert inbox_sync._claude_json_ausgabe(json.dumps({"result": "Kurz und gut", "is_error": False}), "", 0) == "Kurz und gut"
try:
    inbox_sync._claude_json_ausgabe(json.dumps({"result": "Kaputt", "is_error": True}), "", 0)
    raise AssertionError("Hätte Fehler werfen müssen")
except RuntimeError as e:
    assert "Kaputt" in str(e)

# 4. Projekt-Check-Fehler liefert 'fehler' statt None (kein Dauer-Hänger in der App)
with tempfile.TemporaryDirectory() as tmp:
    alt_checks = inbox_sync.CHECKS
    try:
        inbox_sync.CHECKS = Path(tmp)
        erg = inbox_sync.projekt_fehler_speichern("TEST123", "demo", "Ordner fehlt")
        assert erg["passt"] == "fehler"
        assert (Path(tmp) / "TEST123--demo.json").exists()
    finally:
        inbox_sync.CHECKS = alt_checks

# 5. Desktop-API /api/app/funde lädt bestehende Notizen ohne Fehler
data = server.api_funde()
assert "funde" in data and isinstance(data["funde"], list)
if data["funde"]:
    assert "analyse_modus" in data["funde"][0]

print(f"OK: {len(data['funde'])} Funde geprüft, alle Selbsttests bestanden.")

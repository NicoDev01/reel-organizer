"""Hintergrund-Dienst für die Reel-Inbox (startet bei der Windows-Anmeldung, siehe dienst_einrichten.ps1).

- gleicht beim Start einmal ab, danach höchstens alle 12 Std.
- reagiert sofort auf den Knopf "Jetzt übermitteln" in der App (Realtime-Insert in sync_auftraege)
- schreibt alle 5 Min. ein Lebenszeichen nach geraete (App zeigt "PC online")
- sieht alle 20 s nach offenen Aufträgen (Rückfallebene, falls Realtime ausfällt) und baut
  eine abgerissene Realtime-Verbindung selbst wieder auf

Start zum Testen im Vordergrund:  .venv/Scripts/python scripts/inbox_dienst.py
"""

import asyncio
import datetime as dt
import logging
import os
import socket
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
from dotenv import load_dotenv  # noqa: E402

load_dotenv(ROOT / ".env")
from realtime import RealtimePostgresChangesListenEvent  # noqa: E402
from supabase import acreate_client  # noqa: E402

PY = ROOT / ".venv" / "Scripts" / "python.exe"
INTERVALL_S = 12 * 3600
HERZSCHLAG_S = 300
NACHSEHEN_S = 20
AUTO_WARTE_S = 45  # kurze Pause nach dem Teilen, damit Notiz/Sprachnotiz im Sheet noch ankommen
EINZEL_PORT = 47651  # verhindert zweite Instanz

logging.basicConfig(
    filename=ROOT / "daten" / "inbox_dienst.log", level=logging.INFO, encoding="utf-8",
    format="%(asctime)s %(levelname)s %(message)s",
)
if sys.stdout:  # unter pythonw gibt es keine Konsole
    logging.getLogger().addHandler(logging.StreamHandler(sys.stdout))
log = logging.getLogger("dienst")
logging.getLogger("httpx").setLevel(logging.WARNING)  # sonst eine Zeile pro Abfrage alle 20 s


def _ordner_aktivitaet(d):
    """Neueste Änderungszeit inkl. direkter Kinder (Windows aktualisiert Ordner-mtime bei tieferen Edits nicht)."""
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
    """Projektordner unter Desktop/Projekte (inkl. Reel-Organizer), zuletzt bearbeitete zuerst."""
    basis = Path(os.environ.get("PROJEKTE_ORDNER") or ROOT.parent)
    ordner = [d for d in basis.iterdir() if d.is_dir() and not d.name.startswith(".")]
    return [d.name for d in sorted(ordner, key=_ordner_aktivitaet, reverse=True)]


def jetzt():
    return dt.datetime.now(dt.timezone.utc).isoformat()


def lauf(auftraege):
    log.info("Abgleich startet (Aufträge: %s)", auftraege or "-")
    r = subprocess.run([str(PY), "scripts/inbox_sync.py", "--auftraege", *map(str, auftraege)], cwd=ROOT,
                       capture_output=True, text=True, encoding="utf-8", errors="replace",
                       creationflags=subprocess.CREATE_NO_WINDOW)
    letzte = (r.stdout.strip().splitlines() or ["?"])[-1]
    log.info("Abgleich beendet (Exit %s): %s", r.returncode, letzte)
    if r.returncode:
        log.warning(r.stderr[-2000:])


async def offene_auftraege(sb):
    res = await sb.table("sync_auftraege").select("id").eq("status", "offen").execute()
    return [a["id"] for a in res.data]


async def offene_nachrichten(sb):
    res = await sb.table("nachrichten").select("id").eq("rolle", "nico").eq("status", "offen").limit(1).execute()
    return bool(res.data)


async def reife_neue_items(sb):
    """Prüft auf neue Reels (status='neu'), deren letzte Änderung mindestens AUTO_WARTE_S her ist –
    damit Notiz/Sprachnotiz aus dem Teilen-Sheet noch ankommen, bevor der automatische Lauf startet."""
    grenze = (dt.datetime.now(dt.timezone.utc) - dt.timedelta(seconds=AUTO_WARTE_S)).isoformat()
    res = await sb.table("items").select("id").eq("status", "neu").lte("geaendert_am", grenze).limit(1).execute()
    return bool(res.data)


async def haengende_aufraeumen(sb):
    """Beim Dienst-Start: nach Absturz/Neustart hängengebliebene 'laeuft'-Aufträge bereinigen,
    damit die App nicht dauerhaft 'PC arbeitet' anzeigt."""
    try:
        res = await sb.table("sync_auftraege").update({
            "status": "fehler",
            "beendet_am": jetzt(),
            "meldung": "Abgebrochen (PC neu gestartet)",
        }).eq("status", "laeuft").execute()
        if res.data:
            log.info("Hängengebliebene Aufträge bereinigt: %d", len(res.data))
    except Exception as e:
        log.warning("Aufräumen hängender Aufträge fehlgeschlagen: %s", e)


async def herzschlag(sb):
    while True:
        try:
            await sb.table("geraete").upsert({
                "name": "pc", "owner": os.environ["SUPABASE_USER_ID"], "zuletzt_gesehen": jetzt(),
                "info": {"host": socket.gethostname(), "projekte": projekte_liste()},
            }).execute()
        except Exception as e:
            log.warning("Herzschlag fehlgeschlagen: %s", e)
        await asyncio.sleep(HERZSCHLAG_S)


async def auftraege_pruefen(sb, wecker):
    """Rückfallebene ohne Push: offene Aufträge, Antworten und reife neue Reels alle 20 s nachsehen."""
    while True:
        try:
            if await offene_auftraege(sb) or await offene_nachrichten(sb) or await reife_neue_items(sb):
                wecker.set()
        except Exception as e:
            log.debug("Aufträge nicht lesbar: %s", e)
        await asyncio.sleep(NACHSEHEN_S)


async def realtime_halten(sb, wecker):
    """Hält den Push-Kanal offen. Die Bibliothek gibt nach 5 Fehlversuchen endgültig auf (z. B. nach
    Standby oder WLAN-Wechsel) – deshalb prüft diese Schleife alle 30 s und baut die Verbindung neu auf."""
    kanal = None
    loop = asyncio.get_running_loop()
    auto_handle = None

    def item_verzoegert_wecken(payload):
        nonlocal auto_handle
        rec = payload.get("data", {}).get("record") or payload.get("record") or {}
        if rec.get("status") not in (None, "neu"):
            return
        if auto_handle is not None:
            auto_handle.cancel()
        log.info("Neues Reel per Push erhalten – starte automatisch in %ds", AUTO_WARTE_S)
        auto_handle = loop.call_later(AUTO_WARTE_S, wecker.set)

    while True:
        try:
            if kanal is None:
                kanal = sb.channel("sync-auftraege")
                kanal.on_postgres_changes(
                    RealtimePostgresChangesListenEvent.Insert, schema="public", table="sync_auftraege",
                    callback=lambda payload: (log.info("Auftrag per Push erhalten"), wecker.set()),
                )
                kanal.on_postgres_changes(
                    RealtimePostgresChangesListenEvent.Insert, schema="public", table="nachrichten",
                    callback=lambda payload: (
                        (log.info("Antwort aus App per Push erhalten"), wecker.set())
                        if (payload.get("data", {}).get("record") or payload.get("record") or {}).get("rolle") == "nico"
                        else None
                    ),
                )
                kanal.on_postgres_changes(
                    RealtimePostgresChangesListenEvent.Insert, schema="public", table="items",
                    callback=item_verzoegert_wecken,
                )
                await kanal.subscribe(lambda status, err: log.info("Realtime: %s %s", status, err or ""))
            elif not sb.realtime.is_connected or not (kanal.is_joined or kanal.is_joining):
                # Alten Kanal ganz verwerfen und frisch abonnieren (subscribe verbindet selbst neu)
                log.info("Realtime getrennt, verbinde neu")
                sb.realtime._remove_channel(kanal)
                if kanal in sb.realtime._channels_to_rejoin:
                    sb.realtime._channels_to_rejoin.remove(kanal)
                kanal = None
                if await offene_auftraege(sb) or await offene_nachrichten(sb) or await reife_neue_items(sb):
                    wecker.set()  # während der Lücke angelegte Aufträge/Antworten/Reels
                continue
        except Exception as e:
            log.warning("Realtime: %s – neuer Versuch in 30 s", e)
        await asyncio.sleep(30)


async def main():
    waechter = socket.socket()
    try:
        waechter.bind(("127.0.0.1", EINZEL_PORT))
    except OSError:
        log.info("Dienst läuft schon, beende.")
        return

    sb = await acreate_client(os.environ["SUPABASE_URL"], os.environ["SUPABASE_SECRET_KEY"])
    await haengende_aufraeumen(sb)
    wecker = asyncio.Event()
    hintergrund = [asyncio.create_task(c) for c in
                   (herzschlag(sb), auftraege_pruefen(sb, wecker), realtime_halten(sb, wecker))]  # noqa: F841 (Referenz halten)
    log.info("Dienst gestartet")

    letzter = 0.0
    wecker.set()  # Abgleich beim Start
    while True:
        rest = max(1.0, letzter + INTERVALL_S - time.time())
        zeit_um = False
        try:
            await asyncio.wait_for(wecker.wait(), timeout=rest)
        except TimeoutError:
            zeit_um = True
        wecker.clear()
        try:
            ids = await offene_auftraege(sb)
            hat_nachricht = await offene_nachrichten(sb)
            hat_item = await reife_neue_items(sb)
        except Exception as e:
            log.warning("Aufträge nicht lesbar: %s", e)
            ids, hat_nachricht, hat_item = [], False, False
        if not ids and not hat_nachricht and not hat_item and not zeit_um and letzter:
            continue  # Wecker kam von einem Auftrag, den der letzte Lauf schon erledigt hat
        await asyncio.to_thread(lauf, ids)
        letzter = time.time()


if __name__ == "__main__":
    asyncio.run(main())

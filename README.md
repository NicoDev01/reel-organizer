# Reel-Organizer

**Vom gespeicherten Social-Media-Reel zur verifizierten Entscheidung — und auf Wunsch direkt als isolierter Git-Branch ins eigene Projekt.**

`Kotlin` · `Jetpack Compose` · `Room (Offline-First)` · `WorkManager` · `Supabase (Postgres + RLS + Realtime + Storage)` · `Python` · `FastAPI` · `faster-whisper` · `RapidOCR` · `Claude Code`

---

## Worum es geht

Interessante Tech-, Design- und Dev-Reels landen meistens im „Gespeichert“-Friedhof: zu viel Hype, kaum Zeit zum Nachprüfen und am Ende weiß man nicht mehr, *warum* man ein Video überhaupt abgelegt hat.

**Reel-Organizer** löst genau das als durchgängige **Mobile → Cloud → Local-AI → Desktop**-Pipeline:

1. **In < 3 Sekunden teilen:** Ein Reel direkt aus Instagram (oder YouTube/X/Web) an das native Android-Bottom-Sheet senden — optional mit Absicht, **Audio/Video-Auswertungsmodus**, Zielprojekt und kurzer Sprachnotiz.
2. **Automatisch lokal prüfen:** Sobald der PC läuft, zieht der Hintergrunddienst das Reel kostenlos herunter, transkribiert Sprache (`faster-whisper`) und liest eingeblendeten Text per OCR (`RapidOCR`), prüft verlinkte GitHub-Repos auf Substanz und erstellt über `Claude Code` eine **kompakte, kritische Einschätzung** — auf Wunsch direkt gegen ein lokales Projekt geprüft.
3. **Antworten & direkt umsetzen:** Auf die Auswertung lässt sich per Text oder Sprache **sowohl am Handy als auch in der Desktop-App** weiterfragen — oder direkt der Auftrag **„Im Projekt umsetzen“** starten, der Änderungen isoliert über ein `git worktree` auf einem eigenen Branch (`reel/<shortcode>`) anlegt.

---

## Warum diese Architektur?

Auf den ersten Blick wirkt der Weg über **Handy-App → Supabase → lokalen PC-Dienst** aufwendig — warum schickt man den Instagram-Link nicht einfach direkt an eine KI? Hinter diesem Aufbau stecken vier konkrete technische Hürden:

- **Kein direkter KI-Zugriff auf Reels (Walled Garden):** Plattformen wie Instagram bieten keine offene Schnittstelle zum Auslesen fremder Reels und blockieren Cloud-Crawler. Ein Sprachmodell kann aus einem geteilten Link weder Ton noch eingeblendeten Text/Code auslesen — erst der lokale Download (`yt-dlp`), Frame-Deduplizierung + OCR (`RapidOCR`) und Transkription (`faster-whisper`) machen den Inhalt überhaupt analysierbar.
- **Handy unterwegs, Projekte lokal am PC:** Beim Teilen ist der Rechner oft aus, die eigenen Code-Projekte liegen aber lokal. **Supabase** funktioniert deshalb als leichtgewichtige, asynchrone Brücke: Das Handy speichert offline-first in Room, lädt im Hintergrund hoch und der PC verarbeitet alles automatisch, sobald er eingeschaltet wird.
- **Lokal & kostenlos statt teurer Cloud-Medienverarbeitung:** Video-Decodierung, OCR und Spracherkennung laufen lokal auf der eigenen Hardware (GPU mit automatischem CPU-Fallback). An `Claude Code` gehen nur der verdichtete Text — und nur bei echtem Bedarf einzelne Bilder.
- **Kontrollierte Umsetzung am echten Code:** Prüfungen gegen eigene Projekte laufen strikt schreibgeschützt; aktive Code-Änderungen passieren isoliert in einem temporären `git worktree` ohne Shell-Zugriff, sodass der eigene Arbeitsstand jederzeit sauber bleibt.

---

## Architektur

```mermaid
flowchart LR
    subgraph Mobile["Android-App (Kotlin · Jetpack Compose)"]
        A1["Teilen-Sheet<br/>Link · Modus · Projekt · Voice"]
        A2["Offline-First Room DB<br/>+ WorkManager Sync"]
        A3["Inbox & Detail<br/>Filter · Rerun · Antworten"]
        A1 --> A2 --> A3
    end

    subgraph Cloud["Supabase (Cloud-Brücke)"]
        S1[("Postgres + RLS<br/>items · sprachnotizen<br/>nachrichten · sync_auftraege")]
        S2[("Private Storage<br/>voice · videos")]
        S3(("Realtime Push"))
    end

    subgraph PC["Lokaler PC-Dienst (Python · GPU/CPU)"]
        P1["inbox_dienst.py<br/>Realtime + Heartbeat"]
        P2["extract.py<br/>yt-dlp · Frames · OCR · Whisper"]
        P3["github_check.py<br/>Repo-Substanz & README"]
        P4["Claude Code CLI<br/>Kurzanalyse · Projekt-Check<br/>git worktree Umsetzung"]
        P1 --> P2 --> P4
        P3 --> P4
    end

    subgraph Desktop["Desktop-App (FastAPI + Edge App-Modus)"]
        D1["3-Spalten-UI<br/>Video · Analyse · Streaming-Chat"]
        D2["Lokales Whisper<br/>+ Terminal-Übergabe"]
    end

    A2 <-->|"Spaltenrechte + JWT"| S1
    A2 <-->|"Signed URLs"| S2
    S1 --> S3 --> P1
    P1 <-->|"Secret Key"| S1
    P2 <-->|"Video / Voice"| S2
    P4 -->|"Notizen & Chat-Sync"| D1
    D1 <-->|"Antworten-Sync"| S1
    D2 --- D1
```

---

## Ablauf: Vom Reel zum Git-Branch

```mermaid
sequenceDiagram
    actor User as Nutzer (Handy)
    participant App as Android-App (Room)
    participant SB as Supabase
    participant PC as PC-Dienst + Claude Code
    participant Repo as Zielprojekt (Git)

    User->>App: Reel teilen (Projekt + Modus + Voice)
    App-->>User: Sofort lokal gespeichert (< 1 s)
    App->>SB: Upload im Hintergrund (WorkManager)
    SB-->>PC: Realtime Push (45 s Debounce)
    PC->>PC: Download · OCR/Whisper · Repo-Check
    PC->>Repo: Projekt-Check (strikt Read-Only)
    PC->>SB: Kurzanalyse + komprimiertes Video zurück
    SB-->>App: Hintergrund-Sync + Benachrichtigung

    User->>App: Antwort (Text/Voice): „Im Projekt umsetzen“
    App->>SB: Nachricht (modus = umsetzen)
    SB-->>PC: Sofort-Trigger per Realtime
    PC->>Repo: Temporäres git worktree auf Branch reel/<id>
    PC->>Repo: Gezielte Code-Änderungen (ohne Bash) + Commit
    PC->>SB: Zusammenfassung + Branch + Dateiliste zurück
    SB-->>App: Ergebnis in Handy-App & Desktop-Chat sichtbar
```

---

## Features im Überblick

| Bereich | Highlights |
|---|---|
| **Android-App** (`android/`) | Natives Teilen-Sheet direkt über Instagram/YouTube/X · **Offline-First** (Room DB v6 + WorkManager) · Wählbarer Auswertungsmodus (**Audio + Video**, **Nur Audio**, **Nur Video**) · Kompakte Analyse-Karten · Volltext-Suche, Status-/Wert- & Projekt-Filter (`Passt`, `Passt nicht`, `Wert A`, `Fehler`), Sortierung · Long-Press Multi-Select (**Alle auswählen**, **Rerun**, **Löschen** inkl. Storage-Cleanup) · Antworten & **„Im Projekt umsetzen“** per Text oder Sprache · Lokale Fertig-Benachrichtigungen mit selbstabschaltendem Hintergrund-Abruf |
| **PC-Pipeline** (`scripts/`) | Vollautomatischer Hintergrunddienst (`inbox_dienst.py`) mit Realtime-Push, 45-s-Debounce, Heartbeat und Startup-Cleanup · Lokale Extraktion (`extract.py`) mit Frame-Deduplizierung (`imagehash`), GPU-OCR (`RapidOCR`) und `faster-whisper` inkl. automatischem CPU-Fallback · GitHub-Repo-Check (`github_check.py`: Alter vs. Sterne, Aktivität, Lizenz, README) · Kompakte, kritische Kurzanalysen statt Textwänden · Isolierte Code-Umsetzung per `git worktree` |
| **Desktop-App** (`review/`) | Lokaler FastAPI-Server im eigenen Edge-App-Fenster mit Auto-Stop · 3-Spalten-Layout (Ordner/Projekte/Neueste/Wert · Video & Analyse · Live-Streaming-Chat) · Umschalter **Nachfragen** vs. **Im Projekt umsetzen** · Lokale Spracheingabe (Whisper) · Direkte Übergabe ins Terminal (`claude --resume`) · Synchronisierter Chat-Verlauf mit dem Handy |
| **Datenbank** (`supabase/`) | Schlankes Postgres-Schema (`items`, `sprachnotizen`, `nachrichten`, `sync_auftraege`, `geraete`) · Strenge Row-Level Security & Spaltenrechte · Private Storage-Buckets (`voice`, `videos`) · Realtime-Updates |

---

## Technische & Sicherheits-Entscheidungen

- **Least-Privilege-Datenbankdesign:** In [capture_inbox.sql](supabase/schema/capture_inbox.sql) werden alle Standard-Rechte für `anon`/`authenticated` entzogen (`REVOKE ALL`) und nur explizite Eingabe-Spalten per `GRANT` freigegeben. Alle Tabellen nutzen Row-Level Security mit `(select auth.uid())`. Das Handy kann Status, Transkripte oder Claude-Antworten niemals selbst fälschen.
- **Sichere, unbeaufsichtigte KI-Ausführung:**
  - Bei Analysen und Projekt-Checks werden Zielprojekte strikt **Read-Only** eingebunden (`--disallowedTools Edit(...)`).
  - Bei **„Im Projekt umsetzen“** arbeitet Claude Code **ohne Bash-Tool** in einem temporären `git worktree` auf einem eigenen Branch (`reel/<shortcode>`), committet sauber und räumt das Worktree wieder auf. Der offene lokale Arbeitsstand bleibt komplett unangetastet.
- **Robuster Offline-First-Sync:** Lokale Änderungen inkrementieren `lokalVersion`; fehlgeschlagene Uploads werden beim nächsten `abholen()` nicht durch alte Server-Stände überschrieben. Löschungen laufen über eine persistente Warteschlange (`geloescht`), die Einträge samt Audio- und Video-Dateien bereinigt.
- **Ressourcenschonung:** Der Auswertungs-Modus (`audio` / `video` / `beides`) überspringt unnötige Whisper- oder OCR-Läufe; der periodische Android-Hintergrund-Abruf stoppt sich automatisch, sobald nichts mehr am PC offen ist.

---

## Projektstruktur

```text
Reel-Organizer/
├── android/                        # Native Android-App (Kotlin · Jetpack Compose · Room · Media3)
│   └── app/src/main/java/de/reelorganizer/capture/
│       ├── capture/                # Share-Sheet (CaptureActivity) & Audio-Recorder
│       ├── data/                   # Room DB, Offline-Repo, Supabase-Sync, Link-Normalizer
│       └── ui/                     # Inbox, Detail, Kompakte Analyse, Antworten-Chat, Theme
├── scripts/                        # Lokale PC-Pipeline & Windows-Hintergrunddienst
│   ├── inbox_dienst.py             # Realtime-Daemon, Auto-Sync-Debounce & Heartbeat
│   ├── inbox_sync.py               # Orchestrierung: Transkription, Auswertung, Projekt-Umsetzung
│   ├── extract.py                  # yt-dlp, Frame-Deduplizierung, RapidOCR, faster-whisper
│   ├── github_check.py             # Automatischer GitHub-Repo-Substanz-Check via gh CLI
│   ├── build_index.py              # Erzeugt Übersicht & Themen-Index aus Markdown-Notizen
│   ├── desktop_app.pyw             # Startet Desktop-App im Edge-App-Modus (Auto-Reload)
│   └── selftest.py                 # Schneller Selbsttest für Pipeline & API
├── review/                         # Lokale Desktop-App
│   ├── server.py                   # FastAPI-Backend, Medien-Proxy, lokales Whisper
│   ├── chat.py                     # Claude-Session-Forking, Streaming, Supabase-Chat-Sync
│   └── app.html                    # 3-Spalten-Oberfläche (Zero-Build Vanilla JS + CSS)
├── supabase/schema/                # Vollständiges SQL-Schema inkl. RLS, Grants & Realtime
├── .claude/skills/reel-inbox/      # Prompt-Skill für die unbeaufsichtigte Kurzanalyse
├── CLAUDE.md                       # Bewertungsregeln, Kategorien & Kurzformat-Vorgaben
├── .env.example                    # Konfigurations-Vorlage für den PC-Dienst
├── profil.example.md               # Vorlage für persönliche Relevanz-Kriterien
└── requirements.txt                # Python-Abhängigkeiten
```

---

## Tech-Stack

| Schicht | Technologien |
|---|---|
| **Mobile (Android)** | Kotlin 2.4, Jetpack Compose, Material 3, Room 2.8, WorkManager, Media3 ExoPlayer, supabase-kt 3.9, Ktor |
| **Cloud / Sync** | Supabase (PostgreSQL 17, Row-Level Security, Realtime, Private Storage, Auth) |
| **Local AI & Media** | Python 3, `yt-dlp`, `ffmpeg`, `faster-whisper` (CUDA + CPU-Fallback), `RapidOCR` (DirectML/CPU), `imagehash`, `Claude Code CLI` |
| **Desktop** | FastAPI, Uvicorn, Vanilla HTML/CSS/JS, marked.js, DOMPurify |

---

## Lokales Setup (Kurzüberblick)

> Persönliche Daten, Zugangsdaten und lokale Medien sind über `.gitignore` vollständig ausgeschlossen.

1. **Supabase vorbereiten:** Neues Projekt anlegen, E-Mail-Nutzer erstellen und [supabase/schema/capture_inbox.sql](supabase/schema/capture_inbox.sql) im SQL-Editor ausführen.
2. **PC-Umgebung einrichten:**
   ```powershell
   python -m venv .venv
   .venv\Scripts\pip install -r requirements.txt
   copy .env.example .env
   copy profil.example.md profil.md
   ```
   Anschließend in `.env` die eigene `SUPABASE_URL`, `SUPABASE_SECRET_KEY` und `SUPABASE_USER_ID` eintragen. Voraussetzungen am PC: `ffmpeg`, `gh` (GitHub CLI) und `claude` (Claude Code CLI).
3. **Selbsttest & Start:**
   ```powershell
   .venv\Scripts\python scripts\selftest.py
   powershell -ExecutionPolicy Bypass -File scripts\dienst_einrichten.ps1
   ```
4. **Android-App bauen:** `android/supabase.properties.example` als `android/supabase.properties` kopieren, Publishable Key eintragen und mit `./gradlew assembleRelease` bauen.

---
name: reel-inbox
description: Neue gespeicherte Instagram-Reels (Datenexport) verarbeiten - herunterladen, auslesen, kritisch prüfen, als Notiz in wissen/ ablegen und die Entscheidungsliste aktualisieren. Verwenden bei "neue Reels verarbeiten", "Inbox abarbeiten", "neuer Instagram-Export".
---

# Reel-Inbox abarbeiten

Regeln, Kategorien und Notiz-Format stehen in `CLAUDE.md`; Fit-Kriterien in `profil.md`.

1. Neuen Export (ZIP) nach `import/instagram-<datum>/` entpacken und
   `python scripts/parse_instagram_export.py import/instagram-<datum> --seit 2025-01-01` ausführen.
2. Offene Beiträge bestimmen: Einträge aus `daten/saved_items.json`, zu denen es noch keine Notiz
   mit diesem `shortcode` unter `wissen/` gibt.
3. `.venv/Scripts/python scripts/extract.py --nur <shortcodes...>` im Hintergrund starten
   (ca. 1 Min. pro Reel, Pausen gegenüber Instagram sind eingebaut).
4. Pro Beitrag auswerten wie in `CLAUDE.md` beschrieben (erst Text, dann `sheet.jpg`, dann Einzel-Frames;
   Websuche und `github_check.py` zum Verifizieren). Bei vielen Beiträgen in Paketen à ~10 an
   Subagenten verteilen.
5. `ENTSCHEIDUNGEN.md` (nach Urteil gruppiert) und `wissen/INDEX.md` (nach Kategorie) neu erzeugen.
6. Dem Nutzer melden: Anzahl neu, Top-Funde, welche Reels er in Instagram aus der Collection entfernen kann.

## Modus `app <shortcodes...> [review <shortcodes...>]` (aus der Android-App, läuft unbeaufsichtigt)

Wird von `scripts/inbox_sync.py` per `claude -p` aufgerufen. Niemand kann Rückfragen beantworten:
nichts fragen, nichts löschen, keine Befehle außer `.venv/Scripts/python scripts/...`.

- Schritte 1 und 3 entfallen: Die Beiträge stehen schon in `daten/saved_items.json`, `extract.py` ist gelaufen.
- **Nicos Kontext:** `medien/<shortcode>/nico.json` (`absicht`, `kategorie_hinweis`, `notiz_text`,
  `sprachnotizen[].transkript`, `analyse_modus`). Das ist das stärkste Signal für `nutzen` und „Für dich“:
  Er sagt dort, warum er es gespeichert hat. `absicht` ist eine von: `ausprobieren`, `nachbauen`, `lernen`,
  `echt-pruefen` (er zweifelt: Behauptungen besonders gründlich belegen oder widerlegen), `inspiration`, `merken`.
  `analyse_modus` (`beides` | `audio` | `video`) strikt beachten (siehe `CLAUDE.md`) und falls != `beides` als Frontmatter `analyse_modus:` setzen.
  Text und Transkripte wörtlich als Abschnitt `## Nicos Notiz` übernehmen (vor `## Belege`, aber **weglassen**, wenn Nico keine Text- oder Sprachnotiz hinterlegt hat), die Absicht als Frontmatter-Feld `absicht:`.
- **Kürze & einfache Sprache (sehr wichtig):** Das neue Kurzformat aus `CLAUDE.md` einhalten (`**Kurz:**` + `## Auf einen Blick` mit 3 kurzen Punkten). Keine Textwände, kein Fachchinesisch ohne Nutzen, max. ~10–15 Zeilen gesamt.
- `projekt` (falls gesetzt): Nico will den Fund gegen diesen Projektordner geprüft haben. Frontmatter
  `projekt:` setzen. Nach der Notiz im selben Lauf den **Projekt-Check** machen. Der Ordner
  `Desktop/Projekte/<projekt>` ist freigegeben, aber **nur lesen**: dort nichts ändern, installieren oder ausführen.
  1. Projekt verstehen: README, CLAUDE.md, Abhängigkeiten (package.json, requirements, build.gradle …),
     Ordnerstruktur, aktueller Stand, Stack, was schon genutzt wird.
  2. Konkret am echten Projekt prüfen: Löst es dort ein echtes Problem oder spart Zeit? Gibt es schon etwas
     Gleichwertiges? Passt es zum Stack? Aufwand, Kosten, Risiken. Streng, im Zweifel „nein“.
  3. Ergebnis als JSON nach `medien/<shortcode>/projekt_check.json`:
     `{"projekt": "<projekt>", "passt": "ja|teilweise|nein", "kurz": "...", "bericht": "..."}`.
     `kurz`: ein einfacher, konkreter Satz fürs Handy (max. 120 Zeichen), ohne „Ja/Nein“ am Anfang.
     `bericht` (Markdown, **max. 4–5 kurze Stichpunkte**, höchstens ~8 Zeilen, einfache Sprache): Wo im Projekt es ansetzt, Nutzen, größter Haken, nächster Schritt.
  Den Abschnitt `## Projekt-Check: <projekt>` in der Notiz setzt `inbox_sync.py` daraus selbst; nicht selbst anlegen.
- `kategorie_hinweis` hat Vorrang vor der eigenen Einordnung, außer er passt offensichtlich nicht
  (dann trotzdem den Hinweis nennen). Ohne Hinweis selbst einordnen.
- Immer eine Notiz anlegen, auch bei geringem Wert (Nico hat es bewusst geteilt). `collection: []`,
  `gespeichert:` = Datum aus `geteilt_am`.
- Caption und Creator stehen in `extract.json` (`caption`, `owner`), weil es keinen Export gibt.
- Gibt es schon eine Notiz mit dem Shortcode: keine neue anlegen, `## Nicos Notiz` aktualisieren
  und Bewertung (`wert`, `urteil`, `nutzen`, „Für Nico") im Licht der Notiz neu prüfen.
- `review <shortcodes>`: Diese Einträge aus `daten/review.json` anwenden wie in `CLAUDE.md` unter
  „Auswerten von review.json" beschrieben.
- Am Ende `.venv/Scripts/python scripts/build_index.py`. Abschlussmeldung: eine Zeile pro Beitrag (Wert, Titel).

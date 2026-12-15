"""Substanz-Check für GitHub-Repos (Hype vs. echt), über die GitHub-API via `gh`.

Score 0-80 aus automatisch messbaren Signalen (Raster aus der Recherche, Abschnitt 5).
Stern-Qualität und Fit zu dir (je 10) bewertet das LLM in der Notiz selbst.

Aufruf:
    python scripts/github_check.py owner/repo [owner/repo ...]
Ausgabe: JSON pro Repo auf stdout.
"""

import base64
import json
import subprocess
import sys
from datetime import datetime, timedelta, timezone

sys.stdout.reconfigure(encoding="utf-8")


def gh(path):
    r = subprocess.run(["gh", "api", path], capture_output=True, text=True, encoding="utf-8")
    if r.returncode != 0:
        return None
    return json.loads(r.stdout)


def gh_count(path):
    """Anzahl Einträge über den Link-Header (per_page=1 -> letzte Seite = Anzahl)."""
    r = subprocess.run(["gh", "api", "-i", f"{path}{'&' if '?' in path else '?'}per_page=1"],
                       capture_output=True, text=True, encoding="utf-8")
    if r.returncode != 0:
        return 0
    for line in r.stdout.splitlines():
        if line.lower().startswith("link:") and 'rel="last"' in line:
            part = [p for p in line.split(",") if 'rel="last"' in p][0]
            return int(part.split("page=")[-1].split(">")[0].split("&")[0])
        if not line.strip():
            break
    body = r.stdout.split("\r\n\r\n", 1)[-1] if "\r\n\r\n" in r.stdout else r.stdout.split("\n\n", 1)[-1]
    try:
        return len(json.loads(body))
    except json.JSONDecodeError:
        return 0


def check(full):
    repo = gh(f"repos/{full}")
    if not repo:
        return {"repo": full, "found": False}
    now = datetime.now(timezone.utc)
    created = datetime.fromisoformat(repo["created_at"].replace("Z", "+00:00"))
    pushed = datetime.fromisoformat(repo["pushed_at"].replace("Z", "+00:00"))
    age_days = max((now - created).days, 1)
    since = (now - timedelta(days=90)).strftime("%Y-%m-%dT%H:%M:%SZ")
    commits_90 = gh_count(f"repos/{full}/commits?since={since}")
    contributors = gh_count(f"repos/{full}/contributors?anon=1")
    releases = gh_count(f"repos/{full}/releases")
    # Issues-Endpoint paginiert per Cursor (kein rel="last") -> Search-API für Anzahlen
    closed_issues = (gh(f"search/issues?q=repo:{full}+type:issue+state:closed&per_page=1") or {}).get("total_count", 0)
    open_i = (gh(f"search/issues?q=repo:{full}+type:issue+state:open&per_page=1") or {}).get("total_count", 0)
    stars = repo["stargazers_count"]
    stars_per_day = stars / age_days
    license_id = (repo.get("license") or {}).get("spdx_id")

    flags, s = [], {}
    s["aktivitaet"] = 20 if commits_90 >= 13 else 12 if commits_90 >= 4 else 5 if commits_90 >= 1 else 0
    if commits_90 == 0:
        flags.append("0 Commits in 90 Tagen")
    if age_days < 90 and stars > 1000:
        s["alter_vs_sterne"] = 3
        flags.append(f"jung ({age_days} Tage) mit {stars} Sternen: Hype-Verdacht")
    else:
        s["alter_vs_sterne"] = 15 if age_days >= 180 else 10
    ratio = closed_issues / (closed_issues + open_i) if (closed_issues + open_i) else None
    s["issues"] = 8 if ratio is None else round(15 * ratio)
    s["contributors"] = 10 if contributors >= 10 else 6 if contributors >= 3 else 2
    if contributors <= 1:
        flags.append("nur 1 Contributor")
    s["lizenz"] = 10 if license_id and license_id != "NOASSERTION" else 0
    if not license_id:
        flags.append("keine Lizenz")
    s["substanz"] = (5 if releases else 0) + (5 if repo.get("size", 0) > 200 else 0)
    if repo.get("archived"):
        flags.append("archiviert")

    readme_kurz = None
    rm = gh(f"repos/{full}/readme")
    if rm and rm.get("content"):
        try:
            readme_kurz = base64.b64decode(rm["content"]).decode("utf-8", errors="replace").strip()[:1200]
        except Exception:
            readme_kurz = None

    return {
        "repo": repo["full_name"], "found": True, "url": repo["html_url"],
        "beschreibung": repo.get("description"), "readme_kurz": readme_kurz, "sterne": stars, "forks": repo["forks_count"],
        "erstellt": created.date().isoformat(), "letzter_push": pushed.date().isoformat(),
        "alter_tage": age_days, "sterne_pro_tag": round(stars_per_day, 1),
        "commits_90_tage": commits_90, "contributors": contributors, "releases": releases,
        "offene_issues": open_i, "geschlossene_issues": closed_issues, "lizenz": license_id,
        "sprache": repo.get("language"), "archiviert": repo.get("archived"),
        "score_auto": sum(s.values()), "score_max": 80, "teilscores": s, "red_flags": flags,
    }


if __name__ == "__main__":
    print(json.dumps([check(r) for r in sys.argv[1:]], ensure_ascii=False, indent=2))

#!/usr/bin/env python3
"""
Gmail watcher for internship / job / freelance application emails. Read-only.
 - interview / offer / assignment / shortlisted -> SMS right away (through the phone)
 - everything job related goes into ~/loki/applications.csv (company, role, status)
 - every evening at digest_hour: one SMS with the day's summary

It uses the gmail.readonly scope, so it can't send, change or delete anything.

One-time setup (free):
 1. console.cloud.google.com -> new project -> enable "Gmail API"
 2. OAuth consent screen -> External -> add yourself as a test user
 3. Credentials -> Create OAuth client ID -> "Desktop app" -> download the JSON
    and save it as ~/loki/credentials.json
 4. python3 gmail_watch.py      (a browser opens once to log in; after that it runs alone)
"""
import csv
import json
import re
import time
from datetime import date, datetime

from common import HOME, config, ollama, outbox

SCOPES = ["https://www.googleapis.com/auth/gmail.readonly"]
SEEN = HOME / "gmail_seen.json"
TRACKER = HOME / "applications.csv"
TODAY_LOG = HOME / "gmail_today.json"
ALERT = {"interview", "offer", "assignment", "shortlisted"}
CATEGORIES = ALERT | {"rejected", "applied", "update", "not_job"}
FIELDS = ["company", "role", "status", "first_seen", "last_update", "last_subject"]

SYSTEM = """You sort a student's emails about internship, job and freelance applications.
Return JSON only: {"category": one of ["interview","offer","assignment","shortlisted","rejected","applied","update","not_job"],
"company": "", "role": "", "deadline": "date/time if any else empty", "summary": "max 15 words", "urgent": true/false}
"assignment" = test, task, assessment or form to complete. "applied" = confirmation of an application.
"not_job" = newsletters, job-alert digests, promotions, anything not about HIS specific application."""

RULES = [  # used when the model is down
    ("offer", r"\boffer letter|pleased to offer|you('| a)re selected|congratulations"),
    ("interview", r"interview|schedule a call|meet with"),
    ("assignment", r"assignment|assessment|coding test|task to complete|submit by"),
    ("shortlisted", r"shortlisted|moved to the next|next round"),
    ("rejected", r"not moving forward|regret to inform|unfortunately|other candidates"),
    ("applied", r"application (has been )?(received|submitted)|thank you for applying|you applied"),
]


def gmail():
    # imported here so the rest of this file (and its tests) work without the Google libraries
    from google.auth.transport.requests import Request
    from google.oauth2.credentials import Credentials
    from google_auth_oauthlib.flow import InstalledAppFlow
    from googleapiclient.discovery import build

    tok = HOME / "token.json"
    creds = Credentials.from_authorized_user_file(str(tok), SCOPES) if tok.exists() else None
    if not creds or not creds.valid:
        if creds and creds.expired and creds.refresh_token:
            creds.refresh(Request())
        else:
            creds = InstalledAppFlow.from_client_secrets_file(str(HOME / "credentials.json"), SCOPES).run_local_server(port=0)
        tok.write_text(creds.to_json())
        tok.chmod(0o600)
    return build("gmail", "v1", credentials=creds, cache_discovery=False)


def rule_classify(sender: str, subject: str, snippet: str) -> dict:
    low = (subject + " " + snippet).lower()
    cat = next((c for c, rx in RULES if re.search(rx, low)), "update")
    name = re.sub(r"<.*?>|\"", "", sender).strip()
    return {"category": cat, "company": name[:30], "role": "", "deadline": "", "summary": subject[:80], "urgent": cat in ALERT}


def clean(r: dict) -> dict:
    """Models sometimes return null or numbers; make every field a plain string."""
    out = {k: ("" if r.get(k) is None else str(r.get(k))).strip() for k in ("category", "company", "role", "deadline", "summary")}
    out["category"] = out["category"].lower()
    out["urgent"] = r.get("urgent") is True or str(r.get("urgent")).lower() == "true"
    return out


def classify(sender: str, subject: str, snippet: str, model=ollama) -> dict:
    text = f"From: {sender}\nSubject: {subject}\nPreview: {snippet}"
    try:
        r = clean(json.loads(model(text, SYSTEM, as_json=True, timeout=90)))
        if r["category"] in CATEGORIES:
            if not r["company"]:
                r["company"] = re.sub(r"<.*?>|\"", "", sender).strip()[:30]
            return r
    except Exception:
        pass
    return rule_classify(sender, subject, snippet)


def track(r: dict, subject: str) -> None:
    rows = []
    if TRACKER.exists():
        with TRACKER.open(newline="") as fh:
            rows = list(csv.DictReader(fh))
    key = (r["company"].lower(), r["role"].lower())
    now = datetime.now().strftime("%Y-%m-%d %H:%M")
    for row in rows:
        if ((row.get("company") or "").lower(), (row.get("role") or "").lower()) == key:
            row.update(status=r["category"], last_update=now, last_subject=subject[:100])
            break
    else:
        rows.append({"company": r["company"], "role": r["role"], "status": r["category"],
                     "first_seen": now, "last_update": now, "last_subject": subject[:100]})
    with TRACKER.open("w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=FIELDS, extrasaction="ignore")
        w.writeheader()
        w.writerows(rows)


def alert_line(r: dict) -> str:
    who = " ".join(x for x in (r["company"], f"({r['role']})" if r["role"] else "") if x)
    line = f"{r['category'].upper()}: {who} - {r['summary']}"
    if r["deadline"]:
        line += f" | by {r['deadline']}"
    return line


def check(svc, cfg, now=None, model=ollama) -> None:
    now = now or datetime.now()
    first_run = not SEEN.exists()
    seen = json.loads(SEEN.read_text()) if SEEN.exists() else []  # ordered list, oldest first
    seen_set = set(seen)
    day = json.loads(TODAY_LOG.read_text()) if TODAY_LOG.exists() else {}
    if day.get("date") != now.date().isoformat():
        day = {"date": now.date().isoformat(), "items": [], "digest_sent": False}

    res = svc.users().messages().list(userId="me", q=cfg["gmail_query"] + " newer_than:2d", maxResults=30).execute()
    for m in reversed(res.get("messages", [])):
        if m["id"] in seen_set:
            continue
        seen.append(m["id"])
        seen_set.add(m["id"])
        if first_run:
            continue  # first start: just remember what's already there, don't text old mail
        msg = svc.users().messages().get(userId="me", id=m["id"], format="metadata",
                                         metadataHeaders=["From", "Subject"]).execute()
        h = {x["name"]: x["value"] for x in msg.get("payload", {}).get("headers", [])}
        subject, sender = h.get("Subject", ""), h.get("From", "")
        r = classify(sender, subject, msg.get("snippet", ""), model=model)
        if r["category"] == "not_job":
            continue
        track(r, subject)
        line = alert_line(r)
        day["items"].append(line)
        if r["category"] in ALERT or r["urgent"]:
            outbox("Mail " + line)
        print(now.strftime("%H:%M"), line)

    if not day["digest_sent"] and now.hour >= int(cfg["digest_hour"]):
        n = len(day["items"])
        outbox(f"Loki 8pm: {n} application mail update(s) today." + (" " + " | ".join(day["items"][-5:]) if n else ""))
        day["digest_sent"] = True

    SEEN.write_text(json.dumps(seen[-2000:]))
    TODAY_LOG.write_text(json.dumps(day))


def main():
    cfg = config()
    svc = gmail()
    print("Gmail watcher running. Ctrl+C to stop.")
    while True:
        try:
            check(svc, cfg)
        except Exception as e:
            print("check failed:", e)
        time.sleep(int(cfg["gmail_every_min"]) * 60)


if __name__ == "__main__":
    main()

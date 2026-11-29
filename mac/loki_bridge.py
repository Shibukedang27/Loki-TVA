#!/usr/bin/env python3
"""
Loki Mac bridge. The phone only talks to this, and every request needs the token.

  POST /command       text from the phone -> reply (ping, status, apps, skip/pause, resume, or a question)
  GET  /outbox        texts waiting to go to you (Gmail alerts, job failures, 8 pm summary)
  GET  /jobs/next     next due job (like a pin) with its flow steps and image
  POST /jobs/result   phone reports how the job went
  POST /dump          page dump from Loki Browser (for fixing flows)

Run: python3 loki_bridge.py      (settings in ~/loki/config.json)
"""
import base64
import csv
import hmac
import json
import threading
import time
from datetime import date, datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from common import HERE, HOME, JOBS, OUTBOX, config, ollama, outbox, token_ok

LOCK = threading.Lock()
MAX_BODY = 8 * 1024 * 1024
SYSTEM = ("You are Loki, Mithilesh's personal assistant. He reads your answer as an SMS on a "
          "feature phone, so reply in plain text, under 300 characters, no markdown.")
SKIP = HOME / "skip_today"


def skipped_today() -> bool:
    return SKIP.exists() and SKIP.read_text().strip() == date.today().isoformat()


def status_text() -> str:
    q = len(list((JOBS / "queue").glob("*.json")))
    today = date.today().strftime("%Y%m%d")
    done = len([p for p in (JOBS / "done").glob("*.json") if p.name.startswith(today)])
    failed = len([p for p in (JOBS / "failed").glob("*.json") if p.name.startswith(today)])
    s = f"Today: {done} posted, {failed} failed, {q} queued."
    return s + (" Posting paused today." if skipped_today() else "")


def apps_text() -> str:
    f = HOME / "applications.csv"
    if not f.exists():
        return "No application emails tracked yet."
    with f.open() as fh:
        rows = list(csv.DictReader(fh))
    if not rows:
        return "No application emails tracked yet."
    rows.sort(key=lambda r: r.get("last_update", ""), reverse=True)
    return "Latest: " + "; ".join(f"{(r.get('company') or '?')[:20]} - {r.get('status', '')}" for r in rows[:6])


def handle_command(text: str) -> str:
    t = text.strip().lower()
    if t == "ping":
        return "pong"
    if t in ("skip", "pause", "nopost"):
        SKIP.write_text(date.today().isoformat())
        return "OK, no posting for the rest of today."
    if t in ("resume", "unskip"):
        SKIP.unlink(missing_ok=True)
        return "Posting resumed."
    if t == "status":
        return status_text()
    if t in ("apps", "applications"):
        return apps_text()
    try:
        return ollama(text, SYSTEM, timeout=80)[:450]
    except Exception as e:
        return f"Model error: {e.__class__.__name__}. Is Ollama running?"


def pop_outbox() -> list:
    with LOCK:
        if not OUTBOX.exists():
            return []
        sending = OUTBOX.with_suffix(".sending")
        OUTBOX.rename(sending)
        msgs = []
        for line in sending.read_text().splitlines():
            try:
                msgs.append(json.loads(line)["text"])
            except (ValueError, KeyError):
                pass
        sending.unlink()
        return msgs


def _load(p):
    try:
        return json.loads(p.read_text())
    except (OSError, ValueError):
        return None


def next_job(now=None):
    now = now or time.time()
    with LOCK:
        # a job "running" for 20+ min means the phone died half way -> failed
        for p in (JOBS / "running").glob("*.json"):
            j = _load(p) or {}
            if now - j.get("started", now) > 1200:
                p.rename(JOBS / "failed" / p.name)
                outbox(f"Loki: {j.get('label', 'Job')} timed out on the phone.")
        if skipped_today() or any((JOBS / "running").glob("*.json")):
            return None
        due = []
        for p in (JOBS / "queue").glob("*.json"):
            j = _load(p)
            if j is None:
                p.rename(JOBS / "failed" / p.name)
                continue
            if j.get("not_before", 0) <= now:
                due.append((j.get("not_before", 0), p, j))
        if not due:
            return None
        _, p, j = min(due, key=lambda x: (x[0], x[1].name))  # earliest due first
        try:
            # read the flow fresh every time, so fixing the JSON needs no new APK
            flow = json.loads((HERE / "flows" / f"{j['flow']}.json").read_text())
            vars_ = dict(j.get("vars", {}))
            if j.get("image"):
                img = HOME / j["image"] if not str(j["image"]).startswith("/") else j["image"]
                with open(img, "rb") as fh:
                    vars_["image_b64"] = base64.b64encode(fh.read()).decode()
                vars_["image_name"] = str(img).rsplit("/", 1)[-1]
                vars_["image_mime"] = "image/png" if str(img).lower().endswith(".png") else "image/jpeg"
        except (OSError, ValueError, KeyError) as e:
            j["result"] = {"ok": False, "error": f"Mac side: {e.__class__.__name__}: {e}"}
            (JOBS / "failed" / p.name).write_text(json.dumps(j, indent=1))
            p.unlink()
            outbox(f"Loki: {j.get('label', 'Job')} could not start on the Mac ({e.__class__.__name__}).")
            return None
        j["started"] = now
        (JOBS / "running" / p.name).write_text(json.dumps(j))
        p.unlink()
    return {"id": j["id"], "label": j.get("label", j["flow"]), "steps": flow["steps"], "vars": vars_}


def job_result(r: dict) -> None:
    with LOCK:
        p = JOBS / "running" / f"{r.get('id')}.json"
        if not p.exists():
            return
        j = _load(p) or {}
        j["result"] = r
        dest = JOBS / ("done" if r.get("ok") else "failed") / p.name
        dest.write_text(json.dumps(j, indent=1))
        p.unlink()
    with (HOME / "jobs.log").open("a") as f:
        f.write(f"{datetime.now():%Y-%m-%d %H:%M} {j.get('label')} ok={r.get('ok')} {r.get('error', '')}\n")
    if not r.get("ok"):
        outbox(f"Loki: {j.get('label')} failed at step {r.get('step')}: {str(r.get('error'))[:120]}")


class H(BaseHTTPRequestHandler):
    def _auth(self) -> bool:
        got = (self.headers.get("X-Loki-Token") or "").encode()
        if not hmac.compare_digest(got, config()["token"].encode()):
            self.send_error(401)
            return False
        return True

    def _send(self, obj) -> None:
        data = json.dumps(obj).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def _body(self):
        n = int(self.headers.get("Content-Length") or 0)
        if n > MAX_BODY:
            self.send_error(413)
            return None
        try:
            b = json.loads(self.rfile.read(n) or b"{}")
        except ValueError:
            self.send_error(400)
            return None
        return b if isinstance(b, dict) else {}

    def do_GET(self):
        if not self._auth():
            return
        path = self.path.rstrip("/")
        if path == "/outbox":
            return self._send({"messages": pop_outbox()})
        if path == "/jobs/next":
            return self._send({"job": next_job()})
        self.send_error(404)

    def do_POST(self):
        if not self._auth():
            return
        b = self._body()
        if b is None:
            return
        path = self.path.rstrip("/")
        if path == "/command":
            reply = handle_command(str(b.get("text", "")))
            with (HOME / "commands.log").open("a") as f:
                f.write(f"{datetime.now():%Y-%m-%d %H:%M} | {b.get('text')!r} -> {reply!r}\n")
            return self._send({"reply": reply})
        if path == "/jobs/result":
            job_result(b)
            return self._send({"ok": True})
        if path == "/dump":
            name = HOME / "dumps" / f"{datetime.now():%Y%m%d-%H%M%S-%f}.json"
            name.write_text(json.dumps(b, indent=1))
            return self._send({"ok": True, "file": str(name)})
        self.send_error(404)

    def log_message(self, *a):
        pass


def serve():
    cfg = config()
    if not token_ok(cfg["token"]):
        raise SystemExit(f"Set a real token (16+ characters) in {HOME / 'config.json'} first.")
    print(f"Loki bridge on {cfg['bind']}:{cfg['port']}  (data in {HOME})")
    ThreadingHTTPServer((cfg["bind"], int(cfg["port"])), H).serve_forever()


if __name__ == "__main__":
    serve()

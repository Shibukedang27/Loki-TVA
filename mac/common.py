"""Shared bits for the Loki Mac scripts. Everything lives in ~/loki (or $LOKI_HOME)."""
import json
import os
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
HOME = Path(os.environ.get("LOKI_HOME", Path.home() / "loki"))
JOBS = HOME / "jobs"
for d in (HOME, JOBS / "queue", JOBS / "running", JOBS / "done", JOBS / "failed", HOME / "pins", HOME / "dumps"):
    d.mkdir(parents=True, exist_ok=True)

CONFIG_FILE = HOME / "config.json"
OUTBOX = HOME / "outbox.jsonl"


def defaults() -> dict:
    return json.loads((HERE / "config.example.json").read_text())


def config() -> dict:
    """Your config on top of the defaults, so a missing key never crashes a script."""
    if not CONFIG_FILE.exists():
        CONFIG_FILE.write_text((HERE / "config.example.json").read_text())
        print(f"Created {CONFIG_FILE}: edit it (token, Amazon tag, etc.)")
    os.chmod(CONFIG_FILE, 0o600)  # it holds the bridge token
    cfg = defaults()
    cfg.update(json.loads(CONFIG_FILE.read_text()))
    return cfg


def token_ok(token: str) -> bool:
    return bool(token) and not token.startswith("change-me") and len(token) >= 16


def outbox(text: str) -> None:
    """Queue an SMS to you. The phone collects these every 15 min. Plain text keeps it to one SMS."""
    with OUTBOX.open("a") as f:
        f.write(json.dumps({"text": text[:320]}) + "\n")


def ollama(prompt: str, system: str = "", as_json: bool = False, timeout: int = 120) -> str:
    cfg = config()
    body = {"model": cfg["model"], "system": system, "prompt": prompt, "stream": False, "think": False}
    if as_json:
        body["format"] = "json"
    req = urllib.request.Request(cfg["ollama_url"].rstrip("/") + "/api/generate",
                                 data=json.dumps(body).encode(), headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read())["response"].strip()

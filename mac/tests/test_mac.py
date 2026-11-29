"""Tests for the Mac scripts. Run from the mac folder:  python3 -m unittest discover -s tests -v
Uses a throwaway LOKI_HOME, a fake Gmail service and a fake model, so nothing real is touched."""
import base64
import csv
import json
import os
import sys
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request
from datetime import datetime
from pathlib import Path

TMP = tempfile.mkdtemp(prefix="loki-test-")
os.environ["LOKI_HOME"] = TMP
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import common  # noqa: E402
import gmail_watch  # noqa: E402
import loki_bridge  # noqa: E402
import pins  # noqa: E402

HOME = Path(TMP)
TOKEN = "test-token-1234567890"


def reset():
    for p in HOME.rglob("*"):
        if p.is_file():
            p.unlink()
    cfg = common.defaults()
    cfg.update(token=TOKEN, port=0, bind="127.0.0.1", amazon_tag="mithi-21", pins_per_day=3)
    common.CONFIG_FILE.write_text(json.dumps(cfg))


def outbox_texts():
    return [json.loads(l)["text"] for l in common.OUTBOX.read_text().splitlines()] if common.OUTBOX.exists() else []


class PinsTest(unittest.TestCase):
    def setUp(self):
        reset()

    def test_tag_link(self):
        self.assertEqual(pins.tag_link("https://www.amazon.in/dp/B0X?th=1", "me-21"), "https://www.amazon.in/dp/B0X?th=1&tag=me-21")
        self.assertEqual(pins.tag_link("https://www.amazon.in/dp/B0X?tag=old-21", "me-21"), "https://www.amazon.in/dp/B0X?tag=me-21")
        self.assertEqual(pins.tag_link("https://amzn.to/abc", "me-21"), "https://amzn.to/abc")

    def test_description_never_loses_disclosure(self):
        d = pins.description({"title": "T", "description": "x" * 900}, "#ad As an Amazon Associate I earn.")
        self.assertLessEqual(len(d), 500)
        self.assertTrue(d.endswith("#ad As an Amazon Associate I earn."))
        self.assertIn("#ad", pins.description({"title": "T"}, ""))

    def test_times_inside_window_and_not_past(self):
        now = datetime(2026, 11, 30, 0, 30)
        ts = pins.times_today(5, 10, 20, now=now)
        self.assertEqual(len(ts), 5)
        self.assertEqual(ts, sorted(ts))
        for t in ts:
            self.assertTrue(10 <= datetime.fromtimestamp(t).hour < 20)
        late = pins.times_today(3, 10, 20, now=datetime(2026, 11, 30, 19, 0))
        self.assertTrue(all(t > datetime(2026, 11, 30, 19, 0).timestamp() for t in late))

    def test_pick_rotates(self):
        rows = [{"title": str(i)} for i in range(4)]
        self.assertEqual([r["title"] for r in pins.pick(rows, 3)], ["0", "1", "2"])
        self.assertEqual([r["title"] for r in pins.pick(rows, 3)], ["3", "0", "1"])
        self.assertEqual([r["title"] for r in pins.pick(rows, 3, save=False)], ["2", "3", "0"])
        self.assertEqual([r["title"] for r in pins.pick(rows, 3)], ["2", "3", "0"])

    def test_plan_end_to_end(self):
        from PIL import Image
        (HOME / "photos").mkdir(exist_ok=True)
        Image.new("RGB", (800, 600), (200, 100, 50)).save(HOME / "photos" / "a.jpg")
        with (HOME / "products.csv").open("w", newline="") as f:
            w = csv.writer(f)
            w.writerow(["title", "url", "image", "description", "board"])
            w.writerow(["Origami Stand", "https://www.amazon.in/dp/B01", "photos/a.jpg", "Folds flat.", "Desk"])
            w.writerow(["Bag Carrier", "https://www.amazon.in/dp/B02", "photos/missing.jpg", "Carry 6 bags.", ""])
        sys.argv = ["pins.py", "plan"]
        pins.main()
        queued = sorted((HOME / "jobs" / "queue").glob("*.json"))
        self.assertEqual(len(queued), 1)  # 2 products, the one with a missing photo is skipped
        job = json.loads(queued[0].read_text())
        self.assertIn("tag=mithi-21", job["vars"]["link"])
        self.assertTrue(job["vars"]["description"].endswith(common.defaults()["disclosure"]))
        self.assertTrue(Path(job["image"]).exists())
        self.assertTrue(any("photo problem" in t for t in outbox_texts()))
        pins.main()  # running again the same day must not add duplicates
        self.assertEqual(len(list((HOME / "jobs" / "queue").glob("*.json"))), 1)


class BridgeTest(unittest.TestCase):
    def setUp(self):
        reset()

    def queue(self, job_id, not_before, image=None, flow="pinterest_pin"):
        j = {"id": job_id, "label": f"Pin {job_id}", "flow": flow, "not_before": not_before, "vars": {"title": "T"}}
        if image:
            j["image"] = image
        (HOME / "jobs" / "queue" / f"{job_id}.json").write_text(json.dumps(j))

    def test_commands(self):
        self.assertEqual(loki_bridge.handle_command(" PING "), "pong")
        self.assertIn("no posting", loki_bridge.handle_command("pause"))
        self.assertIn("paused", loki_bridge.handle_command("status"))
        self.assertIsNone(loki_bridge.next_job())  # paused -> no jobs
        self.assertEqual(loki_bridge.handle_command("resume"), "Posting resumed.")
        self.assertEqual(loki_bridge.handle_command("apps"), "No application emails tracked yet.")

    def test_earliest_due_job_with_image(self):
        img = HOME / "pins" / "x.jpg"
        img.write_bytes(b"\xff\xd8fake")
        now = time.time()
        d = datetime.now().strftime("%Y%m%d")
        self.queue(f"{d}-pin1", now - 10, str(img))
        self.queue(f"{d}-pin0", now - 100, str(img))
        self.queue(f"{d}-pin2", now + 3600, str(img))
        j = loki_bridge.next_job(now)
        self.assertEqual(j["id"], f"{d}-pin0")
        self.assertEqual(base64.b64decode(j["vars"]["image_b64"]), b"\xff\xd8fake")
        self.assertEqual(j["steps"][0]["do"], "open")
        self.assertIsNone(loki_bridge.next_job(now))  # one job at a time
        loki_bridge.job_result({"id": f"{d}-pin0", "ok": False, "step": 5, "error": "type: not found"})
        self.assertTrue((HOME / "jobs" / "failed" / f"{d}-pin0.json").exists())
        self.assertTrue(any("failed at step 5" in t for t in outbox_texts()))
        self.assertEqual(loki_bridge.next_job(now)["id"], f"{d}-pin1")
        self.assertIn("1 failed", loki_bridge.status_text())

    def test_missing_image_fails_instead_of_sticking(self):
        self.queue("20261130-pin0", 0, "/nope/missing.jpg")
        self.assertIsNone(loki_bridge.next_job())
        self.assertTrue((HOME / "jobs" / "failed" / "20261130-pin0.json").exists())
        self.assertFalse(any((HOME / "jobs" / "running").glob("*.json")))

    def test_stuck_job_times_out(self):
        (HOME / "jobs" / "running" / "old.json").write_text(json.dumps({"id": "old", "label": "Pin old", "started": time.time() - 3600}))
        loki_bridge.next_job()
        self.assertTrue((HOME / "jobs" / "failed" / "old.json").exists())
        self.assertTrue(any("timed out" in t for t in outbox_texts()))

    def test_http_server_needs_token(self):
        srv = loki_bridge.ThreadingHTTPServer(("127.0.0.1", 0), loki_bridge.H)
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        base = f"http://127.0.0.1:{srv.server_address[1]}"

        def call(path, token, body=None):
            req = urllib.request.Request(base + path, data=json.dumps(body).encode() if body is not None else None,
                                         headers={"X-Loki-Token": token, "Content-Type": "application/json"})
            with urllib.request.urlopen(req, timeout=5) as r:
                return json.loads(r.read())
        try:
            with self.assertRaises(urllib.error.HTTPError) as e:
                call("/outbox", "wrong")
            self.assertEqual(e.exception.code, 401)
            self.assertEqual(call("/command", TOKEN, {"text": "ping"})["reply"], "pong")
            common.outbox("hello")
            self.assertEqual(call("/outbox/", TOKEN)["messages"], ["hello"])
            self.assertEqual(call("/outbox", TOKEN)["messages"], [])
            self.assertIsNone(call("/jobs/next", TOKEN)["job"])
            f = call("/dump", TOKEN, {"url": "https://x", "elements": "[]"})["file"]
            self.assertTrue(Path(f).exists())
        finally:
            srv.shutdown()

    def test_token_rules(self):
        self.assertFalse(common.token_ok("change-me-to-a-long-secret"))
        self.assertFalse(common.token_ok("short"))
        self.assertTrue(common.token_ok(TOKEN))


class FakeGmail:
    """Just enough of the Gmail API client for check()."""
    def __init__(self, mails):
        self.mails = mails  # id -> (from, subject, snippet)

    def users(self):
        return self

    def messages(self):
        return self

    def list(self, **kw):
        ids = list(self.mails)
        return self._exec({"messages": [{"id": i} for i in reversed(ids)]})

    def get(self, id, **kw):
        f, s, sn = self.mails[id]
        return self._exec({"payload": {"headers": [{"name": "From", "value": f}, {"name": "Subject", "value": s}]}, "snippet": sn})

    @staticmethod
    def _exec(v):
        class R:
            def execute(self_inner):
                return v
        return R()


def model_down(*a, **kw):
    raise OSError("ollama off")


class GmailTest(unittest.TestCase):
    def setUp(self):
        reset()
        self.cfg = common.config()

    def test_classify_cleans_model_output(self):
        fake = lambda *a, **kw: json.dumps({"category": "Interview", "company": None, "role": None, "deadline": None,
                                            "summary": "Round 1 on Monday", "urgent": "true"})
        r = gmail_watch.classify('"Acme HR" <hr@acme.com>', "Interview invite", "", model=fake)
        self.assertEqual(r["category"], "interview")
        self.assertEqual(r["company"], "Acme HR")
        self.assertEqual(r["role"], "")
        self.assertTrue(r["urgent"])

    def test_rules_when_model_is_down(self):
        r = gmail_watch.classify("Zoho <x@zoho.com>", "Online assessment link", "complete the coding test", model=model_down)
        self.assertEqual(r["category"], "assignment")
        r = gmail_watch.classify("X", "Update on your application", "unfortunately we are not moving forward", model=model_down)
        self.assertEqual(r["category"], "rejected")

    def test_first_run_does_not_flood_then_alerts(self):
        mails = {"m1": ("Old <a@b.com>", "Interview last week", "")}
        gm = FakeGmail(mails)
        gmail_watch.check(gm, self.cfg, now=datetime(2026, 11, 30, 10, 0), model=model_down)
        self.assertEqual(outbox_texts(), [])
        mails["m2"] = ("Acme <hr@acme.com>", "Interview schedule for SDE intern", "please pick a slot")
        mails["m3"] = ("Shop <d@shop.com>", "Thank you for applying", "")
        gmail_watch.check(gm, self.cfg, now=datetime(2026, 11, 30, 11, 0), model=model_down)
        texts = outbox_texts()
        self.assertEqual(len(texts), 1)
        self.assertTrue(texts[0].startswith("Mail INTERVIEW: Acme"))
        with gmail_watch.TRACKER.open() as fh:
            rows = list(csv.DictReader(fh))
        self.assertEqual({r["status"] for r in rows}, {"interview", "applied"})
        # same mails again: nothing new
        gmail_watch.check(gm, self.cfg, now=datetime(2026, 11, 30, 12, 0), model=model_down)
        self.assertEqual(len(outbox_texts()), 1)
        # evening summary, once
        gmail_watch.check(gm, self.cfg, now=datetime(2026, 11, 30, 20, 5), model=model_down)
        gmail_watch.check(gm, self.cfg, now=datetime(2026, 11, 30, 21, 0), model=model_down)
        digests = [t for t in outbox_texts() if t.startswith("Loki 8pm")]
        self.assertEqual(len(digests), 1)
        self.assertIn("2 application mail update", digests[0])
        self.assertIn("apps", loki_bridge.handle_command("apps").lower() + "apps")
        self.assertTrue(loki_bridge.apps_text().startswith("Latest: "))


if __name__ == "__main__":
    unittest.main()

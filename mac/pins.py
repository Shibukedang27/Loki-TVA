#!/usr/bin/env python3
"""
Plans today's pins: picks products from ~/loki/products.csv, makes a 1000x1500 pin image,
adds your Amazon tag + disclosure, and queues jobs at random times inside your pin window.
The phone picks each one up when it's due.

  python3 pins.py plan        # queue today's pins (run once a day; setup_mac.sh schedules it)
  python3 pins.py preview     # just make the images for the next pins, don't queue

products.csv columns: title,url,image,description,board
  - image: path to YOUR photo (la Stampa products, or images Amazon lets you use via SiteStripe)
"""
import csv
import json
import random
import sys
import textwrap
from datetime import datetime
from pathlib import Path
from urllib.parse import parse_qsl, urlencode, urlparse, urlunparse

from common import HERE, HOME, JOBS, config, outbox

STATE = HOME / "pins_state.json"
PRODUCTS = HOME / "products.csv"

FONT_PATHS = [
    "/System/Library/Fonts/Supplemental/Arial Bold.ttf",
    "/System/Library/Fonts/Helvetica.ttc",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
]


def font(size: int):
    from PIL import ImageFont
    for p in FONT_PATHS:
        if Path(p).exists():
            return ImageFont.truetype(p, size)
    return ImageFont.load_default(size=size)


def tag_link(url: str, tag: str) -> str:
    """Adds ?tag=yourtag-21 to amazon.* links. Short amzn.to links are kept as-is (make them in SiteStripe)."""
    u = urlparse(url.strip())
    if "amazon." not in u.netloc:
        return url.strip()
    q = dict(parse_qsl(u.query))
    q["tag"] = tag
    return urlunparse(u._replace(query=urlencode(q)))


def make_image(p: dict, out: Path, brand: str) -> Path:
    from PIL import Image, ImageDraw
    W, H = 1000, 1500
    img = Image.new("RGB", (W, H), (250, 247, 242))
    src = Path(p["image"]).expanduser()
    if not src.is_absolute():
        src = HOME / src
    with Image.open(src) as im:
        photo = im.convert("RGB")
    photo.thumbnail((920, 1040))
    img.paste(photo, ((W - photo.width) // 2, 40 + (1040 - photo.height) // 2))

    d = ImageDraw.Draw(img)
    d.rectangle([0, 1110, W, H], fill=(24, 24, 27))
    lines = textwrap.wrap(p["title"], width=24)[:3]
    f = font(64)
    y = 1150
    for line in lines:
        w = d.textlength(line, font=f)
        d.text(((W - w) / 2, y), line, font=f, fill=(255, 255, 255))
        y += 80
    if brand:
        small = font(34)
        w = d.textlength(brand, font=small)
        d.text(((W - w) / 2, H - 70), brand, font=small, fill=(200, 200, 200))
    img.save(out, "JPEG", quality=88)
    return out


def load_products() -> list:
    if not PRODUCTS.exists():
        (PRODUCTS).write_text((HERE / "products.example.csv").read_text())
        raise SystemExit(f"Created {PRODUCTS}: fill in your products, then run again.")
    with PRODUCTS.open(newline="") as fh:
        rows = [r for r in csv.DictReader(fh) if r.get("title") and r.get("url") and r.get("image")]
    if not rows:
        raise SystemExit(f"No usable rows in {PRODUCTS} (need title, url, image).")
    return rows


def pick(rows: list, n: int, save: bool = True) -> list:
    """Rotate through products so the same ones aren't pinned every day."""
    state = json.loads(STATE.read_text()) if STATE.exists() else {"next": 0}
    out = []
    for k in range(min(n, len(rows))):
        out.append(rows[(state["next"] + k) % len(rows)])
    state["next"] = (state["next"] + len(out)) % len(rows)
    if save:
        STATE.write_text(json.dumps(state))
    return out


def times_today(n: int, start_h: int, end_h: int, now=None) -> list:
    """n random times spread across the window (one per slice), never in the past."""
    now = now or datetime.now()
    base = now.replace(hour=start_h, minute=0, second=0, microsecond=0).timestamp()
    span = (end_h - start_h) * 3600 / n
    ts = [base + i * span + random.uniform(0.1, 0.9) * span for i in range(n)]
    return [max(t, now.timestamp() + 120 + i * 600) for i, t in enumerate(ts)]


def description(p: dict, disclosure: str, limit: int = 500) -> str:
    """Pinterest allows 500 characters. Cut the text, never the affiliate disclosure."""
    disclosure = (disclosure or "").strip() or "#ad As an Amazon Associate I earn from qualifying purchases."
    desc = (p.get("description") or p["title"]).strip()
    room = limit - len(disclosure) - 2
    if len(desc) > room:
        desc = desc[: max(room - 1, 0)].rstrip() + "…"
    return f"{desc}\n\n{disclosure}"


def already_planned(job_id: str) -> bool:
    return any((JOBS / d / f"{job_id}.json").exists() for d in ("queue", "running", "done", "failed"))


def main():
    cfg = config()
    mode = sys.argv[1] if len(sys.argv) > 1 else "plan"
    if mode not in ("plan", "preview"):
        raise SystemExit("usage: pins.py plan|preview")
    stamp = datetime.now().strftime("%Y%m%d")
    if mode == "plan" and any(any((JOBS / d).glob(f"{stamp}-pin*.json")) for d in ("queue", "running", "done", "failed")):
        print("Today's pins are already planned.")
        return
    rows = pick(load_products(), int(cfg["pins_per_day"]), save=(mode == "plan"))
    queued = 0
    for i, (p, at) in enumerate(zip(rows, times_today(len(rows), *cfg["pin_window"]))):
        job_id = f"{stamp}-pin{i}"
        try:
            img = make_image(p, HOME / "pins" / f"{job_id}.jpg", cfg.get("brand", ""))
        except Exception as e:  # missing or broken photo: skip this one, keep the rest
            print(f"skipped {p['title']!r}: {e}")
            outbox(f"Loki: pin skipped, photo problem for {p['title'][:40]}")
            continue
        job = {
            "id": job_id,
            "label": f"Pin {i + 1}: {p['title'][:30]}",
            "flow": "pinterest_pin",
            "not_before": at,
            "image": str(img),
            "vars": {
                "title": p["title"][:100],
                "description": description(p, cfg["disclosure"]),
                "link": tag_link(p["url"], cfg["amazon_tag"]),
                "board": (p.get("board") or cfg["default_board"]).strip(),
            },
        }
        if mode == "plan" and not already_planned(job_id):
            (JOBS / "queue" / f"{job_id}.json").write_text(json.dumps(job, indent=1))
            queued += 1
        print(f"{datetime.fromtimestamp(at):%H:%M}  {job['label']}  -> {img}")
    if mode == "plan":
        outbox(f"Loki: {queued} pins queued for today ({cfg['pin_window'][0]}:00-{cfg['pin_window'][1]}:00).")


if __name__ == "__main__":
    main()

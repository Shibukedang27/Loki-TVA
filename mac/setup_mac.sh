#!/bin/bash
# One-time Mac setup for Loki. Run from this folder:  bash setup_mac.sh
set -e
cd "$(dirname "$0")"
DIR="$(pwd)"
PY="$(command -v python3)"

echo "== Python packages"
"$PY" -m pip install --user -r requirements.txt || "$PY" -m pip install --user --break-system-packages -r requirements.txt

echo "== Ollama model (needs the Ollama app: https://ollama.com)"
MODEL=$("$PY" -c "import common; print(common.config()['model'])")
command -v ollama >/dev/null && ollama pull "$MODEL" || echo "!! Install Ollama, then run: ollama pull $MODEL"

echo "== Config"
# make a random token the first time, so the bridge is never left on the example one
"$PY" - <<'PYEOF'
import json, secrets, common
cfg = json.loads(common.CONFIG_FILE.read_text()) if common.CONFIG_FILE.exists() else common.defaults()
if not common.token_ok(cfg.get("token", "")):
    cfg["token"] = secrets.token_urlsafe(24)
    common.CONFIG_FILE.write_text(json.dumps(cfg, indent=2))
    print("Made a new bridge token in", common.CONFIG_FILE)
common.config()  # sets the file to owner-only (600)
PYEOF

echo "== Background services (start at login, restart if they crash)"
mkdir -p ~/Library/LaunchAgents ~/loki/logs
make_agent () {  # name, script args, extra xml
cat > ~/Library/LaunchAgents/com.loki.$1.plist <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
 <key>Label</key><string>com.loki.$1</string>
 <key>ProgramArguments</key><array><string>$PY</string>$2</array>
 <key>WorkingDirectory</key><string>$DIR</string>
 <key>StandardOutPath</key><string>$HOME/loki/logs/$1.log</string>
 <key>StandardErrorPath</key><string>$HOME/loki/logs/$1.log</string>
 $3
</dict></plist>
PLIST
launchctl unload ~/Library/LaunchAgents/com.loki.$1.plist 2>/dev/null || true
launchctl load ~/Library/LaunchAgents/com.loki.$1.plist
}
make_agent bridge "<string>$DIR/loki_bridge.py</string>" "<key>RunAtLoad</key><true/><key>KeepAlive</key><true/><key>ThrottleInterval</key><integer>30</integer>"
make_agent pins "<string>$DIR/pins.py</string><string>plan</string>" "<key>StartCalendarInterval</key><dict><key>Hour</key><integer>0</integer><key>Minute</key><integer>30</integer></dict>"
if [ -f ~/loki/token.json ]; then
  make_agent gmail "<string>$DIR/gmail_watch.py</string>" "<key>RunAtLoad</key><true/><key>KeepAlive</key><true/><key>ThrottleInterval</key><integer>60</integer>"
else
  echo "!! Gmail: do the credentials.json steps at the top of gmail_watch.py, run 'python3 gmail_watch.py' once to log in, then run this script again."
fi

echo "== Keep the Mac awake while on the charger (asks for your password)"
sudo pmset -c sleep 0 || true

LAN=$(ipconfig getifaddr en0 2>/dev/null || true)
TS=$(command -v tailscale >/dev/null && tailscale ip -4 2>/dev/null | head -1 || true)
echo
echo "Done. In Loki on the phone: Settings -> Mac bridge"
[ -n "$TS" ] && echo "  URL (Tailscale, use this one): http://$TS:8765"
[ -n "$LAN" ] && echo "  URL (home Wi-Fi only):         http://$LAN:8765"
echo "  Token: run   python3 -c \"import common; print(common.config()['token'])\"   in this folder"
echo "Logs: ~/loki/logs   Jobs: ~/loki/jobs   Tracker: ~/loki/applications.csv"

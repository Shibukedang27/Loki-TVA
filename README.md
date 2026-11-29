# Loki Agent

An Android app that turns a spare phone into a personal assistant. I leave my Nothing Phone 2
at home on charge with its own SIM, carry a basic feature phone, and Loki keeps me on schedule
by SMS and missed-call rings. It also has a chat screen for a model running on my Mac and a
password vault.

No root and no system changes needed. Package id is `com.loki.agent`, so it installs next to the
older `com.loki.app`.

## What it does

- **Reminders.** Reads every calendar synced to the phone plus reminders added in the app or by SMS.
  At the right time it texts my feature phone and rings it. If I don't reply OK it tries again,
  up to 2 more times, 5 minutes apart (both numbers can be changed).
- **Morning brief.** One SMS with today's schedule at a set time (07:00 by default).
- **SMS commands.** Only from the owner number (see below). Texts from anyone else get forwarded
  to me. Other numbers never get schedule data back.
- **Call screening.** If I call the agent phone, the call is rejected and today's schedule comes back
  by SMS. Other callers can be rejected (off by default) and get one auto-text: "This is Mithilesh's
  assistant, please text your message". Their reply is forwarded to me.
- **OTP and bank texts are not forwarded** unless I turn that on. The model never sees them.
- **Chat.** Talks to any OpenAI style endpoint. First choice is Ollama on my Mac over Tailscale,
  then Groq or NVIDIA if keys are set. If none answer it says so instead of hanging.
  Optionally my non-command SMS get answered by the model too.
- **Password vault.** AES-256-GCM. The data key is wrapped by an Android Keystore key that only
  works after fingerprint or screen lock. Auto-lock (2 min default, and when the app goes to the
  background), screenshots blocked on the vault screen, copied passwords are marked sensitive and
  wiped from the clipboard after 30 s, password generator, encrypted backup file with a passphrase
  (PBKDF2-SHA256, 210k rounds). The model never gets vault data.
- **Loki Browser.** A built-in browser with saved logins (Pinterest, Instagram, LinkedIn,
  Internshala, Amazon Associates, Upwork, WhatsApp Web). Log in once by hand; Loki never sees or
  stores those passwords. "Dump page" sends a page's buttons and fields to the Mac for fixing
  flows, "Log out all" clears every session.
- **Flows.** Small JSON files on the Mac (`mac/flows/`) that tell Loki which page to open, what to
  click and what to type. They run in the browser with pauses of 0.8-2.5 s between steps and
  typing a few letters at a time. Flows can only open https pages on the sites above. Fixing a
  broken flow is just editing the JSON on the Mac, no new APK.
- **Mac bridge.** Every 15 minutes the phone asks `mac/loki_bridge.py` (over home Wi-Fi or
  Tailscale) for texts to send me and for the next due job, like posting a pin. Every request
  carries a token, which the app stores encrypted.
- **Action log.** Every SMS sent, call, command and error is listed on the Log tab.
- **Keeps running.** Foreground service with a small notification, restarts after reboot and app
  updates, uses exact alarms, and also wakes every 15 minutes to pick up calendar changes.

No analytics, no trackers. The only network calls are to the model endpoints you type in.

## SMS commands (send from the owner number)

| Text | What happens |
|---|---|
| `TODAY` | today's schedule |
| `TOMORROW` | tomorrow's schedule |
| `REMIND 18:30 call Ravi` | reminder at 18:30 (tomorrow if that time already passed) |
| `REMIND TOMORROW 08:00 bring lab record` | reminder for tomorrow |
| `REMIND 6:30 pm gym` | 12 hour time works too |
| `SKIP` | skip the next reminder and stop any repeating one |
| `OK` | stop the reminder that is repeating |
| `SYNC` | reload the calendar now and say how many items are coming up |
| `STATUS` | phone status, next alert, and today's pins from the Mac |
| `APPS` | latest job/internship application updates (Mac Gmail watcher) |
| `PAUSE` / `RESUME` | stop / restart pin posting for today |
| `HELP` | list of commands |
| anything else | "unknown command", or a model reply if that's switched on |

Calling the agent phone from the owner number = instant `TODAY`.

## Install and set up on the phone

1. Download `Loki-Agent-1.0.apk` (or the debug APK from the Actions tab) and open it.
   Allow "Install unknown apps" for your browser/files app. If Play Protect warns, tap
   *More details → Install anyway*.
2. Make sure the phone has a screen lock (PIN + fingerprint). The vault needs it.
3. Open **Loki Agent → Setup** and go top to bottom:
   1. Owner number: your feature phone number with +91.
   2. Notifications → Allow.
   3. SMS → Allow. Phone → Allow. Calendar → Allow.
      On Android 13+ a sideloaded app can get a **"Restricted setting"** popup for SMS/phone.
      Fix: *Open app info → ⋮ (top right) → Allow restricted settings*, then press Allow again.
   4. Call screening role → pick Loki Agent.
   5. Exact alarms → allow (on Android 14/15 this is usually already on).
   6. Battery optimisation → Allow.
   7. App info → Battery → **Unrestricted**. Nothing OS is strict about background apps, so
      skip this and reminders will stop after a while.
4. Also on Nothing OS: open recents and lock the Loki card (long press → Lock), and keep the
   Google Calendar account syncing on this phone.
5. Mac jobs (optional): step 9 *Display over other apps* → allow (so a pin job can open its
   screen by itself), step 10 → enter the Mac bridge URL (`http://100.x.y.z:8765`) and token,
   Save, then **Test: Mac bridge** should say `pong`. Then **Open Loki Browser** and log in to
   Pinterest (and any other site) with email + password, not "Continue with Google", because
   Google blocks sign-in inside app browsers. Keep the phone's screen lock; jobs show over the
   lock screen, and the vault needs the lock anyway.
6. Press **Test: reminder in 1 min**. The feature phone should get a text and a ring.
   Reply `OK` and check the Log tab.
7. If the phone sits on charge all day, turn on the battery charge limit (Battery → 80%) if your
   OS version has it.

## Mac setup (Ollama + Tailscale)

1. Install Ollama on the Mac and pull a model that fits 8 GB/16 GB RAM, e.g.
   `ollama pull qwen2.5:7b` (or `llama3.1:8b`).
2. Let Ollama listen on the network, not only localhost:
   `launchctl setenv OLLAMA_HOST 0.0.0.0` then restart the Ollama app.
3. Install Tailscale on both the Mac and the phone, log in with the same account.
   Note the Mac's Tailscale IP (`100.x.y.z`) or MagicDNS name.
4. In Loki → Settings → *Mac Ollama URL*: `http://100.x.y.z:11434/v1`, model `qwen2.5:7b`.
   Press **Test model**.
5. Optional fallbacks: paste a Groq and/or NVIDIA API key. They are stored encrypted with a
   Keystore key and are never written to logs.

Traffic to the Mac is plain http, but it goes through the Tailscale tunnel which is encrypted.
Don't put the Mac URL on the open internet.

## Mac bridge, pins and Gmail watcher (`mac/` folder)

What runs on the Mac:

- `loki_bridge.py`: the small server the phone talks to (port 8765, token needed).
- `pins.py`: every night at 00:30 it picks products from `~/loki/products.csv`, makes 1000x1500
  pin images, adds my Amazon tag to the links, adds the "#ad As an Amazon Associate…" line to
  every description (it never gets cut off), and spreads the pins between 10:00 and 20:00.
- `gmail_watch.py`: read-only Gmail check every 20 min. Interview, offer, assignment and
  shortlisted mails come to the feature phone as an SMS right away. Everything is tracked in
  `~/loki/applications.csv`, and an 8 pm SMS sums up the day. The first run only remembers
  what's already in the inbox, so it doesn't text old mail.
- `flows/pinterest_pin.json`: the steps for posting one pin.

Setup:

1. `cd mac && bash setup_mac.sh`
   It installs the Python packages, pulls the model, makes `~/loki/config.json` with a random
   token (file is owner-only), starts the bridge and the 00:30 pin planner at login, and stops
   the Mac sleeping while on the charger. At the end it prints the Tailscale URL.
2. Edit `~/loki/config.json`: `amazon_tag`, `default_board`, `brand`. Leave `token` as made.
3. Fill `~/loki/products.csv` (title, Amazon URL, photo path, description, board) and put the
   photos in `~/loki/photos/`. Use my own photos (la Stampa) or images Amazon allows through
   SiteStripe, not photos copied off product pages.
4. Gmail: follow the 4 steps at the top of `mac/gmail_watch.py`, run
   `python3 gmail_watch.py` once to log in, then run `bash setup_mac.sh` again so it starts
   by itself.
5. Show the token: `python3 -c "import common; print(common.config()['token'])"` in `mac/`.
6. Keep the MacBook on the charger with the lid open (it sleeps with the lid closed).
7. Try it: `python3 pins.py preview` makes the images without queueing anything.

Tests for the Mac side: `cd mac/tests && python3 -m unittest -v test_mac` (needs Pillow). They
use a throwaway folder, a fake Gmail and a fake model.

## Limits (read this)

- **No talking on SIM calls.** Since Android 10 normal apps can't play audio into a call or hear
  the other side without root. Loki only rings you as a nudge and puts the details in the SMS.
  If I want real voice later, the options are:
  - a Raspberry Pi paired to the phone over Bluetooth as a hands-free "car kit" (HFP), so the Pi
    gets the call audio and runs speech-to-text/text-to-speech, or
  - a cloud number (Exotel / Plivo) that forwards calls to a voice bot on the Mac. Costs per minute.
- Ringing hangs up after 30 s (configurable). Hanging up uses an older Android API; if a
  phone ignores it, the network ends the unanswered call on its own.
- Some Android builds don't pass calls from saved contacts through call screening. Loki has a
  backup that still notices the owner calling and sends the schedule, but then the call is not
  auto-rejected.
- SMS costs whatever your plan charges. Long schedules get cut at about 480 characters.
- The vault lives only on this phone. If you remove the screen lock or factory reset, the Keystore
  key is gone, so export a backup now and then and keep the passphrase somewhere safe.
- Model replies by SMS depend on the Mac being awake or a cloud key being set.
- **Posting through the browser is against how Pinterest wants pins made** (they want their
  API). Even with pauses and slow typing, a new account posting 5 pins a day at odd times can
  get flagged or limited. Start with 1-2 pins a day (`pins_per_day` in the config) and watch.
- The Pinterest selectors in `flows/pinterest_pin.json` have not been tried on the live site
  yet. Expect the first runs to fail at some step; the SMS says which. Fix: open Loki Browser
  on that page, tap "Dump page", and update the selectors from the file in `~/loki/dumps/`.
- A job only starts when "Display over other apps" is allowed and the browser screen isn't
  open. If the phone is in your hand at that moment it will take over the screen for a minute.
- The bridge token travels in plain http. Use the Tailscale address, not home Wi-Fi, if other
  people share that Wi-Fi. Anyone with the token can make the phone open pages on the allowed
  sites in your logged-in browser, so keep it private.
- If a site asks for an OTP during login, it goes to that account's phone number.

## Build it yourself

Needs JDK 17 and the Android SDK (platform 35).

```bash
./gradlew testDebugUnitTest   # SMS commands, scheduler, vault crypto, model client, flows,
                              # Mac bridge client, plus SMS/call handling on Robolectric
./gradlew assembleDebug       # app/build/outputs/apk/debug/app-debug.apk
```

Release signing reads a properties file kept outside the repo:

```bash
./gradlew assembleRelease -PlokiSigning=/path/to/signing.properties
# storeFile=..., storePassword=..., keyAlias=..., keyPassword=...
```

The GitHub Actions workflow runs the Android tests, builds a debug APK, and checks and tests the
Mac scripts on every push.

## Code layout

```
app/src/main/java/com/loki/agent/
  core/    command parser, scheduler logic, SMS text, OTP filter (plain Kotlin, unit tested)
  agent/   Agent glue, alarms, boot receiver, foreground service
  comms/   SMS send/receive, ringing, call screening
  brain/   OpenAI style chat client
  vault/   crypto, generator, encrypted storage
  data/    settings, encrypted values, reminders, calendar, action log
  ui/      Compose screens
  flow/    flow JSON parsing and the step runner (unit tested with a fake page)
  bridge/  client for the Mac bridge
  web/     Loki Browser, the job screen, WebView setup
mac/       bridge, pin planner, Gmail watcher, flows, setup script, tests
```

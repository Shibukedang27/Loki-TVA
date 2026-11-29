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
5. Press **Test: reminder in 1 min**. The feature phone should get a text and a ring.
   Reply `OK` and check the Log tab.
6. If the phone sits on charge all day, turn on the battery charge limit (Battery → 80%) if your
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

## Build it yourself

Needs JDK 17 and the Android SDK (platform 35).

```bash
./gradlew testDebugUnitTest   # 45 tests: SMS commands, scheduler, vault crypto, model client,
                              # plus SMS/call handling end to end on Robolectric
./gradlew assembleDebug       # app/build/outputs/apk/debug/app-debug.apk
```

Release signing reads a properties file kept outside the repo:

```bash
./gradlew assembleRelease -PlokiSigning=/path/to/signing.properties
# storeFile=..., storePassword=..., keyAlias=..., keyPassword=...
```

The GitHub Actions workflow runs the tests and builds a debug APK on every push.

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
```

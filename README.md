# Loki Agent

An Android app that turns a spare phone into a personal assistant. I leave my Nothing Phone 2
at home on charge with its own SIM, carry a basic feature phone, and Loki keeps me on schedule
by SMS and missed-call rings. It also has a chat screen, an offline model that runs on the phone,
image generation, a Pinterest pin planner, job alerts from my mail, a password vault, a video
editor and voice chat ("Hey Loki"). Since 1.7 Loki doesn't control the phone: anything it does happens inside Loki Browser.

**Everything runs on the phone. No computer is needed.** (There is an old optional Mac bridge,
off by default, see the end.)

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
  by SMS. Other callers can be rejected (off by default) and get one auto-text: "This is <your name>'s
  assistant, please text your message". Their reply is forwarded to me.
- **OTP and bank texts are not forwarded** unless I turn that on. The model never sees them.
- **Chat with a fallback chain.** Providers are tried in an order I set in Settings:
  on-device first, then Groq, Gemini, NVIDIA NIM and a custom OpenAI style URL (for example Ollama
  on a laptop on the same Wi-Fi). Each has its own model name and a Test button. The chat screen has
  a picker to use one provider only. Keys are stored encrypted with an Android Keystore key and
  are cut out of any error text before it goes in the log.
- **Offline model.** llama.cpp built into the app (arm64 only). Download a model once on Wi-Fi from
  the Model screen (downloads resume if they stop, and the SHA-256 is checked), or import a `.gguf`
  file. It loads when needed, works with no internet, and is freed from memory after 5 idle minutes.
- **Images.** Gemini (gemini-2.5-flash-image or Imagen), NVIDIA NIM (FLUX.1 schnell or SDXL) or a
  custom `/images/generations` URL. The Images screen has prompt, size, a gallery and share. Every
  image is also saved to `Pictures/Loki`. `IMAGE <prompt>` by SMS makes one too (the SMS only says
  where it was saved, a basic phone can't get pictures).
- **Pinterest pin planner.** Products live in the app (add by hand or import a CSV, photos from the
  gallery). Each day it plans up to the cap (2 by default) at random times between 10:00 and 20:00.
  For each pin it:
  - writes the title, description and hashtags with the model chain (falls back to the product text),
  - makes a 1000x1500 picture: the product photo, a generated picture, or a generated background
    with the product photo on top, in one of 6 styles,
  - draws the title on a dark band on the phone itself (generated text comes out garbled, this
    stays sharp), plus an optional brand line,
  - adds my Amazon Associates tag to Amazon links and the disclosure line to the description
    (the disclosure never gets cut, the description stays under 500 characters).

  New pins wait in the **review queue** on the PINS tab: Approve or Skip each one. Auto-approve is
  off by default. Approved pins are posted at their time by the Loki Browser flow, never more than
  the daily cap.
- **Job alerts.** Reads the notifications of Gmail, LinkedIn, Naukri, Indeed, Internshala and
  Unstop (needs notification access, no Google login or OAuth). Interview, offer, assignment and
  shortlist ones come to my feature phone as an SMS right away. Everything goes in the job updates
  list in the app, an 8 pm SMS sums up the day, and `APPS` by SMS gives the last 7 days. It only
  reads what the notification shows; it never opens, marks or answers mail. OTP notifications
  are ignored.
- **Password vault.** AES-256-GCM. The data key is wrapped by an Android Keystore key that only
  works after fingerprint or screen lock. Auto-lock (2 min default, and when the app goes to the
  background), screenshots blocked on the vault screen, copied passwords are marked sensitive and
  wiped from the clipboard after 30 s, password generator, encrypted backup file with a passphrase
  (PBKDF2-SHA256, 210k rounds). The model never gets vault data.
- **Loki Browser.** A built-in browser with saved logins (Pinterest, Instagram, LinkedIn,
  Internshala, Amazon Associates, Upwork, WhatsApp Web). Log in once by hand; Loki never sees or
  stores those passwords. "Dump page" saves a page's buttons and fields to `Download/Loki` for
  fixing flows, "Log out all" clears every session.
- **Flows.** Small JSON files that say which page to open, what to click and what to type. They run
  in the browser with pauses of 0.8-2.5 s between steps and type a few letters at a time. Flows can
  only open https pages on the sites above. The Pinterest flow ships inside the app; if Pinterest
  changes its page, load a fixed flow file from Pins → *Load flow file*, no new APK needed.
- **Action log.** Every SMS sent, call, command and error is listed under CONFIG → Log.
- **Keeps running.** Foreground service with a small notification, restarts after reboot and app
  updates, uses exact alarms, and also wakes every 15 minutes to pick up calendar changes.

No analytics, no trackers. The only network calls are to the model and image providers you set
up, Hugging Face for the model download, and the sites you open in Loki Browser.

## New in 1.7.3: anyone can use Loki

Loki no longer has one owner built in. A fresh install has no name, no phone number, no email and no keys.

- **Boss profile.** It opens on first run, and once after updating from an older version. You can edit it any time in CONFIG > Profile. It asks for:
  - your name, what Loki should call you (default "boss"), your emails, phone, username and your own WhatsApp chat name (for "message me")
  - your city, time zone, language, and your work or study and role
  - your goals, interests, contacts' nicknames ("mom = Amma"), your writing tone, other preferences, and things Loki must never do

  All of it stays on the phone. It's used in the chat prompt, in replies (your name for "boss"), for "message me", for nicknames, in the morning brief, and as a fallback number for reminder texts.
- **Form filling in Loki Browser.**
  - `fill_profile` puts your name, email, phone and username into empty sign-up and login fields. It never fills password, OTP or card fields.
  - `fill_login` fills a login you saved in the Vault, but only if you ticked "Loki may fill this login". It only fills on the exact same site, over https: `github.com` matches `github.com` and its subdomains, but never `github.com.evil.io`, look-alike names or anything a page tells it. Loki works out the site from the page's real address and checks it again inside the page.
  - Passwords never go to the model or the log. Password, OTP and card fields show up to the model as "(filled, hidden)".
  - OTPs, captchas and card details still go to you through Take over / I'm done / Skip, and pay and order buttons are still blocked.
  - Saved logins you allow are copied, encrypted with a device key, so Loki can fill them in the background. Viewing logins still needs your fingerprint or screen lock.
- **Old messages stay old.** Replies like "I've sent the WhatsApp message" written with a curly apostrophe got past the check for fake "done" claims; now they're caught. If the model tries to send the last message again in reply to a new, unrelated message, Loki asks first.
- **Updating keeps everything:** your chats, settings and WhatsApp Web login, plus your old owner name, which moves into the profile.
- **Privacy check:** `ApkPrivacyScanTest` scans the built APK (dex, resources, libraries) for the original developer's name, college, city, GitHub handle and email. CI fails if any of them show up.

## New in 1.7.2: WhatsApp messages go to the right person with the right words

What went wrong with 1.7.1 on the phone: "send a message on whatsapp to rahul saying, welcome home mate" was read as a message to "rahul saying, welcome home" with the text "whatsapp", so nobody was found. "no no on your browser open whatsapp and search for contact rahul and text him welcome home" went to the general browser loop instead of the WhatsApp steps.

- New message parser (`WaText`). It handles "saying", "that", "with", "telling him", commas, "to X: msg", "msg to X", "send X a message ...", "search for X and text him ...", "say/wish ... to X" and greetings. It keeps the words exactly as you said them, so "mate" stays in "welcome home mate".
- Anything that asks to message someone on WhatsApp goes to the WhatsApp steps. The model is only used if those steps can't handle it.
- WhatsApp steps:
  - clear the old search text first
  - wait until the search results stop changing
  - open the chat with a row-level tap (pointer and mouse events on the row itself), falling back to ArrowDown + Enter and then a real tap
  - check the chat header shows the right name, both before typing and before sending
  - only use the message box in the open chat's footer, never the search box
- Browser loop:
  - marks each text box as SEARCH-BOX or MESSAGE-BOX
  - if the same step is asked for a third time in a row, skips it and makes the model plan a different way; stops after three of those
- Real taps are rescaled when the hidden view's size doesn't match the page's pixel ratio, and a view that hasn't been laid out gets the phone's size first.
- Tests:
  - a new WhatsApp Web mock in the phone layout (real Lexical, rows that only open on a row mousedown, delayed search results, stale search text, a decoy box in the chat header)
  - run in headless Chrome at 412x915 with pixel ratio 2.625 (Nothing Phone 2)
  - both of the messages above plus 22 other phrasings, from what you type to the sent message bubble

## New in 1.7.1: the browser works hidden, in the background

What happened on the phone with 1.7 (Bypass on): "yeah mate can you send a message on whatsapp on your browser to rahul which greets him welcome to India" opened WhatsApp Web, searched, opened the chat with RAHUL, then stopped with "couldn't type into the message box". After that, "don't open you just do it in background redo the task" got a plain "Boss, what do you need?".

Why typing failed: WhatsApp's message box is a Lexical editor, and Lexical applies `execCommand('insertText')` a moment later, not right away. 1.7 checked the box in the same call, so it saw it empty. It then fired its backup input events too, and the box ended up holding the message three times. The exact-text check failed, and clearing it again didn't work either, because Lexical hadn't picked up the selection yet. I reproduced this in the tests with the real `lexical` npm package.

What changed:

- **Loki's browser is hidden.** It is a WebView owned by the Loki app, living in a `Presentation` on a private `VirtualDisplay`, so it never comes on screen.
  - It is laid out at 412 x 915 css px, so WhatsApp shows its phone layout.
  - It keeps running JS, timers and frames with Loki in the background.
  - A foreground service (`BrowserService`) keeps the app alive while it works. Its ongoing notification shows the current step.
  - It uses the same cookies and storage as before, so your logins carry over.
  - Tasks never start the browser screen. It only opens when you ask ("open your browser") or tap **Open browser**. Opening it shows the same live page, and closing it puts the page back into hiding, still running.
  - The orange strip is gone. Progress shows only in the chat's tool log ("hidden browser › …") and in the notification.
  - Background pin / Mac jobs run in their own hidden tab too. The visible job screen is gone, and so is the "Display over other apps" permission.
- **Typing, step by step with a check after each step.** Loki clicks and focuses the box, then tries these ways in order until one works:
  1. `execCommand('insertText')`
  2. a `beforeinput` InputEvent
  3. a synthetic paste (`DataTransfer`)
  4. the WebView's own text input (InputConnection `commitText`)
  5. real key events, one per character

  After each try the box must hold exactly the text (not twice, not half). Between tries it is emptied: select, wait for the editor to see the selection, delete. The generic agent's `type` action uses the same routine. If every try fails, the reply says what the box looked like.
- **Send** is the `Send` button (or `span[data-icon*=send]`), with Enter as the fallback. Loki still says "Sent" only after reading the new bubble back with a tick.
- **When Loki needs you** (a WhatsApp QR / link page, a login, an OTP or a captcha), you get a notification ("Loki needs you to log in to WhatsApp Web") and a chat card. Both have three buttons:
  - **Take over** opens Loki's browser on that page.
  - **I'm done** hands control back to Loki.
  - **Skip** stops the task.

  The browser also shows I'm done / Skip at the top while you're in it. Loki waits up to 10 minutes and carries on by itself when the page no longer needs you. In the generic agent, QR and captcha gates are detected on the page. For logins and OTPs the model asks with `ask_user`. Loki still never types passwords, OTPs or card numbers.
- **Follow-ups**: "redo the task", "try again", "retry", "do it again" and "do it in background" re-run your last task (kept across restarts). If it already went through, Loki asks before doing it again.
- "send a message on whatsapp to X which greets him welcome to India" is understood without the model and becomes "Welcome to India!".
- "open youtube" / "search X" now load in the hidden browser. A search reads the top results back to you.
- Tests:
  - `WhatsAppLexicalChromeTest` runs every typing way, Enter-to-send, the fallbacks, a box that takes nothing, the login ping and resume, and your two exact messages, against real Lexical (`app/src/test/resources/wa/lexical_mock.js`, built from `lexical_mock.entry.js`).
  - `NeverShowsBrowserTest` runs full chat tasks through the real Android classes and checks that no activity is ever started.

## New in 1.7: Loki works only in its own browser

I recorded 1.6.2 on the phone. Here is what actually happened:

- **"now send hi message to rahul on whatsapp"** (Bypass on): the message *was* sent (two ticks at 12:17 in WhatsApp Web), but Loki said "Not sent". It checked for the sent bubble with `#main .message-out`. Loki Browser shows WhatsApp's narrow one-pane layout, and that layout has no `#main`.
- **"send a message to rahul saying "hi" on whatsapp"**: the quotes went out as part of the message (`"hi"`), and Loki again said "Not sent".
- **"say hi to rahul on whatsapp"**: no rule matched "say X to Y", so the on-device model picked `open_app(whatsapp)` and only opened the WhatsApp app.
- **"... from your browser"**: about 35 s of on-device model time. The search and pick worked, then "the chat didn't open", because in the narrow layout the message box wasn't found in time.

What changed:

- **No phone control any more.** The accessibility services, opening other apps, dialer and SMS intents, the Contacts permission, the shopping/food/ride/maps app tools and game sessions (screen recording) are all gone. Loki acts only inside Loki Browser. Chat, memory, the offline model, reminders, pins, the vault and voice (now the same as typing in chat) stay.
  - What I kept on purpose: Loki's own reminder side (SMS and ring to the feature phone, SMS commands, call screening). That is the agent phone texting *me*, not Loki driving other apps. Remove `SEND_SMS` / `CALL_PHONE` if you want it fully browser-only.
- **Loki Browser is now an agent browser** (built like browser-use / Playwright agents):
  - Every step, an injected script (`app/src/main/resources/loki/agent.js`) lists the interactive elements on the page. For each one it records an index, role, text, aria-label, placeholder, whether it's editable, whether it's a password/OTP/card field, and its position.
  - The model answers with one action by index: click, type, clear, key, scroll, wait, navigate, back, read or done.
  - Actions use real events. Clicks send pointer and mouse events. Typing uses `execCommand('insertText')` / `beforeinput`, so editors like WhatsApp's Lexical take it.
  - If the page doesn't react, Loki falls back to a native tap (MotionEvent at the element's screen spot) or native typing (InputConnection / key events).
  - After each action Loki waits for the page to settle and checks whether anything changed.
  - There is a 25-step budget, with loop and stuck detection.
  - Every step shows live in the chat ("browser › 3/25 · click [5] "Search" ✓"). Since 1.7.1 this happens in the hidden browser only.
  - In chat it is one tool, `browser_task(goal)`. "search lofi on youtube" and "open linkedin in your browser and check my notifications" go straight to it.
- **WhatsApp recipe rebuilt against the recording** (`whatsapp.js`):
  - It works in both the narrow and the wide layout.
  - If a chat is already open, it goes back to the chat list first.
  - It finds the message box by footer / aria-label "Type a message" / `data-tab=10`, or the lowest box on screen.
  - Waits are longer (slow chat opens).
  - If script input is ignored, it falls back to native taps and typing.
  - It only says **Sent** when a *new* outgoing bubble with exactly your text shows a tick. It finds the bubble by `data-id="true_…"`, `.message-out` or the tick icons, whichever is there.
  - A bubble still on the clock is reported as "waiting to send", not "sent".
  - Quotes around the message are removed.
  - "say hi to X on whatsapp" and "... from your browser" are understood without the model.
- **Rules that didn't change:** never type into password / OTP / PIN / card fields; never press pay / buy / order / book. In *Ask for everything*, send / post / submit (and Enter in a chat box) wait for your yes. *Bypass* does them itself.
- **Your WhatsApp Web login carries over.** Same WebView storage, same desktop user agent.
- **Tests run in a real browser.** `WhatsAppWebChromeTest` and `BrowserAgentChromeTest` start headless Chrome set up like the phone (412 px wide, DPR 2.625) and run the same scripts and Kotlin code. They use three pages:
  - the real WhatsApp Web login page (saved, scripts stripped, QR token removed)
  - a WhatsApp stand-in whose editors ignore plain DOM edits like Lexical does (narrow/wide, slow, offline, "real taps only" variants)
  - a small shop page with password/OTP fields, a Buy button and a Post button

  My exact messages from the recordings are regression tests. These tests are skipped if Chrome isn't installed. CI has it.

## New in 1.6.2: Loki sends WhatsApp messages and drives Loki Browser

In 1.6.1, "send hi message to rahul on whatsapp" only opened WhatsApp. Now it does the job, inside Loki Browser, using the WhatsApp Web login you already have there (same WebView storage and cookies, desktop user agent like before, so the login survives the update).

- **Messages:** "send hi message to rahul on whatsapp", "open whatsapp on your browser and send hi message to rahul", "message rahul hi", "tell mom that I'm on my way", "send test to me on whatsapp" (your own chat). Loki searches the chat in WhatsApp Web, opens it and types the message. If several chats match, it asks which one.
- **Mode switch in the chat bar:**
  - *Ask for everything* (default): the message is typed, then Loki asks "Send it, boss?" and presses send only after you say yes (or tap SEND IT).
  - *Bypass permissions* (orange): Loki presses send by itself.
  - In both modes Loki reads the last sent bubble back and only says "Sent" when it sees your text there, with its tick status.
- If WhatsApp Web isn't logged in, Loki shows the login page and waits up to 3 minutes for you to log in, then carries on.
- **SMS:** "sms mom reached home" opens your SMS app with the text typed (asks for Contacts access the first time). You tap send.
- **Browser control for any site:** the chat model can use browser_open / browser_read / browser_click / browser_type / browser_press_enter / browser_scroll, step by step (max 8 steps), with every step in the tool log.
- **Never, in any mode:** typing into password, OTP, PIN or card fields; pressing pay / order / book / buy buttons. In Ask mode, send / post / submit buttons and Enter in a chat wait for your yes.
- Loki Browser has a "UA: desktop/mobile" button for other sites. WhatsApp Web always stays on desktop.

## New in 1.6.1: chat opens the right thing

Fixes a real chat from 1.6 where "check WhatsApp in your browser" opened LinkedIn and the offline model then said it couldn't browse.

- New chat tools: `open_app` (WhatsApp, YouTube, Instagram, Gmail, Telegram, Spotify, Maps and more, with a WhatsApp chat link for a number), `open_url` (any website in Loki Browser, e.g. web.whatsapp.com), `web_search` (Google in Loki Browser) and `dial` (fills the dialer, you tap Call).
- "open X", "check X in your browser", "search ...", "call 98765 43210" and "can you see my X" are handled by rules before the model, so a small model can't pick the wrong app. "Check in your browser" uses the app you just talked about. "not linkedin" is respected.
- If the model still picks a different app or site than the one you named, Loki opens the one you named.
- Reply checker: plain-text "opening / checking / searching ..." with no tool behind it is replaced, and so are replies that contradict what Loki can do (saying it can't browse or open the dialer, or saying it can read your messages).
- What Loki says it can and can't do now follows what you granted. Without Accessibility it says plainly: it can open apps and links, it can't see inside other apps. It never reads private chats.
- No more off-topic offers (games, schedule, pins) unless you brought them up. The schedule is only reference for the model.

## New in 1.6: keeps working in the background

Loki now keeps going when it's closed, the screen is off or it's swiped from recents:

- The agent runs as a foreground service with a quiet notification. After a swipe-away an alarm brings it back; after a reboot or an update the boot receiver does.
- A WorkManager job every 15 minutes re-runs the scheduler, scheduled bots, pins and job summaries, even if Nothing OS killed the process. The slow work after each tick also runs as WorkManager work now, so it finishes.
- Hands-free ("Hey Loki") comes back by itself if the hands-free accessibility service is on. Otherwise you get a "Tap to resume hands-free" notification, because Android 14+ doesn't let any app turn the mic back on from the background.
- The hands-free notification has Mute and Stop. The CPU is only kept awake while a command runs.
- Setup step 8b checks that background running is allowed. On a Nothing Phone: App info → Battery → **Unrestricted**.

Game sessions still need you to start them (Android asks for screen-capture permission every time), and they can't come back on their own if Android kills the app.

## New in 1.5

### Video editor (CONFIG → Editor)

A timeline editor built on Media3 Transformer, in the same black/red HUD style.

- **Projects** are saved as JSON in the app's storage with their media copied in, so they survive
  the gallery being cleaned up. Duplicate, rename, delete. Every change autosaves.
- **Tracks:** main video track (videos and photos), text track, music/voice-over track and a
  sticker track (PNG/JPG logos and stickers). Tap the timeline to move the playhead (▲).
- **Cutting:** split at ▲, trim start/end to ▲, reorder (◀ ▶), delete, add more clips.
- **Speed:** 0.25x to 4x per clip, and ramps (montage 1→3→1, slow-mo hit, build-up, ease out).
- **Transitions:** fade from black, white flash, zoom punch, into each clip.
- **Looks:** 8 filters (mono, sepia, warm, cool, vivid, faded, noir) with strength, your own 3D
  `.cube` LUTs, crop presets, and aspect ratios 9:16, 1:1, 16:9, 4:5.
- **Keyframes:** zoom and pan at the playhead; the editor eases between them.
- **Text:** title, caption and label styles with short fades. **Auto-captions** come from offline
  speech to text (Vosk, same model as voice) and handle speed changes and trims.
- **Music:** add any audio file, set volume, loop, fade in/out, and **ducking**: music drops to 25%
  while captions are on screen.
- **Undo / redo** (100 steps).
- **Export** at 720p or 1080p, 30 or 60 fps, H.264 + AAC, saved to Movies/Loki. Progress is shown.
- **Preview:** a still frame at the playhead with the filter and text drawn on top, and **▶ play**
  through Media3's CompositionPlayer.

**Loki and bots can edit too.** New tools: `video_projects`, `video_new`, `video_quick_edit`,
`video_edit` (aspect, filter, speed, ramp, transition, text, title, music, duck, volume),
`video_captions` and `video_export`. Try "cut my last game into a 30 second short with a vivid
filter and export it". A new **Editor** bot template has only these tools. The **Game Session**
bot gets them as well.

**Game sessions** now go through the editor. The session becomes a project (the recording is
kept for the last 2 sessions), the same auto-edit is turned into clips and text, and the editor
exports it. If that export fails, the 1.4 exporter is used, so a session still ends with a video.
Re-edit it any time in CONFIG → Editor.

### Hands-free voice (CONFIG → Voice)

- **Offline wake word:** say "Hey Loki", wait for the beep (and the Glyph pulse), then talk. The
  wake word, commands and the stop word are all recognised on the phone by Vosk with a small
  Indian English model (38 MB download, checked by SHA-256, Apache 2.0). Only the command text goes
  to the chat model, the same as typing it.
- **Spoken replies** use the phone's text-to-speech in the FRIDAY tone, shortened for speech (no
  lists or links read out). It picks an Indian or British English voice if one is installed.
  Voice turns also show up in CHAT.
- **Phone control** goes through a separate accessibility service, **Loki hands-free**:
  - open any app by name
  - scroll, back, home, recents, notifications
  - read the screen out loud
  - "tap <button>", "type <text>"
  - multi-step tasks like "open YouTube and search lofi beats"
  
  For tasks, the agent reads the accessibility node tree first. Only when there's too little to go
  on (games, custom-drawn screens) does it send a screenshot to the vision model from CONFIG →
  Game. It takes one step at a time and stops after 12 steps.
- **Same hard rule as the apps:**
  - It never taps pay, buy, place order, book, request ride, subscribe, add money, UPI or anything
    with a price on it, and no spoken "yes" unlocks these.
  - It never types into password, OTP, PIN, CVV or card fields.
  - Send, post, share, delete, call, install, allow, log out and add to cart need a clear spoken
    "yes". Silence or anything unclear counts as no.
  - Buttons with no label also need a yes.
  - The check runs twice: once in the agent and again in the accessibility service, on the real
    node text and its row.
- **Stop word:** "stop" or "cancel" any time while it's working.
- **Battery:** pauses below a battery level you pick (default 20%), while battery saver is on, or
  whenever it isn't charging if you turn on "only while charging". A notification with **Stop
  listening** shows whenever the mic is on.

## New in 1.4

### Apps: shopping, food, rides and Maps

Loki can now use **Amazon, Swiggy, Zomato, Blinkit, Swiggy Instamart, Zepto, Google Maps, Rapido,
Ola and Uber** from chat. Every app is **off** until you switch it on in CONFIG → Apps.

**The hard rule: Loki never pays, never places an order and never books a ride.** It searches,
compares, fills the cart or picks the ride, then shows a red *ready in <app> · your tap* card. You
open the app from the card and tap Pay / Book yourself. There is no setting that changes this:

- every tap inside another app goes through one check (`apps/SafeTap.kt`) that refuses anything
  with pay, place order, checkout, confirm, book, request, slide, UPI, card, wallet and so on. The
  accessibility helper checks the real button text (and its parent's) again before clicking;
- OTP, CVV, card-number and UPI-PIN lines are dropped from the screen text before anything reads
  it, and no payment details are ever stored;
- a reply that says "ordered", "paid", "booked" or "order placed" is replaced with a correction,
  even after a tool ran. The only time Loki mentions a confirmation is when the app itself showed
  one after *your* tap (it then says "Swiggy shows: Order placed, that was your Pay tap").

None of these apps has a public API for ordering, so it works like this:

| App | How Loki drives it | Needs the app helper for |
| --- | --- | --- |
| Amazon | search link; official add-to-cart page for an ASIN (B0...) | reading prices, ADD from search |
| Blinkit, Zepto, Instamart | search links | prices, ADD, cart count |
| Swiggy | search link (or typing) | menu prices, ADD |
| Zomato | no links: opens the app and types the search | everything |
| Google Maps | official links: navigation, search, directions | reading places and travel time |
| Uber | official link with pickup = current location and drop set | reading fares, picking a ride |
| Ola | app link with the drop (best effort, may open on home) | reading fares, picking a ride |
| Rapido | no links: opens the app and types the drop | everything |

New chat tools: `search_products`, `compare_prices`, `food_search`, `add_to_cart`, `open_cart`,
`ride_quote`, `book_ride_prepare`, `navigate`, `find_places`, `eta`. Common asks skip the model:
"order me a pizza" (→ food search, nothing ordered), "get milk from blinkit", "book an uber to the
airport" (→ ride picked, you book), "how much is a cab to college", "navigate to MG Road",
"how long to reach the airport", "find coffee shops near me", "compare prices of amul butter".
Results show as log lines under the tool call. "Added to cart" is only said when the cart count on
screen really went up after the tap.

**App helper.** The reading and tapping is an Android accessibility service called *Loki app
helper*, limited to those ten apps plus the two games. Turn it on in Settings → Accessibility →
Installed apps (Setup step 13). Without it, only the links work: Loki opens the right screen and
you take it from there.

### Bots

CONFIG → Bots. Each bot has a name, a glyph, its own persona, a model (or the normal chain), a
list of allowed tools, an optional schedule, its own chat history and notes, and a daily action
cap. Templates: **Pin Maker**, **Job Watcher**, **Shopper**, **Study Buddy**, **Game Session**.
Create, edit, clone, delete, chat with a bot, or *run task now*.

- **FRIDAY** is the main bot and is the CHAT tab. It can hand a task to another bot with the
  `handoff` tool and reports back with that bot's answer and tool lines. Only FRIDAY hands off,
  and only one level deep.
- Schedules: `daily 09:00`, `weekdays 18:30`, `weekends 10am`, `mon,wed 9:15`, `every 2h`, or
  simple cron (`30 7 * * 1-5`). Nothing faster than every 15 minutes. A run missed by more than
  30 minutes (phone off) is skipped, not caught up. Finished runs post a notification.
- Same rules for every bot: only its own tools, the same never-pay guard, honest results, the
  daily cap (refusals don't count) and an **audit log** of every tool call (CONFIG → Bots → audit
  log).

### Game sessions (opt-in)

CONFIG → Game, or a bot made from the Game Session template. Loki opens **Clash of Clans** or
**Minecraft (Bedrock)**, plays for a set time, records the screen and cuts a **30-60 s vertical
short** into `Movies/Loki`. It never posts anything.

- Recording uses Android's screen capture. Android shows its own *Start now* prompt for every
  session, so a scheduled run waits for that tap (a notification takes you there).
- Taps and swipes go through the app helper. Every few seconds a screenshot goes to a vision model
  (Gemini or NVIDIA, your key from Settings) which answers with taps in JSON. Anything labelled buy,
  gems, shop, offer, pass or a price is dropped. Without a key, or when the model fails, simple
  built-in routines run (CoC: collect, train, attack; Minecraft: walk, mine, build).
- Stops on the time limit, the STOP button in the notification, the model saying stop (login or
  purchase screen), or when the game has been out of front for 30 s.
- The edit (Media3 Transformer): idle parts are cut, calm parts sped up 2x, the busiest bits kept
  to fit 60 s, a title on the first clip and short captions from what the bot was doing.
- **Clash of Clans: Supercell's Terms of Service ban bots.** Accounts can be suspended or banned.
  CoC stays blocked until you accept that warning in CONFIG → Game.

## New in 1.3

**New look.** The whole app is a dark terminal / HUD style now: black screen, thin gauges, faint
scanlines, square buttons and a dot-matrix font for big numbers. Four tabs at the bottom:

- **HOME**: next event in a big ring with a countdown, gauges for pins, job updates, battery and
  the offline model, a short status line from Loki built from real numbers, a quick input that goes
  to chat, and the last few lines of the action log.
- **CHAT**: chat with tool calls shown as log lines (see below).
- **PINS**: the next pin waiting for review on top (image, slot, mode, board, text) with
  Approve / Skip / Redo, then the rest of the queue and the products list.
- **CONFIG**: Settings (model chain with Test and up/down, persona, Glyph), Setup, Agenda, Vault,
  Images, Jobs, Model, Log, Loki Browser and Licences.

Text colours were picked to pass WCAG AA (4.5:1 or better; there's a unit test for it). Buttons and
tool results give small vibrations. Fonts are bundled, all under the SIL Open Font License:
Doto (big numbers), Space Grotesk (body text) and Share Tech Mono (labels). The licence texts are
in CONFIG → Licences.

**Chat persona.** Chat has its own personality now: calm, a bit dry, loyal, calls me "boss" now
and then, and gives full answers instead of one-liners. SMS replies stay short. There's a
**SMS sarcasm** switch in Settings if you want the SMS side drier too (off by default).

**Chat can actually do things now (tool calls).** The model can answer with one line of JSON like
`{"tool":"add_reminder","args":{"date":"tomorrow","time":"10:00","text":"Submit DBMS"}}` and the
app runs it. Only these tools exist:

| Tool | What it does |
| --- | --- |
| `add_reminder` | adds a reminder (same as SMS REMIND) |
| `cancel_reminder` | cancels the one reminder whose text matches |
| `read_agenda` | reads today / tomorrow / a date |
| `list_jobs` | job and internship updates from notifications |
| `plan_pins` | plans today's pins into the review queue |
| `pin_queue` | what's waiting or approved |
| `post_next_pin` | posts the next pin that I already approved (never skips review) |
| `make_image` | makes an image with the image chain |
| `open_site` | opens a site from Loki Browser's list (Pinterest, Instagram, LinkedIn, ...) |

How it behaves:

- Simple requests like "remind me to submit the DBMS assignment tomorrow at 10" or "what's on
  tomorrow" are caught by a few fixed patterns and go straight to the tool, so they work the same
  even with the small offline model.
- Every tool run shows up under the reply as `> add_reminder(...)` and `✓ OK · id r-118` (or
  `✕ FAILED · ...` in red). Loki only says "done" after the tool really worked.
- Reminders, cancelled reminders, planned pins and made images have an **Undo** button.
- Anything else (email, payments, logins, ...) gets an honest "I can't do that from here" instead
  of a made-up "done". If a normal answer still claims it did something ("reminder set", "access
  granted", "I've sent ..."), that answer is replaced with an honest one.
- Money questions (stocks, SIPs, mutual funds, crypto, tax, loans, ...) get a small
  *Not financial advice* note under the answer.
- Chat tools can be turned off in Settings (**Chat tools**); then chat only talks.

**Glyph lights (Nothing Phone).** On a Nothing phone with Android 14 or newer, Loki can use the
Glyph lights on the back. It's off by default: CONFIG → Settings → *Glyph lights* → **Use the
Glyph lights**. Each use has its own switch:

- progress on the camera ring while the offline model downloads or an image is being made
  (image APIs don't report progress, so that bar is an estimate that jumps to full when it's done),
- a short flash of all lights for important job updates (interview, offer, test, shortlist),
- a countdown ring in the last few minutes before a reminder or event alert (5 minutes by
  default), then a flash,
- a slow pulse while a pin is being posted or chat is thinking.

**Test lights** in the same section runs a quick progress bar and a flash. On other phones the
switches do nothing and nothing breaks.

Limits: Nothing only lets an app drive the lights **while it is open on screen**, so the countdown
and job flash only show if Loki is in front at that moment (pin posting always is). The lights
library is Nothing's Glyph Developer Kit. It has no licence file in its repo, so it is not stored
in this repo: the build downloads it from Nothing's GitHub and checks its SHA-256.

**Glyph key.** Nothing's docs say apps need an API key, except that the rule was dropped on
Nothing OS 4.0 (Android 16) for every phone except the Phone (1). So:

1. Check *Settings → About phone* on the Phone (2). If it says Nothing OS 4.0 or later, just turn
   the switch on and press **Test lights**. Done.
2. If the test shows nothing (older Nothing OS), ask Nothing for a key: email
   GDKsupport@nothing.tech with what the app does, the package name `com.loki.agent` and the
   SHA-1 of the release signing certificate. They reply with a key.
3. Build with the key: `./gradlew assembleRelease -PlokiSigning=... -PlokiGlyphKey=THE_KEY`. The
   key goes into the app manifest at build time and is never stored in the repo. Without
   `-PlokiGlyphKey` the build uses Nothing's test key `test`, which only works with the
   developer setting `adb shell settings put global nt_glyph_interface_debug_enable 1` (it turns
   itself off after 48 hours, needs a computer).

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
| `STATUS` | service, next alert, offline model, pins today, job alerts on or off |
| `APPS` | job updates from the last 7 days |
| `IMAGE a cosy study desk at night` | makes the picture, saves it to Pictures/Loki, texts back the file name |
| `PAUSE` / `RESUME` | stop / restart pin posting |
| `HELP` | list of commands |
| anything else | "unknown command", or a model reply if that's switched on |

Calling the agent phone from the owner number = instant `TODAY`.

## Install and set up on the phone

1. Download `Loki-Agent-1.5.apk` (or the debug APK from the Actions tab) and open it. It updates
   1.0-1.4 in place and keeps your data. Allow "Install unknown apps" for your browser/files app.
   If Play Protect warns, tap *More details → Install anyway*.
2. Make sure the phone has a screen lock (PIN + fingerprint). The vault needs it, and pin jobs open
   over the lock screen so it can stay on.
3. Open **Loki Agent → CONFIG → Setup** and go top to bottom:
   1. Owner number: your feature phone number with +91.
   2. Notifications → Allow.
   3. SMS → Allow. Phone → Allow. Calendar → Allow.
      On Android 13+ a sideloaded app can get a **"Restricted setting"** popup for SMS/phone and
      for notification access. Fix: *Open app info → ⋮ (top right) → Allow restricted settings*,
      then press Allow again.
   4. Call screening role → pick Loki Agent.
   5. Exact alarms → allow (on Android 14/15 this is usually already on).
   6. Battery optimisation → Allow.
   7. (Not needed since 1.7.1: pins post in Loki's hidden browser, so "Display over other apps" can stay off.)
   8. Notification access → turn on **Loki job alerts**.
   9. Offline model → **Download** Qwen2.5 3B (2.1 GB) on Wi-Fi. It keeps going with the screen
      off; if it stops, tap the button again and it resumes.
   10. Cloud keys (optional, faster answers): CONFIG → Settings → Chat models. Paste a Groq key
       (console.groq.com), a Gemini key (aistudio.google.com) and/or an NVIDIA key
       (build.nvidia.com) and press **Test** next to each. The Gemini and NVIDIA keys are also used
       for images.
   11. Open Loki Browser and log in to Pinterest with email + password, not "Continue with Google"
       (Google blocks sign-in inside app browsers).
   12. App info → Battery → **Unrestricted**. Nothing OS is strict about background apps; skip this
       and reminders will stop after a while.
   13. Voice (optional): CONFIG → Voice → **download** the speech model (38 MB), **allow microphone**,
       switch on **"Hey Loki"**. Say "Hey Loki", wait for the beep, then "what's on my agenda".
       Voice is the same as typing in chat.
   14. Loki Browser: open it (CONFIG → Browser, or say "open your browser"), go to web.whatsapp.com once
       and log in (on the same phone use "Link with phone number"). Log in to any other site you want Loki
       to work on. After that Loki works in it hidden; if a login expires you get a "Loki needs you"
       notification. Allow Loki's notifications. Optional: CONFIG → Bots, CONFIG → Editor.
   (1.7 removed the old App helper / Hands-free accessibility steps, CONFIG → Apps and CONFIG → Game.
   If you had them on, you can switch them off in Settings → Accessibility; the services no longer exist.)
4. Also on Nothing OS: open recents and lock the Loki card (long press → Lock), and keep the
   Google Calendar account syncing on this phone. In Gmail settings keep notifications on for the
   inbox (Loki only sees mail that makes a notification).
5. Press **Test: reminder in 1 min**. The feature phone should get a text and a ring.
   Reply `OK` and check CONFIG → Log.
6. If the phone sits on charge all day, turn on the battery charge limit (Battery → 80%) if your
   OS version has it.

### Pins

1. CONFIG → Settings → Pins: Amazon tag (like `yourtag-21`), default board, brand line, pins per day,
   picture type (product photo / generated / generated background + photo) and style. Save.
2. Pins → Products: add products (title, description, link, board, tags, photo from the gallery)
   or **Import CSV** with the columns `title, description, link, board, tags`
   (see `mac/products.example.csv`, photos are added in the app afterwards).
3. Pins → Review queue: turn the planner on. Each morning after 07:00 it makes the day's pins; or
   press **Plan today now**. Check each pin and press Approve or Skip.
4. Approved pins post at their time, in Loki's hidden browser, as long as you aren't using Loki
   Browser at that moment.

### Offline model presets

| Preset | File | Download |
|---|---|---|
| Qwen2.5 3B Instruct Q4_K_M (default) | `Qwen/Qwen2.5-3B-Instruct-GGUF` | 2.10 GB |
| Gemma 3 4B it Q4_K_M | `ggml-org/gemma-3-4b-it-GGUF` | 2.49 GB |
| Llama 3.2 3B Instruct Q4_K_M | `hugging-quants/Llama-3.2-3B-Instruct-Q4_K_M-GGUF` | 2.02 GB |
| Qwen2.5 1.5B Instruct Q4_K_M (light) | `Qwen/Qwen2.5-1.5B-Instruct-GGUF` | 1.12 GB |

All come straight from Hugging Face and are checked against the SHA-256 from the file listing.
Models are stored in the app's own folder (deleted if the app is uninstalled). Context is 2048
tokens by default (4096 possible), 4 threads by default (4-6).

## Limits (read this)

- **No talking on SIM calls.** Since Android 10 normal apps can't play audio into a call or hear
  the other side without root. Loki only rings you as a nudge and puts the details in the SMS.
- Ringing hangs up after 30 s (configurable). Hanging up uses an older Android API; if a
  phone ignores it, the network ends the unanswered call on its own.
- Some Android builds don't pass calls from saved contacts through call screening. Loki has a
  backup that still notices the owner calling and sends the schedule, but then the call is not
  auto-rejected.
- SMS costs whatever your plan charges. Long texts get cut at about 480 characters.
- The vault lives only on this phone. If you remove the screen lock or factory reset, the Keystore
  key is gone, so export a backup now and then and keep the passphrase somewhere safe.
- **Offline model:** a 3B model on the phone is slower and less smart than the cloud ones. Expect
  a few seconds to load and a few words a second; the first answer after it was freed takes
  longest. It uses about 2.5-3 GB RAM while loaded. The wrapper has been tested on a Linux PC
  build, not yet on the phone itself.
- **Posting through the browser is against how Pinterest wants pins made** (they want their
  API). Even with pauses, slow typing and the review queue, an account posting by script can get
  flagged or limited. Start with 1-2 pins a day and watch.
- The Pinterest selectors in the flow have not been tried on the live site yet. Expect the first
  runs to fail at some step; the SMS says which. Fix: open Loki Browser on that page, tap
  "Dump page", fix the selectors in a copy of `app/src/main/assets/flows/pinterest_pin.json` and
  load it in Pins → *Load flow file*.
- A pin job takes over the screen for a minute when it starts. If the phone is in your hand at
  that moment, let it finish.
- Generated images: providers can refuse some prompts, and free tiers have daily limits. If image
  generation fails for a pin, the product photo is used; a product with no photo is skipped.
- Job alerts only see what shows as a notification. If Gmail groups or mutes a mail, Loki misses it.
  Notification text is short, so the SMS has the sender and subject, not the whole mail.
- If a site asks for an OTP during login, it goes to that account's phone number.
- **Apps:** none of the shopping, food or ride apps has a public ordering API, so reading prices and
  tapping ADD works off the visible screen text. A layout change in an app can break it; Loki then
  says it couldn't read the screen and leaves the app open for you. Prices compared across apps
  don't include delivery fees, surge or coupons. The Ola link officially needs a partner token and
  may just open the home screen. Geocoding the drop uses Android's Geocoder, which can pick the
  wrong place for vague names, so check the drop before you book. Tested with fake screens in unit
  tests, not against the live apps yet.
- **Accessibility services** are something Google Play reviews strictly. This APK is sideloaded,
  so that's not a problem here, but Android 13+ may need "Allow restricted settings" in App info
  before the helper can be switched on.
- **Game sessions:** the built-in routines tap fixed spots for a 20:9 phone in landscape, so they
  are rough. Vision costs one API call every few seconds (free tiers run out). Android 14 asks for
  screen-record permission every session; there is no way to make it permanent. No game audio is
  recorded. Captions are plain text overlays, one per clip.
- **Editor transitions** fade from black or white, or zoom-punch, into a clip. They aren't
  overlapping cross-dissolves, because Media3 1.5 can't overlap two clips on one track.
- **Editor overlays** are pictures (stickers, logos). Picture-in-picture video isn't supported.
- **Ducking** follows the captions, so music only ducks where there are captions. Volume changes
  in steps (the fades are 4 steps), not as a smooth curve. Ramps are exported as short
  constant-speed pieces, so a ramp is very slightly stepped.
- **60 fps** export only gives real 60 fps if the source was filmed at 60. Nothing is interpolated.
- **Preview:** ▶ play uses Media3's CompositionPlayer, which is still experimental. On some phones
  it may not start; the still frame and the export always work. Text in the still preview is
  placed approximately. Stay on the export screen until it says saved.
- **Captions** use the small offline model: English only (good with Indian accents, not Hindi),
  worse with music or noise behind the voice, and spelling can be off. Fix lines in the text tab.
- **Game recordings** are kept for the last 2 sessions so they can be re-edited (about 60 MB per
  recorded minute); older ones are deleted.
- **Wake word:** "Loki" isn't a word the offline model knows, so it listens for "hey low key" /
  "okay low key" / "low key". Close-sounding words like "lucky" can also wake it. It works best if
  you say "Hey Loki", wait for the beep, then speak. Saying the command in the same breath only
  works when it comes through clearly. This was tested with computer-generated voices on a PC, not
  yet with a real voice on the phone's mic.
- **Voice recognition** runs offline, so it's less accurate than Google's online one, and noisy rooms
  make it worse. It can't hear you during a phone call or while another app holds the mic.
- **The mic service** can only start while Loki is on screen (an Android 14 rule). After a reboot,
  open Loki once and it turns itself back on. Android shows the green mic dot all the time while
  it's listening.
- **The spoken voice** is the phone's text-to-speech engine. "FRIDAY" is the wording and tone, not
  a custom voice.
- **Phone tasks** need one model call per step, so expect a few seconds per step on cloud models
  and slower, weaker step choices on the offline 3B model. The screenshot fallback sends
  screenshots to Gemini or NVIDIA. Turn it off in CONFIG → Voice if you don't want that. Apps
  drawn without accessibility info (most games, some Flutter apps) can only be driven through the
  screenshot fallback.
- **The safety rules** match English button text. A pay button with no text and no label gets a
  spoken "are you sure" rather than a hard block.
- **Editor and voice testing:** the logic is unit tested (timeline, edits, captions, ducking, export
  plan, commands, safety rules, phone agent). The wake/stop/yes-no grammars were checked with the
  same speech model on a PC. The Media3 export, the CompositionPlayer preview, the microphone loop
  and the accessibility actions have **not** run on a real phone yet. The emulator I had kept
  crashing, so treat the first exports and voice sessions as a test.
- **Bots** share the phone's models, so many scheduled bots at the same minute queue up.
- No on-device image generation: Stable Diffusion models are 1-2 GB more and slow on a phone, so
  images use the cloud providers only.

## Build it yourself

Needs JDK 17, the Android SDK (platform 35), NDK 27.2.12479018 and CMake 3.22.1
(`sdkmanager "ndk;27.2.12479018" "cmake;3.22.1"`). The build downloads llama.cpp v1.1.0 (checked
by SHA-256) the first time, and Nothing's Glyph library (also checked by SHA-256).

```bash
./gradlew testDebugUnitTest   # commands, scheduler, vault crypto, provider chain, downloader,
                              # images, pins, job alerts, flows, app tools and never-pay rules,
                              # bots, game sessions, editor (timeline, ops, undo, codec, captions,
                              # LUTs, ducking, export plan, tools), voice (commands, safety,
                              # phone agent, battery), plus SMS/call handling on Robolectric
./gradlew assembleDebug       # app/build/outputs/apk/debug/app-debug.apk
```

Use a local llama.cpp checkout instead of the download: `-PlokiLlamaDir=/path/to/llama.cpp`.

The llama.cpp wrapper can also be tested on a Linux laptop with a small model:

```bash
cmake -S app/src/main/cpp -B /tmp/llm -DLOKI_LLAMA_DIR=/path/to/llama.cpp -DCMAKE_BUILD_TYPE=Release
cmake --build /tmp/llm --target loki_llm
./gradlew testDebugUnitTest -PlokiLlmLib=/tmp/llm/libloki_llm.so -PlokiLlmModel=/path/qwen2.5-0.5b-instruct-q4_k_m.gguf
```

Release signing reads a properties file kept outside the repo:

```bash
./gradlew assembleRelease -PlokiSigning=/path/to/signing.properties
# storeFile=..., storePassword=..., keyAlias=..., keyPassword=...
```

The GitHub Actions workflow runs the Android tests, builds a debug APK (with the native library),
and checks and tests the old Mac scripts on every push.

## Code layout

```
app/src/main/java/com/loki/agent/
  core/    command parser, scheduler logic, SMS text, OTP filter (plain Kotlin, unit tested)
  agent/   Agent glue, alarms, boot receiver, foreground service
  comms/   SMS send/receive, ringing, call screening
  brain/   provider chain, OpenAI style client, chat persona, chat turn logic;
           tools/ = tool call parsing, the tool list, quick patterns, the "no fake done" guard;
           local/ = llama.cpp wrapper, prompt formats, model presets, resumable downloader
  images/  image provider requests and parsing, saving and sharing
  pins/    products, CSV, planner, pin text, overlay layout and drawing, review queue, posting
  jobs/    notification watcher, job alert rules, 8 pm summary
  vault/   crypto, generator, encrypted storage
  data/    settings, encrypted values, reminders, calendar, action log
  ui/      Compose screens; ui/hud/ = colours, fonts and the HUD widgets (gauges, rings, buttons)
  apps/    app tools (shopping, food, rides, Maps): deep links, screen parsing, SafeTap rules,
           the accessibility helper and the confirm-watch
  bots/    bot model, file store (chat, notes, audit), schedules, scope + caps, handoff, runner
  game/    game sessions: vision action parser, scripted routines, the session loop, auto-edit
           plan (unit tested), screen recording service and the Media3 export
  editor/  video editor: project model + JSON, timeline maths, edit ops + undo, captions, looks
           and .cube LUTs, export plan (all unit tested), project store, editor tools, the Media3
           exporter and Vosk speech-to-text for captions
  voice/   hands-free: command parsing, speakable text, battery policy, PhoneSafety and the phone
           agent loop (unit tested), the speech model download, the voice service (wake word,
           TTS) and the hands-free accessibility service
  glyph/   Glyph lights: progress maths (unit tested), the Nothing SDK wrapper, on/off checks
  flow/    flow JSON parsing and the step runner (unit tested with a fake page)
  web/     Loki Browser, the job screen, WebView setup
  bridge/  client for the optional Mac bridge
app/src/main/cpp/   JNI wrapper around llama.cpp
app/src/debug/      debug-only adb hooks for testing the editor export and speech on an emulator
app/src/main/assets/flows/pinterest_pin.json   the pin posting flow
mac/       old optional Mac scripts (bridge, pin planner, Gmail watcher), not needed any more
```

## Maybe later

- Cross-dissolves and picture-in-picture video in the editor (waiting on Media3 support for
  overlapping clips in a sequence).
- A custom-trained wake word, so "Loki" doesn't have to be matched as "low key".
- Smooth volume curves for ducking, and ducking from detected speech, not just captions.

## Advanced: Mac bridge (optional, off by default)

Version 1.1 used a Mac for pins and Gmail. All of that runs on the phone now. The code is still
there if you ever want it: CONFIG → Settings → *Advanced: Mac bridge*, switch it on, enter the
bridge URL and token, then CONFIG → Setup shows **Test: Mac bridge**. The scripts are in `mac/`
(`bash setup_mac.sh`), with their own tests (`cd mac/tests && python3 -m unittest -v test_mac`).
The bridge token travels in plain http, so only use it over Tailscale.

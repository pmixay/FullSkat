# FullSkat

An AI assistant for your phone and your watch (Wear OS, or a Xiaomi HyperOS watch such as Redmi Watch 6). The **phone app** is the core: you sign up there,
chat with Claude, GPT and Kimi models by text, voice and photos, choose models and settings, and link your
watch. The **watch app** is for speaking: tap the mic (or hold the side key), say it in Russian, read a short
answer, with graphs and figures the model draws. Both show the same conversations: everything syncs through
the server you host, never directly between the devices. Several people can use one server, each with their
own account.

* **Phone app** (`phone/`): Kotlin, Jetpack Compose Material 3. Choosing or installing the server, sign-up,
  dialogs, chat with images from the gallery or the camera, voice input, figures, model settings, linking a watch or another device,
  devices, and for the server's owner its Codex LB accounts and AI gateway. Its release build carries the watch
  app's APK and installs it on the watch over wireless debugging. Android 12 or newer (`minSdk 31`).
* **Watch app** (`app/`): Kotlin, Jetpack Compose for Wear OS (Material 3). Target device: Galaxy Watch7
  (SM-L305F), Wear OS 6/7, `compileSdk 37`, `targetSdk 37`, `minSdk 33`.
* **FullSkat Lite** (`vela/`): the watch app for Xiaomi Vela (HyperOS) watches, a quick app (`.rpk`, Xiaomi's
  aiot-toolkit) for the Redmi Watch 6: the same screens and look as the watch app, light enough for a watch with 32 MB
  of RAM. The phone installs it over Bluetooth and serves it (account, internet, speech) in the background. See
  [`docs/XIAOMI.md`](docs/XIAOMI.md).
* **Shared core** (`core/`): the rich-text and figure renderer, the API client, the local copy of the account's
  dialogs (Room) with sync, chat, accounts and attachments; both apps are built on it.
* **Server** (`server/`): Python, FastAPI, SQLite. Accounts, adding a watch, sync, live events, image attachments
  and the chat relay to the Claude API, OpenRouter, Kimi Code and OpenAI Responses gateways, any of them at
  once. See [`server/README.md`](server/README.md).
* **Protocol** ([`docs/PROTOCOL.md`](docs/PROTOCOL.md)): v2, accounts, linking, sync, attachments, chat, admin.

## How it fits together

1. Install the phone app. On first launch it asks for the address of a server where FullSkat is installed. There is no built-in server. Or, below the line, **Install FullSkat on a VDS**: enter the machine's IP, username and password, and the phone installs the server over SSH itself (a systemd service with its own TLS certificate, which the app pins). It then offers to install [Codex LB](https://github.com/Soju06/codex-lb) next to it and to add ChatGPT accounts to it (device code or link).
2. On the phone, sign up with the server passcode (the first person on a fresh server sets it, and becomes the server's owner), or, to add this phone to an account you already have, choose Linking code and enter the code another signed-in device shows under Settings → Link a device. There is no name or profile: the app makes a random account id at install and never shows it.
3. Put the watch app on the watch (Settings → Install the watch app, see below) and open it. On the phone, Settings → Link a device: the phone finds the watch over the Wear OS data layer (Bluetooth, or Wi-Fi and the cloud when the watch is away), gets a token for it from the server and hands over the server address and the token. There is no code and nothing to tap on the watch: it waits, and the phone searches (every few seconds, while Link a device is open) until the watch answers. Afterwards the watch talks to the server on its own; the phone does not have to be near.
4. Ask on either device. The server keeps the dialogs; the other device catches up when it opens and, while it
   is open, live (a question asked on the phone appears on the watch as it is being answered). Model and effort
   are shared settings; web search and drawings are always on (the server decides whether it offers them);
   vibration stays per device.
5. Answers are generated on the server, so they finish even if the asking device loses its connection.

## What the phone app does

| Feature | How |
| --- | --- |
| Account | Sign up with the server passcode, or join an existing account with a linking code from another device (same dialogs, kept in sync); no name or profile (a hidden random id made at install names the account on the server). Settings lists the devices on your account with their last activity (unlink any of them) and has Sign out. Being unlinked from another device returns the app to sign-up. |
| Install the watch app | Settings → Install the watch app puts the watch app bundled in the phone app on the watch over Wi-Fi, without a computer: the phone finds the watch's wireless debugging on the network (mDNS), pairs once with the 6-digit code from *Pair new device* (the watch remembers the phone's key and the phone remembers the watch, both in no-backup app storage; next time it connects by itself), shows the watch's name, model, Wear OS/Android version, processor and the FullSkat installed on it, streams the APK into the package manager with a progress bar when you tap Install, and then opens the app on the watch. A watch app signed with another key (e.g. a CI build with the debug key) can be replaced after a warning that the watch then has to be linked again. The watch app has the phone app's package name (`com.fullskat.phone`), which the Wear OS data layer requires; an old `com.fullskat.watch` install is removed after the new one is in place. Android 17 asks for the local network ("Nearby devices") permission. Debug builds do not carry the watch app. |
| Server | First launch: the server's address (HTTPS; a self-signed certificate is shown as a fingerprint to compare and is pinned once trusted), or Install FullSkat on a VDS (IP, username, password; root or sudo). The installer streams each step (packages, server, certificate, service) and can then install Codex LB on the same machine. Sign-up has *Change server*. |
| Link a device | Settings → Link a device (also from Settings → Devices) shows an 8-digit linking code for any device with the app (another phone, a tablet): at sign-in it enters the server address, chooses Linking code and types it, and joins this account (`POST /v1/link-codes`); the screen notices the new device and shows it. The code stays the same each time the page opens until it is used (the server forgets it then) or runs out after 10 minutes, when the next one comes by itself; New code replaces it at once. The same page sets up and shows a Xiaomi or Redmi watch. At the same time, without a code, the phone keeps offering the link to the connected watches (Wear OS data layer: those advertising FullSkat, else every connected watch) until one asks back, and the phone adds it to the account (`POST /v1/devices`) and sends it the server and its token. It explains a missing Wear OS connection, no connected watch, a watch whose FullSkat does not answer (not installed, or another build signed with another key), being signed out and an unreachable server. |
| Server owner | The account that set up the server (the first to sign up) gets Settings → Server. **Codex LB accounts** lists the ChatGPT accounts of the server's own Codex LB with plan, status and the 5-hour and weekly limits (share left, when each resets), adds accounts by device code or by link (paste the address the browser fails to open), and pauses, resumes or removes them. **AI gateway** points the server at any OpenAI-compatible endpoint, such as a Codex LB on another machine, which the app does not manage. |
| Dialogs | The account's dialogs, newest first, with a one-line preview (formulas as Unicode, drawings and code as `[drawing]`/`[code]`); new dialog button, pull to refresh, swipe to delete, long press to rename or delete. Live updates while the app is open. |
| Chat | Your questions on the right with their photos; answers rendered like on the watch (Markdown, LaTeX, highlighted code, animated figures), with the collapsible reasoning summary and web sources (tap opens the browser, long press copies). A question that did not reach the server says so and can be resent; failed answers show the reason; usage limits show when to try again. Answers keep running if you leave the chat; Stop ends them. |
| Photos | Attach up to 5 images per question from the photo picker or the in-app camera: a small popup above the composer with the back camera (CameraX; flash, tap to focus, pinch to zoom). Each tap on the shutter attaches the photo at once, with no confirmation, so you can keep shooting until the message has 5; Done, Back or a tap outside closes it. With Settings → Photos → Save photos to gallery (on by default) each shot is also kept in Pictures/FullSkat. Photos are scaled to 1568 px before upload, shown as chips with progress, and sent to the model as images. Images shared from other apps open a new dialog with them attached. Tap a photo for a full-screen view with pinch zoom. |
| Photo sent at once | The paper plane in the camera turns the shutter into "shoot and send": the first photo goes off with the text already typed (or alone), and the camera closes. One photo per message, so it is off while the message already has photos. The choice is remembered. |
| Keyboard | With an ESP32-S3 board running [FullSkat Keyboard](firmware/esp32-keyboard/README.md) (Settings → Keyboard (ESP32)), every block of code gets a Type button, on the phone and on the watches: the board types the code on a computer as a USB keyboard, in the rhythm set there. |
| Computer screenshots | With the keyboard set up and **Screenshots from the computer** turned on, the attach menu (+) gets **Computer screenshot**: the board launches a small helper on the computer ([tools/pc-screenshot](tools/pc-screenshot/README.md)) with Win+R, which sends back a screenshot over the Wi-Fi to attach to the message (phone and computer on the same network). |
| Voice | The mic button, right of the send button, dictates with [GigaAM-v4](https://github.com/salute-developers/GigaAM) (Sber, MIT) on the phone: Russian and English, with punctuation and capitals. It is the phone's only recogniser (not Android's or Google's) and no audio leaves the phone. The model (251 MB) is not in the APK: Settings → Speech recognition downloads it once (resumable, every file checked against its SHA-256), and the mic button offers the download when it is missing. A tap starts recording and the button becomes a stop button; the text field is locked meanwhile. Recording ends on the second tap, or by itself after 15 s in which no voice was heard (with nothing heard at all it ends with "Nothing heard"). Then the whole recording is recognised at once and the text joins what was already typed. The same model recognises a Xiaomi watch's questions and, with Better transcription on, the Wear OS watch's. |
| Figures | Inline as on the watch; tap for a full-screen viewer with pinch zoom, drag and double tap to reset and replay. |
| Settings | Model (grouped by provider, with each provider's budget ring; tap the ring of a provider with a 5-hour and a weekly quota, such as Kimi Code or the OpenAI gateway, to see each one's share left and when it resets), thinking effort (only the levels the model supports): shared with your watch. Web search and drawings are always on. |

## What the watch app does

| Feature | How |
| --- | --- |
| On-device recognition | By default Russian speech is recognised on the watch with [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) and the streaming Zipformer `small-ru-vosk` model (int8, 23 MB, Apache-2.0); no audio leaves the watch. Partial transcripts are drawn in place as you speak, the final one becomes the user turn. The model and runtime are downloaded by the Gradle build (not stored in git) and packed into the watch APK only. |
| Better transcription | Settings → Better transcription sends the microphone to the phone over the Wear OS data layer, where GigaAM-v4 recognises it (more accurate, with punctuation, Russian and English) and streams the words back. When the phone is out of reach, has no GigaAM downloaded or does not answer in time, the watch recognises the same utterance itself (it keeps the audio), so nothing said is lost. Off by default. |
| Answers | Server-sent events stream the reply token by token. The system prompt asks for short plain text in the language you spoke, and allows Markdown, LaTeX and fenced code only when they really help. |
| Rich answers | Assistant messages are rendered as Markdown: **bold**, *italic*, lists, quotes, tables and `inline code`; LaTeX math in `$...$`, `$$...$$`, `\[...\]` and `\begin{align}` (fractions, roots, sums, integrals with limits, matrices, cases, aligned blocks, accents, braces, stretchy delimiters, colours, `\text` in Russian and English); fenced code with syntax highlighting for Kotlin, Java, Python, JS/TS, C/C++, C#, Go, Rust, Swift, Ruby, PHP, Lua, Bash, SQL, JSON, YAML, TOML, CSS, HTML/XML and diffs. The math engine is pure Kotlin (no WebView): a LaTeX parser plus a TeX-style layout (atom spacing, script and limit rules, constants from the font's OpenType MATH table) drawn on a Canvas with the bundled [Noto Sans Math](https://github.com/notofonts/math) font (SIL OFL 1.1, `assets/fonts/OFL-NotoSansMath.txt`). Wide equations shrink to fit down to 62 % and then scroll sideways; unsupported commands are shown literally in red instead of failing. |
| Figures | The model can draw: function graphs (also parametric and polar), line, scatter, bar and pie charts, geometry (angle marks, arrows, polygons, circles) and small diagrams, through the server's `draw` tool. The watch renders them natively on a Canvas (its own expression evaluator, π ticks, asymptote-aware sampling, LaTeX labels) and animates them as the model draws them: axes, then each curve traced with a pen dot, fills, points, bars growing, labels. Tap a figure for the full-screen viewer: bezel or crown to zoom, pinch, drag to pan, double tap to reset and replay. Always on (the server's `FIGURES` setting can turn it off for everyone). |
| Dialogs | The account's dialogs, synced through the server (a local Room copy on the watch). Long-press a dialog in the list to delete it everywhere. Images attached on the phone show as thumbnails above the question. |
| Default assistant | `VoiceInteractionService` + `RecognitionService`. Choose FullSkat in *Settings → Apps → Default apps → Digital assistant app* (or Settings → Set as assistant inside the app). The assist gesture opens a fresh dialog and starts listening at once. |
| Tile | Swipe-left tile with a big amber mic and today's dialog count. |
| Complication | Round watch-face widget showing only a mic icon (monochromatic or small image) that starts a new dialog. |
| Linking | Two ways, both active on the setup screen. By default the watch waits for the phone: Link a device on the phone finds it over the Wear OS data layer (Bluetooth, or Wi-Fi and the cloud), the watch answers with its device id, and the phone sends the server address (with its certificate pin) and a token made for this watch; nothing to type. Or Enter code: the server address (typed with the watch keyboard), the certificate's fingerprint to compare with the phone's Link a device screen when the server's certificate is self-signed, then the 8-digit linking code on a keypad; the watch joins the account itself (`POST /v1/link-codes/redeem`), for a watch the phone cannot reach. The token is kept AES-GCM encrypted with an Android Keystore key. Settings → Unlink this watch ends it (or unlink it from the phone). |
| Models | Settings → Model (shared with the phone): Claude Haiku 5.5 (default), Sonnet 5.5, Opus 5.5, Fable 5.1, and configured OpenRouter, Kimi Code and Codex LB models (GPT-6.1 Terra, GPT-6 Luna, GPT-6.2 Sol, GPT-6.3 Astra, and Gemini Helium, Gemini 4 Neon, Claude Opus 5.5 and Sonnet 5.5 of the Google and Claude accounts linked to it, each at the thinking levels Codex LB lists). The list comes from the server and is grouped by provider (collapsed by default, each with a ring showing its budget left); it shows providers whose probes pass. Server-side additions need no watch reinstall. |
| Web search | The assistant searches the web on its own for news, weather, prices and other fresh facts (server setting `WEB_SEARCH`). An answer that used the web gets a collapsed "Sources (n)" row under it (Claude, OpenRouter and OpenAI models report them); expanded, it lists each page's site and title, and a tap opens the page in the paired phone's browser (or a browser on the watch, if there is one). |
| Languages | Speech recognition on the watch is Russian-only; GigaAM on the phone (and Better transcription) also hears English. The assistant answers in the language the text is in. UI is localized in English and Russian. |

### Power notes

* Charcoal ground, no animation outside the listening state, no wake locks: the screen is
  kept on only while a turn is running.
* The microphone opens for the turn only; an on-watch endpoint detector stops streaming
  2.5 s after you stop talking once words were recognised, gives up after 30 s of silence
  when nothing was heard, and caps a turn at 60 s.
* One HTTP client with a warm TLS connection is reused for every request; there are no
  background services, polling or push registrations.
* Recognition runs on two CPU threads only while a turn is listening; the model is loaded when the app opens. With
  Better transcription the phone does the recognising and the watch only streams audio (32 kB/s) over Bluetooth.
* Release builds are minified and resource-shrunk (R8), with only `en` and `ru` resources.

## Build

Requirements: JDK 21, Android SDK with `platforms;android-37` and `build-tools;37.0.0`
(set `sdk.dir` in `local.properties` or `ANDROID_HOME`).

```sh
./gradlew :app:assembleRelease :phone:assembleRelease
# app/build/outputs/apk/release/app-release.apk     (watch)
# phone/build/outputs/apk/release/phone-release.apk (phone, with the watch APK inside)
```

The phone release build depends on the watch release build: `phone:bundleWatchApk` copies the watch APK into the
phone's assets as `watch/fullskat-watch.apk` (stored uncompressed). Debug phone builds (unit tests, screenshots) do
not build the watch app. The phone app is built for `arm64-v8a` only (almost every phone on Android 12+ is 64-bit); the watch app for `arm64-v8a` and `armeabi-v7a`.

Release signing reads `FULLSKAT_KEYSTORE_FILE`, `FULLSKAT_KEYSTORE_PASSWORD`,
`FULLSKAT_KEY_ALIAS`, `FULLSKAT_KEY_PASSWORD` from the environment and falls back to the
debug key when they are not set, so every build is installable.

### Installing on the watch

A **Wear OS** watch: Settings → Install the watch app. A **Xiaomi HyperOS** watch: Settings → Link a device → Xiaomi or
Redmi watch → Set up.

**Xiaomi HyperOS** (Redmi Watch 6 and other Vela watches, see [`docs/XIAOMI.md`](docs/XIAOMI.md)): pair the watch with
Mi Fitness as usual, force-stop Mi Fitness, then in FullSkat: pick the watch, get its auth key (32 hex characters)
with "Read the key from Mi Fitness" (from Mi Fitness's log, through the phone's own wireless debugging; or sign in to
the Mi account, or enter it yourself), Connect, Install (FullSkat Lite goes over Bluetooth), Link. The phone keeps the watch connected in the
background (a notification shows it) and answers for it; questions are spoken into the watch through its call
audio, the way phone calls use the watch. Link a device then shows whether it works, one line each for the Bluetooth
connection (with the battery), FullSkat Lite on the watch, the app answering the phone and the account, with the fix
next to whatever is missing; Settings shows the same in one line ("Redmi Watch 6 works").

**Wear OS** goes in three stages, one at a time:

1. **Pair** (once per watch). Watch and phone on the same Wi-Fi; on the watch: Settings → System → About → Versions,
   tap *Software version* (or *Build number*) 7 times to unlock Developer options; then Settings → Developer options →
   **Wireless debugging** on, **Pair new device**, and type the 6-digit code into the phone (the phone usually finds
   the address itself). The phone remembers the watch (in no-backup app storage, next to the ADB key the watch now
   trusts), so next time this stage is skipped.
2. **Connect** — by itself: as soon as a remembered watch's wireless debugging shows up on the Wi-Fi (or answers at its
   last address), the phone connects. Several remembered watches are listed; tap one to pick it, the cross forgets it.
   The address can still be typed by hand where the network hides the watch.
3. **Install** on the button (or update); then the phone opens FullSkat on the watch. Afterwards turn Wireless
   debugging off again: it costs battery.

The installer uses [libadb-android](https://github.com/MuntashirAkon/libadb-android) (Apache-2.0 option of its
GPL-3.0-or-later / Apache-2.0 dual licence; its SPAKE2 pairing library is LGPL-3.0), Conscrypt (Apache-2.0) for
TLS 1.3 and BouncyCastle (MIT-style) for the phone's ADB certificate.

Fallback with a computer (wireless debugging, `adb` 30+):

```sh
adb pair <watch-ip>:<pairing-port>      # the code and port from "Pair new device"
adb connect <watch-ip>:<port>           # the port on the Wireless debugging screen
adb install -r app/build/outputs/apk/release/app-release.apk
```

## CI

`.github/workflows/build-apk.yml` builds the phone release APK on every push to `main` and `claude/**` branches and
on tags `v*` (push only: no pull-request or manual triggers). The one uploaded artifact, `fullskat-phone-apk`, is a
single zip (compression level 9) containing only `fullskat-phone.apk`. The phone APK carries both watch apps: the
Wear OS APK (same version and key) and FullSkat Lite for Xiaomi watches (`vela/`, built first with Node), so
installing the phone app is enough to put either watch app on the watch. It also runs the unit tests of all three Android modules, a client-server interop test
(the Kotlin client against the real server with a scripted model, `tools/interop/`). Rendering the watch and
phone screenshots (artifact `fullskat-screenshots`, `claude/**` branches) is skipped unless the repository variable
`CI_SCREENSHOTS` is `true`; screens are rendered locally instead. To sign with
your own key add the repository secrets `FULLSKAT_KEYSTORE_B64` (base64 of the `.jks`),
`FULLSKAT_KEYSTORE_PASSWORD`, `FULLSKAT_KEY_ALIAS`, `FULLSKAT_KEY_PASSWORD`. The same
workflow runs the server test suite.

## Run the server

```sh
cd server
cp .env.example .env     # set ANTHROPIC_API_KEY
docker compose up -d --build
```

Put it behind HTTPS (Caddy example in the server README), then sign up in the phone app: the first
registration sets the server passcode; share it with the people who should get their own accounts.
Dialogs and images now live on the server (`DATA_DIR`: `fullskat.db` and `attachments/`), so back that up.

## Design

Three directions were drawn for the 1.3-inch round screen; the shipped one is
"Ember": charcoal ground, amber accent, chat bubbles, a round floating mic and a bezel
ring that breathes with your voice while listening. All colors and the bubble shapes
live in `core/src/main/java/com/fullskat/core/ui/theme/Ember.kt`, shared by both apps.

## Repository layout

```
phone/      Android phone application (Gradle module)
app/        Wear OS application (Gradle module)
core/       Android library both apps use: renderer, API client, sync, chat, accounts
vela/       FullSkat Lite, the Xiaomi Vela (HyperOS) quick app: src/ (pages), test/, tools/ (icons, preview)
server/     FastAPI server, Dockerfile, tests
firmware/   FullSkat Keyboard for the ESP32-S3 (types code on a computer)
tools/      screenshot rendering (render/), interop (interop/), PC screenshot helper (pc-screenshot/)
docs/       PROTOCOL.md, XIAOMI.md
.github/    CI workflow
```

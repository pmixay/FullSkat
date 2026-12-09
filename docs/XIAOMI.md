# FullSkat Lite on Xiaomi watches

FullSkat Lite (`vela/`) is FullSkat's watch app for Xiaomi watches running Vela (HyperOS), built and tested for the
**Redmi Watch 6** (432 × 514 AMOLED, 32 MB of RAM). It looks and works like the Wear OS watch app: dialog list, chat
with bubbles, voice questions with a listening ring, model and effort settings. It is much lighter: about 40 KB
installed, and it keeps at most 20 dialog titles and the last 8 messages of one dialog in memory.

The watch has no internet for quick apps and no account of its own. The **phone app** does that work. It talks to the
watch over Bluetooth with Xiaomi's own wear protocol, the way Mi Fitness does, and answers FullSkat Lite with the
phone's account. Only short plain texts travel to the watch.

## Restrictions that shaped it

| Watch / Vela | Consequence |
|---|---|
| Quick apps (JS on QuickJS, `.ux` templates, CSS subset) built with `aiot-toolkit`; no canvas worth using, no `requestAnimationFrame` | Pages use plain `div`/`text`/`list` only. Answers arrive as plain text: Markdown, formulas, code and drawings are flattened on the phone (`[drawing]`, `[code]`). |
| 32 MB of RAM shared with the system | One small JSON message at a time; lists are virtualised `list`s; the phone trims everything (`LiteSession`: 20 dialogs, 8 messages, 1200 characters per answer, 400 of thinking). |
| `@system.record` is documented for Xiaomi Watch S5 only, not Redmi Watch 6 | The microphone is used the **headset way** (below). |
| No `fetch` to the internet from a quick app | The phone is the bridge (`system.interconnect` on the watch). |
| Sideloading needs Mi Fitness's debug menu or a third-party client | The phone app installs the rpk itself over Bluetooth. |
| Only one phone app can hold the watch's link at a time | Mi Fitness must be force-stopped while FullSkat serves the watch. |

## Installing (phone: Settings → Install the watch app → Xiaomi HyperOS)

1. **Watch and key.** Pair the watch with Mi Fitness as usual: that creates the Bluetooth bond and the watch's call
   audio (hands-free) profile. Get the watch's 16-byte **auth key** (32 hex characters, made at pairing; see
   [Getting the auth key](#getting-the-auth-key)). Force-stop Mi Fitness, pick the watch in FullSkat (bonded devices
   named like `Redmi Watch 6 XXXX`) and enter the key, or paste the whole log line or record that holds it.
2. **Connect.** The phone opens RFCOMM to the watch and authenticates with the key. It then keeps the connection in
   `LiteBridgeService`, a foreground service with a notification, and reconnects with back-off (5 s up to 60 s). Once
   connected, it asks the system once to associate the watch as a companion device. That lets the service start again
   in the background when the watch comes near (`LiteCompanionService`).
3. **Install.** The phone app carries the rpk (asset `watch/fullskat-lite.rpk`, built by CI from `vela/`) and uploads it.
   CI writes the build number into the rpk's `versionCode` (`npm run stamp`): the watch takes a new package only when
   that number grows. The phone remembers the version it installed. When a phone update carries a newer one, the
   phone installs it once the watch connects, one attempt per version, and setup also offers Update.
4. **Link.** FullSkat Lite uses the phone's account from then on. "Unlink this watch" on the watch, or Unlink on the
   phone, stops that.

## Getting the auth key

Mi Fitness (package `com.xiaomi.wearable`; Mi Health: `com.mi.health`) makes the key when it pairs the watch and keeps a
copy. The watch keeps it until it is paired again.

**In FullSkat, from Mi Fitness's log (the main way):** "Read the key from Mi Fitness" in step 1 (`MiFitnessLog`).
Mi Fitness (3.4x–3.5x, 2025–2026) writes the bound watch's key in plain text to
`Android/data/com.xiaomi.wearable/files/log/XiaomiFit.main.log` whenever it syncs the watch, not only at pairing:
a `getCurrentDeviceModelFromNative` JSON line with `"encryptKey"` (and `"token"`, the same value). Other apps cannot
open `Android/data` since Android 11, but the phone's shell user can. So FullSkat connects to the phone's own
**wireless debugging** with the ADB client that also installs the Wear OS app:

1. The user opens Mi Fitness once so it syncs, and turns on Developer options → Wireless debugging (on Xiaomi phones
   also "USB debugging (Security settings)").
2. FullSkat finds the phone's own `_adb-tls-connect._tcp` service by mDNS and connects to it at 127.0.0.1. The first
   time, it is not paired. Settings closes its "Pair device with pairing code" dialog (and cancels the pairing) when
   it is no longer visible (it is dropped when Settings pauses), so the code goes in without leaving Settings:
   - FullSkat's notification, pulled down over Settings, has a reply field. It is posted as a conversation (a
     messaging style with a long-lived shortcut, like a chat app's), because some phones, HyperOS among them, give a
     reply field only to those and showed none for a plain notification's reply action.
   - A floating code box over Settings (`MiPairingOverlay`, a window of FullSkat's drawn over other apps), once the
     user allows "Display over other apps" (on Xiaomi phones also "Display pop-up windows while running in the
     background"). It shows while the code is awaited and comes back if the notification's reply arrives empty.
   - FullSkat's own code field, with both apps on screen: split screen, or one of them in a floating window.
     "Open Wireless debugging" opens it highlighted, beside FullSkat where the phone allows.
   FullSkat pairs with the `_adb-tls-pairing._tcp` service and connects. The pairing is kept for later.
3. It greps the newest 40 key lines of every `*.log*` file under `Android/data/{com.xiaomi.wearable,com.mi.health}/
   files/log`. If there is none, for example on Android 16 builds that refuse the shell these files, it greps
   `logcat -d`, where Mi Fitness also prints the key while it syncs. Keys named `encryptKey`/`authKey` come before
   `token`, newest first, each with the Bluetooth address on its line. The one matching the chosen watch fills the
   field, or the user picks one.

Nothing leaves the phone. The user can turn wireless debugging off again afterwards.

**In FullSkat, from the Mi account (fallback):** "Or sign in to your Mi account instead" signs in to the account Mi
Fitness uses and fills in the key of the chosen watch (matched by its Bluetooth address) (`MiAccount`,
`MiCloudCrypto`):

- `account.xiaomi.com`: `pass/serviceLogin` (sid `miothealth`, JSON), then `pass/serviceLoginAuth2` with the upper-case
  MD5 of the password, then the returned `location` with `clientSign` = Base64(SHA-1(`nonce=<nonce>&<ssecurity>`)),
  which sets `serviceToken`. A captcha (`captchaUrl`) is shown in the form and posted again as `captCode`.
- Two-step verification (`notificationUrl`) opens Xiaomi's own pages on a full-screen page of its own
  (`MiVerifyActivity`, plain views: a browser view inside a Compose dialog drew only black on some phones). The
  browser starts with the sign-in's cookies alone and sends the same user agent as the sign-in request. Its last
  steps work once, and the pages' own scripts may take them, so every request is watched and the first to
  `identity/result/check` or `serviceLoginAuth2/end` is stopped before the browser makes it. The phone then follows
  the chain itself, one hop at a time, with the browser's cookies for every path of the account site (`/identity`
  ones included): `result/check` redirects to `serviceLoginAuth2/end` (which may answer once with a "Tips" page),
  whose `extension-pragma` header carries `ssecurity` and whose redirect leads to the `sts` address that sets
  `serviceToken` (visited as given, then with `clientSign` if that set nothing). If the chain fails, or the pages
  stopped on a "verified" message and the user tapped Done, the pass token the verification left in the cookies
  signs in again. A failure says what each way got.
- `POST https://hlth.io.mi.com/app/v1/source/get_source_list` with `data={"page_size":50,"status":1}`, encrypted the
  Mi Fitness way: nonce = 8 random bytes ‖ minutes since 1970, key = SHA-256(ssecurity ‖ nonce), parameters and the
  answer in RC4 with the first 1024 bytes dropped, SHA-1 signatures `rc4_hash__` and `signature`. Each entry's
  `detail` holds `mac` and `auth_key`.

The password is only hashed for the request and nothing about the account is stored, apart from a random device id
(so a second sign-in is not a new device). The flow follows the MIT-licensed huami-token and
Xiaomi-cloud-tokens-extractor projects. Its encryption is tested against huami-token's captured Mi Fitness traffic
(`XiaomiAccountTest`), and the whole flow against a fake account site. Xiaomi can change this flow at any time; the
other ways below still work then.

Without signing in, any of these ways gets the key:

1. **Mi Fitness logs, no root.** Connect the phone to a computer by USB (file transfer) or use `adb`, and open
   `Android/data/com.xiaomi.wearable/files/log/`. The file names vary by version (`XiaomiFit.device.log`,
   `XiaomiFit.main.log`, `Transfer.device.log`, ...). Look for the last `encryptKey`, `authKey` or `token` followed by
   32 hex characters. File managers on the phone itself usually cannot open `Android/data` on Android 11 and later.
2. **The Mi account, on a computer.** The open-source `huami-token` tool signs in to the Mi account and lists the keys of
   its bound watches: `huami-token --method xiaomi --email <email> --password <password> --bt_keys`. An account with
   extra sign-in checks (two-step verification, captcha) may not work with it.
3. **A rooted phone.** Run `sqlite3 /data/data/com.xiaomi.wearable/databases/device_db "select detail from device"`.
   The key is in the JSON as `encryptKey` or `auth_key`.

Unpairing the watch in Mi Fitness, or resetting the watch, makes a new key. Force-stopping or uninstalling Mi Fitness
keeps the key, and Mi Fitness must not be running while FullSkat serves the watch.

## What the firmware allows (checked December 2026)

- **Microphone:** Xiaomi's quick-app reference lists `@system.record` (recording, with PCM frames) as supported on the
  Xiaomi Watch S5 only. Redmi Watch 6, Redmi Watch 5, Watch S4, S3 and the Bands are listed as not supported. On such
  watches the call returns error 203 ("not supported"), not a permission error, so neither a permission nor a
  signature unlocks it. `@system.audio` only plays sound. This is why FullSkat Lite uses the headset way.
- **Other formats:** the rpk quick app is the only third-party app format documented, by Xiaomi or by the community
  tools (AstroBox, WGPro, Notify for Xiaomi). Vela's native C/C++ apps are built into the firmware: openvela documents
  them for development boards and its own firmware builds, with no install path on retail watches. No source describes
  a higher-privilege rpk or install mode. Watch faces were not examined.
- **Signature:** the rpk certificate is checked against the Android companion app for `system.interconnect` messages
  relayed by Mi Fitness. FullSkat is itself the phone side, so the debug certificate is enough for the link.
- **Limits:** about 20 quick apps per watch. The watch reuses its cached package unless `versionCode` grows.

## The phone ↔ watch protocol (phone side, `phone/.../xiaomi/`)

The protocol was implemented independently from a written description of public facts (no code copied from other
projects). It is tested byte-exactly against known vectors (`XiaomiProtocolTest`) and end-to-end against a scripted
watch (`FakeWatchTest`).

* **Transport**: Bluetooth Classic RFCOMM (SPP UUID `00001101-…-805f9b34fb`) to the bonded watch.
* **Version probe**: the V1 frame `BA DC FE 00 C0 03 00 00 00 00 EF`. The watch answers with a V1 frame whose first
  body byte is the protocol version; 2 or more means "SPP V2".
* **SPP V2 frames** (`SppV2`):
  - `A5 A5`, packet type (0 NACK, 1 ACK, 2 session, 3 data), 8-bit sequence, payload length (LE), CRC-16/ARC of the
    payload (LE), then the payload.
  - A data payload starts with a channel byte (1 commands, 2 file upload) and an opcode byte (1 plain, 2 encrypted).
  - Go-back-N: every data frame is acknowledged, a NACK or 10 s of silence resends everything not yet acknowledged,
    at most 32 frames are in flight, and 3 silent timeouts drop the link.
  - Session start: version 1.0.0, max frame 64512, window 32, timeout 10 s.
* **Authentication** (`XiaomiLink`): protobuf commands 1/26 and 1/27.
  - HKDF-SHA256(salt = phone nonce ‖ watch nonce, key = auth key, info `miwear-auth`, 64 bytes) gives the
    watch→phone key, the phone→watch key and two nonces.
  - The phone checks the watch's HMAC and returns its own HMAC plus its device info, encrypted with AES-CCM (4-byte tag).
* **Encryption** afterwards: AES-128-CTR with the key itself as the IV, restarting for every packet. Auth commands and
  file uploads stay plain.
* **Commands**: a hand-written protobuf `Command {type, subtype, …}` (`Proto.kt`, `XiaomiCommands`).
  - After auth the phone sends the clock (2/3), asks for device info (2/2) and battery (2/1), and asks for the battery
    every 15 minutes.
* **Installing the rpk** (`QuickAppChannel.install`):
  - 20/1 install request (package, versionCode, size), then 22/0 upload request (type 64, MD5, size).
  - Then the blob `00 40 MD5 size data CRC32`, in parts of (chunk − 4) bytes, each with total and index, on channel 2.
  - The watch confirms with 20/2.
* **Quick-app messages**:
  - 20/0 lists installed apps (their id and hash are needed below). 20/4 opens the app channel (it also launches the
    app), and the watch answers 20/6. 20/8 carries one message (`RpkMessage {app, payload}`).
  - The watch also sends 20/6 `{22: {5: {1: id, 2: sha}}}` on its own whenever the quick app starts (seen on a Redmi
    Watch 6 Lite). FullSkat answers it like `hello`: `state`, `settings` and, when linked, `dialogs`. The app's own
    `hello` did not reach the phone on that watch, so this is what links it.
  - The phone sends unasked only while the app runs (after a 20/6): sending to a closed app means launching it with
    20/4, and an app the phone launched showed a blank grey screen.
  - The watch → phone direction is not publicly documented. FullSkat reads the message part of `RpkMessage` (22.9.2)
    first, then any value anywhere in a type-20 command (except the list and install replies) that reads as a FullSkat
    Lite message: `{"m":"<json>"}` (what `interconnect.send({data:{m}})` produces), `{"data":{"m"}}` or bare JSON.
    A message part addressed to another app is never read.
  - The setup screen's **Details** shows the link log: every message from the watch (`watch 20/8: hello`), every
    message to it (`to watch: state linked=true`), whether the app channel opened, and any other type-20 command in
    full (`quick app 20/x: {…}`), which is how a firmware that differs shows up.

## Messages between FullSkat Lite and the phone (`vela/src/common/link.js` ↔ `LiteSession`)

Each message is one small JSON object with a type `t`. Unknown types are ignored on both sides.

| Watch → phone | Meaning |
|---|---|
| `hello {v}` | A page opened: the phone answers `state` (and `settings`). |
| `list` | The phone answers `dialogs`. |
| `open {d}` | The phone answers `messages` for dialog `d`. |
| `listen {d, via: "headset"}` | Start listening. `d` "" makes a new dialog, and the phone answers `opened {d}`. |
| `stop {d}` | Done speaking: what was heard becomes the question. |
| `cancel {d}` | Stop listening, or stop the answer that is arriving. |
| `del {d}` | Delete a dialog. |
| `settings` / `set {k, v}` | Read or change `model`, `effort` (account settings, shared with the phone and the Wear watch) or `haptics` (this watch). |
| `unlink` | The watch stops using the account. |

| Phone → watch | Meaning |
|---|---|
| `state {linked, name, reason}` | Linked or not (`reason`: `signedOut`). |
| `dialogs {items: [{id, title, at}]}` | Newest first, at most 20. |
| `messages {d, items: [{r: "u"\|"a", x, th?, err?}]}` | The last 8, plain text. |
| `opened {d}` | The new dialog's id. |
| `level {v}` | Voice level 0..1 while listening (at most 5 per second): the ring. |
| `heard {d, x, final}` | Words so far, then the question (`final`; empty = nothing heard). |
| `delta {d, x, th?}` | The answer so far (whole text, at most every 0.6 s). |
| `done {d, x, th?}` | The final answer; the watch vibrates if `haptics`. |
| `error {d, code, wait?}` | `no_mic`, `offline`, `signed_out`, `busy`, `limit_rate`, `limit_daily`, `limit_quota`, `limit_busy` (with `wait` seconds), `server`, `voice`. |
| `settings {model, models: [{id, name, group}], effort, efforts: [{id, name}], haptics}` | For the settings and picker pages. |

Web search and drawings are not settings: they are always on, as in the other apps.

## The microphone: the headset way

The Redmi Watch 6 answers calls itself. To the phone it is a Bluetooth hands-free (HFP) headset, which is how the dialer
and the call recorder use its microphone. FullSkat does the same (`HeadsetMic`):

1. On `listen`, the phone routes call audio to the watch: `AudioManager.setCommunicationDevice(<the watch's SCO
   device>)`, and waits until the route is up.
2. The phone records the watch microphone itself (`AudioCapture`, VOICE_COMMUNICATION, 16 kHz, the watch's SCO
   device preferred), sends the voice level to the watch and recognises the sound with GigaAM-v4 on the phone
   (`GigaAmSpeech`), as the phone's dictation does. Without the model downloaded (Settings → Speech recognition) the
   watch gets a `voice` error whose text says where to download it.
3. Partial words go to the watch as `heard`. `stop` (tap on the watch), or 2.5 s of quiet after words, gives the
   final text. The route is then released. The question goes through the phone's normal chat (`ChatTurns`), so it
   also appears on the phone and on a Wear watch.

The watch must stay connected for calls in the phone's Bluetooth settings (the default after pairing with Mi
Fitness).

**Background:** `LiteBridgeService` is a foreground service of types `connectedDevice|microphone`. Started while the app
is on screen (from the setup screen), it keeps microphone access when the app is later closed. If the system restarts
it from the background and the microphone type is refused, it keeps the link with `connectedDevice` alone. Questions
then answer `no_mic` until FullSkat is opened once.

## Uncertain points

The following could not be confirmed without the hardware. The link log under Details exists to help with them.

- How a Vela firmware delivers quick-app → phone messages. FullSkat looks for the message anywhere in a type-20 command.
  If the watch says "link needed" while the phone says linked, Details tells which way fails: no `watch …: hello` lines
  means the watch's messages do not reach FullSkat (Mi Fitness running again and holding the link is the usual reason,
  or the firmware refusing an unknown phone app). `watch …: hello` followed by `to watch: state linked=true` means the
  phone answers and the watch does not take it.
- Whether 20/7 ("session end") is needed. FullSkat sends it only when closing.
- Whether the Redmi Watch 6 accepts the toolkit's debug-signed rpk from a third-party client on every firmware. Mi
  Fitness's developer install accepts debug builds.

## Development

```sh
cd vela
npm ci            # aiot-toolkit 2.0.5
npm test          # translations, page texts, router, helpers
npm run build     # dist/com.fullskat.phone.debug.<version>.rpk (CI copies it into the phone APK)
```

* The pages are `src/pages/{index,chat,settings,pick}`. The shared link and voice modules live in `src/app.ux`, so
  every page uses one connection (`this.$app.$def.link`).
* Icons come from the Wear app's own vector drawables: `node vela/tools/icons.js`, run from the repository root.
* Look without a watch: `node vela/tools/preview.js <out dir>` renders the pages with their real styles at 432 × 514.
* Phone side tests: `./gradlew :phone:testDebugUnitTest --tests 'com.fullskat.phone.xiaomi.*'`. Screenshots of the
  setup: `PhoneScreenshotTest.xiaomi_*`.

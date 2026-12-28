# FullSkat Lite on Xiaomi watches

FullSkat Lite (`vela/`) is FullSkat's watch app for Xiaomi watches running Vela (HyperOS), built and tested for the
**Redmi Watch 6** (432 × 514 AMOLED, 32 MB of RAM). It looks and works like the Wear OS watch app: dialog list, chat
with bubbles, voice questions with a listening ring, model and effort settings. It is much lighter: about 40 KB
installed, and it keeps at most 20 dialog titles and the last 8 messages of one dialog in memory.

The watch has no internet for quick apps and no account of its own. The **phone app** does that work. It talks to the
watch over Bluetooth with Xiaomi's own wear protocol, the way Mi Fitness does, and answers FullSkat Lite with the
phone's account. Only plain texts travel to the watch, long ones in pieces.

## Restrictions that shaped it

| Watch / Vela | Consequence |
|---|---|
| Quick apps (JS on QuickJS, `.ux` templates, CSS subset) built with `aiot-toolkit`; no canvas worth using, no `requestAnimationFrame` | Pages use plain `div`/`text`/`list` only. Answers arrive as plain text: Markdown, formulas, code and drawings are flattened on the phone (`[drawing]`, `[code]`). |
| 32 MB of RAM shared with the system | One small JSON message at a time; lists are virtualised `list`s; the phone sends little at a time (`LiteSession`: 20 dialogs, 8 messages, 1200 characters of each, 6000 of an answer as it arrives; "Show more" brings the next 3000). In the emulator the memory in use grew by under 1 MB from a 6000-character answer to 8 long messages. |
| `@system.record` is documented for Xiaomi Watch S5 only, not Redmi Watch 6 | The microphone is used the **headset way** (below). |
| No `fetch` to the internet from a quick app | The phone is the bridge (`system.interconnect` on the watch). |
| Sideloading needs Mi Fitness's debug menu or a third-party client | The phone app installs the rpk itself over Bluetooth. |
| Only one phone app can hold the watch's link at a time | Mi Fitness must be force-stopped while FullSkat serves the watch. |

## Installing (phone: Settings → Link a device → Xiaomi or Redmi watch → Set up)

1. **Watch and key.** Pair the watch with Mi Fitness as usual: that creates the Bluetooth bond and the watch's call
   audio (hands-free) profile. Get the watch's 16-byte **auth key** (32 hex characters, made at pairing; see
   [Getting the auth key](#getting-the-auth-key)). Force-stop Mi Fitness, pick the watch in FullSkat (bonded devices
   named like `Redmi Watch 6 XXXX`) and enter the key, or paste the whole log line or record that holds it.
2. **Connect.** The phone opens RFCOMM to the watch and authenticates with the key. It then keeps the connection in
   `LiteBridgeService`, a foreground service with a notification, and reconnects with back-off (5 s up to 60 s). The
   service also starts when FullSkat is opened, after a reboot and after an update of the app. Once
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

FullSkat keeps the key (`XiaomiStore`): what is in the field is saved as soon as it is typed or found, the key of
each watch it was entered for is remembered, and **Forget this watch** keeps those keys, so picking the watch again
fills its key in. Uninstalling FullSkat deletes them. Builds signed with different keys cannot update each other
(CI signs with a new debug key on every run unless the signing secrets are set, see the README), so installing
such a build means uninstalling first, and the key has to be found again.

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
* **Quick apps** (command type 20, `wear_thirdparty_app`): the subtypes and field numbers below are the firmware's own,
  read from the debug symbols of the Vela watch image the emulator SDK ships (`ThirdpartyApp.ThirdpartyAppID`).

  | Subtype | Name | Direction | Body (`22.<field>`) |
  |---|---|---|---|
  | 0 | GET_INSTALLED_LIST | ↔ | 1: list of `{1 id, 2 fingerprint, 3 versionCode, 4 canRemove, 5 name}` |
  | 1 | PREPARE_INSTALL_APP | ↔ | 2: install request, 3: answer |
  | 2 | REPORT_INSTALL_RESULT | watch → | 4 |
  | 3 | REMOVE_APP | phone → | 5: `BasicInfo {1 id, 2 fingerprint}` |
  | 4 | LAUNCH_APP | phone → | 6: `{1 BasicInfo, 2 uri}` |
  | 6 | REQUEST_PHONE_APP_STATUS | watch → | 5: `BasicInfo` |
  | 7 | SYNC_PHONE_APP_STATUS | phone → | 8: `{1 BasicInfo, 2 status}`: 1 connected, 2 disconnected, 3 uninstalled |
  | 8 | SEND_PHONE_MESSAGE | phone → | 9: `{1 BasicInfo, 2 content}` |
  | 9 | SEND_WEAR_MESSAGE | watch → | 9: `{1 BasicInfo, 2 content}` |

  Subtypes 10 and up are WeChat, Mi Home and other built-in services (an empty 20/10 arrives at connect; ignored).
* **The handshake that opens the watch → phone way**: when a quick app that uses `system.interconnect` starts, the
  watch sends REQUEST_PHONE_APP_STATUS (20/6) and keeps the app's link "not connected" until the phone answers
  SYNC_PHONE_APP_STATUS CONNECTED (20/7). Until then every `send` fails on the watch itself with code 1006 (the
  firmware logs `[interconnect] status is not connected, send failed`), so nothing reaches the phone. This was the
  one-way link seen on a Redmi Watch 6 Lite: the phone's messages arrived, the app's `hello` never left the watch.
  - `QuickAppChannel` answers every 20/6 for FullSkat Lite at once with 20/7 CONNECTED (the fingerprint from the
    request), then reads it as "started": `LiteSession` sends `state`, `settings` and, when linked, `dialogs`.
  - On connecting, when the app is installed, the phone also sends 20/7 CONNECTED unasked (what Mi Fitness does), so
    an app left open across a reconnect can send again. On closing it sends DISCONNECTED.
  - The bytes other clients send as "session end" (20/7 `{8: {app, 2: 1}}`) are this CONNECTED status.
* **Messages**: phone → watch is SEND_PHONE_MESSAGE (20/8), watch → phone is SEND_WEAR_MESSAGE (20/9). The content is
  what `interconnect.send({data: {m}})` produces, `{"m": "<json>"}` (plain JSON is accepted too). Content addressed
  to another app is never read.
  - The phone never sends LAUNCH_APP: an app the phone launched came up as a blank grey screen, and a closed app is
    told everything again when it starts. Unasked messages (`pushState`) go only to an app that runs.
* **Details** on the setup screen shows the link log: `watch 20/6: FullSkat Lite started, answered connected`, every
  message from the watch (`watch 20/9: hello`) and to it (`to watch: state linked=true`), and any other quick-app
  command in full (`quick app 20/x: {…}`), which is how a firmware that differs shows up.
* **On the watch**, when sends keep failing for 10 s or the link reports a problem, the main page says "The phone
  doesn't hear this watch" with the codes (`send 1006, diag 1001, closed`): the `fail` code of
  `interconnect.send`, the result of `interconnect.diagnosis` (run when nothing has been sent yet) and whether the
  link is open. A refused send in the first seconds is normal (the 20/7 answer is still on its way) and is not
  shown: refused messages are sent again every 2 s and as soon as a message from the phone arrives, and dropped
  after 15 s (a late `listen` would open the microphone for nobody; `cancel` drops a waiting `listen` or `stop`).
  A chat opened meanwhile asks for its messages again when the link reopens or the phone next speaks.

## Messages between FullSkat Lite and the phone (`vela/src/common/link.js` ↔ `LiteSession`)

Each message is one small JSON object with a type `t`. Unknown types are ignored on both sides. The watch's messages
carry `v: 2`: it takes long texts in pieces. To a FullSkat Lite without it the phone sends whole texts, cut to 1200
characters with "…".

**Pieces.** `at` in `heard`, `delta` and `done` is where `x` goes: the watch keeps its first `at` characters and puts
`x` after them, so a long answer costs only its new words (marks that disappear once they close move `at` back). `n` is
the length of the whole text when the watch has only its beginning: it shows "Show more", which asks for `more`. A
`delta` whose `at` is beyond what the watch has makes it send `open`, and the phone starts again at 0. Positions are
UTF-16 units. When the next question is asked, the long messages above go back to their first 1200 characters.

| Watch → phone | Meaning |
|---|---|
| `hello` | A page opened: the phone answers `state` (and `settings`). |
| `list` | The phone answers `dialogs`. |
| `open {d}` | The phone answers `messages` for dialog `d`, then `delta`/`done` if an answer is still arriving in it. |
| `listen {d, via: "headset"}` | Start listening. `d` "" is a new dialog: the phone makes it once words were heard (a failed try leaves no blank one) and says `opened {d}` just before the final `heard`. |
| `stop {d}` | Done speaking: what was heard becomes the question. |
| `more {d, i, at}` | The next piece of message `i`, from character `at` on; the phone answers `more`. |
| `cancel {d}` | Stop listening, or stop the answer that is arriving. |
| `del {d}` | Delete a dialog. |
| `type {d, i, n}` | Type block of code `n` (from 0) of message `i` on the computer, with the phone's ESP32 keyboard; the phone answers `typed`. |
| `settings` / `set {k, v}` | Read or change `model`, `effort` (account settings, shared with the phone and the Wear watch) or `haptics` (this watch). |
| `unlink` | The watch stops using the account. |

| Phone → watch | Meaning |
|---|---|
| `state {linked, name, reason}` | Linked or not (`reason`: `signedOut`). |
| `dialogs {items: [{id, title, at}]}` | Newest first, at most 20. |
| `messages {d, items: [{r: "u"\|"a", x, n?, th?, err?, i?, k?}]}` | The last 8, plain text: the first 1200 characters of each, with the message's id `i` and whole length `n` when there is more. The newest one's next piece follows at once as `more`. An answer still arriving is not among them: it follows as `delta`. With an ESP32 keyboard set up on the phone, answers with code carry their id `i` and the number of blocks `k`: one button each. |
| `more {d, i, at, x, n}` | Characters of message `i` from `at` on, of `n` in all (`x` empty and `n` 0: it is gone). |
| `ready` | The phone hears the watch's microphone now: "Listening…" and a short vibration. Before it the watch shows "Turning the microphone on…", and a tap cancels. |
| `ended` | Recording is over (a pause, or `stop`): "Recognising…" until the final `heard`. |
| `opened {d}` | The new dialog's id. |
| `level {v}` | Voice level 0..1 while listening (at most 5 per second): the ring. Also 0 every 5 s while the sound is still opening, so the watch does not give up. |
| `heard {d, at?, x, final}` | Words so far (what changed, at most 4 times a second; the watch shows the last 6 lines), then the whole question (`final`; empty = nothing heard). |
| `delta {d, at, x, n?, th?}` | The answer so far (what changed, at most every 0.6 s, up to 6000 characters). `th` only when it changed. |
| `done {d, at, x, n?, th?, i, k?}` | The final answer (`i`, `k`, `n` as in `messages`); the watch vibrates if `haptics`. |
| `typed {d, x}` | The keyboard has the code and types it, or `x` says why not, in words. |
| `error {d, code, wait?}` | `no_mic`, `offline`, `signed_out`, `busy`, `limit_rate`, `limit_daily`, `limit_quota`, `limit_busy` (with `wait` seconds), `server`, `voice`. |
| `settings {model, models: [{id, name, group}], effort, efforts: [{id, name}], haptics}` | For the settings and picker pages. |

Web search and drawings are not settings: they are always on, as in the other apps.

The watch cannot tell a lost message from a slow phone, so the chat page gives up on its own when the phone stays
silent: 15 s after `listen` without `level` or `heard` (each restarts the wait), 25 s after `stop`, and 120 s
without a `delta` while an answer is due (45 s after `type`, which touches nothing else). It then sends `cancel`, shows the offline error and returns to the mic.
A second tap while the words are being recognised also cancels. Messages that arrive after the turn ended
(`level`, `heard`, `delta`, `done` for a listen or answer that was cancelled) are ignored, and `state` with
`linked: false` (the phone's answer to `listen` from an unlinked watch) or a `signed_out` error returns to the
link screen.

## The microphone: the headset way

The Redmi Watch 6 answers calls itself. To the phone it is a Bluetooth hands-free (HFP) headset, which is how the dialer
and the call recorder use its microphone. FullSkat does the same (`HeadsetMic`, `WatchHeadset`):

1. On `listen`, the phone opens the watch's sound (SCO), one of two ways:
   1. **Voice recognition**, as for a voice assistant: `BluetoothHeadset.startVoiceRecognition(<the watch>)`, then it
      waits until `isAudioConnected`. The watch is shown no call.
   2. **Call audio**, when the first way is not offered or refused (Android 12-14 may keep it to system apps), does not
      open, or its sound is of no use before a word was heard (the watch closes it, 3 s of exact zeros, or the
      recording comes from another microphone): `AudioManager.mode = MODE_IN_COMMUNICATION`,
      `setCommunicationDevice(<the watch's SCO device>)`, and waits until the route is up; if it never reports, the older
      `startBluetoothSco` is tried once. If this way then hears words, later questions use it at once (until it fails
      or the app restarts).

   The watch is matched by its address, else a name with "watch", else the only headset. The mode and the route are
   restored afterwards, also when listening fails or is cancelled.

   Why not call audio first: Android shows the watch a made-up active call with the phone's own number (when the SIM
   gives it). In the emulator's firmware such a call, begun by the phone, arms a 3 s "Cannot connect sco" window in which
   the watch hangs up the sound (`Mobile initiative, disconn sco`); sound that comes later stays, but the call screen
   covers FullSkat Lite, which then stops listening. Without a number the call is ignored and the sound stays. With voice
   recognition the sound stays and the app remains on screen. Whether the Redmi Watch 6's own firmware does the same is
   not confirmed.
2. The phone records the watch microphone itself (`AudioCapture`, VOICE_RECOGNITION or VOICE_COMMUNICATION, 16 kHz,
   the watch's SCO input preferred), sends the voice level to the watch and recognises the sound with GigaAM-v4 on the phone
   (`GigaAmSpeech`), as the phone's dictation does. Without the model downloaded (Settings → Speech recognition) the
   watch gets a `voice` error whose text says where to download it.
   The model takes seconds to load on a phone, so it is loaded as soon as FullSkat Lite starts or opens a chat. The
   microphone does not wait for it: the level, the end of speech and `stop` work on the sound as it is recorded, and
   what was said meanwhile is recognised once the model is there (`VoiceInput`). Details says how long it took:
   `speech: model loaded in 6.1 s`, `speech: 4.2 s of sound took 0.9 s to recognise`.
3. Partial words go to the watch as `heard`. `stop` (tap on the watch), or 2.5 s of quiet after words, gives the
   final text; so does the watch closing its sound after words were heard. The route is then released. The question
   goes through the phone's normal chat (`ChatTurns`), so it also appears on the phone and on a Wear watch.

The watch must stay connected for calls in the phone's Bluetooth settings (the default after pairing with Mi
Fitness).

**When it fails**, the watch always gets an `error` (it never stays on "listening"), and Details on the setup screen
gets one `mic:` line that says why, ending with what the phone saw (`watch=<address>, SCO=[type 'name' address],
other=[…], route=…, mode=…, scoOn=…, soundLink=…, micPermission=…`). `mic: recording from SCO` is the watch's
microphone, `mic: ok via voice recognition` or `mic: ok via call audio` the way that worked, and `mic: voice
recognition: <reason>; trying call audio` why the first way was left:

| Details line | The watch shows | Meaning |
|---|---|---|
| `mic: no_mic - no Bluetooth call audio (SCO) device is offered` | "No microphone. Connect the watch to the phone for calls" | The phone sees no call audio from the watch: it is not connected for calls in Bluetooth settings, or does not offer it. |
| `mic: no_mic - several SCO devices, none is the watch` | the same | Other headsets are connected; the line lists them. |
| `mic: mic_route - setCommunicationDevice(…) returned false` | "The phone refused the watch's call audio" | The system refused the route (a call or another app holds it). |
| `mic: mic_route - route to … did not come up` | "The watch's call audio did not start" | The watch is listed, but the call audio link never started. |
| `mic: mic_closed` | "The watch closed its microphone" | The watch hung up the sound before a word was heard, both ways. |
| `mic: mic_silent` | "The microphone gave only silence: open FullSkat on the phone once" | The recording was all zeros: Android gives silence to a background service without the microphone type (see `service:` lines), or the link carries no sound. |
| `mic: mic_record` / `mic: mic_error` | "The microphone could not record" / "Microphone error" | An exception, named in the line. |
| `mic: mic_background` | "Open FullSkat on the phone once: Android allows the microphone only after that" | The service was started without the app on screen (see Background). Said at once, without opening the sound. |
| `mic: voice_no_permission` | "FullSkat has no microphone permission on the phone" | Allow the microphone for FullSkat on the phone. |

`service: microphone type refused` or `service: no microphone permission` says the background service runs
without the microphone; opening FullSkat on the phone once restarts it with it.

**Background:** `LiteBridgeService` is a foreground service of types `connectedDevice|microphone`: the app need not be
open. It starts whenever FullSkat comes on screen, and then keeps the microphone after the app is closed. It also starts
after a reboot and an app update (`LiteStartReceiver`) and when the watch comes near (`LiteCompanionService`), but Android
gives a service started in the background no microphone: it runs with `connectedDevice` alone, dialogs and answers work,
its notification asks to open FullSkat once, and `listen` answers `mic_background` until then. While it answers a message,
listens or passes on an answer, it holds a wake lock (`keepAwake`): a sleeping phone would otherwise stop halfway.

Phones with their own battery rules (HyperOS, MIUI and others) may stop even a foreground service when the app is swiped
away: there, allow FullSkat "Autostart" and set its battery saver to "No restrictions".

## Uncertain points

The following could not be confirmed without the hardware. The link log under Details exists to help with them.

- Whether every firmware delivers watch messages as 20/9 (the symbols are from the emulator's image). If the watch
  says "link needed" while the phone says linked, Details and the watch's own line tell which way fails: no
  `watch 20/6` line means the phone never heard the app start (Mi Fitness running again and holding the link is the
  usual reason). `watch 20/6` without any `watch 20/9` line, with the watch showing `send 1006`, means the watch did
  not take the CONNECTED answer.
- Whether the Redmi Watch 6 accepts the toolkit's debug-signed rpk from a third-party client on every firmware. Mi
  Fitness's developer install accepts debug builds.

## Development

```sh
cd vela
npm ci            # aiot-toolkit 2.0.5
npm test          # translations, page texts, router, helpers
npm run build     # dist/com.fullskat.phone.debug.<version>.rpk (CI copies it into the phone APK)
```

* The pages are `src/pages/{index,chat,settings,pick}`. Lists are a `scroll` with a column `div` of plain `div`
  rows: Vela's `list`/`list-item` rendered as an empty grey screen on the watch firmware (reproduced in the
  emulator). Layout is Yoga's: containers are rows unless `flex-direction: column`, and children shrink unless
  `flex-shrink: 0`, so every row sets it. The shared link and voice modules live in `src/app.ux`, so
  every page uses one connection (`this.$app.$def.link`).
* Two layout traps, both seen on the emulator: a layer stacked over a `scroll` in a `stack` takes the drags meant for
  the scroll even where it is empty, so layers over a list are only as big as what they show (the chat's mic strip
  is `position: absolute; bottom: 0`); and an absolute child's `width: 100%` is the parent's width minus its
  padding while `left: 0` is the padding's edge, so a full-screen ring sits in a parent without padding.
* Icons come from the Wear app's own vector drawables: `node vela/tools/icons.js`, run from the repository root.
* Look without a watch: `node vela/tools/preview.js <out dir>` renders the pages with their real styles at 432 × 514.
* The real watch firmware in an emulator (QEMU ARM, no KVM needed), from `vela/`:
  `npx aiot initEmulatorEnv` once (downloads the SDK and the `vela-miwear-watch-5.0` image to `~/.vela/sdk`), then
  `python3 tools/emulator/patch_image.py` once (below), `node tools/emulator/vvd.js create` (`create lite` for the
  Redmi Watch 6 Lite's 410 × 502), `node tools/emulator/vvd.js start &`, and `tools/emulator/run.sh --sample`
  (builds the pages, installs them over adb and starts them linked with sample dialogs; without `--sample` it shows
  the link screen). `node tools/emulator/vvd.js shot out.png` takes a screenshot, `tap x y` taps, `swipe x y1 y2` drags. There is no phone,
  so the main page shows `send 1006`, the firmware's own "not connected" refusal. (Behind an HTTP proxy
  `initEmulatorEnv` hangs: its downloader ignores the proxy.)
* The watch app together with the phone app's own code, on the emulator: `tools/emulator/run.sh --phone` installs a
  build that talks over HTTP to this computer instead of Bluetooth, and `LiteEmulatorTest` is the phone (its header has the
  commands): it plays a recording as the watch's microphone, taps the screen, asks twice (the second time with a speech
  model that takes 9 s to load, ended by a tap) and writes screenshots and a timeline of every message to
  `phone/build/emulator`.
* A chat jumps to its newest message with `scrollBy`: `scrollTo` did nothing in the emulator. New rows are laid out late,
  so the jump is repeated for a second.
* The SDK's only watch image is built for a round 466 × 466 watch: whatever the screen, it sizes a quick app's root
  to 466 × 466, so on a 432 × 514 screen pages lay out 466 wide (cut off on the right) and 466 high (the bottom
  48 px missing). `patch_image.py` copies the image to `vela-miwear-watch-5.0-432x514` (or `-410x502`) with that
  root and the system's screen size set to the watch's; pages then fill the screen as on the watch. The watch face
  stays the round image's.
* Phone side tests: `./gradlew :phone:testDebugUnitTest --tests 'com.fullskat.phone.xiaomi.*'`. Screenshots of the
  setup: `PhoneScreenshotTest.xiaomi_*`.

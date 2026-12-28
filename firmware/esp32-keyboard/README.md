# FullSkat Keyboard

Firmware for an **ESP32-S3** board: the computer sees an ordinary USB keyboard, the phone app sends it code from a chat
over Bluetooth LE and the board types it. Nothing is installed on the computer.

Only the S3 will do: it has both a USB OTG port and Bluetooth (the S2 has no Bluetooth; the C3, C6 and the classic ESP32
have no OTG port). Any S3 board with 4 MB of flash or more works; PSRAM is not used.

## Install

You need `fullskat-keyboard-esp32s3.bin` (one image, for address `0x0`; `./build.sh` makes it).

1. Plug the board into the computer with a data cable. If it has two ports, use **UART** (or *COM*) for flashing.
2. In Chrome or Edge open <https://espressif.github.io/esptool-js/>, press **Connect** and choose the board's port.
3. Set **Flash Address** to `0x0`, choose the file and press **Program**.
4. Press **RST** (or replug the board).

Or with esptool on the command line:

```bash
pip install esptool
```

```bash
esptool --chip esp32s3 write-flash 0x0 fullskat-keyboard-esp32s3.bin
```

If it does not connect, or the board has only the native USB port: hold **BOOT**, press and release **RST**, release
**BOOT**, and connect again. An update over the native port always needs this, because the running firmware is only a keyboard.

## Use

1. Plug the board's **USB** (native, OTG) port into the computer that should be typed on. UART gives power, but no keyboard.
2. Phone app: Settings → Keyboard (ESP32) → Find the board, tap it and accept the pairing.
3. Set the computer to the **English (US)** layout, click where the code should go, and tap **Type** on a block of code in
   a chat, on the phone or on a watch linked to it (the watch asks the phone, so the phone must be in reach).

The rhythm (pause between taps, characters at once, random variation, extra pause after a line, how long a key is held),
the wait before typing, what to do about code editors and how Russian letters are typed are settings in the app.

| LED (boards with an RGB LED on GPIO 48) | |
|---|---|
| blinking blue | a phone may pair |
| faint white | ready, waiting for the phone |
| green | the phone is connected |
| pulsing amber | typing |

| BOOT button | |
|---|---|
| press while typing | stop |
| press | another phone may pair during the next minute (the first phone may at any time) |
| hold for 5 s | forget every phone |

The log is on the UART port, 115200 baud.

## Protocol

The firmware knows nothing about text: the phone (`phone/src/main/java/com/fullskat/phone/keyboard/`) turns code into key
strokes and waits, so rhythm, layouts and editor tricks change without flashing the board.

Service `f5ca0001-6b65-7962-6f61-7264466c5374`; all characteristics need an encrypted link to a paired phone (LE Secure
Connections, Just Works). Numbers are little-endian.

| Characteristic | |
|---|---|
| `f5ca0002-…` keys, write | strokes of 2 bytes, `mods, key`: `key` ≥ 4 is a HID usage tapped with the modifiers `mods`; 0 waits `mods` ms; 1 waits `mods` × 10 ms; 2 taps the modifiers alone; 3 is reserved |
| `f5ca0003-…` control, write | `1, u32 strokes, u16 hold ms` starts a job; `2` stops; `3` forgets this phone |
| `f5ca0004-…` status, read and notify | `u8` protocol (1), `u8` flags (1 computer present, 2 typing, 4 Caps Lock, 8 pairing open), `u8` job, `u8` why the last job ended (0 not, or complete; 1 phone; 2 button; 3 no computer; 4 link lost), `u32` strokes received, `u32` done, `u32` capacity, `u32` firmware |

Typing starts with the first strokes. The phone may not have more than `capacity` strokes waiting (received − done). If the
link breaks, a job that arrived whole is typed to its end; one that did not is stopped.

## Build and test

```bash
./build.sh
```

(the tools it needs are in its first lines)

```bash
c++ -std=c++17 -Wall -Wextra -fsanitize=address,undefined -o /tmp/job_test test/job_test.cpp && /tmp/job_test
```

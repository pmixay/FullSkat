# FullSkat PC screen

A small helper that lets the FullSkat phone app take a screenshot of your computer and attach it to a chat, so you
can ask the assistant about what is on the screen. It works together with the [ESP32 keyboard](../../firmware/esp32-keyboard/README.md):
the board (acting as a USB keyboard) launches this helper with **Win+R**, and the screenshot travels back to the phone
over your local Wi‑Fi. Nothing leaves the local network, and the screen is captured only when the phone asks.

## Install (Windows, once)

1. Install **Python** from <https://www.python.org/downloads/> (this gives you the `pyw` launcher).
2. Install the two libraries it needs:

   ```
   pip install pillow zeroconf
   ```

3. Put **`fullskat_screen.pyw`** in your home folder, so its path is `%USERPROFILE%\fullskat_screen.pyw`
   (for example `C:\Users\You\fullskat_screen.pyw`).

That is all. The phone launches it for you.

## How it runs

When you turn on **Settings → Keyboard (ESP32) → Screenshots from the computer** in the app (and when you take the
first screenshot), the board types this into the Run box and presses Enter:

```
pyw %USERPROFILE%\fullskat_screen.pyw --token <one-time token>
```

The helper then runs in the background (no window), announces itself on the Wi‑Fi over mDNS, and answers the phone's
screenshot requests. Take a screenshot from the app's attach menu (the **+** next to the message box). The first time,
Windows asks whether to allow Python through the firewall on **private networks** — allow it, or the phone cannot
reach it.

To stop it, end `pythonw`/`pyw` in Task Manager. It starts again the next time the app needs it.

## Notes

* The phone and the computer must be on the **same Wi‑Fi**, and the board plugged into that computer.
* Only a request carrying the exact token this run was given is answered; the token is new each time the app launches
  the helper.
* It runs on macOS and Linux too (`python3 fullskat_screen.pyw --token …`), but the app types a Windows Run command,
  so there you start it yourself. On Linux, screen capture needs an X11 session (Pillow's `ImageGrab`).
* `python3 fullskat_screen.pyw --selftest` checks the image and token helpers without touching the screen.

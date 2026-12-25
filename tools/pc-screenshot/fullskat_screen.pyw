#!/usr/bin/env python3
"""FullSkat PC screen: serves screenshots of this computer to the FullSkat phone app.

The phone's ESP32 keyboard launches this (Win+R) with a one-time token. It runs windowless (.pyw), advertises itself
on the local network over mDNS, and answers the phone's screenshot requests. The image goes straight to the phone on
the Wi-Fi; nothing leaves the local network and no screen is captured except when the phone asks.

    pip install pillow zeroconf
    pyw %USERPROFILE%\\fullskat_screen.pyw --token <TOKEN>

See README.md. Only a request carrying the exact token is answered, and only this run's token (printed by the app).
"""
import argparse
import hashlib
import io
import socket
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

PORT = 8766  # fixed: a second launch finds the port taken and exits, so only one instance runs
SERVICE = "_fullskat-screen._tcp.local."
MAX_SIDE = 1568  # the phone scales images to this for the model anyway

# --- pure helpers, covered by --selftest -----------------------------------------------------------------------------

def token_hash(token):
    """The short, public id of a token: advertised over mDNS so the phone knows which instance is its own."""
    return hashlib.sha256(token.encode()).hexdigest()[:16]

def to_jpeg(image, max_side=MAX_SIDE):
    """A PIL image as JPEG bytes, scaled so its longest side is at most max_side."""
    from PIL import Image
    w, h = image.size
    scale = min(1.0, max_side / max(w, h))
    if scale < 1.0:
        image = image.resize((max(1, round(w * scale)), max(1, round(h * scale))), Image.LANCZOS)
    if image.mode not in ("RGB", "L"):
        image = image.convert("RGB")
    buffer = io.BytesIO()
    image.save(buffer, "JPEG", quality=85)
    return buffer.getvalue()

def capture():
    """A JPEG of every screen, side by side."""
    from PIL import ImageGrab
    return to_jpeg(ImageGrab.grab(all_screens=True))

def local_ip():
    """This computer's address on the LAN (the interface that reaches the outside), for the mDNS record."""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("8.8.8.8", 80))
        return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"
    finally:
        s.close()

# --- server ----------------------------------------------------------------------------------------------------------

def serve(token):
    expected = token

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass  # windowless: no console to log to

        def do_GET(self):
            url = urlparse(self.path)
            if url.path == "/ping":
                return self._send(200, b"ok", "text/plain")
            if url.path != "/shot":
                return self._send(404, b"not found", "text/plain")
            if parse_qs(url.query).get("token", [""])[0] != expected:
                return self._send(403, b"forbidden", "text/plain")
            try:
                body = capture()
            except Exception as e:  # a locked screen, no display, Pillow missing
                return self._send(500, str(e).encode(), "text/plain")
            self._send(200, body, "image/jpeg")

        def _send(self, code, body, kind):
            self.send_response(code)
            self.send_header("Content-Type", kind)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

    try:
        httpd = ThreadingHTTPServer(("0.0.0.0", PORT), Handler)
    except OSError:
        return 0  # the port is taken: another instance is already serving, so step aside

    ip = local_ip()
    zc = info = None
    try:
        from zeroconf import Zeroconf, ServiceInfo
        name = socket.gethostname().split(".")[0]
        info = ServiceInfo(
            SERVICE,
            "FullSkat-%s.%s" % (name[:20] or "pc", SERVICE),
            addresses=[socket.inet_aton(ip)],
            port=PORT,
            properties={"h": token_hash(token)},
            server="fullskat-%s.local." % (name[:20] or "pc"),
        )
        zc = Zeroconf()
        zc.register_service(info)
    except Exception:
        zc = None  # without mDNS the phone cannot find us; nothing else to do but keep trying on the next launch

    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        if zc is not None:
            try:
                zc.unregister_service(info)
                zc.close()
            except Exception:
                pass
        httpd.server_close()
    return 0

def selftest():
    assert token_hash("abc") == hashlib.sha256(b"abc").hexdigest()[:16]
    assert len(token_hash("x")) == 16 and token_hash("a") != token_hash("b")
    from PIL import Image
    big = Image.new("RGB", (4000, 2000), (20, 40, 60))
    data = to_jpeg(big)
    assert data[:3] == b"\xff\xd8\xff", "not JPEG"
    out = Image.open(io.BytesIO(data))
    assert max(out.size) == MAX_SIDE, out.size
    small = Image.open(io.BytesIO(to_jpeg(Image.new("RGB", (100, 50)))))
    assert small.size == (100, 50)
    print("fullskat_screen selftest: ok")
    return 0

def main(argv=None):
    parser = argparse.ArgumentParser(description="FullSkat PC screen helper")
    parser.add_argument("--token", help="the one-time token the FullSkat app shows")
    parser.add_argument("--selftest", action="store_true", help="check the pure helpers and exit")
    args = parser.parse_args(argv)
    if args.selftest:
        return selftest()
    if not args.token:
        parser.error("--token is required")
    return serve(args.token)

if __name__ == "__main__":
    sys.exit(main())

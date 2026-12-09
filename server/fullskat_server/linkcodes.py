"""Linking codes: a signed-in device shows a short code, and a new device that enters it (with the server's
address) joins the same account and sees the same dialogs. Codes live in memory only, for a few minutes, and work
once; a server restart simply forgets them."""

from __future__ import annotations

import hashlib
import re
import secrets
import threading
from dataclasses import dataclass
from typing import Callable

CODE_DIGITS = 8
CODE_TTL_SECONDS = 600
CODE_RE = re.compile(rf"^[0-9]{{{CODE_DIGITS}}}$")


def normalize(code: str) -> str:
    """The digits of a code as typed: spaces and dashes (the apps show "1234 5678") are ignored."""
    return re.sub(r"[\s\-]", "", code)


def _key(code: str) -> str:
    return hashlib.sha256(code.encode()).hexdigest()


@dataclass(frozen=True)
class LinkCode:
    user_id: str
    device_id: str  # the device that showed it
    expires_at: float


class LinkCodes:
    def __init__(self, clock: Callable[[], float], ttl: int = CODE_TTL_SECONDS) -> None:
        self._clock = clock
        self._ttl = ttl
        self._codes: dict[str, LinkCode] = {}  # by SHA-256 of the code
        self._lock = threading.Lock()

    def issue(self, user_id: str, device_id: str) -> tuple[str, int]:
        """A fresh code for this device (its earlier one stops working) and its lifetime in seconds."""
        now = self._clock()
        with self._lock:
            self._codes = {
                k: v for k, v in self._codes.items() if v.expires_at > now and v.device_id != device_id
            }
            while True:
                code = "".join(secrets.choice("0123456789") for _ in range(CODE_DIGITS))
                if _key(code) not in self._codes:
                    break
            self._codes[_key(code)] = LinkCode(user_id, device_id, now + self._ttl)
        return code, self._ttl

    def redeem(self, code: str) -> LinkCode | None:
        """The code's account if it is valid; it is used up either way only when valid."""
        now = self._clock()
        with self._lock:
            entry = self._codes.get(_key(code))
            if entry is None or entry.expires_at <= now:
                return None
            del self._codes[_key(code)]
            return entry

    def revoke_device(self, device_id: str) -> None:
        """An unlinked device's codes stop working."""
        with self._lock:
            self._codes = {k: v for k, v in self._codes.items() if v.device_id != device_id}

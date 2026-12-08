"""Managing a Codex LB installed next to this server (https://github.com/Soju06/codex-lb).

Codex LB keeps the ChatGPT accounts the OpenAI provider is balanced over. Its dashboard API listens on
the same machine (CODEX_LB_URL, normally http://127.0.0.1:2455) and grants local callers full access
when no dashboard password is set, which is how the installer leaves it: the port is never published.
This module calls that API for the owner's account screen in the apps: the accounts with their 5-hour
and weekly limits, adding one with a device code or a sign-in link, pausing, resuming and removing.

A Codex LB on another machine is not managed: point OPENAI_BASE_URL (or the app's gateway setting) at it
and it is used like any OpenAI-compatible gateway.
"""

from __future__ import annotations

import logging
from datetime import datetime
from typing import Any

import httpx

log = logging.getLogger(__name__)

TIMEOUT = httpx.Timeout(15.0, connect=5.0)
ACCOUNT_STATUSES = ("active", "rate_limited", "quota_exceeded", "paused", "reauth_required", "deactivated")


class CodexLBError(Exception):
    """A failed call; `status` and `code` become the API error the apps see."""

    def __init__(self, status: int, code: str, message: str) -> None:
        super().__init__(message)
        self.status = status
        self.code = code
        self.message = message


def _unix(value: Any) -> int | None:
    """An ISO-8601 time (Codex LB writes UTC with a trailing Z) or unix seconds as unix seconds."""
    if value is None or value == "":
        return None
    if isinstance(value, (int, float)):
        return int(value)
    try:
        return int(datetime.fromisoformat(str(value).replace("Z", "+00:00")).timestamp())
    except ValueError:
        return None


def _share(percent: Any) -> float | None:
    try:
        return max(0.0, min(1.0, float(percent) / 100.0))
    except (TypeError, ValueError):
        return None


def account_json(entry: dict[str, Any]) -> dict[str, Any]:
    """One Codex LB account summary in the shape the apps read (docs/PROTOCOL.md, Codex LB accounts)."""
    usage = entry.get("usage") or {}
    windows = []
    for key, default_minutes in (("primary", 300), ("secondary", 10080), ("monthly", None)):
        remaining = _share(usage.get(f"{key}RemainingPercent"))
        resets_at = _unix(entry.get(f"resetAt{key.capitalize()}"))
        minutes = entry.get(f"windowMinutes{key.capitalize()}") or default_minutes
        if remaining is None and resets_at is None:
            continue
        if minutes is None:
            minutes = 43200
        windows.append({"seconds": int(minutes) * 60, "remaining": remaining, "resets_at": resets_at})
    windows.sort(key=lambda w: w["seconds"])
    status = str(entry.get("status") or "")
    return {
        "id": str(entry.get("accountId") or ""),
        "email": str(entry.get("email") or ""),
        "name": str(entry.get("alias") or entry.get("displayName") or entry.get("email") or ""),
        "plan": str(entry.get("planType") or ""),
        "status": status if status in ACCOUNT_STATUSES else (status or "active"),
        "reason": str(entry.get("deactivationReason") or ""),
        "windows": windows,
        "credits": entry.get("creditsBalance"),
        "requests": int(((entry.get("requestUsage") or {}).get("requestCount")) or 0),
    }


class CodexLB:
    """The dashboard API of the local Codex LB."""

    def __init__(self, base_url: str, client: httpx.AsyncClient) -> None:
        self.base_url = base_url.rstrip("/")
        self._client = client

    async def _call(self, method: str, path: str, **kwargs: Any) -> Any:
        try:
            response = await self._client.request(method, self.base_url + path, timeout=TIMEOUT, **kwargs)
        except httpx.HTTPError as exc:
            log.warning("Codex LB at %s is unreachable: %s", self.base_url, exc)
            raise CodexLBError(502, "codex_lb_unreachable", "Codex LB does not answer") from exc
        if response.status_code >= 400:
            message, code = _error_of(response)
            if response.status_code == 404:
                raise CodexLBError(404, "not_found", message or "no such account or sign-in")
            if response.status_code in (401, 403):
                raise CodexLBError(502, "codex_lb_auth", message or "Codex LB refused the server (dashboard password set?)")
            raise CodexLBError(502, code or "codex_lb_error", message or f"Codex LB answered {response.status_code}")
        if not response.content:
            return {}
        try:
            return response.json()
        except ValueError as exc:
            raise CodexLBError(502, "codex_lb_error", "Codex LB sent an unreadable answer") from exc

    async def accounts(self) -> list[dict[str, Any]]:
        data = await self._call("GET", "/api/accounts")
        return [account_json(entry) for entry in (data.get("accounts") or []) if isinstance(entry, dict)]

    async def start_sign_in(self, method: str) -> dict[str, Any]:
        """Starts adding an account: a device code to enter on a sign-in page, or a link to open (browser)."""
        data = await self._call("POST", "/api/oauth/start", json={"forceMethod": method})
        return {
            "flow_id": data.get("flowId") or "",
            "method": data.get("method") or method,
            "verification_url": data.get("verificationUrl") or "",
            "user_code": data.get("userCode") or "",
            "authorization_url": data.get("authorizationUrl") or "",
            "expires_in": int(data.get("expiresInSeconds") or 0),
            "interval": int(data.get("intervalSeconds") or 5),
        }

    async def sign_in_status(self, flow_id: str) -> dict[str, Any]:
        data = await self._call("GET", "/api/oauth/status", params={"flowId": flow_id})
        return {"status": str(data.get("status") or "pending"), "error": data.get("errorMessage") or ""}

    async def finish_sign_in(self, flow_id: str, callback_url: str) -> dict[str, Any]:
        """The browser method: the address the sign-in page sent the browser to (it cannot reach this machine)."""
        data = await self._call("POST", "/api/oauth/manual-callback", json={"callbackUrl": callback_url, "flowId": flow_id})
        return {"status": str(data.get("status") or "error"), "error": data.get("errorMessage") or ""}

    async def pause(self, account_id: str) -> None:
        await self._call("POST", f"/api/accounts/{_seg(account_id)}/pause")

    async def resume(self, account_id: str) -> None:
        await self._call("POST", f"/api/accounts/{_seg(account_id)}/reactivate")

    async def delete(self, account_id: str) -> None:
        await self._call("DELETE", f"/api/accounts/{_seg(account_id)}")


def _seg(value: str) -> str:
    from urllib.parse import quote

    return quote(value, safe="")


def _error_of(response: httpx.Response) -> tuple[str, str]:
    try:
        data = response.json()
    except ValueError:
        return response.text[:200], ""
    if isinstance(data, dict):
        error = data.get("error")
        if isinstance(error, dict):
            return str(error.get("message") or ""), str(error.get("code") or "")
        detail = data.get("detail")
        if isinstance(detail, str):
            return detail, ""
        return str(data.get("message") or ""), str(error or "")
    return "", ""

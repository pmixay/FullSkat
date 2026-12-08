"""Adding a device from the phone, the owner, the gateway setting and managing a local Codex LB."""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

import httpx
import pytest
from fastapi import FastAPI
from httpx import ASGITransport, AsyncClient

from fullskat_server.app import create_app
from fullskat_server.codexlb import account_json
from fullskat_server.config import Settings
from helpers import FakeLLM, add_watch, bearer, register, token_for


# ---- adding a device ----------------------------------------------------------------


async def test_the_phone_adds_its_watch(client: AsyncClient) -> None:
    phone = await register(client)
    watch = await add_watch(client, phone["token"], device_name="Galaxy Watch7")
    assert watch["device"] == {**watch["device"], "id": "watch-1", "kind": "watch", "name": "Galaxy Watch7", "current": True}
    assert watch["user"]["id"] == phone["user"]["id"] and watch["models"] and watch["server_name"] == "FullSkat"
    me = await client.get("/v1/me", headers=bearer(watch["token"]))
    assert me.status_code == 200 and me.json()["owner"] is True  # the watch belongs to the owner's account

    # Linking it again (a new phone, a reinstalled app) keeps the record and replaces the token.
    again = await client.post("/v1/devices", json={"device_id": "watch-1", "device_kind": "watch"}, headers=bearer(phone["token"]))
    assert again.status_code == 200
    assert (await client.get("/v1/me", headers=bearer(watch["token"]))).status_code == 401
    assert (await client.get("/v1/me", headers=bearer(again.json()["token"]))).status_code == 200


async def test_a_watch_moves_to_the_account_that_adds_it(client: AsyncClient) -> None:
    first = await register(client)
    await add_watch(client, first["token"])
    second = await register(client, device_id="phone-2", name="Other")
    moved = await add_watch(client, second["token"])
    assert moved["user"]["id"] == second["user"]["id"]
    assert [d["id"] for d in (await client.get("/v1/devices", headers=bearer(first["token"]))).json()["devices"]] == ["phone-1"]


async def test_adding_a_device_needs_a_token_and_a_valid_body(client: AsyncClient) -> None:
    assert (await client.post("/v1/devices", json={"device_id": "w"})).status_code == 401
    token = await token_for(client)
    assert (await client.post("/v1/devices", json={"device_id": ""}, headers=bearer(token))).status_code == 400
    itself = await client.post("/v1/devices", json={"device_id": "phone-1"}, headers=bearer(token))
    assert itself.status_code == 400


async def test_code_linking_is_gone(client: AsyncClient) -> None:
    assert (await client.post("/v1/link/start", json={"device_id": "w"})).status_code == 410
    assert (await client.get("/v1/link/status?link_id=x")).status_code == 410
    token = await token_for(client)
    assert (await client.post("/v1/link/claim", json={"code": "ABCDEF"}, headers=bearer(token))).json()["error"] == "gone"


async def test_device_adds_are_rate_limited(tmp_path: Path) -> None:
    app = create_app(Settings(_env_file=None, data_dir=tmp_path, anthropic_api_key="k", device_add_per_min=2))
    app.state.llm = FakeLLM()
    async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as client:
        token = await token_for(client)
        for n in range(2):
            await add_watch(client, token, device_id=f"w{n}")
        limited = await client.post("/v1/devices", json={"device_id": "w9"}, headers=bearer(token))
        assert limited.status_code == 429 and "Retry-After" in limited.headers
    app.state.store.close()


# ---- the owner ----------------------------------------------------------------------


async def test_the_first_user_owns_the_server(client: AsyncClient) -> None:
    owner = await register(client)
    other = await register(client, device_id="phone-2", name="Other")
    assert owner["owner"] is True and other["owner"] is False
    assert (await client.get("/v1/me", headers=bearer(other["token"]))).json()["owner"] is False
    refused = await client.get("/v1/admin/gateway", headers=bearer(other["token"]))
    assert refused.status_code == 403 and refused.json()["error"] == "forbidden"


def test_an_older_server_gets_its_first_phone_user_as_owner(tmp_path: Path) -> None:
    from fullskat_server.store import Store

    store = Store(tmp_path / "fullskat.db")
    with store.db.tx() as con:
        con.execute("INSERT INTO users (id, name, created_at) VALUES ('u_watch', 'Owner', 1)")
        con.execute("INSERT INTO devices (id, user_id, kind, name, token_hash, created_at, last_seen) "
                    "VALUES ('w', 'u_watch', 'watch', '', 'h1', 1, 1)")
        con.execute("INSERT INTO users (id, name, created_at) VALUES ('u_phone', 'x', 2)")
        con.execute("INSERT INTO devices (id, user_id, kind, name, token_hash, created_at, last_seen) "
                    "VALUES ('p', 'u_phone', 'phone', '', 'h2', 2, 2)")
    store.close()
    reopened = Store(tmp_path / "fullskat.db")
    assert reopened.get_meta_now("owner") == "u_phone"
    reopened.close()


# ---- the gateway --------------------------------------------------------------------


@pytest.fixture
def built(app: FastAPI) -> list[Settings]:
    """Records the settings the providers are rebuilt with when the gateway changes."""
    seen: list[Settings] = []

    def factory(settings: Settings, _http: Any) -> FakeLLM:
        seen.append(settings)
        return FakeLLM()

    app.state.llm_factory = factory
    return seen


async def test_the_owner_points_the_openai_provider_at_a_gateway(app: FastAPI, client: AsyncClient, built: list[Settings]) -> None:
    token = await token_for(client)
    before = (await client.get("/v1/admin/gateway", headers=bearer(token))).json()
    assert before["source"] == "none" and before["managed"] is False and before["has_key"] is False

    put = await client.put("/v1/admin/gateway", headers=bearer(token), json={
        "base_url": "https://lb.example.com/v1/", "api_key": "sk-lb", "models": "gpt-6.1-terra, gpt-6-luna"})
    assert put.status_code == 200, put.text
    body = put.json()
    assert body["source"] == "app" and body["base_url"] == "https://lb.example.com/v1" and body["has_key"] is True
    assert built[-1].openai_base_url == "https://lb.example.com/v1" and built[-1].openai_api_key == "sk-lb"
    assert built[-1].openai_allowed_models == "gpt-6.1-terra,gpt-6-luna" and built[-1].openai_model == "gpt-6.1-terra"
    assert "openai" in built[-1].configured_providers

    # The key is kept when it is not sent again; a gateway without keys still enables the provider.
    await client.put("/v1/admin/gateway", headers=bearer(token), json={"base_url": "http://10.0.0.5:2455/v1"})
    assert built[-1].openai_api_key == "sk-lb"
    await client.put("/v1/admin/gateway", headers=bearer(token), json={"base_url": "http://10.0.0.5:2455/v1", "api_key": ""})
    assert built[-1].openai_api_key == "none"

    # It survives a restart, and an empty address goes back to the environment.
    assert json.loads(await app.state.store.get_meta("gateway"))["base_url"] == "http://10.0.0.5:2455/v1"
    cleared = await client.put("/v1/admin/gateway", headers=bearer(token), json={"base_url": ""})
    assert cleared.json()["source"] == "none" and built[-1].openai_base_url == "https://api.openai.com/v1"
    bad = await client.put("/v1/admin/gateway", headers=bearer(token), json={"base_url": "ftp://x"})
    assert bad.status_code == 400


def test_the_stored_gateway_is_applied_on_start(tmp_path: Path) -> None:
    from fullskat_server.store import Store

    store = Store(tmp_path / "fullskat.db")
    with store.db.tx() as con:
        con.execute("INSERT INTO server_meta (key, value) VALUES ('gateway', ?)",
                    (json.dumps({"base_url": "http://lb:2455/v1", "api_key": "k", "models": ""}),))
    store.close()
    app = create_app(Settings(_env_file=None, data_dir=tmp_path))
    assert app.state.settings.openai_base_url == "http://lb:2455/v1"
    assert list(app.state.llm.providers) == ["openai"]
    app.state.store.close()


# ---- Codex LB -----------------------------------------------------------------------


ACCOUNT = {
    "accountId": "acc_1", "email": "me@example.com", "displayName": "me@example.com", "alias": None,
    "planType": "plus", "status": "active",
    "usage": {"primaryRemainingPercent": 64.0, "secondaryRemainingPercent": 12.5, "monthlyRemainingPercent": None},
    "resetAtPrimary": "2026-12-08T15:00:00Z", "resetAtSecondary": "2026-12-12T09:30:00Z",
    "windowMinutesPrimary": 300, "windowMinutesSecondary": 10080,
    "requestUsage": {"requestCount": 7}, "deactivationReason": None,
}


class FakeCodexLB:
    """The dashboard API of Codex LB 1.24, as much of it as the server uses."""

    def __init__(self) -> None:
        self.calls: list[tuple[str, str, Any]] = []
        self.status = "pending"
        self.down = False

    def handler(self, request: httpx.Request) -> httpx.Response:
        if self.down:
            raise httpx.ConnectError("refused")
        body = json.loads(request.content) if request.content else None
        self.calls.append((request.method, request.url.path, body))
        path = request.url.path
        if path == "/api/accounts":
            return httpx.Response(200, json={"accounts": [ACCOUNT]})
        if path == "/api/oauth/start":
            if body["forceMethod"] == "device":
                return httpx.Response(200, json={"flowId": "f1", "method": "device", "verificationUrl": "https://auth.openai.com/codex/device",
                                                 "userCode": "ABCD-1234", "intervalSeconds": 5, "expiresInSeconds": 900})
            return httpx.Response(200, json={"flowId": "f2", "method": "browser", "authorizationUrl": "https://auth.openai.com/oauth/authorize?x=1",
                                             "callbackUrl": "http://localhost:1455/auth/callback"})
        if path == "/api/oauth/status":
            return httpx.Response(200, json={"status": self.status, "errorMessage": None})
        if path == "/api/oauth/manual-callback":
            return httpx.Response(200, json={"status": "success"})
        if path.endswith("/pause"):
            return httpx.Response(200, json={"status": "paused"})
        if path.endswith("/reactivate"):
            return httpx.Response(200, json={"status": "reactivated"})
        if request.method == "DELETE" and path == "/api/accounts/acc_1":
            return httpx.Response(200, json={"status": "deleted"})
        return httpx.Response(404, json={"error": {"code": "account_not_found", "message": "Account not found"}})


@pytest.fixture
def codex(app: FastAPI) -> FakeCodexLB:
    fake = FakeCodexLB()
    app.state.base_settings = app.state.base_settings.model_copy(update={"codex_lb_url": "http://127.0.0.1:2455"})
    app.state.http = httpx.AsyncClient(transport=httpx.MockTransport(fake.handler))
    return fake


def test_account_json_reads_both_windows() -> None:
    account = account_json(ACCOUNT)
    assert account["id"] == "acc_1" and account["plan"] == "plus" and account["status"] == "active"
    assert account["windows"] == [
        {"seconds": 18000, "remaining": 0.64, "resets_at": 1796742000},
        {"seconds": 604800, "remaining": 0.125, "resets_at": 1797067800},
    ]
    assert account["requests"] == 7 and account["name"] == "me@example.com"


async def test_the_owner_manages_codex_lb_accounts(client: AsyncClient, codex: FakeCodexLB) -> None:
    token = await token_for(client)
    accounts = await client.get("/v1/admin/codex/accounts", headers=bearer(token))
    assert accounts.status_code == 200 and accounts.json()["accounts"][0]["email"] == "me@example.com"

    device = (await client.post("/v1/admin/codex/accounts", json={"method": "device"}, headers=bearer(token))).json()
    assert device == {"flow_id": "f1", "method": "device", "verification_url": "https://auth.openai.com/codex/device",
                      "user_code": "ABCD-1234", "authorization_url": "", "expires_in": 900, "interval": 5}
    assert (await client.get("/v1/admin/codex/sign-ins/f1", headers=bearer(token))).json() == {"status": "pending", "error": ""}
    codex.status = "success"
    assert (await client.get("/v1/admin/codex/sign-ins/f1", headers=bearer(token))).json()["status"] == "success"
    assert ("GET", "/api/oauth/status", None) in codex.calls

    browser = (await client.post("/v1/admin/codex/accounts", json={"method": "browser"}, headers=bearer(token))).json()
    assert browser["authorization_url"].startswith("https://auth.openai.com/")
    done = await client.post("/v1/admin/codex/sign-ins/f2/callback", headers=bearer(token),
                             json={"callback_url": "http://localhost:1455/auth/callback?code=c&state=s"})
    assert done.json() == {"status": "success", "error": ""}
    assert codex.calls[-1] == ("POST", "/api/oauth/manual-callback",
                               {"callbackUrl": "http://localhost:1455/auth/callback?code=c&state=s", "flowId": "f2"})

    for action in ("pause", "resume"):
        assert (await client.post(f"/v1/admin/codex/accounts/acc_1/{action}", headers=bearer(token))).status_code == 204
    assert (await client.delete("/v1/admin/codex/accounts/acc_1", headers=bearer(token))).status_code == 204
    missing = await client.delete("/v1/admin/codex/accounts/nope", headers=bearer(token))
    assert missing.status_code == 404

    codex.down = True
    down = await client.get("/v1/admin/codex/accounts", headers=bearer(token))
    assert down.status_code == 502 and down.json()["error"] == "codex_lb_unreachable"


async def test_codex_lb_management_needs_the_owner_and_a_local_codex_lb(client: AsyncClient) -> None:
    token = await token_for(client)
    missing = await client.get("/v1/admin/codex/accounts", headers=bearer(token))
    assert missing.status_code == 404 and missing.json()["error"] == "not_configured"
    other = await token_for(client, device_id="phone-2")
    assert (await client.get("/v1/admin/codex/accounts", headers=bearer(other))).status_code == 403

"""Sign-up with the passcode, the session (/v1/me) and the user's devices."""

from pathlib import Path

from fastapi import FastAPI
from httpx import ASGITransport, AsyncClient

from fullskat_server.app import create_app
from fullskat_server.config import Settings
from helpers import FakeClock, FakeLLM, REGISTER, add_watch, bearer, register, token_for


async def test_first_registration_sets_the_passcode(client: AsyncClient) -> None:
    assert (await client.get("/healthz")).json() == {"ok": True, "users": 0}
    first = await client.post("/v1/register", json=REGISTER)
    assert first.status_code == 201
    body = first.json()
    assert body["first_setup"] is True
    assert body["server_name"] == "FullSkat"
    assert body["user"]["name"] == "Миша" and body["user"]["id"].startswith("u_")
    assert body["device"] == {
        "id": "phone-1", "kind": "phone", "name": "Pixel 9",
        "created_at": body["user"]["created_at"], "last_seen": body["user"]["created_at"], "current": True,
    }
    assert body["model"] == "claude-haiku-5-5" and body["effort"] == "medium"
    assert body["web_search"] is True and body["figures"] is True
    assert len(body["token"]) >= 43

    # The passcode is an invitation: anyone who knows it gets their own account.
    second = await client.post("/v1/register", json={**REGISTER, "name": "Аня", "device_id": "phone-2"})
    assert second.status_code == 201
    assert second.json()["first_setup"] is False
    assert second.json()["user"]["id"] != body["user"]["id"]
    assert (await client.get("/healthz")).json() == {"ok": True, "users": 2}

    wrong = await client.post("/v1/register", json={**REGISTER, "passcode": "9999", "device_id": "phone-3"})
    assert wrong.status_code == 401 and wrong.json()["error"] == "invalid_passcode"


async def test_registering_a_known_device_returns_its_account_with_a_fresh_token(client: AsyncClient) -> None:
    first = await register(client)
    again = await client.post("/v1/register", json={**REGISTER, "name": "Someone else", "device_name": "Pixel 10"})
    assert again.status_code == 200
    body = again.json()
    assert body["user"] == first["user"]  # same user, not renamed
    assert body["device"]["name"] == "Pixel 10"
    assert body["token"] != first["token"]
    assert (await client.get("/v1/me", headers=bearer(first["token"]))).status_code == 401
    assert (await client.get("/v1/me", headers=bearer(body["token"]))).status_code == 200


async def test_register_validates_its_fields(client: AsyncClient, app: FastAPI) -> None:
    from fullskat_server.ratelimit import PairLimiter

    app.state.register_limiter = PairLimiter(per_minute=100, lock_failures=10, lock_minutes=15)  # malformed tries count
    for bad in ("123", "123456789", "12ab", "١٢٣٤"):
        response = await client.post("/v1/register", json={**REGISTER, "passcode": bad})
        assert response.status_code == 400, bad
        assert response.json()["error"] == "invalid_passcode_format"
    for extra in ({"name": ""}, {"name": "   "}, {"name": "x" * 41}, {"device_kind": "fridge"}, {"device_id": ""}):
        response = await client.post("/v1/register", json={**REGISTER, **extra})
        assert response.status_code == 400, extra
        assert response.json()["error"] == "invalid_request"
    assert (await client.post("/v1/register", json={"passcode": "1234"})).json()["error"] == "invalid_request"
    assert (await client.post("/v1/register", content=b"{nope")).json()["error"] == "invalid_request"
    assert (await client.get("/healthz")).json()["users"] == 0


async def test_register_rate_limited_on_sixth_attempt(client: AsyncClient) -> None:
    for i in range(5):
        response = await client.post("/v1/register", json={**REGISTER, "device_id": f"p{i}"})
        assert response.status_code == 201
    sixth = await client.post("/v1/register", json={**REGISTER, "device_id": "p6"})
    assert sixth.status_code == 429
    assert sixth.json()["error"] == "rate_limited"
    assert int(sixth.headers["retry-after"]) >= 1


async def test_register_lockout_after_consecutive_failures(tmp_path: Path) -> None:
    settings = Settings(_env_file=None, data_dir=tmp_path, pair_per_min=100, pair_lock_failures=3)
    app = create_app(settings=settings)
    app.state.llm = FakeLLM()
    async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as client:
        await register(client)
        for _ in range(3):
            assert (await client.post("/v1/register", json={**REGISTER, "passcode": "0000"})).status_code == 401
        locked = await client.post("/v1/register", json=REGISTER)
        assert locked.status_code == 429
        assert locked.json()["error"] == "locked"
        assert int(locked.headers["retry-after"]) > 60


async def test_pairing_is_gone(client: AsyncClient) -> None:
    response = await client.post("/v1/pair", json={"passcode": "1234", "device_id": "w"})
    assert response.status_code == 410 and response.json()["error"] == "gone"


async def test_me_and_rename(client: AsyncClient) -> None:
    body = await register(client)
    me = await client.get("/v1/me", headers=bearer(body["token"]))
    assert me.status_code == 200
    data = me.json()
    assert data["user"] == body["user"]
    assert data["device"]["id"] == "phone-1" and data["device"]["current"] is True
    assert data["server_name"] == "FullSkat"
    assert data["models"] == body["models"] and data["model_efforts"] == body["model_efforts"]
    assert data["providers"]["anthropic"]["ok"] is True
    assert data["web_search"] is True and data["figures"] is True
    assert data["limits"] == {"chat_per_min": 20, "chat_per_day": 500}

    renamed = await client.patch("/v1/me", json={"name": "  Михаил  "}, headers=bearer(body["token"]))
    assert renamed.status_code == 200 and renamed.json()["user"]["name"] == "Михаил"
    assert (await client.get("/v1/me", headers=bearer(body["token"]))).json()["user"]["name"] == "Михаил"
    bad = await client.patch("/v1/me", json={"name": ""}, headers=bearer(body["token"]))
    assert bad.status_code == 400


async def test_devices_list_and_unlink(client: AsyncClient) -> None:
    phone = await register(client)
    watch = await add_watch(client, phone["token"])

    listed = (await client.get("/v1/devices", headers=bearer(phone["token"]))).json()["devices"]
    assert [(d["id"], d["kind"], d["current"]) for d in listed] == [("phone-1", "phone", True), ("watch-1", "watch", False)]
    from_watch = (await client.get("/v1/devices", headers=bearer(watch["token"]))).json()["devices"]
    assert [d["current"] for d in from_watch] == [False, True]

    # Another user can neither see nor unlink them.
    other = await token_for(client, device_id="phone-other", name="Other")
    assert (await client.delete("/v1/devices/watch-1", headers=bearer(other))).status_code == 404
    assert len((await client.get("/v1/devices", headers=bearer(other))).json()["devices"]) == 1

    assert (await client.delete("/v1/devices/watch-1", headers=bearer(phone["token"]))).status_code == 204
    gone = await client.get("/v1/me", headers=bearer(watch["token"]))
    assert gone.status_code == 401 and gone.json()["error"] == "invalid_token"
    assert (await client.delete("/v1/devices/watch-1", headers=bearer(phone["token"]))).status_code == 404

    # Unlinking the calling device is signing out.
    assert (await client.delete("/v1/devices/phone-1", headers=bearer(phone["token"]))).status_code == 204
    assert (await client.get("/v1/me", headers=bearer(phone["token"]))).status_code == 401


async def test_last_seen_is_refreshed_at_most_once_a_minute(client: AsyncClient, clock: FakeClock) -> None:
    body = await register(client)
    created = body["device"]["last_seen"]
    clock.advance(30)
    assert (await client.get("/v1/me", headers=bearer(body["token"]))).json()["device"]["last_seen"] == created
    clock.advance(31)
    seen = (await client.get("/v1/me", headers=bearer(body["token"]))).json()["device"]["last_seen"]
    assert seen >= created + 61_000


async def test_concurrent_first_registrations_agree_on_one_passcode(app: FastAPI) -> None:
    import asyncio

    async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as client:
        results = await asyncio.gather(*(
            client.post("/v1/register", json={**REGISTER, "passcode": code, "device_id": f"p-{code}"})
            for code in ("1111", "2222", "3333")
        ))
    statuses = sorted(r.status_code for r in results)
    assert statuses == [201, 401, 401]  # exactly one set the passcode; the others did not match it
    assert sum(1 for r in results if r.status_code == 201 and r.json()["first_setup"]) == 1


# ---- linking codes ------------------------------------------------------------------------


async def test_a_linking_code_signs_a_new_device_in_to_the_same_account(client: AsyncClient) -> None:
    phone = await register(client)
    issued = await client.post("/v1/link-codes", headers=bearer(phone["token"]))
    assert issued.status_code == 201
    code = issued.json()["code"]
    assert len(code) == 8 and code.isdigit() and issued.json()["expires_in"] == 600

    # Typed as the apps show it, with a space in the middle.
    joined = await client.post("/v1/link-codes/redeem", json={
        "code": f"{code[:4]} {code[4:]}", "device_id": "tablet-1", "device_name": "Tab S10", "device_kind": "phone",
    })
    assert joined.status_code == 201, joined.text
    body = joined.json()
    assert body["user"] == phone["user"]
    assert body["device"]["id"] == "tablet-1" and body["device"]["current"] is True
    assert body["first_setup"] is False and body["owner"] is True
    assert (await client.get("/v1/me", headers=bearer(body["token"]))).json()["user"]["id"] == phone["user"]["id"]
    names = [d["id"] for d in (await client.get("/v1/devices", headers=bearer(phone["token"]))).json()["devices"]]
    assert names == ["phone-1", "tablet-1"]

    # Once only.
    again = await client.post("/v1/link-codes/redeem", json={"code": code, "device_id": "tablet-2"})
    assert again.status_code == 401 and again.json()["error"] == "invalid_code"


async def test_linking_codes_expire_and_are_replaced(tmp_path: Path) -> None:
    clock = FakeClock()
    app = create_app(Settings(_env_file=None, data_dir=tmp_path), clock=clock)
    app.state.llm_factory = lambda *a, **k: FakeLLM()
    async with app.router.lifespan_context(app):
        async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as client:
            phone = await register(client)
            first = (await client.post("/v1/link-codes", headers=bearer(phone["token"]))).json()["code"]
            second = (await client.post("/v1/link-codes", headers=bearer(phone["token"]))).json()["code"]
            old = await client.post("/v1/link-codes/redeem", json={"code": first, "device_id": "t1"})
            assert old.status_code == 401  # a new code replaces the device's earlier one
            clock.advance(601)
            late = await client.post("/v1/link-codes/redeem", json={"code": second, "device_id": "t1"})
            assert late.status_code == 401 and late.json()["error"] == "invalid_code"


async def test_linking_code_redeem_validates_and_limits(client: AsyncClient) -> None:
    phone = await register(client)
    code = (await client.post("/v1/link-codes", headers=bearer(phone["token"]))).json()["code"]
    bad = await client.post("/v1/link-codes/redeem", json={"code": "12ab", "device_id": "t1"})
    assert bad.status_code == 400 and bad.json()["error"] == "invalid_code_format"
    self_link = await client.post("/v1/link-codes/redeem", json={"code": code, "device_id": "phone-1"})
    assert self_link.status_code == 400
    assert (await client.post("/v1/link-codes")).status_code == 401  # issuing needs a session
    # The passcode's per-IP limit covers redeeming too (register above was the first attempt).
    statuses = [
        (await client.post("/v1/link-codes/redeem", json={"code": "00000000", "device_id": f"x{i}"})).status_code
        for i in range(4)
    ]
    assert statuses[-1] == 429


async def test_unlinking_a_device_voids_its_linking_code(client: AsyncClient) -> None:
    phone = await register(client)
    watch = await add_watch(client, phone["token"])
    code = (await client.post("/v1/link-codes", headers=bearer(watch["token"]))).json()["code"]
    assert (await client.delete("/v1/devices/watch-1", headers=bearer(phone["token"]))).status_code == 204
    assert (await client.post("/v1/link-codes/redeem", json={"code": code, "device_id": "t1"})).status_code == 401

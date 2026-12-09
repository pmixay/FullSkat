"""Sign-up (with the server passcode or a linking code), the session and devices."""

from __future__ import annotations

import asyncio
import logging
from typing import Any, Literal

from fastapi import APIRouter, Depends, Request, Response
from fastapi.responses import JSONResponse
from pydantic import BaseModel, ConfigDict, Field

from ..api import (
    PASSCODE_RE,
    ApiError,
    Auth,
    check_name,
    client_ip,
    limits,
    model_info,
    rate_limited,
    read_json,
    require_auth,
    validate,
)
from ..auth import generate_token, hash_passcode, token_hash, verify_passcode
from ..linkcodes import CODE_RE, normalize
from ..store import device_json, user_json

log = logging.getLogger(__name__)

router = APIRouter()

DeviceKind = Literal["phone", "watch", "other"]


class RegisterRequest(BaseModel):
    model_config = ConfigDict(extra="ignore")

    passcode: str
    name: str = Field(max_length=200)
    device_id: str = Field(min_length=1, max_length=128)
    device_name: str = Field(default="", max_length=128)
    device_kind: DeviceKind = "phone"


class AddDeviceRequest(BaseModel):
    model_config = ConfigDict(extra="ignore")

    device_id: str = Field(min_length=1, max_length=128)
    device_name: str = Field(default="", max_length=128)
    device_kind: DeviceKind = "watch"


class RedeemRequest(BaseModel):
    model_config = ConfigDict(extra="ignore")

    code: str = Field(max_length=32)
    device_id: str = Field(min_length=1, max_length=128)
    device_name: str = Field(default="", max_length=128)
    device_kind: DeviceKind = "phone"


class RenameRequest(BaseModel):
    name: str = Field(max_length=200)


# ---- health and the retired pairing ---------------------------------------------


@router.get("/healthz")
async def healthz(request: Request) -> dict[str, Any]:
    return {"ok": True, "users": await request.app.state.store.count_users()}


@router.post("/v1/pair")
async def pair() -> None:
    raise ApiError(410, "gone", "pairing was replaced by accounts: the phone app adds its watch (POST /v1/devices)")


# ---- sign-up ----------------------------------------------------------------------


async def _check_passcode(request: Request, passcode: str) -> bool | None:
    """True: this call set the passcode (first setup); False: it matches; None: it does not match."""
    state = request.app.state
    async with state.passcode_lock:
        record = await state.store.get_passcode()
        if record is None:
            fresh = await asyncio.to_thread(hash_passcode, passcode)
            if await state.store.set_passcode(fresh):
                return True
            record = await state.store.get_passcode()
    return False if await asyncio.to_thread(verify_passcode, passcode, record) else None


@router.post("/v1/register")
async def register(request: Request) -> JSONResponse:
    state = request.app.state
    settings = state.settings
    ip = client_ip(request, settings)
    decision = state.register_limiter.check(ip)
    if not decision.allowed:
        raise rate_limited(decision)
    body = validate(RegisterRequest, await read_json(request))
    if not PASSCODE_RE.fullmatch(body.passcode):
        raise ApiError(400, "invalid_passcode_format", "passcode must be 4 to 8 digits")
    name = check_name(body.name)
    first_setup = await _check_passcode(request, body.passcode)
    if first_setup is None:
        state.register_limiter.record_failure(ip)
        log.warning("Sign-up with a wrong passcode from %s", ip)
        raise ApiError(401, "invalid_passcode", "passcode does not match")
    state.register_limiter.record_success(ip)
    token = generate_token()
    user, device, created = await state.store.register(
        name, body.device_id, body.device_name, body.device_kind, token_hash(token)
    )
    if not created:
        state.hub.revoke_device(device["id"])  # its old token no longer works
    log.info("Registered device %s (%s) for user %s, new user=%s, first_setup=%s",
             device["id"], device["kind"], user["id"], created, first_setup)
    payload = {
        "token": token,
        "first_setup": first_setup,
        "owner": await state.store.owner_id() == user["id"],
        "server_name": settings.server_name,
        "user": user_json(user),
        "device": device_json(device, device["id"]),
        **await model_info(request.app),
    }
    return JSONResponse(payload, status_code=201 if created else 200)


# ---- the session and devices ------------------------------------------------------


@router.get("/v1/me")
async def me(request: Request, auth: Auth = Depends(require_auth)) -> dict[str, Any]:
    settings = request.app.state.settings
    return {
        "owner": await request.app.state.store.owner_id() == auth.user_id,
        "user": user_json(auth.user),
        "device": device_json(auth.device, auth.device_id),
        "server_name": settings.server_name,
        **await model_info(request.app),
        "limits": limits(settings),
    }


@router.patch("/v1/me")
async def rename(request: Request, auth: Auth = Depends(require_auth)) -> dict[str, Any]:
    body = validate(RenameRequest, await read_json(request))
    user = await request.app.state.store.rename_user(auth.user_id, check_name(body.name))
    return {"user": user_json(user)}


@router.get("/v1/devices")
async def devices(request: Request, auth: Auth = Depends(require_auth)) -> dict[str, Any]:
    rows = await request.app.state.store.list_devices(auth.user_id)
    return {"devices": [device_json(row, auth.device_id) for row in rows]}


@router.delete("/v1/devices/{device_id}", status_code=204)
async def unlink(device_id: str, request: Request, auth: Auth = Depends(require_auth)) -> Response:
    if not await request.app.state.store.delete_device(auth.user_id, device_id):
        raise ApiError(404, "not_found", "no such device")
    request.app.state.hub.revoke_device(device_id)
    request.app.state.link_codes.revoke_device(device_id)
    log.info("User %s unlinked device %s", auth.user_id, device_id)
    return Response(status_code=204)


# ---- adding a device (linking a watch) -----------------------------------------------


@router.post("/v1/devices")
async def add_device(request: Request, auth: Auth = Depends(require_auth)) -> JSONResponse:
    """A signed-in device adds another one to its account and gets that device's token, which it hands over
    itself (the phone sends it to its watch over the Wear OS data layer). The new device then talks to the
    server on its own."""
    state = request.app.state
    decision = state.device_add_limiter.check("device_add", auth.user_id)
    if not decision.allowed:
        raise rate_limited(decision)
    body = validate(AddDeviceRequest, await read_json(request))
    if body.device_id == auth.device_id:
        raise ApiError(400, "invalid_request", "a device cannot add itself")
    token = generate_token()
    user, device, created = await state.store.add_device(
        auth.user_id, body.device_id, body.device_name, body.device_kind, token_hash(token)
    )
    if not created:
        state.hub.revoke_device(device["id"])  # its old token no longer works
    log.info("User %s added device %s (%s), new=%s", user["id"], device["id"], device["kind"], created)
    payload = {
        "token": token,
        "server_name": state.settings.server_name,
        "user": user_json(user),
        "device": device_json(device, device["id"]),
        **await model_info(request.app),
    }
    return JSONResponse(payload, status_code=201 if created else 200)


# ---- linking codes: any device joins the account with a code from a signed-in one -----------------


@router.post("/v1/link-codes")
async def issue_link_code(request: Request, auth: Auth = Depends(require_auth)) -> JSONResponse:
    """A short-lived code that signs a new device in to this account (POST /v1/link-codes/redeem)."""
    state = request.app.state
    decision = state.device_add_limiter.check("link_code", auth.user_id)
    if not decision.allowed:
        raise rate_limited(decision)
    code, ttl = state.link_codes.issue(auth.user_id, auth.device_id)
    log.info("Device %s of user %s made a linking code", auth.device_id, auth.user_id)
    return JSONResponse({"code": code, "expires_in": ttl}, status_code=201)


@router.post("/v1/link-codes/redeem")
async def redeem_link_code(request: Request) -> JSONResponse:
    """Sign-in with a linking code instead of the passcode: the device joins the code's account (its dialogs and
    preferences) and gets its own token, as at sign-up. Limited and locked out like the passcode."""
    state = request.app.state
    ip = client_ip(request, state.settings)
    decision = state.register_limiter.check(ip)
    if not decision.allowed:
        raise rate_limited(decision)
    body = validate(RedeemRequest, await read_json(request))
    code = normalize(body.code)
    if not CODE_RE.fullmatch(code):
        raise ApiError(400, "invalid_code_format", "a linking code is 8 digits")
    entry = state.link_codes.redeem(code)
    if entry is None:
        state.register_limiter.record_failure(ip)
        log.warning("Wrong or expired linking code from %s", ip)
        raise ApiError(401, "invalid_code", "the linking code is wrong or has expired")
    if body.device_id == entry.device_id:
        raise ApiError(400, "invalid_request", "a device cannot link itself")
    state.register_limiter.record_success(ip)
    token = generate_token()
    user, device, created = await state.store.add_device(
        entry.user_id, body.device_id, body.device_name, body.device_kind, token_hash(token)
    )
    if not created:
        state.hub.revoke_device(device["id"])  # its old token no longer works
    log.info("Linking code added device %s (%s) to user %s, new=%s", device["id"], device["kind"], user["id"], created)
    payload = {
        "token": token,
        "first_setup": False,
        "owner": await state.store.owner_id() == user["id"],
        "server_name": state.settings.server_name,
        "user": user_json(user),
        "device": device_json(device, device["id"]),
        **await model_info(request.app),
    }
    return JSONResponse(payload, status_code=201 if created else 200)


# ---- the retired code linking ---------------------------------------------------------


@router.post("/v1/link/start")
@router.get("/v1/link/status")
@router.post("/v1/link/claim")
async def link_gone() -> None:
    raise ApiError(410, "gone", "code linking was replaced: the phone app adds its watch (POST /v1/devices)")

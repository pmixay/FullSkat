"""The owner's server settings: the OpenAI-compatible gateway and the accounts of a local Codex LB."""

from __future__ import annotations

import json
import logging
from typing import Any, Literal
from urllib.parse import urlsplit

from fastapi import APIRouter, Depends, Request, Response
from pydantic import BaseModel, ConfigDict, Field

from ..api import ApiError, Auth, read_json, require_auth, validate
from ..gateway import GATEWAY_KEY, apply_gateway, gateway_overrides
from ..codexlb import CodexLB, CodexLBError

log = logging.getLogger(__name__)

router = APIRouter()


async def require_owner(request: Request, auth: Auth = Depends(require_auth)) -> Auth:
    if await request.app.state.store.owner_id() != auth.user_id:
        raise ApiError(403, "forbidden", "only the owner of this server may change its settings")
    return auth


def _codex(request: Request) -> CodexLB:
    url = request.app.state.base_settings.codex_lb_url.strip()
    if not url:
        raise ApiError(404, "not_configured", "no Codex LB is managed by this server (CODEX_LB_URL is empty)")
    return CodexLB(url, request.app.state.http)


async def _codex_call(coro: Any) -> Any:
    try:
        return await coro
    except CodexLBError as exc:
        raise ApiError(exc.status, exc.code, exc.message) from exc


class GatewayRequest(BaseModel):
    model_config = ConfigDict(extra="ignore")

    base_url: str = Field(max_length=500)
    api_key: str | None = Field(default=None, max_length=500)  # None: keep the stored key
    models: str = Field(default="", max_length=1000)


class SignInRequest(BaseModel):
    model_config = ConfigDict(extra="ignore")

    method: Literal["device", "browser"] = "device"


class CallbackRequest(BaseModel):
    callback_url: str = Field(min_length=1, max_length=4000)


# ---- the gateway ---------------------------------------------------------------------


async def _gateway_json(request: Request) -> dict[str, Any]:
    state = request.app.state
    stored = gateway_overrides(await state.store.get_meta(GATEWAY_KEY))
    settings = state.settings
    providers = await state.llm.providers_info()
    return {
        "source": "app" if stored.get("base_url") else ("env" if settings.openai_api_key.strip() else "none"),
        "base_url": settings.openai_base_url if (stored.get("base_url") or settings.openai_api_key.strip()) else "",
        "has_key": bool(settings.openai_api_key.strip()),
        "models": settings.openai_allowed_models if stored.get("models") else "",
        "managed": bool(state.base_settings.codex_lb_url.strip()),
        "provider": providers.get("openai"),
    }


@router.get("/v1/admin/gateway")
async def get_gateway(request: Request, _: Auth = Depends(require_owner)) -> dict[str, Any]:
    return await _gateway_json(request)


@router.put("/v1/admin/gateway")
async def put_gateway(request: Request, _: Auth = Depends(require_owner)) -> dict[str, Any]:
    """Points the OpenAI provider at a gateway (a Codex LB elsewhere, or any OpenAI Responses endpoint);
    an empty base_url goes back to the environment's setting."""
    state = request.app.state
    body = validate(GatewayRequest, await read_json(request))
    base_url = body.base_url.strip().rstrip("/")
    if not base_url:
        await state.store.set_meta(GATEWAY_KEY, None)
    else:
        parts = urlsplit(base_url)
        if parts.scheme not in ("http", "https") or not parts.netloc:
            raise ApiError(400, "invalid_request", "base_url must be an http(s) address")
        stored = gateway_overrides(await state.store.get_meta(GATEWAY_KEY))
        key = body.api_key.strip() if body.api_key is not None else stored.get("api_key", "")
        models = ",".join(m.strip() for m in body.models.split(",") if m.strip())
        # Codex LB without proxy API keys takes any bearer token; the provider needs one to be enabled at all.
        await state.store.set_meta(GATEWAY_KEY, json.dumps({"base_url": base_url, "api_key": key or "none", "models": models}))
    old = state.llm
    apply_gateway(request.app, await state.store.get_meta(GATEWAY_KEY))
    close = getattr(old, "aclose", None)
    if close is not None and old is not state.llm:
        try:
            await close()
        except Exception:  # an old client that fails to close must not fail the change
            log.debug("closing the previous providers failed", exc_info=True)
    log.info("Gateway set to %s", base_url or "the environment's setting")
    return await _gateway_json(request)


# ---- Codex LB accounts ----------------------------------------------------------------


@router.get("/v1/admin/codex/accounts")
async def codex_accounts(request: Request, _: Auth = Depends(require_owner)) -> dict[str, Any]:
    return {"accounts": await _codex_call(_codex(request).accounts())}


@router.post("/v1/admin/codex/accounts")
async def codex_add(request: Request, _: Auth = Depends(require_owner)) -> dict[str, Any]:
    body = validate(SignInRequest, await read_json(request))
    return await _codex_call(_codex(request).start_sign_in(body.method))


@router.get("/v1/admin/codex/sign-ins/{flow_id}")
async def codex_sign_in(flow_id: str, request: Request, _: Auth = Depends(require_owner)) -> dict[str, Any]:
    return await _codex_call(_codex(request).sign_in_status(flow_id))


@router.post("/v1/admin/codex/sign-ins/{flow_id}/callback")
async def codex_callback(flow_id: str, request: Request, _: Auth = Depends(require_owner)) -> dict[str, Any]:
    body = validate(CallbackRequest, await read_json(request))
    return await _codex_call(_codex(request).finish_sign_in(flow_id, body.callback_url.strip()))


@router.post("/v1/admin/codex/accounts/{account_id}/pause", status_code=204)
async def codex_pause(account_id: str, request: Request, _: Auth = Depends(require_owner)) -> Response:
    await _codex_call(_codex(request).pause(account_id))
    return Response(status_code=204)


@router.post("/v1/admin/codex/accounts/{account_id}/resume", status_code=204)
async def codex_resume(account_id: str, request: Request, _: Auth = Depends(require_owner)) -> Response:
    await _codex_call(_codex(request).resume(account_id))
    return Response(status_code=204)


@router.delete("/v1/admin/codex/accounts/{account_id}", status_code=204)
async def codex_delete(account_id: str, request: Request, _: Auth = Depends(require_owner)) -> Response:
    await _codex_call(_codex(request).delete(account_id))
    return Response(status_code=204)

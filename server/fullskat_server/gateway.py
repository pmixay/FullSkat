"""The owner's OpenAI-compatible gateway, stored in the database and applied on top of the environment."""

from __future__ import annotations

import json
import logging

from fastapi import FastAPI

from .config import Settings

log = logging.getLogger(__name__)

GATEWAY_KEY = "gateway"


def gateway_overrides(raw: str | None) -> dict[str, str]:
    """The owner's OpenAI-compatible gateway (base_url, api_key, models) as stored, {} when none is set."""
    if not raw:
        return {}
    try:
        data = json.loads(raw)
    except ValueError:
        log.warning("Ignoring an unreadable gateway setting")
        return {}
    return {k: str(v) for k, v in data.items() if k in ("base_url", "api_key", "models") and isinstance(v, str)}


def apply_gateway(app: FastAPI, raw: str | None) -> None:
    """Rebuilds the settings and the providers with the stored gateway on top of the environment's settings."""
    base: Settings = app.state.base_settings
    gateway = gateway_overrides(raw)
    update: dict[str, object] = {}
    if gateway.get("base_url"):
        update["openai_base_url"] = gateway["base_url"]
        update["openai_api_key"] = gateway.get("api_key") or ""
        if gateway.get("models"):
            models = gateway["models"]
            update["openai_allowed_models"] = models
            update["openai_model"] = models.split(",")[0].strip()
    settings = base.model_copy(update=update) if update else base
    app.state.settings = settings
    app.state.llm = app.state.llm_factory(settings, app.state.http)

"""Server settings, loaded from environment variables (see server/.env.example)."""

from __future__ import annotations

from pathlib import Path
from pydantic import Field, field_validator
from pydantic_settings import BaseSettings, SettingsConfigDict

DEFAULT_ALLOWED_MODELS = "openai/gpt-6.1-terra,openai/gpt-6-luna"
# Kimi Code model ids (https://www.kimi.com/code/docs/en/). "kimi-for-coding" is what the docs call K2.8 Preview.
DEFAULT_KIMI_ALLOWED_MODELS = "k3.1-pro,kimi-for-coding"
# Efforts per model: both take low/high/max. K3.1 Pro always thinks (max by default; thinking off is rejected),
# so "none" is not offered, and the docs do not list its levels, only its sibling K3's (low/high/max) and
# OpenRouter's catalog (max/high/low/none) agree on the rest.
DEFAULT_KIMI_MODEL_EFFORTS = {"k3.1-pro": "low,high,max", "kimi-for-coding": "low,high,max"}
DEFAULT_ANTHROPIC_ALLOWED_MODELS = "claude-haiku-5-5,claude-sonnet-5-5,claude-opus-5-5,claude-fable-5-1"
# The OpenAI-compatible gateway (Codex LB): its GPT models, and the Gemini and Claude models of the Google and
# Claude accounts linked to it. A model is offered only while the gateway's /models lists it (or a variant of it
# with an effort suffix, such as gemini-helium-high: see llm.OpenAILLM).
DEFAULT_OPENAI_ALLOWED_MODELS = (
    "gpt-6.1-terra,gpt-6-luna,gpt-6.2-sol,gpt-6.3-astra,gemini-helium,gemini-4-neon,claude-opus-5-5,claude-sonnet-5-5"
)
# Models replaced by a newer one: an allowlist (the environment's or the owner's stored gateway) and a saved or
# requested choice that still name the old id get the new one, so a server picks up the change by updating.
RENAMED_MODELS = {"gpt-6.2-astra": "gpt-6.3-astra"}


def current_model(model: str) -> str:
    """The id to use for `model`: its replacement when it was replaced (RENAMED_MODELS), else itself."""
    return RENAMED_MODELS.get(model, model)


PROVIDERS = ("anthropic", "openrouter", "kimi", "openai")


class Settings(BaseSettings):
    """All tunables of the server. Every field maps to an env var of the same (upper-case) name."""

    model_config = SettingsConfigDict(env_file=".env", env_file_encoding="utf-8", extra="ignore")

    # Chat providers are not pinned: every provider with an API key set is probed (see llm.MultiLLM) and
    # its models are offered to the watch for as long as the probe succeeds. Priority: anthropic, openrouter, kimi, openai.
    # Let the model search the web (Anthropic web_search tool, OpenRouter web_search server tool, OpenAI web_search, Kimi $web_search)
    web_search: bool = True
    web_search_max_uses: int = Field(default=3, ge=1, le=20)
    # Stream the model's reasoning summary to the watch (SSE `thinking` events)
    show_thinking: bool = True
    # Let the model draw figures (graphs, charts, geometry) with the `draw` tool; the watch renders them (see figures.py)
    figures: bool = True
    figures_max_per_answer: int = Field(default=3, ge=1, le=8)

    # Anthropic (chat)
    anthropic_api_key: str = ""
    anthropic_model: str = "claude-haiku-5-5"
    anthropic_effort: str = "medium"
    anthropic_allowed_models: str = DEFAULT_ANTHROPIC_ALLOWED_MODELS
    anthropic_base_url: str = ""
    # Upper bound for one answer including adaptive thinking tokens.
    anthropic_max_tokens: int = Field(default=4096, ge=1)

    # OpenRouter (chat)
    openrouter_api_key: str = ""
    openrouter_model: str = "openai/gpt-6.1-terra"
    openrouter_reasoning_effort: str = "high"
    openrouter_allowed_models: str = DEFAULT_ALLOWED_MODELS
    openrouter_base_url: str = "https://openrouter.ai/api/v1"
    # Upper bound for one answer including reasoning tokens (a small cap lets reasoning eat the whole answer).
    openrouter_max_tokens: int = Field(default=4096, ge=1)

    # Kimi Code platform (chat, OpenAI-compatible API of the Kimi Code membership, with an API key from the
    # Kimi Code console). Overseas: https://api.kimi.ai/coding/v1, mainland China: https://api.kimi.com/coding/v1
    kimi_api_key: str = ""
    kimi_model: str = "k3.1-pro"
    kimi_allowed_models: str = DEFAULT_KIMI_ALLOWED_MODELS
    kimi_base_url: str = "https://api.kimi.ai/coding/v1"
    # Upper bound for one answer including thinking (K3.1 Pro always thinks, at max effort by default).
    kimi_max_tokens: int = Field(default=8192, ge=1)
    # Effort levels per Kimi model, since they differ and the API has no endpoint that lists them. In order:
    # KIMI_MODEL_EFFORTS (JSON, per model; "" = not adjustable; the default follows Kimi Code's docs),
    # OpenRouter's public model list (moonshotai/<model>, only with KIMI_EFFORTS_FROM_CATALOG=true; its model
    # ids and rules are those of the Moonshot API, not Kimi Code) and KIMI_EFFORTS (comma-separated, e.g.
    # "low,high"), the list for every model without its own; empty = not adjustable.
    kimi_model_efforts: dict[str, str] = Field(default_factory=lambda: dict(DEFAULT_KIMI_MODEL_EFFORTS))
    kimi_efforts_from_catalog: bool = False
    kimi_efforts: str = ""
    kimi_default_effort: str = ""

    # OpenAI Responses API, directly or through a gateway such as Codex LB.
    openai_api_key: str = ""
    openai_base_url: str = "https://api.openai.com/v1"
    openai_model: str = "gpt-6.1-terra"
    openai_allowed_models: str = DEFAULT_OPENAI_ALLOWED_MODELS
    openai_reasoning_effort: str = "medium"
    openai_max_tokens: int = Field(default=4096, ge=1)
    # Explicit per-model effort overrides; otherwise read gateway /models metadata.
    openai_model_efforts: dict[str, str] = Field(default_factory=dict)
    # A Codex LB on this machine whose accounts the owner manages from the phone app (its dashboard API,
    # normally http://127.0.0.1:2455; the installer sets it). Empty: no account management. A Codex LB on
    # another machine is used through OPENAI_BASE_URL alone, without managing it.
    codex_lb_url: str = ""

    # Identity and storage: DATA_DIR holds fullskat.db (SQLite) and attachments/ (images)
    server_name: str = "FullSkat"
    data_dir: Path = Path("./data")

    # Rate limits. Sign-up (POST /v1/register) per client IP; the PAIR_* names are kept from the old pairing.
    pair_per_min: int = Field(default=5, ge=1)
    pair_lock_failures: int = Field(default=10, ge=1)
    pair_lock_minutes: int = Field(default=15, ge=1)
    # Devices a signed-in phone adds to its account (POST /v1/devices: linking a watch), per user
    device_add_per_min: int = Field(default=10, ge=1)
    # Chat per user (all their devices together)
    chat_per_min: int = Field(default=20, ge=1)
    chat_per_day: int = Field(default=500, ge=1)
    # Image uploads per user
    uploads_per_hour: int = Field(default=60, ge=1)

    # Chat shaping
    max_history_messages: int = Field(default=24, ge=1)
    max_history_chars: int = Field(default=12000, ge=1)
    # Images go to the model only with the newest N user messages that have any (older ones become "[image]")
    max_history_image_messages: int = Field(default=2, ge=0)

    # Networking / misc
    trust_proxy_headers: bool = False
    # Serve HTTPS directly (python -m fullskat_server), e.g. with the self-signed certificate the phone app's
    # installer makes; the app pins it. Empty: plain HTTP (put a reverse proxy with a real certificate in front).
    ssl_certfile: str = ""
    ssl_keyfile: str = ""
    log_level: str = "INFO"

    @field_validator("openrouter_reasoning_effort", "anthropic_effort", "openai_reasoning_effort", mode="before")
    @classmethod
    def _blank_effort_means_none(cls, value: object) -> str:
        return "" if value is None else str(value).strip()

    @property
    def configured_providers(self) -> list[str]:
        """Providers that have an API key, in priority order. Whether they actually work is probed at runtime."""
        keys = {
            "anthropic": self.anthropic_api_key, "openrouter": self.openrouter_api_key,
            "kimi": self.kimi_api_key, "openai": self.openai_api_key,
        }
        return [name for name in PROVIDERS if keys[name].strip()]

    def provider_default_model(self, provider: str) -> str:
        return current_model({
            "anthropic": self.anthropic_model, "openrouter": self.openrouter_model,
            "kimi": self.kimi_model, "openai": self.openai_model,
        }[provider])

    def provider_models(self, provider: str) -> list[str]:
        """Allowlist of one provider; its default model is always allowed and listed first if missing."""
        raw = {
            "anthropic": self.anthropic_allowed_models,
            "openrouter": self.openrouter_allowed_models,
            "kimi": self.kimi_allowed_models,
            "openai": self.openai_allowed_models,
        }[provider]
        models = list(dict.fromkeys(current_model(m) for m in _split(raw)))
        default = current_model(self.provider_default_model(provider))
        if default not in models:
            models.insert(0, default)
        return models

    def provider_for(self, model: str) -> str | None:
        """The provider that serves `model` (the first one, in priority order, whose list has it), or None.

        A provider with an API key comes before one without: Claude models are also on the gateway's list, and
        a server without an Anthropic key serves them there.
        """
        listed = [provider for provider in PROVIDERS if model in self.provider_models(provider)]
        configured = [provider for provider in listed if provider in self.configured_providers]
        return (configured or listed or [None])[0]

    @property
    def reasoning_effort(self) -> str | None:
        """Reasoning effort to send upstream, or None to omit the `reasoning` field entirely."""
        return self.openrouter_reasoning_effort or None


def _split(raw: str) -> list[str]:
    return [item.strip() for item in raw.split(",") if item.strip()]


def load_settings() -> Settings:
    return Settings()

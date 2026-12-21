"""Responses gateway compatibility and the chat protocol on top of it."""

import json
from pathlib import Path

import httpx
import pytest

from fullskat_server.app import create_app
from fullskat_server.config import Settings
from fullskat_server.llm import LLMError, OpenAILLM, Thinking, Usage, create_llm


MODELS = ["gpt-6.1-terra", "gpt-6-luna", "gpt-6.2-sol", "gpt-6.3-astra"]


def settings(tmp_path: Path, **kwargs) -> Settings:
    kwargs.setdefault("figures", False)  # the draw tool has its own tests (test_figures.py)
    return Settings(_env_file=None, data_dir=tmp_path, openai_api_key="test-key",
                    openai_base_url="http://gateway/v1", **kwargs)


def sse(*events: dict) -> bytes:
    return "".join(f"event: {event['type']}\ndata: {json.dumps(event)}\n\n" for event in events).encode()


def completed() -> dict:
    return {"type": "response.completed", "response": {"usage": {"input_tokens": 12, "output_tokens": 7}}}


def catalog() -> dict:
    return {"data": [{"id": model, "metadata": {
        "supported_reasoning_levels": [{"effort": effort} for effort in ("low", "medium", "high", "max")],
        "default_reasoning_level": "low",
    }} for model in MODELS]}


async def test_gateway_stream_translates_to_watch_items(tmp_path: Path):
    requests = []

    def handler(request):
        requests.append(request)
        return httpx.Response(200, content=sse(
            {"type": "response.reasoning_summary_text.delta", "delta": "Thinking."},
            {"type": "response.output_text.delta", "delta": "Привет"}, completed(),
        ))

    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as client:
        llm = OpenAILLM(settings(tmp_path), client)
        items = [item async for item in llm.stream([
            {"role": "system", "content": "Be brief."},
            {"role": "user", "content": "Hello"},
        ], MODELS[0], effort="low", web_search=True)]
    assert items == [Thinking("Thinking."), "Привет", Usage(12, 7)]
    request = requests[0]
    assert str(request.url) == "http://gateway/v1/responses"
    assert request.headers["authorization"] == "Bearer test-key"
    body = json.loads(request.content)
    assert body["input"] == [{"role": "user", "content": "Hello"}]
    assert body["instructions"] == "Be brief."
    assert body["store"] is False and body["stream"] is True
    assert body["reasoning"] == {"effort": "low", "summary": "auto"}
    assert body["tools"] == [{"type": "web_search"}]
    assert body["include"] == ["web_search_call.action.sources"]  # on Codex LB's include allowlist
    assert "max_tool_calls" not in body  # Codex backend rejects this parameter.


async def test_openai_respects_search_and_summary_switches(tmp_path: Path):
    def handler(request):
        body = json.loads(request.content)
        assert "tools" not in body and "reasoning" not in body and "include" not in body
        return httpx.Response(200, content=sse(
            {"type": "response.reasoning_summary_text.delta", "delta": "hidden"}, completed()))

    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as client:
        llm = OpenAILLM(settings(tmp_path, web_search=False, show_thinking=False), client)
        assert [x async for x in llm.stream([], MODELS[0], web_search=True)] == [Usage(12, 7)]


@pytest.mark.parametrize(("status", "body", "code"), [
    (401, {"error": {"message": "Invalid key"}}, "upstream_auth"),
    (429, {"error": {"message": "Slow down"}}, "upstream_rate_limited"),
    (402, {"error": {"message": "Quota exhausted"}}, "upstream_quota"),
])
async def test_gateway_http_errors_keep_retry_after(tmp_path: Path, status, body, code):
    async with httpx.AsyncClient(transport=httpx.MockTransport(
        lambda _: httpx.Response(status, json=body, headers={"Retry-After": "42"})
    )) as client:
        with pytest.raises(LLMError) as caught:
            _ = [x async for x in OpenAILLM(settings(tmp_path), client).stream([], MODELS[0])]
    assert caught.value.code == code and caught.value.retry_after == 42


@pytest.mark.parametrize("payload", [
    sse({"type": "response.output_text.delta", "delta": "Partial"}),
    sse({"type": "response.incomplete", "response": {"incomplete_details": {"reason": "max_output_tokens"}}}),
    b"data: invalid json\n\n",
])
async def test_gateway_truncation_never_succeeds(tmp_path: Path, payload):
    async with httpx.AsyncClient(transport=httpx.MockTransport(
        lambda _: httpx.Response(200, content=payload)
    )) as client:
        with pytest.raises(LLMError, match="stream|response|max_output_tokens"):
            _ = [x async for x in OpenAILLM(settings(tmp_path), client).stream([], MODELS[0])]


async def test_gateway_stream_error_maps_quota(tmp_path: Path):
    payload = sse({"type": "response.failed", "response": {
        "error": {"code": "insufficient_quota", "message": "No credits", "retry_after_seconds": 60}}})
    async with httpx.AsyncClient(transport=httpx.MockTransport(
        lambda _: httpx.Response(200, content=payload)
    )) as client:
        with pytest.raises(LLMError) as caught:
            _ = [x async for x in OpenAILLM(settings(tmp_path), client).stream([], MODELS[0])]
    assert caught.value.code == "upstream_quota" and caught.value.retry_after == 60


async def test_gateway_multiline_sse_and_unterminated_final_frame(tmp_path: Path):
    payload = b'data: {"type":\n' + b'data: "response.completed", "response": {}}'
    async with httpx.AsyncClient(transport=httpx.MockTransport(
        lambda _: httpx.Response(200, content=payload)
    )) as client:
        assert [x async for x in OpenAILLM(settings(tmp_path), client).stream([], MODELS[0])] == [Usage(0, 0)]


async def test_gateway_efforts_usage_and_recovery(tmp_path: Path):
    healthy = True

    def handler(request):
        if not healthy:
            return httpx.Response(401, json={"error": {"message": "Revoked"}})
        if request.url.path.endswith("/models"):
            return httpx.Response(200, json=catalog())
        return httpx.Response(200, json={"limits": [
            {"limit_window": "5h", "remaining_value": 75, "max_value": 100, "reset_at": "2026-11-26T15:00:00Z"},
            {"limit_window": "7d", "remaining_value": 40, "max_value": 100, "reset_at": "2026-11-30T00:00:00Z"},
            {"limit_window": "7d", "remaining_value": 1, "max_value": 2, "model_filter": "gpt-6-luna"},
        ]})

    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as client:
        cfg = settings(tmp_path, openai_model_efforts={MODELS[1]: "low,high"})
        router = create_llm(cfg, client)
        assert cfg.provider_models("openai")[:4] == MODELS and "gemini-helium" in cfg.provider_models("openai")
        assert all(cfg.provider_for(m) == "openai" for m in MODELS)
        assert (await router.models())[1] == MODELS  # what the gateway does not list is not offered
        info = await router.providers_info()
        assert info["openai"]["usage"]["remaining"] == .4
        assert info["openai"]["usage"]["windows"] == [
            {"seconds": 18000, "remaining": .75, "resets_at": 1795705200},
            {"seconds": 604800, "remaining": .4, "resets_at": 1795996800},
        ]
        efforts = await router.model_efforts(MODELS)
        assert efforts[MODELS[0]].default == "medium"
        assert efforts[MODELS[1]].efforts == ("low", "high")
        assert efforts[MODELS[1]].default == "low"
        healthy = False
        router._health.clear()
        assert await router.models() == ("", [])
        healthy = True
        router._health.clear()
        assert (await router.models())[1] == MODELS


async def test_existing_account_works_after_server_restart(tmp_path: Path):
    cfg = settings(tmp_path)

    def handler(request):
        if request.url.path.endswith("/models"):
            return httpx.Response(200, json=catalog())
        if request.url.path.endswith("/usage"):
            return httpx.Response(404)
        return httpx.Response(200, content=sse(
            {"type": "response.output_text.delta", "delta": "OK"}, completed()))

    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as gateway:
        app = create_app(cfg)
        app.state.llm = create_llm(cfg, gateway)
        async with app.router.lifespan_context(app):
            async with httpx.AsyncClient(transport=httpx.ASGITransport(app), base_url="http://watch") as watch:
                registered = await watch.post("/v1/register", json={
                    "device_id": "watch", "passcode": "1234", "name": "Owner", "device_kind": "watch"})
                assert registered.status_code == 201
                auth = {"Authorization": f"Bearer {registered.json()['token']}"}
        restarted = create_app(cfg)
        restarted.state.llm = create_llm(cfg, gateway)
        async with restarted.router.lifespan_context(restarted):
            async with httpx.AsyncClient(transport=httpx.ASGITransport(restarted), base_url="http://watch") as watch:
                info = await watch.get("/v1/me", headers=auth)
                assert info.status_code == 200 and info.json()["models"] == MODELS
                assert info.json()["providers"]["openai"]["ok"] is True
                for model in MODELS:
                    result = await watch.post("/v1/chat", headers=auth, json={
                        "model": model, "messages": [{"role": "user", "content": "Hello"}]})
                    assert result.status_code == 200
                    assert 'event: delta\ndata: {"text": "OK"}' in result.text
                    assert "event: done" in result.text and "event: error" not in result.text


async def test_gateway_reports_cited_and_consulted_sources(tmp_path: Path):
    from fullskat_server.sources import Source, Sources

    search = {"type": "response.output_item.done", "output_index": 0, "item": {
        "type": "web_search_call", "id": "ws_1", "status": "completed",
        "action": {"type": "search", "query": "weather", "sources": [
            {"type": "url", "url": "https://consulted.example/"}, {"type": "api", "name": "oai-weather"},
        ]},
    }}
    annotation = {"type": "response.output_text.annotation.added", "output_index": 1, "content_index": 0,
                  "annotation_index": 0, "annotation": {
                      "type": "url_citation", "url": "https://cited.example/a?utm_source=openai", "title": "Cited",
                      "start_index": 0, "end_index": 3}}

    def handler(request):
        body = json.loads(request.content)
        if body["input"][0]["content"] == "cited":
            return httpx.Response(200, content=sse(
                {"type": "response.web_search_call.in_progress", "item_id": "ws_1", "output_index": 0},
                search, {"type": "response.output_text.delta", "delta": "+8"}, annotation, completed()))
        return httpx.Response(200, content=sse(search, {"type": "response.output_text.delta", "delta": "+8"}, completed()))

    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as client:
        llm = OpenAILLM(settings(tmp_path), client)
        cited = [x async for x in llm.stream([{"role": "user", "content": "cited"}], MODELS[0])]
        uncited = [x async for x in llm.stream([{"role": "user", "content": "plain"}], MODELS[0])]
    assert cited == ["+8", Sources((Source("https://cited.example/a", "Cited"),)), Usage(12, 7)]
    assert uncited == ["+8", Sources((Source("https://consulted.example/", ""),)), Usage(12, 7)]


def test_a_replaced_model_becomes_its_successor(tmp_path: Path):
    from fullskat_server.config import current_model
    from fullskat_server.store import _prefs

    # An allowlist written before the change (the environment's or the owner's stored gateway) offers the new id.
    s = settings(tmp_path, openai_allowed_models="gpt-6.1-terra,gpt-6.2-astra,gpt-6.3-astra", openai_model="gpt-6.2-astra")
    assert s.provider_models("openai") == ["gpt-6.1-terra", "gpt-6.3-astra"]  # once, in place
    assert s.provider_for("gpt-6.3-astra") == "openai" and s.provider_for("gpt-6.2-astra") is None
    assert current_model("gpt-6.2-astra") == "gpt-6.3-astra" and current_model("gpt-6.1-terra") == "gpt-6.1-terra"
    # A user who had picked the old one keeps the family: the saved choice reads as the new id.
    assert _prefs(json.dumps({"model": "gpt-6.2-astra"}))["model"] == "gpt-6.3-astra"
    assert "gpt-6.3-astra" in Settings(_env_file=None).provider_models("openai")


def variant_catalog() -> dict:
    """Codex LB with Google and Claude accounts linked: Gemini and Claude models as one model per effort."""
    ids = ["gpt-6.1-terra"]
    ids += [f"gemini-helium-{e}" for e in ("low", "medium", "high", "xhigh")]
    ids += ["gemini-4-neon"] + [f"gemini-4-neon-{e}" for e in ("low", "medium", "high", "xhigh")]
    ids += [f"claude-{m}-5-5-{e}" for m in ("opus", "sonnet") for e in ("low", "medium", "high")]
    gpt = {"supported_reasoning_levels": [{"effort": e} for e in ("low", "medium", "high")]}
    return {"data": [{"id": i, "metadata": gpt if i.startswith("gpt-") else {}} for i in ids]}


async def test_gateway_models_with_effort_variants(tmp_path: Path):
    requests = []

    def handler(request):
        if request.url.path.endswith("/models"):
            return httpx.Response(200, json=variant_catalog())
        if request.url.path.endswith("/responses"):
            requests.append(json.loads(request.content))
            return httpx.Response(200, content=sse({"type": "response.output_text.delta", "delta": "ok"}, completed()))
        return httpx.Response(404)

    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as client:
        router = create_llm(settings(tmp_path), client)  # no Anthropic key: Claude comes from the gateway
        default, models = await router.models()
        assert models == ["gpt-6.1-terra", "gemini-helium", "gemini-4-neon", "claude-opus-5-5", "claude-sonnet-5-5"]
        assert (await router.providers_info())["openai"]["models"] == models
        efforts = await router.model_efforts(models)
        assert efforts["gemini-helium"].efforts == ("low", "medium", "high", "xhigh")
        assert efforts["gemini-helium"].default == "medium"  # OPENAI_REASONING_EFFORT
        assert efforts["claude-opus-5-5"].efforts == ("low", "medium", "high")

        async def ask(model, effort=None):
            items = [i async for i in router.stream([{"role": "user", "content": "q"}], model, effort=effort)]
            assert items[0] == "ok"
            return requests[-1]

        sent = await ask("gemini-helium", "xhigh")
        assert sent["model"] == "gemini-helium-xhigh" and "effort" not in sent.get("reasoning", {})
        assert (await ask("gemini-helium"))["model"] == "gemini-helium-medium"
        assert (await ask("claude-sonnet-5-5", "max"))["model"] == "claude-sonnet-5-5-high"  # the nearest it has
        assert (await ask("gemini-4-neon", "low"))["model"] == "gemini-4-neon-low"
        sent = await ask("gpt-6.1-terra", "high")  # a plain model keeps the effort field
        assert sent["model"] == "gpt-6.1-terra" and sent["reasoning"]["effort"] == "high"


async def test_claude_models_go_to_anthropic_while_it_works(tmp_path: Path):
    from fullskat_server.llm import MultiLLM, OpenAILLM

    def handler(request):
        return httpx.Response(200, json=variant_catalog())

    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as client:
        cfg = settings(tmp_path, anthropic_api_key="sk-ant")
        assert cfg.provider_for("claude-opus-5-5") == "anthropic"

        class FakeAnthropic:
            ok = True

            async def probe(self):
                if not self.ok:
                    raise LLMError("upstream_auth", "revoked")

            async def usage(self):
                return None

        anthropic = FakeAnthropic()
        router = MultiLLM(cfg, {"anthropic": anthropic, "openai": OpenAILLM(cfg, client)})
        info = await router.providers_info()
        assert "claude-opus-5-5" in info["anthropic"]["models"]
        assert "claude-opus-5-5" not in info["openai"]["models"]  # listed once, under the provider that serves it
        assert router._route("claude-opus-5-5") == "anthropic"
        anthropic.ok = False
        router._health.clear()
        info = await router.providers_info()
        assert "claude-opus-5-5" in info["openai"]["models"]
        assert router._route("claude-opus-5-5") == "openai"

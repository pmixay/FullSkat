from datetime import date

from fullskat_server.prompts import build_system_prompt


def test_prompt_allows_math_and_code_markup():
    prompt = build_system_prompt("ru-RU", date(2026, 10, 27))
    # The watch renders LaTeX, fenced code and light Markdown now.
    assert "$$" in prompt and "\\frac" in prompt and "```python" in prompt
    assert "PLAIN TEXT ONLY" not in prompt
    # The format() placeholders are all filled and the escaped example braces came out single.
    assert "{date}" not in prompt and "{locale}" not in prompt
    assert "{{" not in prompt and "\\frac{-b" in prompt
    assert "Current date: 2026-10-27. User locale: ru-RU." in prompt


def test_prompt_keeps_answers_short_by_default():
    prompt = build_system_prompt("en-US")
    assert "at most about 60 words" in prompt


def test_prompt_follows_the_asking_device():
    watch = build_system_prompt("ru-RU", date(2026, 10, 27), device="watch")
    phone = build_system_prompt("ru-RU", date(2026, 10, 27), device="phone")
    assert "smartwatch" in watch and "at most about 60 words" in watch
    assert "phone app" in phone and "at most about 150 words" in phone and "smartwatch" not in phone
    assert build_system_prompt("en-US", device="other") == build_system_prompt("en-US", device="phone")
    for prompt in (watch, phone):
        assert "{intro}" not in prompt and "{length}" not in prompt and "{screen}" not in prompt
        assert "Current date: 2026-10-27. User locale: ru-RU." in prompt


def test_brief_answers_add_one_line():
    for device in ("watch", "phone"):
        plain = build_system_prompt("en-US", date(2026, 10, 27), device=device)
        brief = build_system_prompt("en-US", date(2026, 10, 27), device=device, brief=True)
        assert "Keep your answers brief." in brief and "Keep your answers brief." not in plain
        assert brief.replace(" Keep your answers brief.", "") == plain

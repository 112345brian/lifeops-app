"""AI calls on the user's Claude plan: the SDK wrapper, its callers and /api/ai."""
import asyncio
import os

import pytest
from fastapi.testclient import TestClient

from lifeops import claude_plan, config, llm, web


@pytest.fixture
def answer(monkeypatch, tmp_path):
    monkeypatch.setattr(config, "ROOT", tmp_path)
    monkeypatch.setattr(config, "WEB_TOKEN", "")
    monkeypatch.setattr(config, "AI_BACKEND", "plan")
    asked = []
    reply = {"text": '{"category": "Groceries"}'}

    async def fake(prompt, model):
        asked.append((prompt, model, os.environ.get("ANTHROPIC_API_KEY")))
        if isinstance(reply["text"], Exception):
            raise reply["text"]
        return reply["text"], {"input_tokens": 3, "output_tokens": 4}

    monkeypatch.setattr(claude_plan, "_ask", fake)
    reply["asked"] = asked
    return reply


def test_options_give_claude_nothing_to_act_with():
    options = claude_plan._options("m")
    assert options.tools == [] and options.mcp_servers == {} and options.strict_mcp_config
    assert options.setting_sources == [] and options.permission_mode == "dontAsk"


def test_an_api_key_never_reaches_the_plan_call(answer, monkeypatch):
    monkeypatch.setenv("ANTHROPIC_API_KEY", "sk-should-not-be-used")
    assert claude_plan.complete("hi", "m")[0]
    assert answer["asked"][0][2] is None


@pytest.mark.parametrize("prompt", ["", "  ", "\x00", "a" * 50_001])
def test_bad_prompts_are_refused(answer, prompt):
    with pytest.raises(claude_plan.PlanError):
        claude_plan.complete(prompt, "m")
    assert answer["asked"] == []


@pytest.mark.parametrize("outcome", [RuntimeError("secret detail"), asyncio.TimeoutError(), ""])
def test_failures_are_plan_errors_and_the_next_call_works(answer, outcome):
    answer["text"] = outcome
    with pytest.raises(claude_plan.PlanError) as error:
        claude_plan.complete("hi", "m")
    assert "secret" not in str(error.value)
    answer["text"] = "ok"
    assert claude_plan.complete("hi", "m")[0] == "ok"


def test_python_callers_use_the_plan(answer):
    assert llm.categorize_unknown("Shop", 1.0, ["Groceries"]) == "Groceries"
    assert answer["asked"][0][1] == config.JUDGE_MODEL


def test_python_callers_keep_their_fallbacks_when_the_plan_fails(answer):
    answer["text"] = RuntimeError("down")
    assert llm.extract_readings("page", 1) == []
    assert llm.shorten_assignment_name("A long name") is None
    assert llm.propose_assignment_phases("A", "do it", "assignment", 2) is None
    with pytest.raises(claude_plan.PlanError):
        llm.weekly_digest({})


def test_plan_needs_no_api_key(monkeypatch):
    monkeypatch.setattr(config, "ANTHROPIC_API_KEY", "")
    monkeypatch.setattr(config, "AI_BACKEND", "plan")
    assert llm.available()
    monkeypatch.setattr(config, "AI_BACKEND", "api")
    assert not llm.available()


client = TestClient(web.app)


def test_endpoint_answers(answer):
    response = client.post("/api/ai", json={"prompt": "hi"})
    assert response.json() == {"text": answer["text"]}


@pytest.mark.parametrize("body", [{}, [], {"prompt": 1}, {"prompt": " "}, {"prompt": "a" * 50_001}])
def test_endpoint_refuses_bad_input(answer, body):
    assert client.post("/api/ai", json=body).status_code == 400


def test_endpoint_needs_json_and_the_token(answer, monkeypatch):
    assert client.post("/api/ai", content=b'{"prompt":"hi"}').status_code == 415
    monkeypatch.setattr(config, "WEB_TOKEN", "secret")
    assert client.post("/api/ai", json={"prompt": "hi"}).status_code == 401
    assert client.post("/api/ai", json={"prompt": "hi"},
                       headers={"cookie": "lifeops_auth=secret"}).status_code == 200
    assert len(answer["asked"]) == 1


def test_endpoint_reports_a_failure(answer):
    answer["text"] = RuntimeError("down")
    assert client.post("/api/ai", json={"prompt": "hi"}).status_code == 502

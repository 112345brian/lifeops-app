"""AI calls on the user's Claude plan: the SDK wrapper, its callers and /api/ai."""
import asyncio
import functools

import pytest
from fastapi.testclient import TestClient

from lifeops import claude_plan, config, llm


class Answer:
    """Stands in for the SDK round trip (claude_plan._ask)."""

    def __init__(self):
        self.text = '{"category": "Groceries"}'
        self.asked = []

    async def __call__(self, prompt, model):
        self.asked.append((prompt, model))
        if isinstance(self.text, Exception):
            raise self.text
        return self.text, {"input_tokens": 3, "output_tokens": 4}


@pytest.fixture
def answer():
    return Answer()


@pytest.fixture
def complete(answer):
    return functools.partial(claude_plan.complete, ask=answer)


@pytest.fixture
def plan_llm(state, complete):
    settings = config.load_llm_settings({"AI_BACKEND": "plan"})
    return llm.Llm(state, functools.partial(llm.new_anthropic_client, settings, complete=complete),
                   settings.model)


def test_options_give_claude_nothing_to_act_with():
    options = claude_plan._options("m")
    assert options.tools == [] and options.mcp_servers == {} and options.strict_mcp_config
    assert options.setting_sources == [] and options.permission_mode == "dontAsk"


def test_an_api_key_never_reaches_the_plan_call():
    assert claude_plan._options("m").env == {"ANTHROPIC_API_KEY": "", "ANTHROPIC_AUTH_TOKEN": ""}


@pytest.mark.parametrize("prompt", ["", "  ", "\x00", "a" * 50_001])
def test_bad_prompts_are_refused(answer, complete, prompt):
    with pytest.raises(claude_plan.PlanError):
        complete(prompt, "m")
    assert answer.asked == []


@pytest.mark.parametrize("outcome", [RuntimeError("secret detail"), asyncio.TimeoutError(), ""])
def test_failures_are_plan_errors_and_the_next_call_works(answer, complete, outcome):
    answer.text = outcome
    with pytest.raises(claude_plan.PlanError) as error:
        complete("hi", "m")
    assert "secret" not in str(error.value)
    answer.text = "ok"
    assert complete("hi", "m")[0] == "ok"


def test_python_callers_use_the_plan(answer, plan_llm):
    assert plan_llm.categorize_unknown("Shop", 1.0, ["Groceries"]) == "Groceries"
    assert answer.asked[0][1] == config.load_llm_settings({}).model


def test_the_digest_reports_a_plan_failure(answer, plan_llm):
    answer.text = RuntimeError("down")
    with pytest.raises(claude_plan.PlanError):
        plan_llm.weekly_digest({})


def test_plan_needs_no_api_key():
    assert config.load_llm_settings({"AI_BACKEND": " Plan "}).available
    assert not config.load_llm_settings({}).available
    assert config.load_llm_settings({"ANTHROPIC_API_KEY": "k"}).available


@pytest.fixture
def client(app_factory, complete):
    ask = functools.partial(complete, model="m")
    return lambda **more: TestClient(app_factory(ask_claude=ask, **more))


def test_endpoint_answers(answer, client):
    response = client().post("/api/ai", json={"prompt": "hi"})
    assert response.json() == {"text": answer.text}


@pytest.mark.parametrize("body", [{}, [], {"prompt": 1}, {"prompt": " "}, {"prompt": "a" * 50_001}])
def test_endpoint_refuses_bad_input(client, body):
    assert client().post("/api/ai", json=body).status_code == 400


def test_endpoint_needs_json_and_the_token(answer, client):
    assert client().post("/api/ai", content=b'{"prompt":"hi"}').status_code == 415
    locked = client(auth=config.load_auth_settings({"WEB_TOKEN": "secret"}))
    assert locked.post("/api/ai", json={"prompt": "hi"}).status_code == 401
    assert locked.post("/api/ai", json={"prompt": "hi"},
                       headers={"cookie": "lifeops_auth=secret"}).status_code == 200
    assert len(answer.asked) == 1


def test_endpoint_reports_a_failure(answer, client):
    answer.text = RuntimeError("down")
    assert client().post("/api/ai", json={"prompt": "hi"}).status_code == 502

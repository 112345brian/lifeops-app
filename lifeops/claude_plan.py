"""One prompt, one answer, on the user's own Claude plan through the Agent SDK.

The SDK runs Claude Code with this Windows user's sign-in. It is given no tools,
MCP servers, settings or skills: a prompt can only be answered, never acted on.
"""
import asyncio
import threading

MAX_PROMPT = 50_000
TIMEOUT_SECONDS = 80
# Any of these would be used instead of the plan.
_OTHER_SIGN_INS = ("ANTHROPIC_API_KEY", "ANTHROPIC_AUTH_TOKEN")

_one_at_a_time = threading.Lock()


class PlanError(Exception):
    """No answer. The message is short and safe to show."""


def _options(model):
    from claude_agent_sdk import ClaudeAgentOptions
    return ClaudeAgentOptions(
        # The SDK lays these over the inherited environment; blank means unset.
        env={name: "" for name in _OTHER_SIGN_INS},
        model=model, tools=[], mcp_servers={}, strict_mcp_config=True,
        setting_sources=[], permission_mode="dontAsk", max_turns=1,
        system_prompt="Answer the request directly, in exactly the form it asks for.",
        extra_args={"no-session-persistence": None, "disable-slash-commands": None})


async def _ask(prompt, model):
    from claude_agent_sdk import ResultMessage, query
    result = None
    async for message in query(prompt=prompt, options=_options(model)):
        if isinstance(message, ResultMessage):
            result = message
    if result is None or result.is_error:
        raise PlanError("Claude could not answer")
    return (result.result or "").strip(), result.usage or {}


def complete(prompt, model, ask=_ask):
    """(text, usage). Blocks. Raises PlanError."""
    prompt = prompt.replace("\x00", "")
    if not prompt.strip() or len(prompt) > MAX_PROMPT:
        raise PlanError("Prompt is empty or too long")
    if not _one_at_a_time.acquire(timeout=TIMEOUT_SECONDS):
        raise PlanError("Claude is busy")
    try:
        text, usage = asyncio.run(asyncio.wait_for(ask(prompt, model), TIMEOUT_SECONDS))
    except PlanError:
        raise
    except asyncio.TimeoutError:
        raise PlanError("Claude took too long")
    except Exception as error:
        raise PlanError(f"Claude is unavailable ({type(error).__name__})") from error
    finally:
        _one_at_a_time.release()
    if not text:
        raise PlanError("Claude gave an empty answer")
    return text, usage

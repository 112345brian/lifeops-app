"""FlowSavvy REST client — retry behavior on transient connection failures."""
import pytest
from unittest.mock import Mock
import requests
from lifeops import flowsavvy as flowsavvy_module
from lifeops.flowsavvy import FlowSavvy
from lifeops import config


class _Clock:
    """A fake clock: `sleep` advances it, `monotonic` reads it."""
    def __init__(self, step=0.0):
        self.now = 0.0
        self.sleeps = []
        self._step = step

    def sleep(self, seconds):
        self.sleeps.append(seconds)
        self.now += self._step or seconds

    def monotonic(self):
        return self.now


class _Http:
    """requests-style `get`/`post`: each call pops the next scripted outcome (a
    response, or an exception to raise); the last one repeats."""
    def __init__(self, get=(), post=()):
        self._outcomes = {"get": list(get), "post": list(post)}
        self.calls = {"get": [], "post": []}

    def _next(self, verb, url, kwargs):
        self.calls[verb].append({"url": url, **kwargs})
        queue = self._outcomes[verb]
        outcome = queue.pop(0) if len(queue) > 1 else queue[0]
        if isinstance(outcome, BaseException):
            raise outcome
        return outcome

    def get(self, url, **kwargs):
        return self._next("get", url, kwargs)

    def post(self, url, **kwargs):
        return self._next("post", url, kwargs)


def _client(http, clock=None):
    settings = config.load_flowsavvy_settings({"FLOWSAVVY_TOKEN": "x",
                                                "FLOWSAVVY_BASE_URL": "https://my.flowsavvy.app/api"})
    clock = clock or _Clock()
    limiter = flowsavvy_module.RateLimiter(sleep=clock.sleep, monotonic=clock.monotonic)
    return FlowSavvy(http=http, limiter=limiter, sleep=clock.sleep, settings=settings)


def _ok_response(payload=None):
    r = Mock()
    r.raise_for_status = Mock()
    r.json = Mock(return_value=payload or {})
    r.content = b"{}"
    return r


def test_get_retries_transient_connection_error_then_succeeds():
    # regression: a one-off SSL/TCP handshake blip (ConnectionError, never
    # reached the server) should be retried instead of failing the whole
    # domain run and paging a false-alarm health alert.
    http = _Http(get=[
        requests.exceptions.ConnectionError("SSLEOFError"),
        _ok_response({"items": []}),
    ])
    fs = _client(http)
    out = fs.list_items(itemType="task")
    assert out == {"items": []}
    assert len(http.calls["get"]) == 2


def test_get_gives_up_after_exhausting_retries():
    http = _Http(get=[requests.exceptions.ConnectionError("down")])
    fs = _client(http)
    try:
        fs.list_items(itemType="task")
        assert False, "expected ConnectionError to propagate"
    except requests.exceptions.ConnectionError:
        pass
    assert len(http.calls["get"]) == 6   # 1 initial + 5 retries


def test_post_does_not_retry_on_http_error_response():
    # a real response (even an error one) means the server saw the request --
    # retrying a POST here risks creating a duplicate task server-side.
    r = Mock()
    r.raise_for_status = Mock(side_effect=requests.exceptions.HTTPError("500"))
    http = _Http(post=[r])
    fs = _client(http)
    try:
        fs.create_task(title="X")
        assert False, "expected HTTPError to propagate"
    except requests.exceptions.HTTPError:
        pass
    assert len(http.calls["post"]) == 1


def test_list_items_follows_pagination_to_return_the_complete_list():
    # regression (2026-09-03): /items is paginated (nextPageToken) but every
    # caller treats the returned "items" as the complete answer for
    # dedup/lookup -- silently returning only page 1 made an already-created
    # task look "missing" against live state, and the resulting "fix"
    # created a real duplicate before this was caught.
    page1 = _ok_response({"items": [{"id": "1"}, {"id": "2"}], "nextPageToken": "tok2"})
    page2 = _ok_response({"items": [{"id": "3"}], "nextPageToken": None})
    http = _Http(get=[page1, page2])
    fs = _client(http)
    out = fs.list_items(itemType="task", listId="l1", completed=False)
    assert [i["id"] for i in out["items"]] == ["1", "2", "3"]
    assert len(http.calls["get"]) == 2
    assert http.calls["get"][1]["params"]["pageToken"] == "tok2"


def test_throttle_paces_a_burst_under_the_rate_limit_ceiling():
    # regression (2026-09-03): a live probe against the real account found
    # FlowSavvy rate-limits around 30 requests/60s with no Retry-After header
    # and a ~45-60s cooldown once tripped -- far worse than this client's
    # old backoff could survive. _throttle() must cap request RATE (not just
    # retry after failing), so simulate a burst well past _RATE_LIMIT_MAX and
    # confirm it never lets more than that many through within one window.
    ok = _ok_response({"items": []})
    http = _Http(get=[ok])
    # the fake clock advances 0.01s per sleep so the window-pruning eventually
    # admits new requests, instead of spinning on a clock that never moves
    clock = _Clock(step=0.01)
    fs = _client(http, clock)
    for _ in range(flowsavvy_module._RATE_LIMIT_MAX + 10):
        fs.list_items(itemType="task")
    assert len(http.calls["get"]) == flowsavvy_module._RATE_LIMIT_MAX + 10
    assert clock.sleeps, "a burst past the ceiling must trigger throttling waits"


def test_list_items_single_page_makes_one_call():
    page1 = _ok_response({"items": [{"id": "1"}]})   # no nextPageToken key at all
    http = _Http(get=[page1])
    fs = _client(http)
    out = fs.list_items(itemType="task", listId="l1")
    assert [i["id"] for i in out["items"]] == ["1"]
    assert len(http.calls["get"]) == 1

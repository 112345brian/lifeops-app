"""One pagination helper; a failed all-events fetch is never cached."""
import os, re

import pytest

from lifeops import config, flowsavvy, gather

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def _pages(*pages):
    def fetch(**params):
        i = int(params.get("pageToken") or 0)
        return {"items": pages[i], "nextPageToken": str(i + 1) if i + 1 < len(pages) else None}
    return fetch


def test_paginate_follows_tokens_and_passes_params_through():
    seen = []
    def fetch(**params):
        seen.append(dict(params))
        return _pages([1], [2], [3])(**params)
    assert flowsavvy.paginate(fetch, itemType="event", limit=5) == [1, 2, 3]
    assert seen[0] == {"itemType": "event", "limit": 5}
    assert seen[2] == {"itemType": "event", "limit": 5, "pageToken": "2"}


@pytest.mark.parametrize("page", [{}, {"items": []}, {"items": None}, {"nextPageToken": ""}])
def test_paginate_tolerates_empty_or_partial_pages(page):
    assert flowsavvy.paginate(lambda **p: dict(page)) == []


def test_paginate_raises_instead_of_returning_a_partial_list():
    def fetch(**params):
        if params.get("pageToken") == "1":
            raise ConnectionError("page 2 down")
        return {"items": [1], "nextPageToken": "1"}
    with pytest.raises(ConnectionError):
        flowsavvy.paginate(fetch)


def test_paginate_refuses_a_token_loop_and_an_endless_list():
    with pytest.raises(RuntimeError):
        flowsavvy.paginate(lambda **p: {"items": [1], "nextPageToken": "same"})
    n = iter(range(10 ** 6))
    with pytest.raises(RuntimeError):
        flowsavvy.paginate(lambda **p: {"items": [1], "nextPageToken": str(next(n))})


class _FS:
    """list_items fails for the first `fail_times` calls, then serves 2 pages."""
    def __init__(self, fail_times=0, pages=(([{"id": "1"}]), [{"id": "2"}])):
        self.fail_times, self.calls, self._fetch = fail_times, 0, _pages(*pages)

    def list_items(self, **params):
        self.calls += 1
        if self.fail_times:
            self.fail_times -= 1
            raise ConnectionError("flowsavvy down")
        return self._fetch(**params)


@pytest.fixture
def cache():
    return gather.AllEventsCache()


def test_failure_then_success_is_not_cached_as_empty(cache):
    fs = _FS(fail_times=1)
    assert cache.get(fs) == []            # callers still degrade to "none"
    assert cache.cached is None
    assert cache.get(fs) == [{"id": "1"}, {"id": "2"}]   # retried, not stuck on []
    calls = fs.calls
    assert cache.get(fs) == [{"id": "1"}, {"id": "2"}]
    assert fs.calls == calls                                # a success IS cached


def test_failure_on_a_later_page_does_not_cache_or_return_the_partial_list(cache):
    class Flaky(_FS):
        def list_items(self, **params):
            if params.get("pageToken") == "1" and not getattr(self, "ok", False):
                raise ConnectionError("page 2 down")
            return super().list_items(**params)
    fs = Flaky()
    assert cache.get(fs) == []
    assert cache.cached is None
    fs.ok = True
    assert [e["id"] for e in cache.get(fs)] == ["1", "2"]


def test_a_genuinely_empty_calendar_is_cached(cache):
    fs = _FS(pages=([],))
    assert cache.get(fs) == []
    assert cache.cached == []
    calls = fs.calls
    cache.get(fs)
    assert fs.calls == calls


def test_live_fetch_never_touches_the_cache_and_strict_variant_raises(cache):
    fs = _FS(fail_times=1)
    assert gather._fetch_all_events(fs) == []
    assert cache.cached is None
    with pytest.raises(ConnectionError):
        gather._fetch_all_events_strict(_FS(fail_times=1))
    assert [e["id"] for e in gather._fetch_all_events(_FS())] == ["1", "2"]


class _PagedHttp:
    """requests-style `get` that serves `fetch(**params)` as the JSON body."""
    def __init__(self, fetch):
        self._fetch = fetch

    def get(self, url, headers=None, params=None, timeout=None):
        body = self._fetch(**params)

        class _Response:
            def raise_for_status(self):
                pass

            def json(self):
                return body
        return _Response()


def test_the_real_client_uses_the_shared_helper():
    pages = _pages([{"id": "a"}], [{"id": "b"}])
    never_waits = flowsavvy.RateLimiter(sleep=lambda seconds: None, monotonic=lambda: 0.0)
    c = flowsavvy.FlowSavvy(http=_PagedHttp(pages), limiter=never_waits, sleep=lambda seconds: None,
                           settings=config.load_flowsavvy_settings({}))
    assert c.list_items(itemType="task") == {"items": [{"id": "a"}, {"id": "b"}]}


def test_only_flowsavvy_py_follows_next_page_tokens():
    hits = []
    for top in ("lifeops", "scripts"):
        for dirpath, dirnames, files in os.walk(os.path.join(REPO, top)):
            dirnames[:] = [d for d in dirnames if d != "__pycache__"]
            for f in files:
                if f.endswith(".py") and f != "flowsavvy.py":
                    if re.search(r"nextPageToken|pageToken", open(os.path.join(dirpath, f), encoding="utf-8").read()):
                        hits.append(f)
    assert not hits, hits

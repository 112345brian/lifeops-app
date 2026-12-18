"""FlowSavvy REST client.

The MCP connector we used is a thin wrapper over this REST API, so the method
set + payload shapes below mirror exactly what we already saw working.

ENDPOINT PATHS ARE INFERRED from the connector's tool set and REST convention.
Verify them against my.flowsavvy.app/api/docs and adjust _paths below if needed
(base URL + token go in .env).
"""
import collections, threading, time, requests

# A transient TLS/TCP blip (connection refused, reset, SSL handshake EOF) means
# the request never reached the server -- retrying is safe regardless of verb.
# A response that came back (even a 5xx) means the server DID see the request,
# so we do NOT retry those here: blindly retrying a non-idempotent POST/PUT
# after an ambiguous server-side response risks creating a duplicate task
# exactly like the title-suffix dedup issue this codebase already had to fix.
#
# FlowSavvy exposes NO rate-limit headers at all (no X-RateLimit-*, and 429
# responses carry no Retry-After either) -- a one-time bulk backfill (the
# whole semester's coursework backlog, 50+ creates in one run) blew straight
# through whatever the real limit is and silently dropped 11 tasks
# (2026-09-03). A live read-only probe against the real account that day
# measured the actual behavior: roughly 30 requests/60s before a 429, and
# ~45-60s before it clears again once tripped -- both far worse than this
# client's old backoff (maxed out around 15s total) could survive.
#
# RateLimiter below is the real fix: a sliding-window limiter that paces
# EVERY outgoing request (across every FlowSavvy instance a composition root
# makes -- creating a fresh FlowSavvy() per call is common in this codebase,
# so the root builds ONE limiter and gives it to each instance, see
# new_flowsavvy_factory) to stay under the measured limit with margin, so a
# burst self-paces instead of ever erroring. _RETRIES/_BACKOFF below are just the safety net for the
# remaining case the throttle can't cover -- another process/session
# sharing the same account token and consuming budget concurrently -- sized
# to the measured ~60s real cooldown instead of guessing short.
_RATE_LIMIT_MAX = 20        # requests allowed per rolling window (measured safe ceiling ~30/60s; keep margin)
_RATE_LIMIT_WINDOW = 60.0   # seconds

_RETRIES = 5
_BACKOFF = 2.0


class RateLimiter:
    """The shared sliding-window pacing for every FlowSavvy request. `sleep` and
    `monotonic` are the clock it waits on (time.sleep / time.monotonic in
    production, a fake clock in a test)."""

    def __init__(self, *, sleep, monotonic):
        self._sleep = sleep
        self._monotonic = monotonic
        self._request_times = collections.deque()
        self._lock = threading.Lock()

    def wait(self):
        """Block until one more request fits in the window, then count it."""
        while True:
            with self._lock:
                now = self._monotonic()
                while self._request_times and now - self._request_times[0] > _RATE_LIMIT_WINDOW:
                    self._request_times.popleft()
                if len(self._request_times) < _RATE_LIMIT_MAX:
                    self._request_times.append(now)
                    return
                wait = _RATE_LIMIT_WINDOW - (now - self._request_times[0]) + 0.05
            self._sleep(wait)


def _with_retry(fn, *, limiter, sleep):
    last = None
    for attempt in range(_RETRIES + 1):
        limiter.wait()
        try:
            return fn()
        except requests.exceptions.ConnectionError as e:
            last = e
            if attempt < _RETRIES:
                sleep(_BACKOFF * (2 ** attempt))
        except requests.exceptions.HTTPError as e:
            # A 429 is safe to retry even for POST/PUT (unlike other
            # non-2xx responses): the server is saying it REJECTED the
            # request before doing anything, not that it processed it
            # ambiguously -- the concern the ConnectionError-only policy
            # above exists for doesn't apply here. Every gather.py/runner.py
            # call site currently swallows a persistent failure to an empty
            # result with no distinction from genuine emptiness, so retrying
            # transient rate-limiting here (rather than at every call site)
            # is the cheapest place to reduce how often that happens.
            if e.response is not None and e.response.status_code == 429 and attempt < _RETRIES:
                last = e
                retry_after = e.response.headers.get("Retry-After")
                try:
                    delay = float(retry_after) if retry_after else _BACKOFF * (2 ** attempt)
                except ValueError:
                    delay = _BACKOFF * (2 ** attempt)
                sleep(delay)
                continue
            raise
    raise last

MAX_PAGES = 200   # runaway-loop backstop, never an expected limit


def paginate(fetch_page, **params):
    """Every item of a ``nextPageToken``-paginated list, as one list.

    `fetch_page(**params)` returns one page, ``{"items": [...], "nextPageToken":
    ...}``. This is the only place that follows ``nextPageToken``: the REST
    client's ``list_items`` and gather's all-events sweep both use it. A failure
    on any page raises (a partial list must never pass for the whole list), and
    so does a token that repeats or a list that will not end after MAX_PAGES."""
    items, seen_tokens = [], set()
    page_params = dict(params)
    for _ in range(MAX_PAGES):
        page = fetch_page(**page_params)
        items.extend(page.get("items") or [])
        token = page.get("nextPageToken")
        if not token:
            return items
        if token in seen_tokens:
            raise RuntimeError(f"pagination loop: pageToken {token!r} returned twice")
        seen_tokens.add(token)
        page_params["pageToken"] = token
    raise RuntimeError(f"pagination did not finish within {MAX_PAGES} pages")


class FlowSavvy:
    """`http` is requests-style (get/post/put/delete), `limiter` the shared
    RateLimiter, `sleep` the backoff wait, `settings` the FlowSavvySettings
    (base URL and token)."""

    def __init__(self, *, http, limiter, sleep, settings):
        self._http = http
        self._limiter = limiter
        self._sleep = sleep
        self.base = settings.base_url.rstrip("/")
        self.h = {"Authorization": f"Bearer {settings.token}",
                  "Content-Type": "application/json"}

    def _retry(self, call):
        return _with_retry(call, limiter=self._limiter, sleep=self._sleep)

    def _get(self, path, **params):
        params = {k: (str(v).lower() if isinstance(v, bool) else v)
                  for k, v in params.items() if v is not None and v != ""}
        def call():
            r = self._http.get(f"{self.base}{path}", headers=self.h, params=params, timeout=30)
            r.raise_for_status()
            return r.json()
        return self._retry(call)

    def _post(self, path, body=None):
        def call():
            r = self._http.post(f"{self.base}{path}", headers=self.h, json=body or {}, timeout=30)
            r.raise_for_status()
            return r.json() if r.content else {}
        return self._retry(call)

    def _put(self, path, body):
        def call():
            r = self._http.put(f"{self.base}{path}", headers=self.h, json=body, timeout=30)
            r.raise_for_status()
            return r.json() if r.content else {}
        return self._retry(call)

    def _delete(self, path, **params):
        def call():
            r = self._http.delete(f"{self.base}{path}", headers=self.h, params=params, timeout=30)
            r.raise_for_status()
            return {}
        return self._retry(call)

    # --- reads (mirror connector: list_calendars / list_items / get_schedule) ---
    def list_calendars(self):              return self._get("/calendars")
    def list_lists(self):                  return self._get("/lists")
    def list_scheduling_hours(self):       return self._get("/scheduling-hours")
    def list_items(self, **params):
        """/items is paginated (a nextPageToken means more results exist) --
        every caller in this codebase treats the returned "items" list as
        the COMPLETE answer for dedup/lookup purposes (seen_titles,
        seen_source_ids, due-date rechecks, ...), so silently returning only
        page 1 here is worse than returning nothing: on 2026-09-03 a course
        list crossing the page boundary made an already-created task look
        "missing" from a diff against live state, and the resulting "fix"
        created a real duplicate before the truncation was caught. Follow
        pageToken internally so every caller gets the true complete list
        without having to know pagination exists."""
        return {"items": paginate(lambda **p: self._get("/items", **p), **params)}
    def get_schedule(self, start, end):    return self._get("/schedule", startDate=start, endDate=end)
    def get_month(self, month="current"):  return self._get(f"/months/{month}")

    # --- writes ---
    def create_task(self, **body):         return self._post("/tasks", body)
    def update_task(self, task_id, **body):return self._put(f"/tasks/{task_id}", body)
    def complete_task(self, task_id):      return self._post(f"/tasks/{task_id}/complete")
    def create_event(self, **body):        return self._post("/events", body)
    def update_event(self, event_id, **body): return self._put(f"/events/{event_id}", body)
    def delete_item(self, item_id, **p):   return self._delete(f"/items/{item_id}", **p)
    def recalculate(self, reschedule_past=False):
        return self._post("/recalculate", {"reschedulePastTasks": reschedule_past})


def new_flowsavvy_factory(settings):
    """``() -> FlowSavvy`` for a composition root: every client it makes talks
    over `requests`, authenticates with `settings` (FlowSavvySettings) and shares
    ONE RateLimiter, so the pacing holds across the fresh-client-per-call pattern."""
    limiter = RateLimiter(sleep=time.sleep, monotonic=time.monotonic)
    return lambda: FlowSavvy(http=requests, limiter=limiter, sleep=time.sleep, settings=settings)

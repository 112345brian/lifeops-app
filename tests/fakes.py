"""Hand-written fakes for the collaborators the code under test is handed.

Nothing in the test suite patches a lifeops module: production code receives its
ntfy client, FCM transport, notifier, weather client, FlowSavvy factory and so
on as parameters, and a test passes one of these in their place.

Settings are values too: a test builds the one it needs by calling a
``lifeops.config.load_*_settings`` loader over a plain dict (an empty dict is
"nothing configured", the loader's own defaults)."""
import functools

from lifeops import config, gather


def gym_input_settings(env=None):
    """The settings ``gather.gym_input`` reads, loaded from `env` (a plain dict)."""
    env = env or {}
    return dict(calendars=config.load_calendar_settings(env), social=config.load_social_settings(env),
                coursework=config.load_coursework_settings(env), sleep=config.load_sleep_settings(env))


def gym_input_reader(env=None):
    """``gather.gym_input`` bound to its settings, the way ``runner.bind_domains`` binds it."""
    return functools.partial(gather.gym_input, **gym_input_settings(env))


class FakeNtfy:
    """Stands in for ``ntfy.Ntfy``: records alerts, serves `messages` to
    ``poll``, and can be told to fail either call."""

    def __init__(self, messages=(), *, alert_error=None, poll_error=None):
        self.messages = list(messages)
        self.alerts = []          # [(args, kwargs)] exactly as alert() was called
        self.polled = []          # every `since` poll() was asked for
        self.alert_error = alert_error
        self.poll_error = poll_error

    def panel_url(self, anchor=""):
        return f"https://panel/{anchor}"

    def alert(self, *args, **kwargs):
        if self.alert_error is not None:
            raise self.alert_error
        self.alerts.append((args, kwargs))

    def poll(self, since=0):
        self.polled.append(since)
        if self.poll_error is not None:
            raise self.poll_error
        return [dict(m) for m in self.messages if m.get("time", 0) >= since]


class FakeFcm:
    """Stands in for ``fcm.Fcm``: records what it was asked to push and returns
    `sent` (whether the push "went out")."""

    def __init__(self, sent=True):
        self.sent = sent
        self.briefings = []
        self.next_tasks = []

    def send_briefing(self, date, text, facts, version):
        self.briefings.append((date, text, facts, version))
        return self.sent

    def send_next_tasks(self, tasks, events, gym_ring, version):
        self.next_tasks.append((tasks, events, gym_ring, version))
        return self.sent


class RecordingNotifier:
    """Stands in for ``notify.Notifier`` where a test only wants to see what
    would have been sent: `alerts` is [(key_or_None, text)], one per alert()
    or alert_once()."""

    def __init__(self, push_result=True):
        self.alerts = []
        self.keys = []            # dedup key (or None) of each alert, in order
        self.texts = []           # text of each alert, in order
        self.alert_calls = []     # [(args, kwargs)] as alert()/alert_once() were called
        self.once_calls = []
        self.briefings = []
        self.next_tasks = []
        self.push_result = push_result

    def panel_url(self, path=""):
        return f"https://panel/{path}"

    def alert(self, text, *args, **kwargs):
        self._record(kwargs.get("dedup_key"), text)
        self.alert_calls.append(((text,) + args, kwargs))

    def alert_once(self, key, text, *args, **kwargs):
        self._record(key, text)
        self.once_calls.append(((key, text) + args, kwargs))

    def push_briefing(self, date, text, facts, version):
        self.briefings.append((date, text, facts, version))
        return self.push_result

    def push_next_tasks(self, tasks, events, gym_ring, version):
        self.next_tasks.append((tasks, events, gym_ring, version))
        return self.push_result

    def _record(self, key, text):
        self.alerts.append((key, text))
        self.keys.append(key)
        self.texts.append(text)


class NoWeather:
    """A weather client with nothing to report (``current`` -> None)."""

    def current(self, now, *, state):
        return None


class FixedWeather:
    def __init__(self, reading):
        self.reading = reading

    def current(self, now, *, state):
        return self.reading


class NoHttp:
    """An http client that must never be called."""

    def get(self, *a, **k):
        raise AssertionError("network client")

    post = put = delete = get


def no_flowsavvy():
    """A ``new_flowsavvy`` that fails loudly if a route builds a client."""
    raise AssertionError("network client")


class FakeInputs:
    """The gather readers (``homework_input``, ``deadline_input``,
    ``spend_input``, ``social_input``, ``upcoming_schedule``) with canned
    answers: assign `homework`, `deadline`, `spend`, `social`, `schedule`.
    `spend` may be an exception instance to raise instead (a budget outage)."""

    def __init__(self, *, homework=(), deadline=(), spend=None, social=None, schedule=()):
        self.homework = list(homework)
        self.deadline = list(deadline)
        self.spend = spend if spend is not None else {
            "fun_money": 0.0, "today_budget": 0.0, "ynab_category_balances": {}, "events": []}
        self.social = social if social is not None else {}
        self.schedule = list(schedule)

    def homework_input(self, fs, now):
        return self.homework

    def deadline_input(self, fs, now):
        return self.deadline

    def spend_input(self, fs, budget, now):
        if isinstance(self.spend, Exception):
            raise self.spend
        return self.spend

    def social_input(self, fs, now, *, history):
        return self.social

    def upcoming_schedule(self, fs, now):
        return self.schedule


class EngineWithPlan:
    """A canvas engine whose ``plan`` is the given function and whose every
    other attribute is the real engine's (``_canvas_sync`` takes its engine as a
    parameter, so a test can spy on / replace just ``plan``)."""

    def __init__(self, engine, plan):
        self._engine = engine
        self.plan = plan

    def __getattr__(self, name):
        return getattr(self._engine, name)

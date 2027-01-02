"""Deployment settings as small frozen values, one per consumer concern.

Nothing here reads the environment or a file. ``lifeops.config`` is the only
module that does: its ``load_*_settings(env)`` functions turn a plain mapping
(``.env`` merged with the process environment) into these values, and the
composition roots (``runner._run``, ``web.build_app``, the ``scripts/`` entry
points, ``ynab.cli.main``) call them once and hand each consumer only the value
it reads, as an explicit keyword parameter. A test builds the value it needs
directly, or calls a loader over a ``dict``; it never touches ``os.environ``.

There is deliberately no bundle that holds them all: a function that needs the
partner's task title takes ``SocialSettings``, not "the settings".
"""
from dataclasses import dataclass
from types import MappingProxyType


def _frozen_map(value):
    return MappingProxyType(dict(value))


@dataclass(frozen=True)
class FlowSavvySettings:
    """Where the FlowSavvy API lives and how to authenticate to it."""
    base_url: str
    token: str


@dataclass(frozen=True)
class YnabSettings:
    """The YNAB REST client: personal access token and the budget id."""
    token: str
    budget: str


@dataclass(frozen=True)
class YnabPolicySettings:
    """The categorizer's rules, read by the ynab domain and the ynab CLI.

    no_assign:    pure money-move funds a card swipe is never assigned to.
    review_milli: an outflow at/above this many milliunits is never auto-approved.
    cover_order:  discretionary categories drained first to cover overspending.
    """
    no_assign: tuple
    review_milli: int
    cover_order: tuple

    def __post_init__(self):
        object.__setattr__(self, "no_assign", tuple(self.no_assign))
        object.__setattr__(self, "cover_order", tuple(self.cover_order))


@dataclass(frozen=True)
class LlmSettings:
    """The Anthropic client and the model the judgment calls run on. `backend`
    "plan" runs every call on the user's Claude plan; "api" bills `api_key`."""
    api_key: str
    model: str
    timeout_seconds: float
    max_retries: int
    backend: str = "api"

    @property
    def available(self):
        """True when a call has something to pay for it."""
        return self.backend == "plan" or bool(self.api_key)


@dataclass(frozen=True)
class AccessSettings:
    """Publishing the panel through a Cloudflare Tunnel: the public hostname and
    the Cloudflare Access application that signs its visitors. Blank = off."""
    public_host: str
    issuer: str
    audience: str


@dataclass(frozen=True)
class ConnectorSettings:
    """The Java runtime and jar folder of the desktop app's MCP server, which
    the Claude connector at /mcp talks to."""
    java: str
    lib: str


@dataclass(frozen=True)
class JobSearchSettings:
    """The FlowSavvy list must-apply jobs go to (blank = that sync is off) and
    their priority."""
    list_id: str
    priority: str


@dataclass(frozen=True)
class NtfySettings:
    """The ntfy topics (phone -> app signal, app -> phone alerts) and the public
    panel URL that notifications deep-link into (blank = no tap-through link)."""
    signal_topic: str
    alerts_topic: str
    panel_url: str


@dataclass(frozen=True)
class FcmSettings:
    """Path of the Firebase service-account key the widget push is signed with."""
    service_account_file: str


@dataclass(frozen=True)
class PlacementSettings:
    """Where the tasks LifeOps creates for the user's own life land in FlowSavvy:
    the personal list, its scheduling hours, the evenings hours and the meal priority."""
    list_personal: str
    sh_personal: str
    sh_evenings: str
    prio_meal: str


@dataclass(frozen=True)
class SocialSettings:
    """Who and what counts as a partner / friends hangout. The identifiers live
    in ``.env``, never in code."""
    partner_name: str
    partner_task: str       # FlowSavvy task title
    partner_signal: str     # ntfy body
    friends_task: str
    friend_names: tuple     # names that make a task title a friend hangout

    def __post_init__(self):
        object.__setattr__(self, "friend_names", tuple(self.friend_names))


@dataclass(frozen=True)
class CalendarSettings:
    """Which FlowSavvy calendars matter.

    event_cals: {calendar id: outing type} -- calendars that block evenings and
                drive social spend.
    social_cal: the partner's calendar id.
    block_cal:  calendar the panel writes busy blocks to.
    """
    event_cals: object
    social_cal: str
    block_cal: str

    def __post_init__(self):
        object.__setattr__(self, "event_cals", _frozen_map(self.event_cals))


@dataclass(frozen=True)
class SpendSettings:
    """Per-outing marginal cost by type, and the discretionary ("fun money")
    category names (lower-cased)."""
    outing_costs: object
    discretionary: tuple

    def __post_init__(self):
        object.__setattr__(self, "outing_costs", _frozen_map(self.outing_costs))
        object.__setattr__(self, "discretionary", tuple(self.discretionary))


@dataclass(frozen=True)
class CourseworkSettings:
    """The FlowSavvy list coursework lives in (homework load, gym deadline pressure)."""
    list_course: str


@dataclass(frozen=True)
class SleepSettings:
    """Minutes of real sleep that count as rested."""
    ok_min: int


@dataclass(frozen=True)
class RoutineEventSettings:
    """Calendar event titles known to be routine (matched case-insensitively)."""
    titles: tuple

    def __post_init__(self):
        object.__setattr__(self, "titles", tuple(self.titles))


@dataclass(frozen=True)
class WeatherSettings:
    """NWS lookup: blank lat/lon = feature off. ``user_agent`` is required by the API."""
    lat: str
    lon: str
    user_agent: str


@dataclass(frozen=True)
class AuthSettings:
    """The web panel's shared secret. Blank = open (localhost-only use)."""
    web_token: str


@dataclass(frozen=True)
class BackupSettings:
    """Where the daily state.db snapshots go and how many to keep."""
    dir: str
    keep: int


@dataclass(frozen=True)
class HeartbeatSettings:
    """Dead-man's-switch ping URL (blank = off)."""
    url: str

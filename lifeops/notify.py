"""Outbound notification facade.

LifeOps domains should ask for product-level messages ("alert this", "push
today's briefing") instead of knowing which transport carries them. ntfy stays
the cross-platform fallback/human alert channel; FCM is the Android widget's
rich briefing path.
"""
import datetime


def _dedup_db_key(key):
    return f"notify:alert_dedup:{key}"


def alerted_today(key, *, kv):
    """Whether alert(dedup_key=key, ...) has already sent today -- exposed
    (not just an internal helper) so a caller can check dedup state without
    duplicating this module's storage format, e.g. web.py's _canvas_status
    checking whether today's canvas-session alert already fired."""
    return kv.get(_dedup_db_key(key), default={}).get("date") == datetime.date.today().isoformat()


def _mark_alerted_today(key, kv):
    kv.set(_dedup_db_key(key), {"date": datetime.date.today().isoformat()})


class Notifier:
    """What the domains and the runner send through: human alerts (ntfy) with
    once-a-day dedup (`kv`), and rich pushes to the widget (`fcm`). Built over
    exactly those three collaborators by the composition root."""

    def __init__(self, *, ntfy, fcm, kv):
        self._ntfy = ntfy
        self._fcm = fcm
        self._kv = kv

    def panel_url(self, path=""):
        """Build a safe panel deep-link for transports that support click-through."""
        return self._ntfy.panel_url(path)

    def alert(self, text, priority="default", tags=None, actions=None, click_anchor="", msg_type="alert", dedup_key=None):
        """Send a human-visible alert.

        Today this is ntfy-backed for cross-platform reliability. Keeping the
        runner behind this function lets us add Android-native/Web Push channels
        without threading transport details through every domain.

        `msg_type` is the notification's semantic type (e.g. "urgent_alert",
        "action_result", "system_health") -- mirrors fcm._send's msg_type.
        Default "alert" preserves prior behavior exactly (no extra tag). Any
        other value is threaded onto ntfy's existing `tags` (rendered as an ntfy
        emoji/tag), since ntfy has no separate semantic-type field of its own.

        `dedup_key`, if given, sends at most once per calendar day per key --
        the SINGLE dedup mechanism for every notification in this codebase now:
        runner.py's ~15 tick-driven per-domain alerts (via `alert_once`,
        which just forwards its own `key` here) and this module's own
        push-unavailable fallback (see push_next_tasks) both go through this
        same parameter instead of each keeping separate dedup state (previously
        runner.py kept its own private/logs/alert_state.json file while this
        module kept a separate, independent mechanism -- two mechanisms that
        could independently decide to alert about the same underlying event,
        which is exactly how push_briefing's now-removed fallback ended up
        duplicating run_briefing's existing ntfy alert).

        Storage: the state.db KeyValue (`kv`), one atomic per-key SQL upsert against
        the durable, backed-up state.db (matching the old alert_state.json
        file's own durability -- unlike the local.db KeyValue's ephemeral
        storage, which would silently lose dedup history across a restore).
        Deliberately NOT one shared JSON blob holding every key (the earlier
        shape this went through in review): web.py's control panel and
        runner.py's scheduled tick are separate OS processes that can call
        alert() for two DIFFERENT keys at the same moment (e.g. a user clicking
        "run gym now" in the panel while the tick is mid-run) -- a shared
        blob's read-modify-write would let the second writer's stale in-memory
        copy silently clobber the first writer's key on save (a lost update
        across UNRELATED keys, not just a same-key race). One row per key
        avoids that entirely; each key's own mark-as-sent is a single atomic
        SQL statement. (A same-key double-fire -- two processes racing the
        exact same dedup_key -- is still possible in the narrow window between
        the read and the write for THAT key; this existed in the original
        file-based design too and is a much rarer, lower-consequence case than
        the cross-key clobber above, so it's left alone for now.)

        The dedup key is only marked sent AFTER ntfy.alert succeeds: a failed
        send (e.g. ntfy.sh briefly down) leaves it unmarked so the NEXT call
        retries instead of silently giving up for the rest of the day. The
        exception itself still propagates unchanged -- this function doesn't
        swallow send failures; a caller that needs a failed *fallback* send to
        not break its own contract (push_next_tasks, a side channel that must
        never raise) catches it there instead, since for every other caller in
        this codebase a failed alert should fail loud, not be silently eaten.
        """
        if dedup_key is not None and alerted_today(dedup_key, kv=self._kv):
            return
        if msg_type != "alert":
            tags = list(tags or []) + [msg_type]
        self._ntfy.alert(
            text,
            priority=priority,
            tags=tags,
            actions=actions,
            click=self.panel_url(click_anchor),
        )
        if dedup_key is not None:
            _mark_alerted_today(dedup_key, self._kv)

    def alert_once(self, key, text, priority="default", tags=None, actions=None, click_anchor=""):
        """Send an alert at most once per calendar day per key. The tick runs every
        10 min -- without this, advisory alerts would spam. Just `alert` with
        `dedup_key=key`, which is the single dedup mechanism for every notification
        in this codebase (see alert's docstring). click_anchor: panel section to
        deep-link into when the notification is tapped (e.g. "gym") -- "" links to
        the panel root; omitted entirely if PANEL_URL isn't configured."""
        self.alert(text, priority=priority, tags=tags, actions=actions,
                   click_anchor=click_anchor, dedup_key=key)


    def push_briefing(self, date, text, facts, version):
        """Push the structured daily briefing to rich clients. Returns whether a
        send was actually attempted -- see fcm.send_briefing's docstring.

        No ntfy fallback here (unlike push_next_tasks): runner.py's run_briefing
        already sends the full briefing text over ntfy unconditionally
        (alert_once("briefing:"+date, ...)) before this is even called, so an
        FCM-unavailable install already gets the content -- a second "FCM push
        unavailable" alert on top would just be redundant noise, not a genuine
        fallback."""
        return self._fcm.send_briefing(date, text, facts, version)


    def push_next_tasks(self, tasks, events, gym_ring, version):
        """Push a fresh next-tasks + today's-events snapshot to rich clients --
        the Tailscale-independent counterpart to the widget's periodic direct
        pull. See fcm.send_next_tasks's docstring, including the return value.

        Falls back to a deduped (see alert's dedup_key) ntfy alert when FCM
        no-ops, so a broken/unconfigured FCM doesn't silently drop the
        next-tasks refresh -- unlike push_briefing, there's no other existing
        alert covering this content. Side-channel only: the returned bool is
        untouched, and a failure sending the fallback itself (e.g. ntfy.sh
        briefly down) is caught and logged here rather than allowed to
        propagate -- this really is best-effort, unlike every other alert()
        caller in this codebase."""
        sent = self._fcm.send_next_tasks(tasks, events, gym_ring, version)
        if not sent:
            try:
                self.alert("Next tasks updated — FCM push unavailable, check the panel.",
                           msg_type="system_health", dedup_key="push_fallback:next_tasks")
            except Exception as e:
                print(f"[notify] push_next_tasks fallback alert failed: {e}")
        return sent

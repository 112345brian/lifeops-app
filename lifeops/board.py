"""Cards the self-hosted server puts on the phone's scheduled widgets.

A script, job or anything else on the server writes a card under a key; it is pushed over
Firebase Cloud Messaging at once, and shows wherever a widget has a "From my server" block.
The whole set travels each time, stamped `at`, so a lost or late message cannot leave a
removed card behind. The phone also reads GET /api/board on its own schedule. See
docs/scheduled_widgets.md.
"""
import json, time

# FCM refuses a data message over 4096 bytes; the rest is its own keys.
MAX_PAYLOAD_BYTES = 3800
_KEY = "board_cards"


def _size(payload):
    return len(json.dumps(payload).encode("utf-8"))


def _text(value, name, limit):
    if not isinstance(value, str) or len(value) > limit:
        raise ValueError(f"{name} must be text of at most {limit} characters")
    return value


class Board:
    """The card set, kept in `local_kv`; `send(payload)` pushes it to the phone
    and returns whether a push went out (see fcm.Fcm.send_board)."""

    def __init__(self, local_kv, send):
        self._local_kv = local_kv
        self._send = send

    def snapshot(self, now_ms=None):
        """{"at": ms of the last change, "cards": {key: card}}, without expired cards."""
        now_ms = now_ms or int(time.time() * 1000)
        stored = self._local_kv.get(_KEY, default=None) or {"at": 0, "cards": {}}
        return {"at": stored["at"], "cards": {
            key: card for key, card in stored["cards"].items()
            if not card.get("expiresAt") or card["expiresAt"] > now_ms
        }}

    def _store(self, cards, now_ms):
        # Strictly later than the last one, even within a millisecond or after a clock step back.
        current = {"at": max(now_ms, self.snapshot(now_ms)["at"] + 1), "cards": cards}
        if _size(current) > MAX_PAYLOAD_BYTES:
            raise ValueError("too much text for one push: shorten or remove a card")
        self._local_kv.set(_KEY, current)
        return current

    def set_card(self, key, title="", lines=(), headline="", ttl_seconds=None):
        """Writes one card and pushes. Returns whether a push was sent."""
        if not _text(key, "key", 64).strip():
            raise ValueError("key required")
        if not isinstance(lines, (list, tuple)) or len(lines) > 20:
            raise ValueError("lines must be a list of at most 20")
        card = {"title": _text(title, "title", 80), "headline": _text(headline, "headline", 40),
                "lines": [_text(line, "a line", 300) for line in lines]}
        now_ms = int(time.time() * 1000)
        if ttl_seconds is not None:
            if isinstance(ttl_seconds, bool) or not isinstance(ttl_seconds, (int, float)) or not 0 < ttl_seconds <= 31_536_000:
                raise ValueError("ttl_seconds must be a number of seconds up to a year")
            card["expiresAt"] = now_ms + int(ttl_seconds * 1000)
        return self._push(self._store({**self.snapshot(now_ms)["cards"], key.strip(): card}, now_ms))

    def remove_card(self, key):
        """Takes a card down and pushes. False when there was none, or no push went out."""
        now_ms = int(time.time() * 1000)
        cards = self.snapshot(now_ms)["cards"]
        if cards.pop(key, None) is None:
            return False
        return self._push(self._store(cards, now_ms))

    def notify(self, title, text="", key=""):
        """A notification on the phone, sent with the current cards. The same key replaces."""
        note = {"title": _text(title, "title", 80), "text": _text(text, "text", 500), "key": _text(key, "key", 64)}
        if not note["title"].strip():
            raise ValueError("title required")
        now_ms = int(time.time() * 1000)
        cards = self.snapshot(now_ms)["cards"]
        # Checked before storing, so a refused notification changes nothing.
        if _size({"at": now_ms, "cards": cards, "notify": note}) > MAX_PAYLOAD_BYTES:
            raise ValueError("too much text for one push: shorten the notification or remove a card")
        # A new stamp, or the phone would take this for a repeat and drop it.
        return self._push({**self._store(cards, now_ms), "notify": note})

    def _push(self, payload):
        """A failed send keeps the card: the phone's own pull picks it up."""
        try:
            return self._send(payload)
        except Exception as error:
            print(f"[board] push failed: {error}")
            return False

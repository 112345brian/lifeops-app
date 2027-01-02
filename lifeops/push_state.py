"""Push-until-acked state for FCM-delivered widget payloads."""
import hashlib, json


def state_file(msg_type, *, state):
    return state.logs_path(f"push_ack_{msg_type}.json")


def _load_state(path, state):
    return state.load_json(path, default=None, require_type=dict)


def version_for(snapshot):
    return hashlib.sha1(json.dumps(snapshot, sort_keys=True).encode()).hexdigest()[:16]


def push_with_ack(msg_type, snapshot, push_fn, *, state):
    """Send ``snapshot`` unless this exact version is already acked.

    ``push_fn(version)`` returns whether a real send was attempted. A no-op
    send, such as no registered FCM token, writes no state so the same content
    can still be delivered later after configuration changes.
    """
    version = version_for(snapshot)
    path = state_file(msg_type, state=state)
    current = _load_state(path, state)
    if current and current.get("version") == version and current.get("acked"):
        return
    sent = push_fn(version)
    if not sent:
        return
    state.save_json_atomic(path, {"version": version, "acked": False})


def mark_acked(msg_type, version, *, state):
    path = state_file(msg_type, state=state)
    current = _load_state(path, state)
    if current and current.get("version") == version:
        current["acked"] = True
        state.save_json_atomic(path, current)

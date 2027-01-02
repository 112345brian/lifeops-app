"""The one ``.env`` parser (and writer) for LifeOps.

Three modules used to carry their own: ``config`` (load into ``os.environ``),
``routers.core._env_value`` (read one key for the settings page) and
``routers.settings._set_env`` (rewrite one key). They agreed on ``KEY=value``
and nothing else, so a quoted value, an ``export`` prefix or a BOM behaved
differently depending on which one looked. Everything now goes through
``parse_line`` here.

Format:
- blank lines and lines starting with ``#`` are ignored; so is any line
  without ``=`` or with an invalid key (``[A-Za-z_][A-Za-z0-9_.-]*``)
- an optional ``export `` prefix is accepted
- a UTF-8 BOM at the start of the file is ignored
- the value is the rest of the line, trimmed. Values wrapped in matching
  single quotes are taken literally; in double quotes ``\\"`` and ``\\\\``
  are unescaped (nothing else, so ``"C:\\new\\path"`` stays a path). Text after
  the closing quote is ignored. Unquoted values are taken whole, ``#``
  included (no inline comments: a URL fragment is not a comment)
- the first occurrence of a key wins, matching ``os.environ.setdefault``

Pure stdlib; the only I/O is ``read``/``read_value``/``set_value`` on a path.
"""
import os, re, tempfile

_KEY = re.compile(r"[A-Za-z_][A-Za-z0-9_.\-]*")
_EXPORT = re.compile(r"export\s+")


def parse_line(line):
    """``(key, value)`` for an assignment line, else None."""
    line = line.strip()
    if not line or line.startswith("#"):
        return None
    line = _EXPORT.sub("", line, count=1)
    key, eq, raw = line.partition("=")
    key = key.strip()
    if not eq or not _KEY.fullmatch(key):
        return None
    return key, _unquote(raw.strip())


def _unquote(raw):
    if raw[:1] == "'":
        end = raw.find("'", 1)
        if end != -1:
            return raw[1:end]
    elif raw[:1] == '"':
        out, i = [], 1
        while i < len(raw):
            c = raw[i]
            if c == "\\" and raw[i + 1:i + 2] in ('"', "\\"):
                out.append(raw[i + 1]); i += 2
                continue
            if c == '"':
                return "".join(out)
            out.append(c); i += 1
    return raw      # unquoted, or an unterminated quote: taken as written


def parse(text):
    """All assignments in `text` as a dict (first occurrence of a key wins)."""
    out = {}
    for line in text.lstrip("\ufeff").splitlines():
        kv = parse_line(line)
        if kv and kv[0] not in out:
            out[kv[0]] = kv[1]
    return out


def read(path):
    """``parse`` of the file at `path`; a missing file is an empty dict."""
    try:
        with open(path, encoding="utf-8-sig") as f:
            return parse(f.read())
    except FileNotFoundError:
        return {}


def read_value(path, key, default=""):
    return read(path).get(key, default)


def format_line(key, value):
    """The line ``parse_line`` reads back as (key, value)."""
    if not _KEY.fullmatch(key):
        raise ValueError(f"invalid env key: {key!r}")
    if any(c in value for c in "\r\n\0"):
        raise ValueError("env values cannot contain newlines or NUL")
    needs_quotes = value != value.strip() or value[:1] in ("'", '"')
    if needs_quotes:
        value = '"' + value.replace("\\", "\\\\").replace('"', '\\"') + '"'
    return f"{key}={value}"


def set_value(path, key, value):
    """Set `key` in the file at `path`, replacing its first assignment in place
    (other lines, comments included, are kept) or appending it. The write is
    atomic: a temp file in the same directory, fsynced, then renamed over."""
    new_line = format_line(key, value)
    try:
        with open(path, encoding="utf-8-sig") as f:
            lines = f.read().splitlines()
    except FileNotFoundError:
        lines = []
    for i, line in enumerate(lines):
        kv = parse_line(line)
        if kv and kv[0] == key:
            lines[i] = new_line
            break
    else:
        lines.append(new_line)
    directory = os.path.dirname(path)
    os.makedirs(directory, exist_ok=True)
    fd, tmp = tempfile.mkstemp(prefix="env-", dir=directory)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            f.write("\n".join(lines) + "\n")
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, path)
    finally:
        try:
            os.remove(tmp)
        except FileNotFoundError:
            pass

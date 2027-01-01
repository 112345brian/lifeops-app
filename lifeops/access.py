"""Who is asking, when the panel is published at a public hostname.

A Cloudflare Tunnel delivers internet traffic from loopback, so the address says
nothing. Cloudflare Access signs each visitor it lets through; this checks that
signature. Every failure, including signing keys that cannot be fetched, refuses.
"""
import re

import jwt

from . import config

_keys = {}  # issuer -> PyJWKClient, which caches the signing keys


def is_public(request):
    """True when the request came through the tunnel or names the public host."""
    if "cf-ray" in request.headers or "cf-connecting-ip" in request.headers:
        return True
    host = request.headers.get("host", "").split(":", 1)[0].lower().rstrip(".")
    return bool(config.PUBLIC_HOST) and host == config.PUBLIC_HOST


def _signing_key(issuer, assertion):
    if issuer not in _keys:
        _keys[issuer] = jwt.PyJWKClient(f"{issuer}/cdn-cgi/access/certs", timeout=5)
    return _keys[issuer].get_signing_key_from_jwt(assertion).key


def signed_in(assertion):
    """True only for a current assertion from our team, for this application."""
    issuer, audience = config.ACCESS_ISSUER, config.ACCESS_AUDIENCE
    if not re.fullmatch(r"https://[a-z0-9-]+\.cloudflareaccess\.com", issuer):
        return False
    if not audience or not assertion or len(assertion) > 16384:
        return False
    try:
        jwt.decode(assertion, _signing_key(issuer, assertion), algorithms=["RS256"],
                   audience=audience, issuer=issuer,
                   options={"require": ["exp", "iss", "aud", "sub"]})
    except (jwt.PyJWTError, OSError, ValueError):
        return False
    return True

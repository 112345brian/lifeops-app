"""Who is asking, when the panel is published at a public hostname.

A Cloudflare Tunnel delivers internet traffic from loopback, so the address says
nothing. Cloudflare Access signs each visitor it lets through; this checks that
signature. Every failure, including signing keys that cannot be fetched, refuses.
"""
import re

import jwt


class Access:
    """`settings` is AccessSettings. `signing_key(issuer, assertion)` finds the
    key an assertion was signed with; the default asks Cloudflare."""

    def __init__(self, settings, signing_key=None):
        self.public_host = settings.public_host
        self._issuer = settings.issuer
        self._audience = settings.audience
        self._clients = {}  # issuer -> PyJWKClient, which caches the signing keys
        self._signing_key = signing_key or self._cloudflare_key

    def is_public(self, request):
        """True when the request came through the tunnel or names the public host."""
        if "cf-ray" in request.headers or "cf-connecting-ip" in request.headers:
            return True
        host = request.headers.get("host", "").split(":", 1)[0].lower().rstrip(".")
        return bool(self.public_host) and host == self.public_host

    def _cloudflare_key(self, issuer, assertion):
        if issuer not in self._clients:
            self._clients[issuer] = jwt.PyJWKClient(f"{issuer}/cdn-cgi/access/certs", timeout=5)
        return self._clients[issuer].get_signing_key_from_jwt(assertion).key

    def signed_in(self, assertion):
        """True only for a current assertion from our team, for this application."""
        issuer, audience = self._issuer, self._audience
        if not re.fullmatch(r"https://[a-z0-9-]+\.cloudflareaccess\.com", issuer):
            return False
        if not audience or not assertion or len(assertion) > 16384:
            return False
        try:
            jwt.decode(assertion, self._signing_key(issuer, assertion), algorithms=["RS256"],
                       audience=audience, issuer=issuer,
                       options={"require": ["exp", "iss", "aud", "sub"]})
        except (jwt.PyJWTError, OSError, ValueError):
            return False
        return True

"""The public hostname's sign-in rules and the Claude connector at /mcp."""
import sys
import time

import jwt
import pytest
from cryptography.hazmat.primitives.asymmetric import rsa
from fastapi.testclient import TestClient

from lifeops import access, config, mcp_bridge, web
from lifeops.routers import mcp

HOST = "lifeops.example.com"
ISSUER = "https://team.cloudflareaccess.com"
KEY = rsa.generate_private_key(public_exponent=65537, key_size=2048)
PING = {"jsonrpc": "2.0", "id": 1, "method": "ping"}


def token(**changes):
    claims = {"iss": ISSUER, "aud": "aud", "sub": "me", "exp": time.time() + 60, **changes}
    return jwt.encode(claims, KEY, algorithm="RS256")


class Echo:
    def __init__(self):
        self.asked = []

    def ask(self, message):
        self.asked.append(message)
        return {"jsonrpc": "2.0", "id": message["id"], "result": {}}


@pytest.fixture
def echo(monkeypatch):
    for name, value in (("PUBLIC_HOST", HOST), ("ACCESS_ISSUER", ISSUER),
                        ("ACCESS_AUDIENCE", "aud"), ("WEB_TOKEN", "")):
        monkeypatch.setattr(config, name, value)
    monkeypatch.setattr(access, "_signing_key", lambda issuer, assertion: KEY.public_key())
    echo = Echo()
    monkeypatch.setattr(mcp, "bridge", echo)
    return echo


def public(signed=None):
    headers = {"host": HOST, "cf-ray": "1"}
    if signed:
        headers["cf-access-jwt-assertion"] = signed
    return headers


client = TestClient(web.app)


def test_signed_in_claude_reaches_the_task_server(echo):
    response = client.post("/mcp", json=PING, headers=public(token()))
    assert response.status_code == 200 and response.json()["id"] == 1
    assert echo.asked == [PING]


@pytest.mark.parametrize("assertion", [
    None, "junk", token(aud="other"), token(iss="https://x.cloudflareaccess.com"),
    token(exp=time.time() - 60)])
def test_connector_refuses_anyone_not_signed_in(echo, assertion):
    assert client.post("/mcp", json=PING, headers=public(assertion)).status_code == 401
    assert echo.asked == []


def test_connector_needs_sign_in_even_locally_and_with_the_web_token(echo, monkeypatch):
    monkeypatch.setattr(config, "WEB_TOKEN", "secret")
    assert client.post("/mcp", json=PING).status_code == 401
    assert client.post("/mcp?token=secret", json=PING, headers=public()).status_code == 401
    assert echo.asked == []


def test_connector_refuses_web_pages(echo):
    headers = {**public(token()), "origin": f"https://{HOST}"}
    assert client.post("/mcp", json=PING, headers=headers).status_code == 403


def test_connector_without_access_set_up_is_closed(echo, monkeypatch):
    monkeypatch.setattr(config, "ACCESS_ISSUER", "")
    assert client.post("/mcp", json=PING, headers=public(token())).status_code == 401


@pytest.mark.parametrize("body,status", [
    (b"", 400), (b"{", 400), (b"[]", 400), (b'{"jsonrpc":"2.0","method":"x"}', 202),
    (b'{"jsonrpc":"2.0","id":1,"result":{}}', 202), (b" " * 1_000_001, 413)])
def test_connector_edge_input(echo, body, status):
    assert client.post("/mcp", content=body, headers=public(token())).status_code == status
    assert echo.asked == []


def test_connector_has_no_event_stream(echo):
    assert client.get("/mcp", headers=public(token())).status_code == 405


def test_public_panel_is_closed_without_sign_in_or_web_token(echo):
    assert client.get("/api/health", headers=public()).status_code == 401
    assert client.get("/api/health", headers={"host": HOST}).status_code == 401
    assert client.get("/api/health", headers={"host": HOST.upper() + ".:443"}).status_code == 401
    assert client.get("/api/health", headers={"host": "other", "cf-connecting-ip": "1.2.3.4"}).status_code == 401


def test_public_panel_opens_to_sign_in(echo):
    assert client.get("/api/health", headers=public(token())).status_code == 200


def test_phone_app_still_uses_its_web_token_publicly(echo, monkeypatch):
    monkeypatch.setattr(config, "WEB_TOKEN", "secret")
    assert client.get("/api/health?token=secret", headers=public()).status_code == 200
    assert client.get("/api/health?token=wrong", headers=public()).status_code == 401
    assert client.get("/api/health", headers=public()).status_code == 401


def test_local_panel_is_unchanged(echo):
    assert client.get("/api/health").status_code == 200


def test_another_site_cannot_post_to_the_public_panel(echo):
    headers = {**public(token()), "origin": "https://other.example.com"}
    assert client.post("/recalc", headers=headers).status_code == 403


STUB = "import sys,json,time\nfor l in sys.stdin:\n m=json.loads(l)\n if m['method']=='die': sys.exit()\n if m['method']=='hang': time.sleep(30)\n print(json.dumps({'id':m['id'],'text':m.get('text')}),flush=True)\n"


@pytest.fixture
def bridge(tmp_path, monkeypatch):
    monkeypatch.setattr(config, "ROOT", tmp_path)
    bridge = mcp_bridge.Bridge(lambda: [sys.executable, "-c", STUB], timeout=5)
    yield bridge
    bridge.close()


def test_bridge_keeps_one_process_and_any_text(bridge):
    text = "a\nb\u2028 é \x00"
    assert bridge.ask({"id": 1, "method": "x", "text": text}) == {"id": 1, "text": text}
    first = bridge._process.pid
    assert bridge.ask({"id": 2, "method": "x"})["id"] == 2
    assert bridge._process.pid == first


@pytest.mark.parametrize("method", ["die", "hang"])
def test_bridge_recovers_after_a_failure(bridge, method):
    with pytest.raises(mcp_bridge.BridgeError):
        bridge.ask({"id": 1, "method": method})
    assert bridge.ask({"id": 2, "method": "x"})["id"] == 2


def test_bridge_reports_a_missing_java(tmp_path, monkeypatch):
    monkeypatch.setattr(config, "ROOT", tmp_path)
    with pytest.raises(mcp_bridge.BridgeError):
        mcp_bridge.Bridge(lambda: [str(tmp_path / "nope")]).ask({"id": 1, "method": "x"})

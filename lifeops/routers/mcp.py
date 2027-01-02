"""The Claude connector: MCP's Streamable HTTP transport, stateless, at /mcp.
Access is checked by the middleware in web.py before a request gets here.
"""
import json

from fastapi import APIRouter, Request
from fastapi.responses import JSONResponse, Response
from starlette.concurrency import run_in_threadpool

from ..mcp_bridge import BridgeError
from .deps import McpBridgeDep

router = APIRouter()
MAX_BYTES = 1_000_000


def _error(status, code, text, id=None):
    return JSONResponse({"jsonrpc": "2.0", "id": id, "error": {"code": code, "message": text}},
                        status_code=status)


@router.post("/mcp")
async def mcp(request: Request, bridge: McpBridgeDep):
    body = bytearray()
    async for chunk in request.stream():
        body += chunk
        if len(body) > MAX_BYTES:
            return _error(413, -32600, "Request too large")
    try:
        message = json.loads(bytes(body))
    except (ValueError, RecursionError):
        return _error(400, -32700, "Parse error")
    if not isinstance(message, dict):
        return _error(400, -32600, "Invalid request")
    # Notifications and replies need no answer.
    if "id" not in message or "method" not in message:
        return Response(status_code=202)
    try:
        return JSONResponse(await run_in_threadpool(bridge.ask, message))
    except BridgeError as error:
        return _error(200, -32603, str(error), message["id"])

"""Talks to the desktop app's MCP server (McpServer.kt), which speaks one JSON
message a line over stdin and stdout. One process is kept running, because
starting a JVM for every call is slow.
"""
import json
import logging
import os
import queue
import subprocess
import threading

log = logging.getLogger("lifeops.mcp")


class BridgeError(Exception):
    """The task server did not answer."""


def command(settings):
    """The MCP server's command line, from ConnectorSettings."""
    return [settings.java, "-cp", os.path.join(settings.lib, "*"),
            "com.lifeops.desktop.McpServerKt"]


class Bridge:
    def __init__(self, command, log_dir, timeout=60):
        """`command()` gives the command line; its errors go to `log_dir`."""
        self._command = command
        self._log_dir = log_dir
        self._timeout = timeout
        self._lock = threading.Lock()
        self._process = None
        self._replies = None

    def _start(self):
        flags = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0
        os.makedirs(self._log_dir, exist_ok=True)
        with open(os.path.join(self._log_dir, "mcp.log"), "ab") as errors:
            self._process = subprocess.Popen(
                self._command(), stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                stderr=errors, encoding="utf-8", creationflags=flags)
        self._replies = queue.Queue()
        threading.Thread(target=self._read, args=(self._process, self._replies), daemon=True).start()

    @staticmethod
    def _read(process, replies):
        for line in process.stdout:
            replies.put(line)
        replies.put(None)  # it exited

    def close(self):
        if self._process:
            self._process.kill()
            self._process.wait()
            self._process = None

    def ask(self, message):
        """The server's reply to a request (a dict with an id).

        A request is written once: after a failure it may already have run, so
        resending could add a task twice. The next request gets a new process.
        """
        with self._lock:
            try:
                if self._process is None or self._process.poll() is not None:
                    self.close()
                    self._start()
                self._process.stdin.write(json.dumps(message) + "\n")
                self._process.stdin.flush()
                line = self._replies.get(timeout=self._timeout)
                if line is None:
                    raise BridgeError("The task server stopped")
                return json.loads(line)
            except queue.Empty:
                self.close()  # a late reply must not answer the next request
                raise BridgeError("The task server took too long")
            except (OSError, ValueError, BridgeError) as error:
                self.close()
                log.warning("MCP bridge: %s", error)
                raise BridgeError(str(error)) from error

"""Canvas coursework kept in LifeOps instead of FlowSavvy.

The computer's LifeOps MCP server (LIFEOPS_MCP_COMMAND) holds the tasks and
syncs them with the phone. `route()` wraps the FlowSavvy client so that the
domains keep their calls: whatever concerns a course list is read from both
places and written only to LifeOps. FlowSavvy is still read, because what it
already holds must not be made a second time.

A read that fails stops every coursework write for the rest of the run. The
callers carry on after a failed read, and would otherwise make again what they
could not see.
"""
import atexit, json, os, queue, shlex, subprocess, threading

from . import config
from .engines import canvas_engine

_IMPORTED = "flowsavvy:"
_PRIORITY = {"high": 1, "asap": 2}
_PRIORITY_NAME = {0: "normal", 1: "high", 2: "asap"}
_TIMEOUT = 120.0


def is_lifeops_id(task_id):
    return str(task_id or "").startswith(("local:", _IMPORTED))


class McpTools:
    """The LifeOps MCP server over stdio, started on first use."""

    def __init__(self, command, timeout=_TIMEOUT):
        self.command, self.timeout = command, timeout
        self._process = None
        self._lines = queue.Queue()
        self._id = 0

    def _start(self):
        command = self.command
        if os.name != "nt" and isinstance(command, str):
            command = shlex.split(command)
        self._process = subprocess.Popen(
            command, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
            encoding="utf-8", creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        stdout = self._process.stdout
        def read():
            for line in stdout:
                self._lines.put(line)
            self._lines.put(None)
        threading.Thread(target=read, daemon=True).start()
        atexit.register(self.close)
        self._request("initialize", {"protocolVersion": "2025-06-18"})

    def _request(self, method, params):
        self._id += 1
        self._process.stdin.write(json.dumps(
            {"jsonrpc": "2.0", "id": self._id, "method": method, "params": params}) + "\n")
        self._process.stdin.flush()
        while True:
            try:
                line = self._lines.get(timeout=self.timeout)
            except queue.Empty:
                self.close()
                raise RuntimeError("LifeOps did not answer")
            if line is None:
                self.close()
                raise RuntimeError("LifeOps stopped")
            reply = json.loads(line)
            if reply.get("id") != self._id:
                continue
            if "error" in reply:
                raise RuntimeError(reply["error"].get("message", "LifeOps refused"))
            return reply["result"]

    def call(self, name, arguments):
        if self._process is None:
            self._start()
        result = self._request("tools/call", {"name": name, "arguments": arguments})
        text = result["content"][0]["text"]
        if result.get("isError"):
            raise RuntimeError(text)
        return json.loads(text)

    def close(self):
        process, self._process = self._process, None
        if process is None:
            return
        try:
            process.stdin.close()
            process.wait(timeout=10)
        except (OSError, subprocess.TimeoutExpired):
            process.kill()


def _local_time(value):
    """FlowSavvy's "2027-01-04T23:59:00" as LifeOps reads it."""
    return value[:16].replace("T", " ") if value else None


def _as_item(task):
    """A LifeOps task in the shape of a FlowSavvy one."""
    minutes = task.get("minutes") or 0
    return {
        "id": task["id"], "title": task.get("title", ""), "notes": task.get("notes") or "",
        "dueDateTime": task["due"].replace(" ", "T") + ":00" if task.get("due") else None,
        "durationMinutes": minutes,
        "progressMinutes": max(0, minutes - task.get("minutes_left", minutes)),
        "priority": _PRIORITY_NAME.get(task.get("priority"), "normal"),
        "completed": bool(task.get("done")),
    }


class CourseworkRouter:
    """A FlowSavvy client whose course lists live in LifeOps.

    Every other call goes to FlowSavvy untouched."""

    def __init__(self, flowsavvy, tools, list_ids):
        self._fs, self._tools = flowsavvy, tools
        self._list_ids = {str(i) for i in list_ids if i}
        self._tasks = None
        self._names = None
        # Coursework FlowSavvy holds, as seen this run.
        self._theirs = set()
        self._failed = None

    def __getattr__(self, name):
        return getattr(self._fs, name)

    def _check(self):
        if self._failed:
            raise RuntimeError(f"coursework is not written after a failed read: {self._failed}")

    def _read(self, read):
        try:
            return read()
        except Exception as e:
            self._failed = str(e) or type(e).__name__
            raise

    def _mine(self):
        if self._tasks is None:
            def read():
                answer = self._tools.call("list_tasks", {"include_done": True, "include_upcoming": True})
                # Without the sync, what the phone holds may be missing here.
                if answer.get("sync_problem"):
                    raise RuntimeError(answer["sync_problem"])
                return {task["id"]: task for task in answer["tasks"]}
            self._tasks = self._read(read)
        return self._tasks

    def _list_name(self, list_id):
        if self._names is None:
            lists = self._read(self._fs.list_lists)
            lists = lists.get("lists", []) if isinstance(lists, dict) else lists
            self._names = {str(entry.get("id")): entry.get("name") for entry in lists}
        return (self._names.get(str(list_id)) or "Coursework").strip()[:60]

    def list_items(self, **params):
        if params.get("itemType") != "task" or str(params.get("listId")) not in self._list_ids:
            return self._fs.list_items(**params)
        theirs = self._read(lambda: self._fs.list_items(**params)).get("items", [])
        self._theirs.update(str(item.get("id")) for item in theirs)
        mine = self._mine()
        name = self._list_name(params["listId"]).lower()
        imported = {_IMPORTED + i for i in self._theirs}
        completed, query = params.get("completed"), (params.get("query") or "").lower()
        items = [
            _as_item(task) for task in mine.values()
            if ((task.get("list") or "").lower() == name or task["id"] in imported)
            and (completed is None or bool(task.get("done")) == completed)
            and query in task.get("title", "").lower()
        ]
        # What has come over counts as LifeOps has it.
        items += [item for item in theirs if _IMPORTED + str(item.get("id")) not in mine]
        return {"items": items}

    def _here(self, task_id):
        """LifeOps' id for [task_id], or None when LifeOps does not hold it."""
        mine = self._mine()
        for candidate in (str(task_id), _IMPORTED + str(task_id)):
            if candidate in mine:
                return candidate
        return None

    def _fields(self, body):
        fields = {
            "title": body.get("title"),
            "minutes": body.get("durationMinutes"),
            "shortest_block_minutes": body.get("minLengthMinutes"),
            "due": _local_time(body.get("dueDateTime")),
            "available_from": _local_time(body.get("canBeStartedAt")),
            "priority": _PRIORITY.get(body["priority"], 0) if body.get("priority") else None,
            "notes": body.get("notes"),
        }
        return {name: value for name, value in fields.items() if value is not None}

    def _existing(self, body, list_name):
        refs = canvas_engine.extract_source_ids([body.get("notes") or ""])
        for task in self._mine().values():
            if refs & canvas_engine.extract_source_ids([task.get("notes") or ""]):
                return task["id"]
            if task.get("title") == body.get("title") and (task.get("list") or "").lower() == list_name.lower():
                return task["id"]
        return None

    def create_task(self, **body):
        if str(body.get("listId")) not in self._list_ids:
            return self._fs.create_task(**body)
        self._check()
        name = self._list_name(body["listId"])
        found = self._existing(body, name)
        if found:
            return {"id": found}
        fields = self._fields(body)
        fields["list"] = name
        waits_for = [here for here in map(self._here, body.get("blockedByIds") or []) if here]
        if waits_for:
            fields["waits_for"] = waits_for
        task = self._tools.call("add_task", fields)
        self._tasks[task["id"]] = task
        return {"id": task["id"]}

    def _coursework(self, task_id):
        return is_lifeops_id(task_id) or str(task_id) in self._theirs

    def update_task(self, task_id, **body):
        if not self._coursework(task_id):
            return self._fs.update_task(task_id, **body)
        self._check()
        here = self._here(task_id)
        if here is None:
            print(f"[coursework] {task_id} is only in FlowSavvy; not changed (import it on the phone)")
            return {}
        self._tools.call("edit_task", {"id": here, **self._fields(body)})
        self._tasks = None
        self._mine()   # listing is what sends the change to the phone
        return {"id": here}

    def complete_task(self, task_id):
        if not self._coursework(task_id):
            return self._fs.complete_task(task_id)
        self._check()
        here = self._here(task_id)
        if here is None:
            print(f"[coursework] {task_id} is only in FlowSavvy; not completed (import it on the phone)")
            return {}
        self._tools.call("complete_task", {"id": here})
        self._tasks = None
        self._mine()
        return {"id": here}


def route(flowsavvy):
    """[flowsavvy] itself unless LifeOps is set up to take the coursework."""
    command = config.LIFEOPS_MCP_COMMAND
    list_ids = [course["list_id"] for course in config.canvas_courses()] + [config.LIST_COURSE]
    if not command or not any(list_ids):
        return flowsavvy
    return CourseworkRouter(flowsavvy, McpTools(command), list_ids)

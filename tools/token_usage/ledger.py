"""Read Codex rollout events and reconcile response usage."""
import json
from collections import defaultdict
from dataclasses import dataclass, field
from pathlib import Path


ZERO = (0, 0, 0)


def usage(value):
    total = value.get("input_tokens", 0)
    cached = value.get("cached_input_tokens", 0)
    return total - cached, cached, value.get("output_tokens", 0)


def totals(rows):
    return tuple(sum(column) for column in zip(ZERO, *rows))


def subtract(left, right):
    return tuple(a - b for a, b in zip(left, right))


def payload_text(content):
    if isinstance(content, str):
        return content
    if isinstance(content, list):
        return "\n".join(payload_text(item) for item in content)
    if isinstance(content, dict):
        return content.get("text", "")
    return ""


@dataclass
class Event:
    file: Path
    line: int
    time: str
    data: dict

    @property
    def key(self):
        return self.time, str(self.file), self.line

@dataclass
class Response:
    id: str
    thread: str
    turn: str
    event: Event
    tokens: tuple
    source: str
    items: list = field(default_factory=list)
    feature: str = ""
    activity: str = ""
    phase: str = ""
    reasons: list = field(default_factory=list)
    subtypes: set = field(default_factory=set)
    flags: set = field(default_factory=set)


@dataclass
class Turn:
    id: str
    thread: str
    root: str
    event: Event
    parent: str = ""
    completed: bool = False
    humans: list = field(default_factory=list)
    responses: list = field(default_factory=list)
    counts: list = field(default_factory=list)
    feature: str = ""
    candidates: set = field(default_factory=set)
    docs: list = field(default_factory=list)


@dataclass
class Chat:
    id: str
    event: Event
    role: str
    branch: str
    parent: str
    commit: str
    turns: list = field(default_factory=list)
    bytes: dict = field(default_factory=lambda: defaultdict(int))
    goal: bool = False
    purpose: str = "mixed/unknown"

    def add_bytes(self, category, text):
        self.bytes[category] += len(text.encode("utf-8"))


class Ledger:
    def __init__(self):
        self.chats = {}
        self.turns = {}
        self.responses = {}
        self.tool_results = {}
        self.quotas = []
        self.reconciliation = []
        self.expected = {}
        self.warnings = []

    def read(self, files, before=None):
        for path in files:
            self.read_file(path.resolve(), before)
        for turn in self.turns.values():
            self.reconcile(turn)
        return self

    def read_file(self, path, before):
        with path.open(encoding="utf-8") as stream:
            self.read_events(path, stream, before)

    def read_events(self, path, stream, before):
        chat = turn = None
        pending = []
        for number, line in enumerate(stream, 1):
            try:
                row = json.loads(line)
            except ValueError:
                self.warnings.append(f"{path.name} line {number} was invalid or incomplete")
                continue
            if not isinstance(row, dict):
                continue
            if before and row.get("timestamp", "") >= before:
                continue
            data = row.get("payload") or {}
            if not isinstance(data, dict):
                continue
            event = Event(path, number, row.get("timestamp", ""), data)
            kind = row.get("type")
            subtype = data.get("type")
            if kind == "session_meta":
                chat = self.add_chat(event)
            if chat is None:
                continue
            if kind == "turn_context" or subtype in {"task_started", "turn_started"}:
                turn = self.add_turn(chat, event)
                pending = []
            if subtype in {"task_complete", "turn_completed"} and turn:
                turn.completed = True
            if subtype == "thread_goal_updated":
                chat.goal = True
            if kind == "compacted" and isinstance(data.get("latest_token_usage_record"), dict):
                record = data["latest_token_usage_record"]
                self.record(chat, Event(path, number, event.time, record), [])
            if kind == "response_item":
                is_generated = self.item(chat, turn, event)
                if is_generated:
                    pending.append(event)
            if kind == "token_usage_record":
                self.record(chat, event, pending)
                pending = []
            if subtype == "token_count":
                if isinstance(data.get("rate_limits"), dict):
                    self.quotas.append((chat.id, event))
                if turn and isinstance(data.get("info"), dict):
                    turn.counts.append((event, pending))
                    pending = []

    def add_chat(self, event):
        data = event.data
        key = data["id"]
        source = data.get("source")
        subagent = source.get("subagent", {}) if isinstance(source, dict) else {}
        if not isinstance(subagent, dict):
            subagent = {}
        spawn = subagent.get("thread_spawn") or {}
        git = data.get("git") or {}
        role = "parent"
        if data.get("thread_source") == "guardian_review" or subagent.get("other") == "guardian":
            role = "approval review"
        elif subagent or data.get("thread_source") == "subagent":
            role = "delegated"
        chat = self.chats.setdefault(key, Chat(
            key, event, role, git.get("branch") or "", spawn.get("parent_thread_id") or "",
            git.get("commit_hash") or "",
        ))
        if chat.event is event:
            chat.add_bytes("system/skill", payload_text(data.get("base_instructions")))
        return chat

    def add_turn(self, chat, event):
        data = event.data
        key = data.get("turn_id")
        if not key:
            return None
        if key not in self.turns:
            attribution = data.get("turn_attribution") or {}
            turn = Turn(key, chat.id, data.get("root_turn_id") or key, event,
                        attribution.get("parent_turn_id") or "")
            self.turns[key] = turn
            chat.turns.append(turn)
        return self.turns[key]

    def item(self, chat, turn, event):
        data = event.data
        kind = data.get("type")
        if kind in {"custom_tool_call_output", "function_call_output"}:
            call = data.get("call_id")
            if call:
                self.tool_results.setdefault((chat.id, call), []).append(event)
            chat.add_bytes("tool results", payload_text(data.get("output")))
        if kind == "message":
            text = payload_text(data.get("content")).strip()
            role = data.get("role")
            if role in {"system", "developer"} or text.startswith(("<skill>", "<environment_context>")):
                chat.add_bytes("system/skill", text)
            elif role == "user" and text.startswith('<codex_internal_context source="user_goal">'):
                chat.goal |= "User set" in text
            elif role == "user" and turn and text and not text.startswith((
                "<turn_aborted>", "<permissions", "Side conversation boundary."
            )):
                if chat.role == "parent":
                    chat.goal |= text.startswith("/goal ")
                    initial = not any(t.humans for t in chat.turns)
                    chat.add_bytes("initial prompt" if initial else "follow-ups", text)
                    if text.startswith("# Response annotations") or "http" in text or "](" in text:
                        chat.add_bytes("reference-bearing prompts (overlaps)", text)
                    turn.humans.append(event)
                else:
                    chat.add_bytes("delegation/review prompts", text)
            return role == "assistant"
        return kind in {"reasoning", "function_call", "custom_tool_call"}

    def record(self, chat, event, items):
        data = event.data
        key = data.get("response_id")
        turn = self.turns.get(data.get("turn_id"))
        if not key or turn is None or not isinstance(data.get("usage"), dict):
            return
        if data.get("turn_token_usage"):
            slot = (data.get("response_id"), event, usage(data["turn_token_usage"]))
            previous = self.expected.get(turn.id)
            if previous is None or event.key > previous[1].key:
                self.expected[turn.id] = slot
        tokens = usage(data["usage"])
        if min(tokens) < 0:
            self.warnings.append(f"Invalid response usage at {event.file.name}:{event.line}")
            return
        existing = self.responses.get(key)
        if existing:
            if existing.tokens != tokens or existing.turn != turn.id:
                self.warnings.append(f"Conflicting duplicate response at {event.file.name}:{event.line}")
            if not existing.items and items and existing.turn == turn.id:
                existing.event = event
                existing.items = items
            return
        response = Response(key, chat.id, turn.id, event, tokens, "response ledger", items)
        self.responses[key] = response
        turn.responses.append(response)

    def reconcile(self, turn):
        # A token-count snapshot often repeats on tool completion. Only a delta
        # equal to last usage with intervening generated items identifies a response.
        previous = None
        used = totals(r.tokens for r in turn.responses)
        expected = self.expected.get(turn.id)
        responses = sorted(turn.responses, key=lambda r: r.event.line)
        for event, items in turn.counts:
            info = event.data["info"]
            if not info.get("total_token_usage") or not info.get("last_token_usage"):
                continue
            current = usage(info["total_token_usage"])
            last = usage(info["last_token_usage"])
            between = [r for r in responses if r.event.file == event.file
                       and (previous is None or r.event.line > previous[0]) and r.event.line < event.line]
            if previous and items and current != previous[1] and min(last) >= 0:
                residual = subtract(subtract(current, previous[1]), totals(r.tokens for r in between))
                fits = expected is None or min(subtract(expected[2], totals((used, last)))) >= 0
                if residual == last and fits:
                    key = f"count:{turn.id}:{event.data.get('ordinal', event.line)}"
                    response = Response(key, turn.thread, turn.id, event, last, "token-count gap", items)
                    self.responses[key] = response
                    turn.responses.append(response)
                    used = totals((used, last))
            previous = event.line, current
        if expected:
            difference = subtract(expected[2], used)
            if difference != ZERO:
                self.reconciliation.append((turn.id, expected[1], expected[2], used))

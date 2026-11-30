"""Decode observed commands and associate asynchronous tool results with their calls."""
import json
import re
import shlex
from collections import defaultdict
from dataclasses import dataclass, field
from pathlib import PurePath

from ledger import payload_text


JS_STRING = r"""(?:"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|`(?:\\.|[^`\\])*`)"""
HEREDOC = re.compile(r"<<-?\s*['\"]?([A-Za-z_][\w-]*)['\"]?")
GATE = re.compile(r"^(?:test\w*|connected\w*Test|\w*Device(?:Android)?Test|check|build|validatorTests|audioAcceptance)$")
BLOCKED = re.compile(
    r"auto-review.*reject|approval (?:required|denied)|not been approved|permission denied|"
    r"read-only file system|operation not permitted|failed to start|no such file or directory|"
    r"sandbox.*(?:denied|blocked)|rejected by|command not found", re.I | re.S
)
TEST_FAILURE = re.compile(r"\btest(?:s)? (?:failed|completed, \d+ failed)\b|\bFAILED \(|AssertionError|There were failing tests|\bFAILURES!!!", re.I)
FAILURE = re.compile(r"BUILD FAILED|\bFAILURE: Build failed|error: |\bFAILED\b", re.I)
TEST_PATH = re.compile(r"(?:^|/)(?:test|tests|androidTest|deviceTest)/|(?:Test|Checks)\.(?:kt|java|py)\b|\btest_[\w]+\.py")
CELL = re.compile(r"Script running with cell ID ([\w:-]+)")
STATUS = re.compile(r"^(?:Wall time: [^\n]+|Process running with session ID \d+|Process exited with code -?\d+|Original token count: \d+|(?:Final )?Output:|Chunk ID: .+)$")


def decode(literal):
    if literal.startswith('"'):
        try:
            return json.loads(literal)
        except ValueError:
            pass
    escapes = {"n": "\n", "r": "\r", "t": "\t"}
    return re.sub(r"\\([\s\S])", lambda m: escapes.get(m[1], m[1]), literal[1:-1])


def arguments(item):
    value = item.data.get("arguments", item.data.get("input", ""))
    if isinstance(value, str):
        try:
            obj = json.loads(value)
        except ValueError:
            return {}
        return obj if isinstance(obj, dict) else {}
    return value if isinstance(value, dict) else {}


def commands(item, stored=None):
    name = item.data.get("name", "").split(".")[-1]
    args = arguments(item)
    if name == "exec_command":
        return [("shell", args["cmd"])] if isinstance(args.get("cmd"), str) else []
    if name == "write_stdin":
        return [("process", str(args["session_id"]))] if "session_id" in args else []
    if name == "wait":
        return [("cell", str(args["cell_id"]))] if "cell_id" in args else []
    if name == "apply_patch":
        return [("patch", args.get("patch", item.data.get("input", "")))]
    if name not in {"exec", "js"}:
        return []
    source = item.data.get("input", "") or args.get("code", "")
    if not isinstance(source, str):
        return []
    # Mask strings before looking for access to tools.*. Shell and patch
    # literals can themselves contain source code or example tool calls.
    literals = list(re.finditer(JS_STRING, source))
    surface = list(source)
    for literal in literals:
        surface[literal.start():literal.end()] = " " * len(literal[0])
    code = "".join(surface)
    if stored is None:
        stored = {}
    for match in re.finditer(r"\bstore\(\s*(" + JS_STRING + r")\s*,\s*(" + JS_STRING + r")\s*\)", source):
        if code[match.start():].startswith("store"):
            stored[decode(match[1])] = decode(match[2])
    result = []
    for match in re.finditer(r"\btools\.(exec_command|write_stdin|apply_patch)\s*\(", code):
        tool = match[1]
        if tool == "apply_patch":
            literal = next((v for v in literals if v.start() >= match.end()), None)
            if literal and not source[match.end():literal.start()].strip():
                result.append(("patch", decode(literal[0])))
        elif tool == "write_stdin":
            value = re.match(r"\s*\{\s*session_id\s*:\s*(\d+)", code[match.end():])
            result.append(("process", value[1] if value else "unknown"))
        else:
            assignment = re.match(r"\s*\{\s*cmd\s*:\s*", source[match.end():])
            if assignment:
                expression = source[match.end() + assignment.end():]
                value = static_string(expression, stored)
                if value is not None:
                    result.append(("shell", value))
                else:
                    result.append(("unresolved", ""))
            elif re.match(r"\s*\{\s*cmd\s*[,}]", code[match.end():]):
                # Common Promise.all tuple form: [label, literal]. Unknown
                # interpolated commands remain unclassified.
                result.extend(("shell", decode(v[0])) for v in literals
                              if v.end() < match.start() and
                              re.match(r"\s*\]", source[v.end():]) and
                              re.search(r",\s*$", source[:v.start()]))
    return result


def static_string(expression, stored):
    """Decode a literal or concatenation of literals and known load() values."""
    term = re.compile(r"\s*(?:(" + JS_STRING + r")|load\(\s*(" + JS_STRING + r")\s*\))\s*")
    pieces = []
    while match := term.match(expression):
        if match[1]:
            value = decode(match[1])
            if match[1].startswith(chr(96)) and re.search(r"(?<!\\)(?:\\\\)*\$\{", match[1]):
                return None
        else:
            value = stored.get(decode(match[2]))
            if value is None:
                return None
        pieces.append(value)
        expression = expression[match.end():]
        if not expression.startswith("+"):
            return "".join(pieces) if expression.startswith((",", "}")) else None
        expression = expression[1:]
    return None


def shell_segments(command):
    end = None
    for line in command.replace("\\\n", " ").splitlines():
        if end:
            if line.strip() == end:
                end = None
            continue
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        match = HEREDOC.search(line)
        if match:
            end = match[1]
        try:
            lexer = shlex.shlex(line, posix=True, punctuation_chars=True)
            lexer.whitespace_split = True
            tokens = list(lexer)
        except ValueError:
            continue
        segment = []
        for token in tokens:
            if token in {";", "&&", "||", "|", "&"}:
                if segment:
                    yield segment
                segment = []
            else:
                segment.append(token)
        if segment:
            yield segment


def invocation(segment):
    tokens = list(segment)
    while tokens:
        first = tokens[0]
        if re.match(r"^\w+=", first) or first in {"env", "command", "time", "nohup", "exec", "sudo", "if", "then", "(", "!"}:
            tokens.pop(0)
        elif first == "timeout" and len(tokens) > 1:
            tokens.pop(0)
            while tokens and tokens[0].startswith("-"):
                tokens.pop(0)
            if tokens:
                tokens.pop(0)
        elif first in {"bash", "sh"} and len(tokens) > 2 and tokens[1] == "-c":
            return next((value for part in shell_segments(tokens[2]) if (value := invocation(part))), None)
        else:
            break
    if not tokens:
        return None
    program, *args = tokens
    name = PurePath(program).name
    if name in {"gradle", "gradlew"}:
        # Option arguments such as --tests, --include-build and -p are never tasks.
        tasks = []
        skip = False
        for arg in args:
            if skip:
                skip = False
            elif re.fullmatch(r">+&?|[<>]+", arg):
                break
            elif arg in {"--tests", "--include-build", "--project-dir", "-p", "--max-workers", "-x",
                         "--exclude-task", "--init-script", "-I", "--gradle-user-home", "-g", "-D", "-P"}:
                skip = True
            elif not arg.startswith("-") and GATE.fullmatch(arg.split(":")[-1]):
                tasks.append(arg)
        if tasks and not any(arg in args for arg in ("--dry-run", "-m", "--help", "-h", "--version", "-v")):
            excluded = {arg.split(":")[-1] for flag, arg in zip(args, args[1:])
                        if flag in {"-x", "--exclude-task"}}
            excluded.update(arg.split("=", 1)[1].split(":")[-1] for arg in args
                            if arg.startswith("--exclude-task="))
            tasks = [task for task in tasks if task.split(":")[-1] not in excluded]
            if excluded.intersection({"test", "check"}):
                tasks = [task for task in tasks if task.split(":")[-1] not in {"check", "build"}]
            if tasks:
                return "Gradle", " ".join(tasks)
    elif name in {"pytest", "nosetests", "ctest", "xcodebuild", "go", "cargo", "npm", "pnpm", "yarn", "maestro"}:
        tests = name in {"pytest", "nosetests", "ctest"} or args[:1] == ["test"]
        if name == "xcodebuild":
            tests = "test" in args or "test-without-building" in args
        elif name in {"npm", "pnpm", "yarn"} and len(args) >= 2 and args[0] == "run":
            tests = args[1] == "test" or args[1].startswith("test:")
        if tests and not any(arg in args for arg in ("--help", "-h", "--version", "--collect-only", "--list-tests", "-N")):
            return name, "test"
    elif (name.startswith("python") and (args[:2] in [["-m", "unittest"], ["-m", "pytest"]] or
          args[:1] in [["validator/acceptance.py"], ["app/src/deviceTest/process_loss.py"]]) and
          "--help" not in args and "--collect-only" not in args):
        return "Python", " ".join(args[:2]) if args[0] == "-m" else args[0]
    elif name == "adb" and {"instrument", "am", "shell"}.issubset(args):
        return "ADB", "am instrument"
    elif name == "test-app" and "/" in program and "--help" not in args and "--dry-run" not in args:
        return "Morsebook test wrapper", " ".join(args) or "default suite"
    return None


def result_parts(output):
    parts = output if isinstance(output, list) else [output]
    for part in parts:
        value = payload_text(part)
        if not value:
            continue
        try:
            obj = json.loads(value)
        except ValueError:
            obj = None
        nodes = obj if isinstance(obj, list) else [obj]
        if all(isinstance(node, dict) for node in nodes):
            for node in nodes:
                node = node.get("value", node)
                if isinstance(node, dict):
                    if any(k in node for k in ("output", "exit_code", "session_id")):
                        yield node.get("session_id"), node.get("exit_code"), payload_text(node.get("output"))
                elif isinstance(node, str):
                    yield None, None, node
        elif not value.startswith(("Script completed\n", "Script running with cell ID", "Script failed\n")):
            session = re.search(r"(?m)^Process running with session ID (\d+)", value)
            exit_code = re.search(r"(?m)^Process exited with code (-?\d+)", value)
            body = "\n".join(line for line in value.splitlines() if not STATUS.fullmatch(line))
            yield session[1] if session else None, int(exit_code[1]) if exit_code else None, body


@dataclass
class Run:
    response: object
    event: object
    runner: str
    task: str
    logfile: str
    bundled_edit: bool
    status: str = "observed"
    outcome: str = "unknown"
    polls: list = field(default_factory=list)
    results: list = field(default_factory=list)
    bytes: int = 0
    status_polls: int = 0
    rerun: bool = False
    failure_time: str = ""
    intentional_red: bool = False
    poll_results: list = field(default_factory=list)

    def observe(self, result, code, output, poll=None, logfile_read=False):
        self.results.append(result)
        output = output.strip()
        self.bytes += len(output.encode("utf-8"))
        if poll:
            self.polls.append(poll)
            self.poll_results.append((poll.id, result, len(output.encode("utf-8"))))
            if not output:
                self.status_polls += 1
        if BLOCKED.search(output) and not re.search(r"> Task |BUILD FAILED|\btests? completed", output):
            if not poll and not logfile_read:
                self.status = "attempted"
                self.outcome = "blocked"
        elif TEST_FAILURE.search(output):
            self.outcome = "test failure"
            self.failure_time = self.failure_time or result.time
        elif (code not in (None, 0) and not logfile_read) or FAILURE.search(output):
            if self.outcome != "test failure":
                self.outcome = "command failure"
                self.failure_time = self.failure_time or result.time
        elif self.outcome == "unknown" and (code == 0 and not logfile_read or "BUILD SUCCESSFUL" in output):
            self.outcome = "passed"


class ProcessTracker:
    def __init__(self, ledger):
        self.ledger = ledger
        self.runs = []
        self.processes = {}
        self.cells = {}
        self.logs = {}
        self.stored = defaultdict(dict)
        self.polls = []
        self.operations = defaultdict(list)

    def analyze(self):
        # Process result events can arrive several responses after a launch.
        timeline = []
        for response in self.ledger.responses.values():
            for item in response.items:
                if item.data.get("type") not in {"function_call", "custom_tool_call"}:
                    continue
                timeline.append((item.key, 0, response, item))
                for result in self.ledger.tool_results.get((response.thread, item.data.get("call_id")), []):
                    timeline.append((result.key, 1, response, (item, result)))
        calls = {}
        for _, kind, response, item in sorted(timeline, key=lambda row: row[:2]):
            if kind == 0:
                calls[id(item)] = self.launch(response, item)
            else:
                call, result = item
                self.result(response, call, result, calls.get(id(call), []))
        for run in self.runs:
            run.bundled_edit = any(operation[1] for operation in self.operations[run.response.id])
        return self

    def launch(self, response, item):
        actions = []
        for kind, value in commands(item, self.stored[response.thread]):
            if kind == "unresolved":
                response.flags.add("unresolved command")
                actions.append(("unrelated", []))
            elif kind == "shell":
                segments = list(shell_segments(value))
                edits, delivery, reads, logs, evidence = shell_activity(value, segments)
                self.operations[response.id].append((item, edits, delivery, reads, evidence))
                runs = []
                for tokens in segments:
                    match = invocation(tokens)
                    if match:
                        logfile = next((b for a, b in zip(tokens, tokens[1:]) if a in {">", ">>"} and b != "/dev/null"), "")
                        run = Run(response, item, *match, logfile, False)
                        run.intentional_red = bool(re.search(r"(?:[-_/]red\d*|[-_/]red[-_].*)\.log$", logfile))
                        self.runs.append(run)
                        runs.append(run)
                        if logfile:
                            self.logs[(response.thread, logfile)] = run
                log_runs = [self.logs[(response.thread, path)] for path in logs
                            if (response.thread, path) in self.logs and self.logs[(response.thread, path)] not in runs]
                actions.append(("launch", runs) if runs else ("logs", log_runs) if log_runs else ("unrelated", []))
                if log_runs or any("test-results/" in path or "build/reports/tests" in path for path in logs):
                    response.flags.add("test results")
            elif kind == "patch":
                self.operations[response.id].append((item, patch_edits(value), False, "", []))
            elif kind == "process":
                runs = self.processes.get((response.thread, value), [])
                self.polls.append((response, item, kind, runs))
                actions.append(("poll", runs))
            elif kind == "cell":
                previous = self.cells.get((response.thread, value), [])
                runs = [r for _, members in previous for r in members]
                self.polls.append((response, item, kind, runs))
                # Keep the original action list so its eventual exec outputs
                # can register process handles in the same order.
                actions.extend((("poll" if key == "launch" else key), members) for key, members in previous)
                if not previous:
                    actions.append(("poll", []))
        return actions

    def result(self, response, call, event, actions):
        value = event.data.get("output")
        text = payload_text(value)
        if match := CELL.search(text):
            self.cells[(response.thread, match[1])] = actions
        parts = list(result_parts(value))
        if not parts:
            for kind, runs in actions:
                for run in runs:
                    if kind == "poll" and CELL.search(text):
                        run.observe(event, None, "", response)
                    elif text.startswith("Script failed"):
                        if kind == "launch":
                            run.status, run.outcome = "attempted", "wrapper failure"
                        run.observe(event, None, text, response if kind == "poll" else None)
            return
        if len(parts) != len(actions):
            # A wrapper may aggregate outputs or print selected fields.
            # Associate a lone result only if the whole call has one action.
            if len(actions) == 1:
                parts = [(next((sid for sid, _, _ in parts if sid), None), parts[-1][1],
                          "\n".join(out for _, _, out in parts))]
            else:
                return
        for (kind, runs), (session, code, output) in zip(actions, parts):
            if session is not None and kind in {"launch", "poll", "unrelated"}:
                self.processes[(response.thread, str(session))] = runs
            for run in runs:
                run.observe(event, code, output, response if kind == "poll" else None, kind == "logs")


def patch_edits(patch):
    paths = re.findall(r"(?m)^\*\*\* (?:Update|Add|Delete|Move to) File: (.+)$", patch)
    return edit_types(paths)


def edit_types(paths):
    return {"test edits" if TEST_PATH.search(path) else "production edits" for path in paths
            if not path.startswith(("/tmp/", ".git/")) and
            re.search(r"\.(?:kt|kts|java|py|toml|xml|ya?ml|json|sh)$", path)}


def shell_activity(command, segments):
    paths, evidence, logs = [], [], []
    delivery = False
    reads = ""
    for tokens in segments:
        head = PurePath(tokens[0]).name
        args = tokens[1:]
        if head in {"git", "gh"} and args:
            if tokens[:2] == ["git", "push"] or tokens[:3] in (
                ["gh", "pr", "create"], ["gh", "pr", "edit"], ["gh", "pr", "comment"],
                ["gh", "pr", "ready"], ["gh", "issue", "comment"], ["gh", "pr", "merge"],
                ["gh", "pr", "view"]
            ) or (tokens[:2] == ["gh", "api"] and any("/pulls/" in arg for arg in args)):
                delivery = True
                evidence.append(" ".join(tokens[:4]))
            if head == "gh" and len(args) > 2 and args[:2] in (
                ["issue", "view"], ["pr", "view"], ["issue", "comment"]
            ) and args[2].isdigit():
                evidence.append(f"{args[0]}:{args[2]}")
            if head == "gh" and len(args) > 1 and args[0] == "api":
                if match := re.search(r"/(pulls|issues)/(\d+)", args[1]):
                    evidence.append(f"{'pr' if match[1] == 'pulls' else 'issue'}:{match[2]}")
            if tokens[:2] == ["git", "commit"] and "-m" in args:
                message = args[args.index("-m") + 1:][:1]
                if message and (match := re.search(r"#(\d+)\b", message[0])):
                    evidence.append(f"commit-issue:{match[1]}")
            if head == "git" and args[0] in {"switch", "checkout", "push"}:
                evidence.extend(f"branch:{arg}" for arg in args if re.search(r"(?:^|/)issue-\d+", arg))
            if head == "git" and args[0] in {"show", "cherry-pick", "worktree", "log"}:
                evidence.extend(f"commit:{arg}" for arg in args if re.fullmatch(r"[a-f\d]{7,40}", arg))
        if head in {"cat", "head", "tail", "grep", "rg", "less"} and ">" not in args:
            logs.extend(arg for arg in args if arg.endswith((".log", ".out", ".txt")) or
                        "test-results/" in arg or "build/reports/tests" in arg)
        if head in {"sed", "perl"} and any(arg.startswith("-i") for arg in args):
            paths.extend(arg for arg in args if "/" in arg or "." in arg)
        if head in {"cp", "mv", "tee", "rm"} or head == "cat" and any(a in {">", ">>"} for a in args):
            paths.extend(args if head in {"tee", "rm"} else args[-1:] if head in {"cp", "mv"} else
                         [b for a, b in zip(args, args[1:]) if a in {">", ">>"}])
        if head in {"rg", "grep", "cat", "ls", "find", "head", "tail", "sed", "git", "rg.exe"}:
            reads = reads or "codebase exploration"
        if head in {"curl", "wget"} or tokens[:3] == ["gh", "issue", "view"]:
            reads = "reference reading"
    # Inline Python edits often use pathlib. Inspect only a command that has
    # a Python interpreter and a write operation in the here-document.
    if re.search(r"(?m)^\s*python\w*\s+.*<<", command) and re.search(r"\.(?:write_text|write_bytes)\(", command):
        literal_paths = re.findall(r"['\"]([\w./-]+\.(?:kt|kts|py|xml|toml|ya?ml))['\"]", command)
        paths.extend(literal_paths)
    return edit_types(paths), delivery, reads, logs, evidence

"""Feature attribution and response activity classification."""
import json
import re
from collections import defaultdict
from pathlib import Path

from ledger import payload_text


POST_ACTIVITIES = (
    "waiting or reading results", "diagnosing failures", "editing fixes",
    "rerunning tests", "running additional tests", "continuing implementation", "GitHub delivery",
    "coordination/other",
)
ACTIVITIES = (
    "reference reading", "codebase exploration", "implementation", "verification",
    "failure repair", "GitHub delivery", "coordination/other",
)
ISSUE_BRANCH = re.compile(r"(?:^|/)issue-(\d+)\b|(?:^|/)mvp-issue-(\d+)\b")
ISSUE_TEXT = re.compile(r"(?:/issues/|\bissue\s*#?)(\d+)\b", re.I)
PR_TEXT = re.compile(r"/pulls?/(\d+)\b")


def issue(number):
    return f"#{int(number)}"


def branch_issue(branch):
    match = ISSUE_BRANCH.search(branch)
    return issue(match[1] or match[2]) if match else ""


def prompt(event):
    return payload_text(event.data.get("content")).strip()


def load_labels(path):
    if not path:
        return {}
    records = {}
    for line_number, line in enumerate(Path(path).read_text(encoding="utf-8").splitlines(), 1):
        if not line.strip():
            continue
        row = json.loads(line)
        if row.get("version") != 1 or not isinstance(row.get("id"), str):
            raise ValueError(f"{path}:{line_number} requires version 1 and an id")
        if row["id"] in records:
            raise ValueError(f"{path}:{line_number} repeats {row['id']}")
        if "activity" in row and row["activity"] not in ACTIVITIES:
            raise ValueError(f"{path}:{line_number} has an invalid activity")
        if "purpose" in row and row["purpose"] not in {"design/research", "feature implementation",
                                                        "glue/debugging", "mixed/unknown"}:
            raise ValueError(f"{path}:{line_number} has an invalid purpose")
        if "order" in row and row["order"] not in {"before", "after", "concurrent/uncertain"}:
            raise ValueError(f"{path}:{line_number} has an invalid ordering label")
        if "phase" in row and row["phase"] not in POST_ACTIVITIES:
            raise ValueError(f"{path}:{line_number} has an invalid phase")
        if "feature" in row and not re.fullmatch(r"#\d+|shared setup|uncertain issue|unattributed", row["feature"]):
            raise ValueError(f"{path}:{line_number} has an invalid feature")
        if "lines" in row and (not row["id"].startswith("range:") or
                               not isinstance(row["lines"], list) or len(row["lines"]) != 2 or
                               not all(isinstance(n, int) for n in row["lines"]) or
                               not 0 < row["lines"][0] <= row["lines"][1]):
            raise ValueError(f"{path}:{line_number} has an invalid response range")
        records[row["id"]] = row
    return records


class Analysis:
    def __init__(self, ledger, tracker, catalog, overrides):
        self.ledger = ledger
        self.tracker = tracker
        self.catalog = catalog
        self.overrides = overrides
        self.queue = {}
        self.features = defaultdict(list)
        self.runs = defaultdict(list)
        self.boundaries = {}
        self.ambiguous_order = set()
        self.prs = {str(row["pr"]): key for key, row in catalog.items() if row.get("pr")}
        self.commits = {sha: key for key, row in catalog.items() for sha in row.get("commits", [])}
        self.ranges = defaultdict(list)
        for key, row in overrides.items():
            if key.startswith("range:"):
                self.ranges[key.split(":")[1]].append(row)

    def analyze(self):
        self.assign_features()
        self.classify_runs()
        for response in self.ledger.responses.values():
            self.classify(response)
            if "test edits" in response.subtypes and self.split(response) in {"before", "invocation", "no invocation"}:
                response.subtypes.add("initial test edits")
        self.classify_chats()
        return self

    def evidence(self, marker):
        kind, _, value = marker.partition(":")
        if kind in {"issue", "commit-issue"}:
            return issue(value)
        if kind == "pr":
            return self.prs.get(value, "")
        if kind == "branch":
            return branch_issue(value)
        if kind == "commit":
            return next((feature for sha, feature in self.commits.items()
                         if sha.startswith(value) or value.startswith(sha)), "")
        return ""

    def assign_features(self):
        root_links = {}
        for chat in self.ledger.chats.values():
            if chat.role != "parent":
                continue
            active = branch_issue(chat.branch)
            multi = False
            for turn in chat.turns:
                texts = [prompt(event) for event in turn.humans]
                direct = set()
                for text in texts:
                    # A list, range, or broad goal does not attest to implementation.
                    if re.search(r"#\d+\s*(?:through|to|[-–])\s*#?\d+", text, re.I):
                        multi = True
                        continue
                    direct.update(issue(n) for n in ISSUE_TEXT.findall(text))
                    direct.update(self.prs[n] for n in PR_TEXT.findall(text) if n in self.prs)
                operations = [o for r in turn.responses for o in self.tracker.operations[r.id]]
                evidence = {self.evidence(value) for o in operations for value in o[4]}
                evidence.discard("")
                commits = {self.evidence(value) for o in operations for value in o[4]
                           if value.startswith("commit-issue:")}
                turn.candidates = direct | evidence
                turn.docs = [e for e in turn.humans if ISSUE_TEXT.search(prompt(e)) or PR_TEXT.search(prompt(e))]
                turn.docs.extend(o[0] for o in operations if any(self.evidence(v) for v in o[4]))
                if len(direct) > 1 or len(commits) > 1:
                    active = ""
                    multi = True
                elif len(direct) == 1:
                    active = next(iter(direct))
                    multi = False
                elif not multi and len(commits) == 1:
                    active = next(iter(commits))
                elif not multi and not active and len(evidence) == 1:
                    active = next(iter(evidence))
                elif not multi and evidence and active not in evidence and len(evidence) == 1:
                    structural = {self.evidence(value) for o in operations for value in o[4]
                                  if value.startswith("branch:")}
                    if structural & evidence:
                        active = next(iter(evidence))
                turn.feature = self.overrides.get(f"turn:{turn.id}", {}).get(
                    "feature", active if not multi else "uncertain issue")
                if not turn.feature and (len(evidence) > 1 or len(direct) > 1):
                    turn.feature = "uncertain issue"
                root_links[turn.id] = turn
                for response in turn.responses:
                    response.feature = self.response_feature(response, turn.feature)
                    if response.feature.startswith("#") and not turn.docs and active == branch_issue(chat.branch):
                        response.reasons.append("branch")
        # A newly spawned worker may carry a dedicated issue name or inherit its
        # parent turn. Approval reviewers carry root/parent turn IDs, too.
        for chat in self.ledger.chats.values():
            if chat.role == "parent":
                continue
            spawn = chat.event.data.get("source")
            path = (spawn.get("subagent", {}).get("thread_spawn", {}).get("agent_path") or ""
                    if isinstance(spawn, dict) and isinstance(spawn.get("subagent"), dict) else "")
            dedicated = re.search(r"(?:^|/)issue[-_]?(\d+)", path)
            for turn in chat.turns:
                parent = root_links.get(turn.parent) or root_links.get(turn.root)
                if not parent:
                    ancestor = self.ledger.turns.get(turn.parent)
                    parent = root_links.get(ancestor.root) if ancestor else None
                inherited = parent.feature if parent else ""
                if parent and turn.responses:
                    earlier = [r for r in parent.responses if r.event.time <= turn.event.time]
                    if earlier:
                        inherited = max(earlier, key=lambda r: r.event.key).feature
                linked = issue(dedicated[1]) if dedicated else inherited or branch_issue(chat.branch)
                turn.feature = self.overrides.get(f"turn:{turn.id}", {}).get("feature", linked)
                if parent:
                    turn.docs = [parent.event]
                for response in turn.responses:
                    response.feature = self.response_feature(response, turn.feature)
                    if dedicated:
                        response.reasons.append("delegated agent issue name")
                    elif parent:
                        response.reasons.append("linked parent/root turn")
        for response in self.ledger.responses.values():
            response.feature = response.feature or "unattributed"
            self.features[response.feature].append(response)
            if response.feature == "uncertain issue" and not self.response_label(response, "feature"):
                turn = self.ledger.turns[response.turn]
                self.enqueue(response, "feature", sorted(turn.candidates | {"shared setup", "uncertain issue"}))

    def response_feature(self, response, default):
        direct = self.response_label(response, "feature")
        if direct:
            response.reasons.append("reviewed response")
            return direct
        matches = [row for row in self.ranges[response.thread]
                   if row["lines"][0] <= response.event.line <= row["lines"][1]]
        if len(matches) > 1:
            raise ValueError(f"Overlapping feature labels at {response.thread}:{response.event.line}")
        if matches:
            response.reasons.append(matches[0]["id"])
            return matches[0]["feature"]
        return default

    def response_label(self, response, field):
        return self.overrides.get(f"{response.id}:{field}", {}).get(
            field, self.overrides.get(response.id, {}).get(field)
        )

    def classify_runs(self):
        seen = set()
        for run in sorted(self.tracker.runs, key=lambda r: r.event.key):
            feature = run.response.feature
            self.runs[feature].append(run)
            if run.status != "attempted":
                self.boundaries.setdefault(feature, run)
                identity = feature, run.runner, tuple(sorted(run.task.split()))
                run.rerun = identity in seen
                seen.add(identity)
            if run.status == "attempted":
                run.response.flags.add("test attempt")
            else:
                run.response.flags.add("rerun" if run.rerun else "test launch")
            if run.outcome in {"test failure", "command failure"}:
                run.response.flags.add("failed")
        for response, _, _, runs in self.tracker.polls:
            response.flags.add("poll")
            if any(r.status != "attempted" for r in runs):
                response.flags.add("test poll")

    def classify(self, response):
        operations = self.tracker.operations[response.id]
        edits = set().union(*(entry[1] for entry in operations))
        delivery = any(entry[2] for entry in operations)
        reads = {entry[3] for entry in operations}
        chat = self.ledger.chats[response.thread]
        if chat.role == "delegated":
            response.flags.add("delegated")
        if delivery:
            response.flags.add("GitHub delivery")
        items = response.items
        names = {item.data.get("name", "") for item in items}
        messages = " ".join(payload_text(item.data.get("content")) for item in items
                            if item.data.get("role") == "assistant")
        boundary = self.boundaries.get(response.feature)
        earlier_failures = [r for r in self.runs[response.feature] if r.failure_time and
                            r.failure_time < response.event.time and
                            not any(other.outcome == "passed" and other.runner == r.runner and
                                    set(r.task.split()) & set(other.task.split()) and
                                    r.failure_time < other.event.time < response.event.time and
                                    other.results and other.results[-1].time < response.event.time
                                    for other in self.runs[response.feature])]
        repair = bool(earlier_failures and (
            any(r.response.thread == response.thread for r in earlier_failures) or
            re.search(r"\b(fail|fix|error|regression|retry)\w*", messages, re.I)
        ))
        test_actions = {"test launch", "rerun", "test poll", "test attempt", "test results"}
        if chat.role == "approval review":
            activity, phase = "coordination/other", "coordination/other"
        elif response.flags & {"test launch", "rerun", "test attempt"}:
            activity = "verification"
            phase = "rerunning tests" if "rerun" in response.flags else "running additional tests"
        elif "test poll" in response.flags or "test results" in response.flags:
            activity, phase = "verification", "waiting or reading results"
        elif edits and repair:
            activity, phase = "failure repair", "editing fixes"
        elif edits:
            activity, phase = "implementation", "continuing implementation"
        elif delivery:
            activity, phase = "GitHub delivery", "GitHub delivery"
        elif "poll" in response.flags or any(n.endswith(("wait_agent", "wait_threads")) for n in names):
            activity, phase = "coordination/other", "coordination/other"
        elif repair and ("codebase exploration" in reads or re.search(r"\b(error|fail|fix)\w*", messages, re.I)):
            activity, phase = "failure repair", "diagnosing failures"
        elif "reference reading" in reads or any(re.search(r"web|search_service|skills.*read", n) for n in names):
            activity, phase = "reference reading", "coordination/other"
        elif "codebase exploration" in reads:
            activity, phase = "codebase exploration", "continuing implementation"
        elif not names and messages and re.search(r"\b(pushed|opened (?:a |the )?pull request)\b", messages, re.I):
            activity, phase = "GitHub delivery", "GitHub delivery"
        else:
            activity, phase = "coordination/other", "coordination/other"
        response.subtypes.update(edits)
        if edits and response.flags & test_actions:
            response.flags.add("bundled edit/test")
        response.activity = self.response_label(response, "activity") or activity
        response.phase = self.response_label(response, "phase") or phase
        if not self.response_label(response, "activity") and (
            "unresolved command" in response.flags or not items or (activity == "coordination/other" and any(
                n in {"exec", "exec_command", "apply_patch"} for n in names
            ) and not response.flags)
        ):
            self.enqueue(response, "activity", list(ACTIVITIES))
        if boundary and response.thread != boundary.response.thread and response is not boundary.response:
            # The actual start of a model response is unobserved. Its preceding
            # response or turn start gives a conservative lower bound.
            turn = self.ledger.turns[response.turn]
            earlier = [r.event.time for r in turn.responses if r.event.key < response.event.key]
            lower = max(earlier, default=turn.event.time)
            if lower <= boundary.event.time <= response.event.time:
                self.ambiguous_order.add(response.id)
                if not self.response_label(response, "order"):
                    self.enqueue(response, "order", ["before", "after", "concurrent/uncertain"])

    def classify_chats(self):
        for chat in self.ledger.chats.values():
            if chat.role != "parent":
                chat.purpose = "feature implementation" if any(
                    r.feature.startswith("#") for t in chat.turns for r in t.responses
                ) else "mixed/unknown"
                continue
            texts = [prompt(event) for turn in chat.turns for event in turn.humans]
            combined = "\n".join(texts)
            design = bool(re.search(r"\b(research|architecture|plan|design|compare|specify)\b", combined, re.I))
            glue = bool(re.search(r"\b(debug|merge conflicts?|code review|configure|install|dependencies|dependabot)\b",
                                  combined, re.I))
            edited = any(r.subtypes for t in chat.turns for r in t.responses)
            feature = edited and (any(r.feature.startswith("#") for t in chat.turns for r in t.responses) or
                                  bool(re.search(r"\b(implement|build|prototype)\b", combined, re.I)))
            if feature and (not glue or re.search(r"\bimplement\b", combined, re.I)):
                chat.purpose = "feature implementation"
            elif design and not edited and not glue:
                chat.purpose = "design/research"
            elif glue and not feature:
                chat.purpose = "glue/debugging"
            else:
                self.queue[f"chat:{chat.id}:purpose"] = {
                    "version": 1, "id": f"chat:{chat.id}", "field": "purpose",
                    "candidates": ["design/research", "feature implementation", "glue/debugging", "mixed/unknown"],
                    "source": f"{chat.event.file.name}:{chat.event.line}",
                }
            chat.purpose = self.overrides.get(f"chat:{chat.id}", {}).get("purpose", chat.purpose)

    def enqueue(self, response, field, candidates):
        key = f"{response.id}:{field}"
        evidence = sorted({item.data.get("name", "") for item in response.items if item.data.get("name")})
        self.queue[key] = {
            "version": 1, "id": key, "field": field, "candidates": candidates,
            "source": f"{response.event.file.name}:{response.event.line}",
            "tools": evidence,
        }

    def split(self, response):
        boundary = self.boundaries.get(response.feature)
        if boundary is None:
            return "no invocation"
        if response is boundary.response:
            return "invocation"
        if response.id in self.ambiguous_order:
            return self.response_label(response, "order") or "concurrent/uncertain"
        return "before" if response.event.time < boundary.event.time else "after"

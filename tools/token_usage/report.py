"""Render Markdown views of the normalized token ledger."""
import json
from pathlib import Path
from statistics import median

from analysis import ACTIVITIES, POST_ACTIVITIES
from ledger import totals

FIELDS = ("uncached", "cached", "output")
PARTS = ("before", "invocation", "after", "concurrent/uncertain")
ROLES = ("parent", "delegated", "approval review")


def tokens(rows):
    return totals(tuple(r[field] for field in FIELDS) for r in rows)


def counts(values):
    return " / ".join(f"{n:,}" for n in values)


def shares(values, denominator):
    return " / ".join(f"{n / d:.1%}" if d else "—" for n, d in zip(values, denominator))


def cell(values, denominator):
    return " / ".join(f"{n:,} ({n / d:.1%})" if d else f"{n:,} (—)"
                      for n, d in zip(values, denominator))


def source(row):
    return evidence([(row["source_file"], row["source_line"])])


def evidence(records, limit=5):
    keys = list(dict.fromkeys(map(tuple, records)))
    links = [f"[line {line}](<{Path(path)}:{line}>)" for path, line in keys[:limit]]
    return " ".join(links) + (f" (+{len(keys) - limit})" if len(keys) > limit else "")


def feature_key(name):
    return int(name[1:])


def feature_link(name):
    return f"[{name}](#feature-{name[1:]})"


def chat_link(thread):
    return f"[{thread[:13]}](#chat-{thread})"


def by_split(rows, phase):
    return [r for r in rows if r["split"] == phase]


class Report:
    def __init__(self, db, catalog, repo, selected, filters, warnings, cutoff):
        self.db, self.catalog, self.repo = db, catalog, repo
        self.warnings, self.cutoff, self.filters = warnings, cutoff, filters
        self.chats = {r["id"]: r for r in db.execute("SELECT * FROM chats ORDER BY source_file")}
        self.rows = list(db.execute("SELECT * FROM responses ORDER BY timestamp, source_file, source_line"))
        self.groups = {key: [r for r in self.rows if r["feature"] == key]
                       for key in sorted({r["feature"] for r in self.rows})}
        self.runs = list(db.execute("""
            SELECT runs.*, responses.thread, responses.feature, responses.split
            FROM runs JOIN responses ON responses.id = runs.response
            ORDER BY runs.timestamp, runs.source_file, runs.source_line, runs.id
        """))
        self.polls = list(db.execute("""
            SELECT responses.*, max(polls.run IS NOT NULL AND runs.status != 'attempted') AS test_poll
            FROM polls JOIN responses ON responses.id = polls.response
            LEFT JOIN runs ON runs.id = polls.run GROUP BY responses.id
            ORDER BY responses.timestamp
        """))
        self.features = sorted((key for key in self.groups if key.startswith("#") and
                                (not selected or key in selected) and self.matches(key)), key=feature_key)
        self.tested = [key for key in self.features if self.first_run(key)]
        self.lines = []

    def matches(self, key):
        rows = self.groups[key]
        flags = set().union(*(json.loads(r["flags"]) for r in rows))
        eligible = key in self.catalog or bool(flags & {"test launch", "test attempt"}) or any(
            json.loads(row["subtypes"]) for row in rows
        )
        required = {"failed": "failed", "failed-tests": "test failure", "reruns": "rerun",
                    "polling": "test poll", "delegation": "delegated", "delivery": "GitHub delivery"}
        if any(r["feature"] == key and r["outcome"] == "test failure" for r in self.runs):
            flags.add("test failure")
        return eligible and all(required[f] in flags for f in self.filters)

    def first_run(self, key):
        return next((run for run in self.runs if run["feature"] == key and
                     run["split"] == "invocation" and run["status"] != "attempted"), None)

    def add(self, *lines):
        self.lines.extend(lines)

    def table(self, headings, rows):
        self.add("| " + " | ".join(headings) + " |",
                 "| " + " | ".join("---" for _ in headings) + " |")
        for row in rows:
            self.add("| " + " | ".join(str(v).replace("|", "&#124;").replace("\n", " ") for v in row) + " |")
        self.add("")

    def render(self):
        self.add("# Codex token usage before and after feature tests", "")
        if self.cutoff:
            self.add(f"Trace snapshot before {self.cutoff} UTC.", "")
        if self.filters:
            self.add("Feature filters applied: " + ", ".join(self.filters) + ".", "")
        self.add("Token columns are **uncached input / cached input / output**. Cached input is included "
                 "in each response's total input. The same context can be counted on successive responses.", "")
        self.findings()
        self.feature_table()
        self.cohorts()
        self.post_invocation()
        self.poll_comparison()
        self.chat_summary()
        self.checks()
        self.details()
        return "\n".join(self.lines).rstrip() + "\n"

    def findings(self):
        self.add("## Largest observed drivers", "")
        if not self.tested:
            self.add("No selected feature had an observed test launch.", "")
            return
        cohort = [r for key in self.tested for r in self.groups[key]]
        after = by_split(cohort, "after")
        if not after:
            self.add("The selected features have no responses after their launch responses.", "")
            return
        post = tokens(after)
        self.add(f"- Across the tested cohort (n={len(self.tested)}), responses after the first test-launch "
                 f"response used **{shares(post, tokens(cohort))}** of feature tokens. "
                 "[Feature splits](#feature-splits) · [Cohorts](#cohorts)")
        amounts = {phase: tokens(r for r in after if r["post_activity"] == phase) for phase in POST_ACTIVITIES}
        for index, name in enumerate(("uncached input", "cached input", "output")):
            phase = max(amounts, key=lambda p: amounts[p][index])
            if post[index]:
                amount = amounts[phase][index]
                self.add(f"- The largest post-launch {name} category was **{phase}** "
                         f"at **{amount:,} tokens ({amount / post[index]:.1%})**. "
                         "[Activity breakdown](#post-invocation-activity)")
        approval = tokens(r for r in after if self.chats[r["thread"]]["role"] == "approval review")
        if approval[0]:
            self.add(f"- Approval-review responses used **{approval[0]:,} uncached input tokens** "
                     f"({approval[0] / post[0]:.1%} of post-launch uncached input). "
                     "[Activity breakdown](#post-invocation-activity)")
        groups = self.poll_groups(set(self.tested))
        polls, other = groups["linked test polls"], groups["other responses"]
        if polls and other:
            self.add(f"- The {len(polls)} linked test-poll responses averaged "
                     f"**{sum(tokens(polls)[:2]) / len(polls):,.0f} input tokens** per response. "
                     f"The {len(other)} responses outside the two poll groups averaged "
                     f"**{sum(tokens(other)[:2]) / len(other):,.0f}**. "
                     "Poll reply bytes are measured from the tool output after the response. "
                     "[Polling and log volume](#polling-and-log-volume)")
        after_polls = [r for r in polls if r["split"] == "after"]
        repair = [r for r in after if r["post_activity"] in {"diagnosing failures", "editing fixes"}]
        self.add(f"- Direct test polling accounted for **{shares(tokens(after_polls), post)}** of "
                 f"post-launch tokens. Diagnosing and editing fixes accounted for "
                 f"**{shares(tokens(repair), post)}**. [Activity breakdown](#post-invocation-activity)")
        self.add("")

    def feature_table(self):
        self.add("## Feature splits", "")
        self.add("The boundary is the first observed command requesting a test task or runner. A Gradle "
                 "launch can fail before any assertion runs. A launch blocked before execution is an "
                 "attempt. The invoking response keeps all its tokens, including any bundled edit. "
                 "Responses on other threads with uncertain ordering occupy their own column.", "")
        rows = []
        for key in self.features:
            group = self.groups[key]
            total = tokens(group)
            run = self.first_run(key)
            feature = self.catalog.get(key, {})
            outcome = feature.get("outcome") or "feature outcome unverified"
            if feature.get("pr") and self.repo:
                outcome = f"[{outcome}]({self.repo}/pull/{feature['pr']})"
            if run:
                start = f"{chat_link(run['thread'])} {source(run)}"
                split = [cell(tokens(by_split(group, part)), total) for part in PARTS]
                if totals(tokens(by_split(group, part)) for part in PARTS) != total:
                    raise ValueError(f"{key} does not reconcile to its feature total")
            else:
                attempts = sum(r["feature"] == key for r in self.runs)
                start = f"{attempts} blocked attempt(s)" if attempts else "No observed invocation"
                split = ["N/A"] * len(PARTS)
            rows.append((feature_link(key) + " " + feature.get("name", ""), outcome, len(group),
                         counts(total), *split, start))
        self.table(("Feature", "Outcome", "Responses", "Total", "Before", "At invocation",
                    "After", "Concurrent/uncertain", "Launch thread"), rows)
        self.add("### Attribution outside feature splits", "")
        buckets = [(key, rs) for key, rs in self.groups.items() if key not in self.features]
        self.table(("Bucket", "Responses", "Tokens", "Evidence"),
                   ((key, len(rs), counts(tokens(rs)), self.chat_index(rs)) for key, rs in buckets))

    def cohorts(self):
        self.add("## Cohorts", "")
        tested_rows = [r for key in self.tested for r in self.groups[key]]
        pooled = tokens(tested_rows)
        rows = []
        for part in PARTS:
            fractions = [tuple(n / d if d else None for n, d in zip(
                tokens(by_split(self.groups[key], part)), tokens(self.groups[key])
            )) for key in self.tested]
            typical = []
            for i in range(3):
                values = [x[i] for x in fractions if x[i] is not None]
                typical.append(f"{median(values):.1%}" if values else "—")
            part_tokens = tokens(by_split(tested_rows, part))
            rows.append((part, " / ".join(typical), shares(part_tokens, pooled), counts(part_tokens)))
        self.add(f"Tested features (n={len(self.tested)}): " + (", ".join(map(feature_link, self.tested)) or "none") + ".", "")
        self.table(("Split", "Median per-feature share", "Pooled token share", "Pooled tokens"), rows)
        rows = []
        for name, keys in (("Observed test launch", self.tested), ("No observed test launch",
                            [key for key in self.features if key not in self.tested])):
            group = [r for key in keys for r in self.groups[key]]
            rows.append((name, len(keys), ", ".join(map(feature_link, keys)) or "—", len(group),
                         counts(tokens(group)),
                         counts(tuple(round(median(tokens(self.groups[k])[i] for k in keys))
                                      for i in range(3))) if keys else "—"))
        self.table(("Cohort", "Features", "Included traces", "Responses", "Pooled tokens",
                    "Median tokens per feature"), rows)
        if "#9" in self.features and "#9" not in self.tested and any(
            "test edits" in r["subtypes"] for r in self.groups["#9"]
        ):
            self.add("Issue #9 contains agent test edits. The recorded agent trace has no observed launch. "
                     "[Issue #9 evidence](#feature-9)", "")

    def post_invocation(self):
        self.add("## Post-invocation activity", "")
        after = [r for key in self.tested for r in by_split(self.groups[key], "after")]
        grand = tokens(after)
        self.add("Shares use only responses after the launch. Each response has a primary activity. "
                 "The evidence ledger retains flags for mixed actions. Diagnosis and fix classifications "
                 "use preceding failures and the observed action.", "")
        self.table(("Activity", "Responses", "Tokens and post-launch shares", *ROLES, "Features"),
                   (self.activity_row(phase, after, grand) for phase in POST_ACTIVITIES))

    def activity_row(self, phase, rows, grand):
        group = [r for r in rows if r["post_activity"] == phase]
        features = sorted({r["feature"] for r in group}, key=feature_key)
        return (phase, len(group), cell(tokens(group), grand),
                *(counts(tokens(r for r in group if self.chats[r["thread"]]["role"] == role)) for role in ROLES),
                ", ".join(map(feature_link, features)) or "—")

    def poll_groups(self, keys):
        linked = [r for r in self.polls if r["feature"] in keys and r["test_poll"]]
        other = [r for r in self.polls if r["feature"] in keys and not r["test_poll"]]
        ids = {r["id"] for r in linked + other}
        return {"linked test polls": linked, "other/unlinked polls": other,
                "other responses": [r for r in self.rows if r["feature"] in keys and r["id"] not in ids]}

    def poll_comparison(self):
        self.add("## Polling and log volume", "")
        self.add("One response can issue several polls. The response table counts it once, using the "
                 "linked-test group when any poll belongs to a test run. Output bytes count observed "
                 "substantive text, including redirected logs when the agent reads them. Repeated "
                 "log reads count each visible reply. Empty poll replies have zero substantive bytes.", "")
        replies = self.db.execute("SELECT * FROM poll_calls").fetchall()
        rows = []
        for label, group in self.poll_groups(set(self.features)).items():
            values = tokens(group)
            size = sum(values[:2])
            ids = {r["id"] for r in group}
            sizes = [r["reply_bytes"] for r in replies if r["response"] in ids and r["reply_bytes"] is not None]
            rows.append((label, len(group), f"{size / len(group):,.0f}" if group else "—",
                         f"{values[1] / size:.1%}" if size else "—", counts(values),
                         f"{median(sizes):,.0f}" if sizes else "—", self.chat_index(group)))
        self.table(("Response group", "Responses", "Mean input tokens", "Cached share of input",
                    "Tokens", "Median poll reply bytes (incl. status)", "Chats"), rows)
        self.table(("Feature", "Gradle launches", "Blocked attempts", "Redirected launches",
                    "Status-only poll replies", "Poll replies with text", "Substantive bytes", "Test failures",
                    "Other failures", "Reruns"), (self.gradle_row(key) for key in self.features))
        for chat in self.chats.values():
            if not chat["goal"] or chat["role"] != "parent":
                continue
            group = [r for r in self.polls if r["thread"] == chat["id"]]
            if len({r["feature"] for r in group if r["feature"] in self.features}) < 2:
                continue
            selected = [r for r in group if r["test_poll"]]
            ids = {r["id"] for r in selected}
            sizes = [r["reply_bytes"] for r in replies if r["response"] in ids and r["reply_bytes"] is not None]
            self.add(f"In the multi-feature goal chat, {len(selected)} of {len(group)} process/tool-wait "
                     f"responses were linked to test runs. Their usage was **{counts(tokens(selected))}** "
                     f"out of **{counts(tokens(group))}** for all poll responses. "
                     f"{sum(n < 200 for n in sizes)} of {len(sizes)} linked poll replies had fewer "
                     f"than 200 visible bytes, including tool status text. {chat_link(chat['id'])}", "")

    def gradle_row(self, key):
        attempts = [r for r in self.runs if r["feature"] == key and r["runner"] == "Gradle"]
        runs = [r for r in attempts if r["status"] == "observed"]
        reply_counts = self.db.execute(
            f"SELECT substantive_bytes FROM poll_replies WHERE run IN ({','.join('?' for _ in runs)})",
            tuple(r["id"] for r in runs),
        ).fetchall() if runs else []
        status = sum(r[0] == 0 for r in reply_counts)
        polls = len(reply_counts)
        return (feature_link(key), len(runs), len(attempts) - len(runs), sum(r["redirected"] for r in runs),
                status, polls - status, sum(r["output_bytes"] for r in runs),
                sum(r["outcome"] == "test failure" for r in runs),
                sum(r["outcome"] == "command failure" for r in runs), sum(r["rerun"] for r in runs))

    def chat_index(self, rows, limit=8):
        ids = sorted({r["thread"] for r in rows})
        return ", ".join(map(chat_link, ids[:limit])) + (f" (+{len(ids) - limit})" if len(ids) > limit else "") or "—"

    def chat_summary(self):
        self.add("## Chat and interaction style", "")
        self.add("Purpose and interaction style are measured separately. Explicit goal use is a recorded "
                 "signal. Human turns count turns with visible human messages. The chat cohorts include "
                 "project chats with at least one measured parent response.", "")
        parents = [c for c in self.chats.values() if c["role"] == "parent" and
                   any(r["thread"] == c["id"] for r in self.rows)]
        rows = []
        for purpose in ("design/research", "feature implementation", "glue/debugging", "mixed/unknown"):
            for goal in (True, False):
                chats = [c for c in parents if c["purpose"] == purpose and bool(c["goal"]) == goal]
                ids = {c["id"] for c in chats}
                group = [r for r in self.rows if r["thread"] in ids]
                human = sum(c["human_turns"] for c in chats)
                if chats:
                    rows.append((purpose, "yes" if goal else "no", len(chats), human, len(group),
                                 f"{len(group) / human:.1f}" if human else "—", counts(tokens(group)),
                                 self.chat_index(group)))
        self.table(("Purpose", "Explicit goal", "Chats", "Human turns", "Responses",
                    "Responses per human turn", "Tokens", "Chat evidence"), rows)

    def checks(self):
        self.add("## Ledger and quota", "")
        gap_count = sum(r["measurement"] == "token-count gap" for r in self.rows)
        mismatch = list(self.db.execute("SELECT * FROM reconciliation"))
        self.add(f"Imported {len(self.rows):,} distinct model responses (chats: {len(self.chats):,}). "
                 f"Token-count events filled {gap_count:,} identifiable gaps. "
                 f"{len(mismatch):,} turn totals with a recorded ledger total did not reconcile.", "")
        if mismatch:
            self.table(("Turn", "Recorded", "Measured", "Source"),
                       ((r["turn"], counts(json.loads(r["recorded"])), counts(json.loads(r["measured"])), source(r))
                        for r in mismatch))
        for warning in self.warnings:
            self.add(f"- {warning}")
        if self.warnings:
            self.add("")
        observations = list(self.db.execute("SELECT * FROM quota_observations ORDER BY timestamp"))
        rows = []
        windows = sorted({(r["window"], r["window_minutes"] or 0) for r in observations})
        for name, minutes in windows:
            group = [r for r in observations if r["window"] == name and (r["window_minutes"] or 0) == minutes]
            low = min(group, key=lambda r: r["used_percent"])
            high = max(group, key=lambda r: r["used_percent"])
            rows.append((name, minutes or "—", len(group), len({r["resets_at"] for r in group}),
                         f"{low['used_percent']:g}% {source(low)}", f"{high['used_percent']:g}% {source(high)}"))
        self.add("Quota snapshots are account observations. The sampled minimum and maximum may span multiple "
                 "resets and activity outside these chats. The logs do not identify a conversion from tokens "
                 "to quota or the quota consumed by a feature, test, poll, or cache hit.", "")
        self.table(("Window", "Minutes", "Snapshots", "Reset times", "Observed minimum", "Observed maximum"), rows)

    def details(self):
        self.add("## Feature evidence", "")
        for key in self.features:
            group = self.groups[key]
            catalog = self.catalog.get(key, {})
            self.add(f'<a id="feature-{key[1:]}"></a>', f"### {key} {catalog.get('name', '')}".rstrip(), "")
            if self.repo:
                references = [f"[Issue]({self.repo}/issues/{key[1:]})"]
                if catalog.get("pr"):
                    references.append(f"[PR]({self.repo}/pull/{catalog['pr']})")
                references.extend(f"[{sha}]({self.repo}/commit/{sha})" for sha in catalog.get("commits", []))
                self.add(" · ".join(references), "")
            self.table(("Role", "Responses", "Before", "Invocation", "After", "Uncertain order", "Total"),
                       (self.role_row(role, group) for role in ROLES))
            self.table(("Post-invocation activity", "Responses", "Tokens"),
                       ((phase, len(rows), counts(tokens(rows))) for phase in POST_ACTIVITIES if
                        (rows := [r for r in group if r["split"] == "after" and r["post_activity"] == phase])))
            self.table(("Activity across feature", "Responses", "Tokens"),
                       ((activity, len(rs), counts(tokens(rs))) for activity in ACTIVITIES if
                        (rs := [r for r in group if r["activity"] == activity])))
            edits = [r for r in group if "test edits" in r["subtypes"]]
            initial = sum("initial test edits" in r["subtypes"] for r in edits)
            self.add(f"Production edits appeared in {sum('production edits' in r['subtypes'] for r in group)} "
                     f"responses and test edits in {len(edits)} responses, including {initial} before or at "
                     f"the first launch or in a feature without a launch. " + self.response_evidence(edits), "")
            runs = [r for r in self.runs if r["feature"] == key]
            if runs:
                self.table(("UTC launch", "Last result (UTC)", "Thread", "Task", "Outcome",
                            "Run notes", "Bytes", "Source and results"), (self.run_row(r) for r in runs))
            deliveries = [r for r in group if r["post_activity"] == "GitHub delivery"]
            if deliveries:
                self.table(("GitHub delivery (UTC)", "Thread", "Phase", "Tokens", "Tool or message", "Usage event"),
                           ((r["timestamp"], chat_link(r["thread"]), r["split"], counts(tokens([r])),
                             evidence(json.loads(r["evidence"])["events"], limit=2), source(r))
                            for r in deliveries))
            source_rows = []
            for turn_id in dict.fromkeys(r["turn"] for r in group):
                rs = [r for r in group if r["turn"] == turn_id]
                turn = self.db.execute("SELECT * FROM turns WHERE id = ?", (turn_id,)).fetchone()
                source_rows.append((chat_link(turn["thread"]), source(turn), len(rs),
                                    evidence(json.loads(turn["sources"])),
                                    self.response_evidence(rs), counts(tokens(rs))))
            self.table(("Chat", "Turn", "Responses", "Attribution evidence", "Usage events (first five)", "Tokens"),
                       source_rows)
        self.add("## Chat evidence", "")
        for chat in self.chats.values():
            rows = [r for r in self.rows if r["thread"] == chat["id"]]
            features = sorted({r["feature"] for r in rows})
            amounts = json.loads(chat["visible_bytes"])
            self.add(f'<a id="chat-{chat["id"]}"></a>', f"### {chat['id'][:13]}", "",
                     f"{chat['role'].capitalize()} · {chat['purpose']} · {len(rows)} responses · "
                     f"{chat['human_turns']} human turns · explicit goal {'yes' if chat['goal'] else 'no'} · "
                     f"{counts(tokens(rows))} tokens. {source(chat)}", "",
                     "Linked usage: " + (", ".join(feature_link(key) if key in self.features else key
                                                   for key in features) or "—") + ".", "")
            if amounts:
                self.add("Visible UTF-8 bytes summed from recorded input material: " +
                         ", ".join(f"{key} {value:,}" for key, value in amounts.items()) + ". "
                         "Reference-bearing prompt bytes overlap with prompt counts. These totals describe "
                         "visible material across the trace, without token composition or replayed context.", "")
            report_polls = [r for r in self.polls if r["thread"] == chat["id"]]
            if report_polls:
                self.table(("Poll scope", "Responses", "Tokens", "Events (first five)"),
                           ((label, len(rs), counts(tokens(rs)), self.response_evidence(rs))
                            for label, flag in (("Linked to test", True), ("Other/unlinked", False))
                            if (rs := [r for r in report_polls if bool(r["test_poll"]) == flag])))

    @staticmethod
    def response_evidence(rows):
        return evidence([(r["source_file"], r["source_line"]) for r in rows])

    def role_row(self, role, group):
        rows = [r for r in group if self.chats[r["thread"]]["role"] == role]
        split = [counts(tokens(by_split(rows, part))) for part in PARTS]
        if all(r["split"] == "no invocation" for r in group):
            split = ["N/A"] * len(PARTS)
        return role, len(rows), *split, counts(tokens(rows))

    def run_row(self, r):
        notes = [label for key, label in (("rerun", "rerun"), ("bundled_edit", "bundled edit"),
                 ("redirected", "redirected log"), ("intentional_red", "intentional red (log name)")) if r[key]]
        if r["status"] == "attempted":
            notes.append("attempt only")
        elif r["split"] == "invocation":
            notes.append("first-launch response")
        if r["status_polls"]:
            notes.append(f"{r['status_polls']} status-only polls")
        results = json.loads(r["results"])
        milestones = results if len(results) <= 3 else [*results[:2], results[-1]]
        return (r["timestamp"], r["last_result_at"] or "—", chat_link(r["thread"]),
                f"{r['runner']} {r['task']}", r["outcome"], ", ".join(notes) or "—", r["output_bytes"],
                source(r) + " · " + (evidence(milestones) or "no result"))

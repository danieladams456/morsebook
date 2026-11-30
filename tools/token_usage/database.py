"""Persist the normalized ledger and supporting source references in SQLite."""
import json
import sqlite3

from ledger import payload_text

SCHEMA = """
CREATE TABLE chats (
    id TEXT PRIMARY KEY, role TEXT, purpose TEXT, branch TEXT, commit_hash TEXT, parent TEXT,
    human_turns INTEGER, goal INTEGER, visible_bytes TEXT, source_file TEXT, source_line INTEGER
);
CREATE TABLE turns (
    id TEXT PRIMARY KEY, thread TEXT REFERENCES chats, root_turn TEXT, parent_turn TEXT,
    feature TEXT, completed INTEGER, sources TEXT, source_file TEXT, source_line INTEGER
);
CREATE TABLE responses (
    id TEXT PRIMARY KEY, thread TEXT REFERENCES chats, turn TEXT REFERENCES turns,
    feature TEXT, activity TEXT, post_activity TEXT, split TEXT, subtypes TEXT, flags TEXT,
    uncached INTEGER, cached INTEGER, output INTEGER, measurement TEXT, evidence TEXT,
    timestamp TEXT, source_file TEXT, source_line INTEGER
);
CREATE INDEX responses_by_feature ON responses(feature, split, post_activity);
CREATE INDEX responses_by_chat ON responses(thread, timestamp);
CREATE TABLE runs (
    id INTEGER PRIMARY KEY, response TEXT REFERENCES responses, runner TEXT, task TEXT, status TEXT,
    outcome TEXT, rerun INTEGER, bundled_edit INTEGER, redirected INTEGER, intentional_red INTEGER,
    output_bytes INTEGER, status_polls INTEGER, timestamp TEXT, source_file TEXT, source_line INTEGER,
    results TEXT, last_result_at TEXT
);
CREATE TABLE polls (
    response TEXT REFERENCES responses, kind TEXT, run INTEGER REFERENCES runs, source_line INTEGER
);
CREATE TABLE poll_replies (
    response TEXT REFERENCES responses, run INTEGER REFERENCES runs, substantive_bytes INTEGER,
    source_file TEXT, source_line INTEGER
);
CREATE TABLE poll_calls (
    response TEXT REFERENCES responses, source_line INTEGER, reply_bytes INTEGER,
    result_sources TEXT, PRIMARY KEY (response, source_line)
);
CREATE TABLE reconciliation (
    turn TEXT REFERENCES turns, recorded TEXT, measured TEXT, source_file TEXT, source_line INTEGER
);
CREATE TABLE quota_observations (
    thread TEXT REFERENCES chats, timestamp TEXT, window TEXT, used_percent REAL,
    window_minutes INTEGER, resets_at INTEGER, source_file TEXT, source_line INTEGER
);
"""


def links(events):
    return json.dumps([(str(e.file), e.line) for e in events])


def create(path, analysis):
    ledger = analysis.ledger
    connection = sqlite3.connect(path)
    connection.row_factory = sqlite3.Row
    connection.execute("PRAGMA foreign_keys = ON")
    connection.executescript(SCHEMA)
    with connection:
        connection.executemany(
            "INSERT INTO chats VALUES (?,?,?,?,?,?,?,?,?,?,?)",
            [(c.id, c.role, c.purpose, c.branch, c.commit, c.parent, sum(bool(t.humans) for t in c.turns),
              c.goal, json.dumps(c.bytes, sort_keys=True), str(c.event.file), c.event.line)
             for c in ledger.chats.values()],
        )
        connection.executemany(
            "INSERT INTO turns VALUES (?,?,?,?,?,?,?,?,?)",
            [(t.id, t.thread, t.root, t.parent, t.feature, t.completed, links(t.docs), str(t.event.file), t.event.line)
             for t in ledger.turns.values()],
        )
        connection.executemany(
            "INSERT INTO responses VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            [(r.id, r.thread, r.turn, r.feature, r.activity, r.phase, analysis.split(r),
              json.dumps(sorted(r.subtypes)), json.dumps(sorted(r.flags)), *r.tokens, r.source,
              json.dumps({"labels": r.reasons, "events": json.loads(links(r.items))}), r.event.time,
              str(r.event.file), r.event.line) for r in ledger.responses.values()],
        )
        ids = {id(run): i for i, run in enumerate(analysis.tracker.runs, 1)}
        connection.executemany(
            "INSERT INTO runs VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            [(ids[id(r)], r.response.id, r.runner, r.task, r.status, r.outcome, r.rerun, r.bundled_edit,
              bool(r.logfile), r.intentional_red, r.bytes, r.status_polls, r.event.time,
              str(r.event.file), r.event.line, links(r.results), r.results[-1].time if r.results else "") for r in analysis.tracker.runs],
        )
        connection.executemany(
            "INSERT INTO polls VALUES (?,?,?,?)",
            [(response.id, kind, ids.get(id(run)), e.line)
             for response, e, kind, runs in analysis.tracker.polls for run in (runs or [None])],
        )
        connection.executemany(
            "INSERT INTO poll_replies VALUES (?,?,?,?,?)",
            [(response, ids[id(run)], size, str(event.file), event.line)
             for run in analysis.tracker.runs for response, event, size in run.poll_results],
        )
        for response, event, _, _ in analysis.tracker.polls:
            replies = ledger.tool_results.get((response.thread, event.data.get("call_id")), [])
            size = sum(len(payload_text(e.data.get("output")).encode("utf-8")) for e in replies)
            connection.execute("INSERT INTO poll_calls VALUES (?,?,?,?)",
                               (response.id, event.line, size if replies else None, links(replies)))
        connection.executemany(
            "INSERT INTO reconciliation VALUES (?,?,?,?,?)",
            [(turn, json.dumps(recorded), json.dumps(measured), str(e.file), e.line)
             for turn, e, recorded, measured in ledger.reconciliation],
        )
        for thread, event in ledger.quotas:
            for window in ("primary", "secondary"):
                snapshot = event.data["rate_limits"].get(window)
                if isinstance(snapshot, dict) and isinstance(snapshot.get("used_percent"), (int, float)):
                    connection.execute(
                        "INSERT INTO quota_observations VALUES (?,?,?,?,?,?,?,?)",
                        (thread, event.time, window, snapshot["used_percent"], snapshot.get("window_minutes"),
                         snapshot.get("resets_at"), str(event.file), event.line),
                    )
    return connection

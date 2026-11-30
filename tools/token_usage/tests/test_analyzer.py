import json
import sqlite3
import sys
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from analyze import parser, run
from commands import invocation, shell_segments


def usage(input_tokens, cached, output):
    return {"input_tokens": input_tokens, "cached_input_tokens": cached, "output_tokens": output}


class Rollout:
    def __init__(self, directory, thread, *, branch="main", parent="", root="", role="user"):
        self.file = directory / f"{thread}.jsonl"
        self.events = []
        self.thread = thread
        self.turn = f"{thread}-turn"
        self.root = root or self.turn
        self.cumulative = usage(0, 0, 0)
        source = {"subagent": {"thread_spawn": {"parent_thread_id": parent}}} if parent else "test"
        self.event("session_meta", {"id": thread, "git": {"branch": branch},
                                    "source": source, "thread_source": role}, 0)
        self.event("event_msg", {"type": "task_started", "turn_id": self.turn,
                                 "root_turn_id": self.root,
                                 "turn_attribution": {"parent_turn_id": root}}, 1)

    def event(self, kind, data, seconds):
        self.events.append({"timestamp": f"2026-01-01T00:00:{seconds:02}.000Z", "type": kind, "payload": data})

    def message(self, text, seconds, role="user"):
        self.event("response_item", {"type": "message", "role": role, "content": [{"text": text}]}, seconds)

    def call(self, key, name, value, seconds):
        group = "input" if name == "exec" else "arguments"
        self.event("response_item", {"type": "custom_tool_call" if group == "input" else "function_call",
                                    "name": name, "call_id": key, group: value}, seconds)

    def result(self, key, value, seconds):
        self.event("response_item", {"type": "custom_tool_call_output",
                                    "call_id": key, "output": value}, seconds)

    def increment(self):
        last = usage(100, 70, 10)
        self.cumulative = {k: v + last[k] for k, v in self.cumulative.items()}
        return last

    def response(self, response_id, seconds):
        record = {"response_id": response_id, "turn_id": self.turn, "thread_id": self.thread,
                  "usage": self.increment(), "turn_token_usage": self.cumulative}
        self.event("token_usage_record", record, seconds)
        return record

    def save(self):
        self.file.write_text("".join(json.dumps(event) + "\n" for event in self.events), encoding="utf-8")


class AnalyzerTest(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.sessions = self.root / "sessions"
        self.sessions.mkdir()

    def compile(self, *extra):
        args = parser().parse_args(["--sessions", str(self.sessions), "--all-projects",
                                    "--project", "example/project", "--out", str(self.root / "result"), *extra])
        path, report, queue = run(args)
        db = sqlite3.connect(path)
        db.row_factory = sqlite3.Row
        self.addCleanup(db.close)
        return db, report.read_text(encoding="utf-8"), queue

    def test_redirected_run_repair_and_delivery(self):
        t = Rollout(self.sessions, "chat")
        t.message("Implement issue #1", 2)
        t.call("assemble", "exec_command", {"cmd": "./gradlew assembleDebug assembleDebugAndroidTest"}, 3)
        t.response("before", 3)
        t.result("assemble", {"text": '{"exit_code":0,"output":"BUILD SUCCESSFUL"}'}, 4)
        t.call("red", "exec", '''
            store("gate", "./gradlew :app:testDebugUnitTest")
            text(await tools.apply_patch("*** Add File: app/src/test/NewTest.kt"))
            text(await tools.exec_command({cmd:load("gate") + " > /tmp/red.log 2>&1"}))
            ''', 5)
        t.response("invocation", 5)
        t.result("red", "Script running with cell ID g2:4", 6)
        t.call("cell", "wait", {"cell_id": "g2:4"}, 7)
        t.response("cell-wait", 7)
        t.result("cell", '{"session_id":62,"output":""}', 8)
        t.call("process", "write_stdin", {"session_id": 62, "chars": ""}, 9)
        t.response("process-wait", 9)
        t.result("process", '{"exit_code":1,"output":""}', 10)
        t.call("tail", "exec_command", {"cmd": "tail -30 /tmp/red.log"}, 11)
        t.response("read-results", 11)
        t.result("tail", '{"exit_code":0,"output":"There were failing tests"}', 12)
        t.call("read", "exec_command", {"cmd": "cat app/src/main/Feature.kt"}, 13)
        t.response("diagnose", 13)
        t.call("patch", "apply_patch", {"patch": "*** Update File: app/src/main/Feature.kt"}, 14)
        t.response("repair", 14)
        t.call("green", "exec", 'text(await tools.exec_command({cmd:load("gate")}))', 15)
        t.response("rerun", 15)
        t.result("green", '{"exit_code":0,"output":"BUILD SUCCESSFUL"}', 16)
        t.call("deliver", "exec_command", {"cmd": "gh pr create --title Feature"}, 17)
        t.response("deliver", 17)
        t.save()
        db, report, _ = self.compile("--filter", "failed-tests", "--filter", "reruns",
                                     "--filter", "polling", "--filter", "delivery")
        self.assertEqual([tuple(r) for r in db.execute(
            "SELECT outcome, rerun, bundled_edit, status_polls FROM runs ORDER BY id")],
            [("test failure", 0, 1, 2), ("passed", 1, 0, 0)])
        responses = {r["id"]: r for r in db.execute("SELECT * FROM responses")}
        self.assertEqual(responses["before"]["split"], "before")
        self.assertEqual(responses["invocation"]["split"], "invocation")
        self.assertEqual(responses["repair"]["post_activity"], "editing fixes")
        self.assertEqual(responses["diagnose"]["post_activity"], "diagnosing failures")
        self.assertEqual(responses["read-results"]["post_activity"], "waiting or reading results")
        self.assertEqual(responses["deliver"]["post_activity"], "GitHub delivery")
        self.assertEqual(db.execute("SELECT sum(uncached), sum(cached), sum(output) FROM responses").fetchone()[:],
                         (270, 630, 90))
        self.assertIn("intentional red (log name)", report)
        self.assertIn("Tested features (n=1)", report)

    def test_issue_9_edit_and_quoted_command_do_not_start_test(self):
        t = Rollout(self.sessions, "chat", branch="codex/issue-8-chapter-status")
        t.message("Implement issue #9 only. I will run the tests.", 2)
        t.call("patch", "apply_patch", {"patch": "*** Add File: app/src/test/NewTest.kt"}, 3)
        t.response("patch", 3)
        t.call("describe", "exec_command", {"cmd": "cat > /tmp/pr.md <<'EOF'\n./gradlew test\nEOF"}, 4)
        t.response("describe", 4)
        t.message("Run ./gradlew test.", 5, role="assistant")
        t.response("quote", 5)
        t.save()
        db, report, _ = self.compile()
        self.assertEqual(db.execute("SELECT count(*) FROM runs").fetchone()[0], 0)
        self.assertEqual(db.execute("SELECT DISTINCT feature, split FROM responses").fetchone()[:],
                         ("#9", "no invocation"))
        self.assertIn("test edits in 1 responses", report)

    def test_delegated_launch_attempt_and_unrelated_poll(self):
        t = Rollout(self.sessions, "parent")
        t.message("Implement issue #7", 2)
        t.call("start", "exec_command", {"cmd": "sleep 40"}, 3)
        t.response("setup", 3)
        t.result("start", '{"session_id":42,"output":""}', 4)
        t.call("wait", "write_stdin", {"session_id": 42}, 10)
        t.response("unrelated-poll", 10)
        t.result("wait", '{"session_id":42,"output":""}', 11)
        t.save()
        child = Rollout(self.sessions, "worker", parent="parent", root=t.turn, role="subagent")
        child.call("blocked", "exec_command", {"cmd": "./gradlew test"}, 5)
        child.response("blocked", 5)
        child.result("blocked", "Approval denied by sandbox", 6)
        child.call("go", "exec_command", {"cmd": "./gradlew test"}, 8)
        child.response("worker-launch", 8)
        child.result("go", '{"exit_code":0,"output":"BUILD SUCCESSFUL"}', 9)
        child.save()
        db, _, queue = self.compile("--filter", "delegation")
        self.assertEqual([tuple(r) for r in db.execute(
            "SELECT r.status, s.split, s.feature FROM runs r JOIN responses s ON s.id = r.response ORDER BY r.id")],
            [("attempted", "before", "#7"), ("observed", "invocation", "#7")])
        self.assertEqual(db.execute("SELECT run FROM polls").fetchone()[0], None)
        self.assertEqual(db.execute("SELECT split FROM responses WHERE id = 'unrelated-poll'").fetchone()[0],
                         "concurrent/uncertain")
        labels = [json.loads(line) for line in queue.read_text(encoding="utf-8").splitlines()]
        candidate = next(label for label in labels if label["field"] == "order")
        override = self.root / "override.jsonl"
        override.write_text(json.dumps({"version": 1, "id": candidate["id"], "order": "after"}), encoding="utf-8")
        revised, _, _ = self.compile("--overrides", str(override))
        row = revised.execute("SELECT split, cached FROM responses WHERE id = 'unrelated-poll'").fetchone()
        self.assertEqual(tuple(row), ("after", 70))

    def test_dedup_and_identifiable_gap(self):
        t = Rollout(self.sessions, "chat")
        t.message("Implement issue #1", 2)
        t.message("Exploring", 3, role="assistant")
        entry = t.response("one", 3)
        t.event("token_usage_record", entry, 3)
        t.event("event_msg", {"type": "token_count", "info": {
            "last_token_usage": entry["usage"], "total_token_usage": t.cumulative}}, 4)
        t.message("Working", 5, role="assistant")
        last = t.increment()
        count = {"type": "token_count", "info": {"last_token_usage": last, "total_token_usage": t.cumulative}}
        t.event("event_msg", count, 6)
        t.event("event_msg", count, 7)
        t.message("Done", 8, role="assistant")
        t.response("three", 8)
        t.save()
        db, _, _ = self.compile()
        self.assertEqual(db.execute("SELECT count(*), sum(cached) FROM responses").fetchone()[:], (3, 210))
        self.assertEqual(db.execute("SELECT count(*) FROM reconciliation").fetchone()[0], 0)
        self.assertEqual(db.execute("SELECT count(*) FROM responses WHERE measurement = 'token-count gap'").fetchone()[0], 1)

    def test_shell_commands_distinguish_execution_from_mentions(self):
        for command in ("echo './gradlew test'", "rg 'pytest' tests", "git diff --check",
                        "./gradlew assembleDebugAndroidTest", "./gradlew test --dry-run",
                        "./gradlew build -x test", "npm install test", "pytest --collect-only"):
            with self.subTest(command=command):
                self.assertFalse(any(invocation(part) for part in shell_segments(command)))
        for command in ("JAVA_HOME=/tmp/jdk ./gradlew assembleDebug :app:testDebugUnitTest > a.log",
                        "python3 -m unittest discover", "maestro test .maestro", "npm run test:unit"):
            with self.subTest(command=command):
                self.assertTrue(any(invocation(part) for part in shell_segments(command)))


if __name__ == "__main__":
    unittest.main()

# Codex token usage analysis

Run from the repository root with Python 3.10 or later. The analyzer reads local Codex JSONL rollouts and uses the Python standard library.

```sh
python3 tools/token_usage/analyze.py
```

The command writes three files to the ignored `build/token-usage/` directory.

- `report.md` contains feature splits, cohort comparisons, post-launch activities, run and delivery timelines, chat breakdowns, and links to the source events.
- `usage.sqlite3` contains one row per measured response and joins to chats, turns, runs, poll replies, and quota observations. The source file and line columns point into the original rollouts.
- `review.jsonl` contains ambiguous decisions with stable IDs, candidate labels, tool names, and source positions. It omits raw prompts and tool output.

Reproduce the issue #22 analysis from the same historical snapshot with:

```sh
python3 tools/token_usage/analyze.py --before 2026-11-29T20:39:05Z
```

Use `--sessions` for another rollout directory or a single file and `--out` for another output directory. Repeat `--issue N` to select features or repeat `--filter` to require any combination of `failed` (failed test command), `failed-tests` (visible assertion or test failure), `reruns`, `polling` (linked test polling), `delegation`, and `delivery`. These filters preserve each included feature's full totals. The chat view retains the project corpus.

The default project scope is Morsebook. For another project, pass `--project OWNER/REPO` and, optionally, a `--catalog` JSON file shaped like [features.json](features.json). `--all-projects` skips project filtering. Issue numbers are project-relative, so use that switch with a single project's logs or with fixtures.

## Attribution and measurements

- Each distinct `token_usage_record.usage` measures one model response. Uncached input is total input minus cached input. The analyzer compares the sums against recorded turn totals. A token-count snapshot can supply missing usage when its cumulative delta and generated trace items identify the missing response.
- The first observed test command sets the feature boundary across the parent and linked agents. An approval or environment block before launch is an attempt. A launched command that fails during configuration still requests a test run, while the distinction between command failure and test failure is visible in the timeline. A build can qualify when its lifecycle includes a test gate. Android assembly alone leaves the boundary unset.
- The report counts each response once. Its primary activity describes its observed action, with flags and edit subtypes preserving related actions. A rerun repeats the same runner and normalized task set. Scope changes can lead to another test invocation with a different task set.
- Timelines use observed timestamps. Different threads can have overlapping response intervals with indeterminate ordering. Shared setup and issue attribution outside supported evidence have their own buckets. GitHub Actions and human-run tests enter the analysis only to the extent that the agent rollout records relevant events.
- The command parser statically decodes common shell and tool-wrapper forms, including literal string concatenation and literal values passed through `store` and `load`. Dynamic scripts, missing results, and unfamiliar runners can leave an invocation or its result unresolved. The parser never executes a recorded command. Mixed shell calls can include non-test text alongside test results.
- Visible UTF-8 bytes describe input material that appears in a trace. The ledger measures total response context, and the account-level quota snapshots cannot quantify feature-level quota use or establish how the quota weights cached tokens.

## Review ambiguous classifications

Copy an ID from the review queue and save a versioned label in a new JSONL file. For example:

```json
{"version":1,"id":"resp_example:activity","activity":"failure repair","phase":"diagnosing failures"}
```

Use the queue's ID and relevant field for feature, activity, order, or chat purpose. A plain response ID also accepts multiple fields in one record. Use `turn:<id>` to label a turn's feature. Use `range:<thread-id>:<name>` with inclusive `lines` to label a reviewed response range in a multi-issue chat. The bundled [reviewed ranges](reviewed.jsonl) record the evidence behind the historical attribution decisions. Run with `--no-reviewed-labels` to see the deterministic baseline.

```sh
python3 tools/token_usage/analyze.py --overrides /path/to/labels.jsonl
python3 -m unittest discover -s tools/token_usage/tests -v
```

Overrides change attribution or classification while retaining measured usage. Keep the report, database, and queue local if they contain evidence from private traces.

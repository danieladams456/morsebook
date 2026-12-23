"""Validate, publish and promote immutable offline catalogs."""

import argparse
import base64
from datetime import date, datetime, UTC
import hashlib
import json
import os
from pathlib import Path
import subprocess
import zlib

import manifest

BUILD = Path(__file__).resolve().parent / "build"
FILES = ("catalog.pb.gz", "manifest.json", "standardebooks.pb.gz")
BRANCH = "automation/catalog-update"
ROOT = f"repos/{manifest.REPO}"
BOT = "morsebook-catalog-publication[bot]"
PIN = Path("catalog/manifest.json")
TRACKED = (str(PIN), "tools/catalog/standardebooks.pb.gz")


def due(day):
    # The Monday cron may run late. Use whole UTC weeks across year boundaries.
    return (day - date(2026, 12, 21)).days // 7 % 2 == 0


def api(path, method="GET", **body):
    command = ["gh", "api", f"{ROOT}/{path}", "--method", method]
    if body:
        command.extend(["--input", "-"])
    return json.loads(subprocess.check_output(command, input=json.dumps(body).encode() if body else None))


def next_version(day, tags):
    sequence = 1
    while f"catalog-{day}.{sequence}" in tags:
        sequence += 1
    return f"{day}.{sequence}"


def version():
    day = datetime.now(UTC).strftime("%Y.%m.%d")
    tags = {item["ref"].removeprefix("refs/tags/") for item in api(f"git/matching-refs/tags/catalog-{day}.")}
    return next_version(day, tags)


def check_baseline(pin, baseline, allow_removals):
    manifest.validate(pin)
    manifest.validate(baseline)
    for provider, old in baseline["providers"].items():
        if pin["providers"][provider] * 100 < old * 99 and not allow_removals:
            raise ValueError(f"{provider} declined by more than 1%")


def verify(directory, allow_removals):
    pin = json.loads((directory / "manifest.json").read_text())
    check_baseline(pin, json.loads(PIN.read_text()), allow_removals)
    asset = directory / "catalog.pb.gz"
    if asset.stat().st_size != pin["compressedBytes"] or manifest.digest(asset) != pin["sha256"]:
        raise ValueError("Catalog bytes differ from manifest")
    for name in ("catalog.pb.gz", "standardebooks.pb.gz"):
        # GZIPInputStream can accept concatenated members and trailing junk.
        stream = zlib.decompressobj(wbits=31)
        with (directory / name).open("rb") as source:
            while block := source.read(65536):
                stream.decompress(block)
        if not stream.eof or stream.unused_data:
            raise ValueError(f"Expected one complete gzip stream in {name}")
    hashes = {name: manifest.digest(directory / name) for name in FILES}
    fingerprint = hashlib.sha256(json.dumps(hashes, sort_keys=True).encode()).hexdigest()
    return pin, hashes, fingerprint


def proposal():
    owner = manifest.REPO.split("/")[0]
    pulls = api(f"pulls?base=main&head={owner}:{BRANCH}&state=all&sort=created&direction=desc&per_page=1")
    branch = next((r["object"]["sha"] for r in api(f"git/matching-refs/heads/{BRANCH}")
                   if r["ref"] == f"refs/heads/{BRANCH}"), None)
    if not pulls:
        if branch:
            raise RuntimeError("Unrecognized promotion branch")
        return None
    pr = pulls[0]
    head = pr["head"]["sha"]
    if (pr["user"]["login"] != BOT or pr["head"]["repo"]["full_name"] != manifest.REPO
            or (branch != head and (branch or pr["state"] == "open"))):
        raise RuntimeError("Unexpected promotion author or branch head")
    number = pr["number"]
    if branch:
        commits = api(f"pulls/{number}/commits?per_page=100")
        files = api(f"pulls/{number}/files?per_page=100")
        if (not commits or commits[-1]["sha"] != head
                or any((c["author"] or {}).get("login") != BOT or not c["commit"]["verification"]["verified"]
                       for c in commits)
                or not files or any(f["filename"] not in TRACKED or f["status"] not in ("modified", "added")
                                    for f in files)):
            raise RuntimeError("Unexpected promotion edits. Inspect the branch before retrying")
    # Read the proposed pin as data only. Never use it as the refresh baseline.
    content = api(f"contents/{PIN}?ref={head}")["content"]
    digest = manifest.validate(json.loads(base64.b64decode(content)))["sha256"]
    return dict(number=number, head=head, branch=branch, digest=digest,
                body=pr["body"] or "", title=pr["title"],
                open=pr["state"] == "open", merged=bool(pr["merged_at"]))


def decision(digest, current, previous, scheduled):
    pending = previous and previous["open"]
    if digest == current:
        return "obsolete" if pending and previous["digest"] != digest else "unchanged"
    if previous and digest == previous["digest"]:
        if pending:
            return "pending"
        if scheduled and not previous["merged"]:
            return "rejected"
    return "publish"


def fingerprint_state(previous):
    return hashlib.sha256(json.dumps(previous, sort_keys=True).encode()).hexdigest()


def check_main(sha):
    if api("git/ref/heads/main")["object"]["sha"] != sha:
        raise RuntimeError("main changed. Rebuild from the new commit")


def check_state(sha, previous):
    check_main(sha)
    if previous != proposal():
        raise RuntimeError("Promotion changed. Rebuild before writing")


def comparison(current, pin):
    def metrics(p):
        return (p["entries"], p["editions"], p["providers"]["gutenberg"],
                p["providers"]["standardEbooks"], p["compressedBytes"])
    labels = ("Works", "Editions", "Gutenberg", "Standard Ebooks", "Compressed bytes")
    rows = ["| Metric | Current main | Proposed | Change |", "|---|---:|---:|---:|"]
    for label, old, new in zip(labels, metrics(current), metrics(pin)):
        rows.append(f"| {label} | {old:,} | {new:,} | {new - old:+,} |")
    return "\n".join(rows)


def retire_branch(head):
    # Only delete a completed PR's exact head. The REST delete-ref endpoint lacks a lease.
    ref = f"refs/heads/{BRANCH}"
    subprocess.run(["git", "-c", "credential.helper=", "-c", "credential.helper=!gh auth git-credential",
                    "push", f"--force-with-lease={ref}:{head}", f"https://github.com/{manifest.REPO}.git",
                    f":{ref}"], check=True)


def publish(directory, sha, run, override, expected, expected_state, scheduled):
    pin, hashes, fingerprint = verify(directory, override)
    if fingerprint != expected:
        raise ValueError("Validated release files changed")
    current = json.loads(PIN.read_text())
    previous = proposal()
    if fingerprint_state(previous) != expected_state:
        raise RuntimeError("Promotion changed during validation")
    action = decision(pin["sha256"], current["sha256"], previous, scheduled)
    check_main(sha)
    if action == "obsolete":
        number = previous["number"]
        message = f"Refresh returned to the main catalog in [this run]({run}). Do not merge this proposal."
        print(message)
        if not previous["title"].startswith("Obsolete catalog proposal"):
            api(f"pulls/{number}", "PATCH", title="Obsolete catalog proposal — review before merging",
                body=message + "\n\n" + previous["body"])
        return
    if action != "publish":
        return
    pending = previous and previous["open"]
    tag = "catalog-" + pin["version"]
    if any(ref["ref"] == f"refs/tags/{tag}" for ref in api(f"git/matching-refs/tags/{tag}")):
        raise RuntimeError(f"Tag collision: {tag}")
    notes = (f"Validated at {sha} in [Actions]({run}). Removal override **{override}**.\n\n"
             f"{pin['entries']:,} works, {pin['editions']:,} editions "
             f"({pin['providers']['gutenberg']:,} Gutenberg, "
             f"{pin['providers']['standardEbooks']:,} Standard Ebooks). "
             f"{pin['compressedBytes']:,} compressed bytes.\n\nSHA-256 `{pin['sha256']}`")
    draft = api("releases", "POST", tag_name=tag, target_commitish=sha, name=tag,
                body=notes, draft=True, make_latest="false")
    endpoint = f"releases/{draft['id']}"
    for name in FILES:
        subprocess.run(["gh", "api", draft["upload_url"].split("{")[0] + "?name=" + name,
                        "--method", "POST", "-H", "Content-Type: application/octet-stream",
                        "--input", str(directory / name), "--silent"], check=True)
    assets = api(endpoint + "/assets")
    if len(assets) != len(FILES) or {a["name"]: a["digest"] for a in assets} != {
            name: "sha256:" + digest for name, digest in hashes.items()}:
        raise ValueError("Draft assets differ from tested files")
    check_state(sha, previous)
    # Creating a ref fails atomically on collision. Never retarget an existing tag.
    api("git/refs", "POST", ref=f"refs/tags/{tag}", sha=sha)
    release = api(endpoint, "PATCH", draft=False, make_latest="false")
    print("Published", release["html_url"], flush=True)
    check_state(sha, previous)
    tree = []
    for path in TRACKED:
        content = base64.b64encode((directory / Path(path).name).read_bytes()).decode()
        blob = api("git/blobs", "POST", encoding="base64", content=content)
        tree.append(dict(path=path, type="blob", mode="100644", sha=blob["sha"]))
    parent = previous["head"] if pending else sha
    base = api(f"git/commits/{parent}")["tree"]["sha"]
    updated = api("git/trees", "POST", base_tree=base, tree=tree)
    title = f"Promote catalog {pin['version']}"
    commit = api("git/commits", "POST", message=title, tree=updated["sha"], parents=[parent])
    check_state(sha, previous)
    body = f"[Catalog release]({release['html_url']}) · {notes}\n\n{comparison(current, pin)}"
    if pending:
        api(f"git/refs/heads/{BRANCH}", "PATCH", sha=commit["sha"], force=False)
        number = previous["number"]
        pr = api(f"pulls/{number}")
        if pr["state"] != "open" or pr["head"]["sha"] != commit["sha"]:
            raise RuntimeError("Promotion changed during update. Review the published release")
        result = api(f"pulls/{number}", "PATCH", title=title, body=body)
    else:
        if previous and previous["branch"]:
            retire_branch(previous["branch"])
        api("git/refs", "POST", ref=f"refs/heads/{BRANCH}", sha=commit["sha"])
        result = api("pulls", "POST", title=title, base="main", head=BRANCH, body=body)
    print(result["html_url"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["due", "version", "verify", "publish"])
    args = parser.parse_args()
    scheduled = os.environ.get("GITHUB_EVENT_NAME") == "schedule"
    override = not scheduled and os.environ.get("ALLOW_REMOVALS") == "true"
    if args.action == "due":
        print("true" if not scheduled or due(datetime.now(UTC).date()) else "false")
    elif args.action == "version":
        print(version())
    elif args.action == "verify":
        # Only the read-only validation job has generated Python protobuf bindings.
        from build import verify_snapshot
        verify_snapshot(BUILD / "standardebooks.pb.gz", BUILD / "catalog.pb.gz")
        pin, _, fingerprint = verify(BUILD, override)
        previous = proposal()
        action = decision(pin["sha256"], json.loads(PIN.read_text())["sha256"], previous, scheduled)
        print(f"action={action}")
        print(f"fingerprint={fingerprint}")
        print(f"state={fingerprint_state(previous)}")
    else:
        run = f"https://github.com/{manifest.REPO}/actions/runs/{os.environ['GITHUB_RUN_ID']}"
        publish(BUILD, os.environ["GITHUB_SHA"], run, override, os.environ["FINGERPRINT"],
                os.environ["PROPOSAL_STATE"], scheduled)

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


def promotion_head(main):
    refs = api(f"git/matching-refs/heads/{BRANCH}")
    head = next((r["object"]["sha"] for r in refs if r["ref"] == f"refs/heads/{BRANCH}"), None)
    if not head:
        return None

    # Only replace a single signed data commit based on main (possibly already merged).
    commit = api(f"commits/{head}")
    if ((commit["author"] or {}).get("login") != BOT or not commit["commit"]["verification"]["verified"]
            or len(commit["parents"]) != 1 or not commit["files"]
            or any(f["filename"] not in TRACKED or f["status"] not in ("modified", "added")
                   for f in commit["files"])
            or api(f"compare/{main}...{head}")["ahead_by"] > 1):
        raise RuntimeError("Unexpected promotion edits. Inspect the branch before retrying")
    return head


def check_main(sha):
    if api("git/ref/heads/main")["object"]["sha"] != sha:
        raise RuntimeError("main changed. Rebuild from the new commit")


def comparison(current, pin):
    def metrics(p):
        return (p["entries"], p["editions"], p["providers"]["gutenberg"],
                p["providers"]["standardEbooks"], p["compressedBytes"])
    labels = ("Works", "Editions", "Gutenberg", "Standard Ebooks", "Compressed bytes")
    rows = ["| Metric | Current main | Proposed | Change |", "|---|---:|---:|---:|"]
    for label, old, new in zip(labels, metrics(current), metrics(pin)):
        rows.append(f"| {label} | {old:,} | {new:,} | {new - old:+,} |")
    return "\n".join(rows)


def update_branch(main, expected, new=""):
    ref = f"refs/heads/{BRANCH}"
    remote = f"https://github.com/{manifest.REPO}.git"
    git = ["git", "-c", "credential.helper=", "-c", "credential.helper=!gh auth git-credential"]
    if new:
        # The signed commit was created by the App on GitHub.
        subprocess.run([*git, "fetch", "--no-tags", remote, new], check=True)
    check_main(main)
    subprocess.run([*git, "push", f"--force-with-lease={ref}:{expected or ''}", remote, f"{new}:{ref}"],
                   check=True)


def update_pr(head, title, body):
    owner = manifest.REPO.split("/")[0]
    pulls = api(f"pulls?base=main&head={owner}:{BRANCH}&state=open")
    if not pulls:
        return api("pulls", "POST", title=title, base="main", head=BRANCH, body=body)
    pr = pulls[0]
    if (pr["user"]["login"] != BOT or pr["head"]["repo"]["full_name"] != manifest.REPO
            or pr["head"]["sha"] != head):
        raise RuntimeError("Unexpected promotion PR. Review the published release")
    return api(f"pulls/{pr['number']}", "PATCH", title=title, body=body)


def publish(directory, sha, run, override, expected):
    pin, hashes, fingerprint = verify(directory, override)
    if fingerprint != expected:
        raise ValueError("Validated release files changed")
    current = json.loads(PIN.read_text())
    check_main(sha)
    head = promotion_head(sha)
    if pin["sha256"] == current["sha256"]:
        if head:
            update_branch(sha, head)
        return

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
    check_main(sha)
    # Creating a ref fails atomically on collision. Never retarget an existing tag.
    api("git/refs", "POST", ref=f"refs/tags/{tag}", sha=sha)
    release = api(endpoint, "PATCH", draft=False, make_latest="false")
    print("Published", release["html_url"], flush=True)
    check_main(sha)
    tree = []
    for path in TRACKED:
        content = base64.b64encode((directory / Path(path).name).read_bytes()).decode()
        blob = api("git/blobs", "POST", encoding="base64", content=content)
        tree.append(dict(path=path, type="blob", mode="100644", sha=blob["sha"]))
    base = api(f"git/commits/{sha}")["tree"]["sha"]
    updated = api("git/trees", "POST", base_tree=base, tree=tree)
    title = f"Promote catalog {pin['version']}"
    commit = api("git/commits", "POST", message=title, tree=updated["sha"], parents=[sha])
    update_branch(sha, head, commit["sha"])
    body = f"[Catalog release]({release['html_url']}) · {notes}\n\n{comparison(current, pin)}"
    result = update_pr(commit["sha"], title, body)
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
        changed = pin["sha256"] != json.loads(PIN.read_text())["sha256"]
        print("action=publish" if changed else "action=unchanged")
        print(f"fingerprint={fingerprint}")
    else:
        run = f"https://github.com/{manifest.REPO}/actions/runs/{os.environ['GITHUB_RUN_ID']}"
        publish(BUILD, os.environ["GITHUB_SHA"], run, override, os.environ["FINGERPRINT"])

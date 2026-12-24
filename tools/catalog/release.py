"""Validate, publish and promote immutable offline catalogs."""

import argparse
import base64
from datetime import date, datetime, UTC
import gzip
import hashlib
import json
import os
import re
from pathlib import Path
import subprocess
import sys
import tempfile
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


def stream_digest(path):
    with gzip.open(path) as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def verify(directory, override):
    pin = manifest.validate(json.loads((directory / "manifest.json").read_text()))
    manifest.validate(json.loads(PIN.read_text()))
    asset = directory / "catalog.pb.gz"
    manifest.verify_files(pin, asset, directory / "standardebooks.pb.gz")
    hashes = {name: manifest.digest(directory / name) for name in FILES}
    decision = (directory / "decision.json").read_bytes()
    fingerprint = hashlib.sha256(json.dumps([hashes, override], sort_keys=True).encode() + decision).hexdigest()
    return pin, hashes, fingerprint


def editions(asset):
    import catalog
    from morsebook.v1.book_pb2 import CatalogEntry, PROJECT_GUTENBERG

    result = {}
    for entry in catalog.read_records(asset, CatalogEntry):
        for book in entry.editions:
            if book.source.type == PROJECT_GUTENBERG:
                provider = "Gutenberg"
                link = "https://www.gutenberg.org/ebooks/" + book.source.external_id
            elif book.source.type == catalog.STANDARD_EBOOKS:
                provider = "Standard Ebooks"
                link = book.source.external_id
            else:
                raise ValueError("Unknown provider")
            key = (provider, book.id)
            if key in result:
                raise ValueError(f"Duplicate edition {key}")
            result[key] = dict(provider=provider, id=book.id, title=book.title,
                               author=", ".join(book.authors), source=link)
    return result


def report(directory, previous, candidate, override):
    removed = [previous[key] for key in sorted(previous.keys() - candidate.keys())]
    gutenberg = sum(row["provider"] == "Gutenberg" for row in removed)
    standard = len(removed) - gutenberg
    summary = (f"Removed {gutenberg} Gutenberg and {standard} Standard Ebooks editions. "
               f"Removal override **{override}**.")
    details = summary
    if removed:
        (directory / "removals.json").write_text(json.dumps(removed, indent=2, ensure_ascii=False))
        details += " Download the catalog-removals artifact for the full report."
    if path := os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(path, "a") as output:
            print(details, file=output)
    else:
        print(details, file=sys.stderr)
    if not override and (gutenberg > 100 or standard):
        raise ValueError("Review catalog removals before dispatching with allow_removals=true")
    return summary


def validate_candidate(directory, baseline, override):
    from build import verify_snapshot

    for name in ("removals.json", "decision.json"):
        (directory / name).unlink(missing_ok=True)

    asset = directory / "catalog.pb.gz"
    snapshot = directory / "standardebooks.pb.gz"
    current = manifest.validate(json.loads(PIN.read_text()))
    manifest.verify_files(current, baseline, Path(TRACKED[1]))
    verify_snapshot(Path(TRACKED[1]), baseline)
    verify_snapshot(snapshot, asset)
    summary = report(directory, editions(baseline), editions(asset), override)
    changed = stream_digest(baseline) != stream_digest(asset)
    (directory / "decision.json").write_text(json.dumps(dict(changed=changed, summary=summary)))
    _, _, fingerprint = verify(directory, override)
    return changed, fingerprint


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


def valid_assets(assets, directory, hashes):
    return len(assets) == len(FILES) and {a["name"]: (a["digest"], a["size"]) for a in assets} == {
        name: ("sha256:" + digest, (directory / name).stat().st_size) for name, digest in hashes.items()}


def download(asset, destination):
    with destination.open("wb") as output:
        subprocess.run(["gh", "api", f"{ROOT}/releases/assets/{asset['id']}",
                        "-H", "Accept: application/octet-stream"], stdout=output, check=True)


def verify_pending(release, work, candidate, digest, snapshot):
    assets = release["assets"]
    by_name = {a["name"]: a for a in assets}
    if len(assets) != len(FILES) or set(by_name) != set(FILES):
        raise ValueError("Unexpected asset names")
    download(by_name[FILES[1]], work / FILES[1])
    pin = manifest.validate(json.loads((work / FILES[1]).read_text()))
    if release["tag_name"] != "catalog-" + pin["version"]:
        raise ValueError("Manifest version differs from tag")
    if any(pin[key] != candidate[key] for key in ("entries", "editions", "providers")):
        return None
    for name in (FILES[0], FILES[2]):
        download(by_name[name], work / name)
    hashes = {name: manifest.digest(work / name) for name in FILES}
    if not valid_assets(assets, work, hashes):
        raise ValueError("Pending release asset integrity mismatch")
    manifest.verify_files(pin, work / FILES[0], work / FILES[2])
    if stream_digest(work / FILES[0]) == digest and stream_digest(work / FILES[2]) == snapshot:
        return pin
    return None


def matching_release(directory, work, candidate):
    current = tuple(map(int, json.loads(PIN.read_text())["version"].split(".")))
    digest = stream_digest(directory / FILES[0])
    snapshot = stream_digest(directory / FILES[2])
    page = 1
    while True:
        releases = api(f"releases?per_page=100&page={page}")
        for release in releases:
            tag = release["tag_name"]
            if release["draft"] or release["prerelease"] or not tag.startswith("catalog-"):
                continue
            version = tag.removeprefix("catalog-")
            if not re.fullmatch(r"[0-9]{4}\.[0-9]{2}\.[0-9]{2}\.[1-9][0-9]*", version):
                continue
            if tuple(map(int, version.split("."))) <= current:
                continue
            try:
                pin = verify_pending(release, work, candidate, digest, snapshot)
            except (KeyError, TypeError, AttributeError, ValueError, gzip.BadGzipFile,
                    EOFError, zlib.error, subprocess.CalledProcessError) as error:
                print(f"Skipping invalid pending release {tag}: {error}", file=sys.stderr)
                continue
            if pin:
                return release, pin
        if len(releases) < 100:
            return None
        page += 1


def publish(directory, sha, run, override, expected):
    pin, hashes, fingerprint = verify(directory, override)
    if fingerprint != expected:
        raise ValueError("Validated release files changed")
    current = json.loads(PIN.read_text())
    check_main(sha)
    head = promotion_head(sha)
    decision = json.loads((directory / "decision.json").read_text())
    if not decision["changed"]:
        if head:
            update_branch(sha, head)
        return

    with tempfile.TemporaryDirectory() as work:
        pending = matching_release(directory, Path(work), pin)
        if pending:
            release, pin = pending
            directory = Path(work)
        notes = (f"Validated at {sha} in [Actions]({run}). {decision['summary']}\n\n"
                 f"{pin['entries']:,} works, {pin['editions']:,} editions "
                 f"({pin['providers']['gutenberg']:,} Gutenberg, "
                 f"{pin['providers']['standardEbooks']:,} Standard Ebooks). "
                 f"{pin['compressedBytes']:,} compressed bytes.\n\nSHA-256 `{pin['sha256']}`")
        if not pending:
            release = create_release(directory, pin, hashes, sha, notes)
        print("Catalog release", release["html_url"], flush=True)
        promote(directory, sha, head, current, pin, release, notes)


def create_release(directory, pin, hashes, sha, notes):
    tag = "catalog-" + pin["version"]
    if any(ref["ref"] == f"refs/tags/{tag}" for ref in api(f"git/matching-refs/tags/{tag}")):
        raise RuntimeError(f"Tag collision: {tag}")
    draft = api("releases", "POST", tag_name=tag, target_commitish=sha, name=tag,
                body=notes, draft=True, make_latest="false")
    endpoint = f"releases/{draft['id']}"
    for name in FILES:
        subprocess.run(["gh", "api", draft["upload_url"].split("{")[0] + "?name=" + name,
                        "--method", "POST", "-H", "Content-Type: application/octet-stream",
                        "--input", str(directory / name), "--silent"], check=True)
    assets = api(endpoint + "/assets")
    if not valid_assets(assets, directory, hashes):
        raise ValueError("Draft assets differ from tested files")
    check_main(sha)
    # Creating a ref fails atomically on collision. Never retarget an existing tag.
    api("git/refs", "POST", ref=f"refs/tags/{tag}", sha=sha)
    release = api(endpoint, "PATCH", draft=False, make_latest="false")
    return release


def promote(directory, sha, head, current, pin, release, notes):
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
        changed, fingerprint = validate_candidate(BUILD, BUILD / "baseline.pb.gz", override)
        print("action=publish" if changed else "action=unchanged")
        print(f"fingerprint={fingerprint}")
    else:
        run = f"https://github.com/{manifest.REPO}/actions/runs/{os.environ['GITHUB_RUN_ID']}"
        publish(BUILD, os.environ["GITHUB_SHA"], run, override, os.environ["FINGERPRINT"])

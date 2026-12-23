"""Manual bootstrap of #61. Never update an existing promotion branch."""

import argparse
import base64
from datetime import datetime, UTC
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
    if baseline is None:
        return
    manifest.validate(baseline)
    for provider, old in baseline["providers"].items():
        if pin["providers"][provider] * 100 < old * 99 and not allow_removals:
            raise ValueError(f"{provider} declined by more than 1%")
    if pin["sha256"] == baseline["sha256"]:
        raise ValueError("No catalog change")


def verify(directory, allow_removals):
    pin = json.loads((directory / "manifest.json").read_text())
    baseline = Path("catalog/manifest.json")
    check_baseline(pin, json.loads(baseline.read_text()) if baseline.exists() else None, allow_removals)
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


def check_main(sha):
    if api("git/ref/heads/main")["object"]["sha"] != sha:
        raise RuntimeError("main changed. Rebuild from the new commit")
    if any(ref["ref"] == f"refs/heads/{BRANCH}" for ref in api(f"git/matching-refs/heads/{BRANCH}")):
        raise RuntimeError("Bootstrap branch already exists. Preserve PR 2 implementation edits")


def publish(directory, sha, run, override, expected):
    pin, hashes, fingerprint = verify(directory, override)
    if fingerprint != expected:
        raise ValueError("Validated release files changed")
    check_main(sha)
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
    for path in ("catalog/manifest.json", "tools/catalog/standardebooks.pb.gz"):
        content = base64.b64encode((directory / Path(path).name).read_bytes()).decode()
        blob = api("git/blobs", "POST", encoding="base64", content=content)
        tree.append(dict(path=path, type="blob", mode="100644", sha=blob["sha"]))
    base = api(f"git/commits/{sha}")["tree"]["sha"]
    updated = api("git/trees", "POST", base_tree=base, tree=tree)
    title = f"Promote catalog {pin['version']}"
    commit = api("git/commits", "POST", message=title, tree=updated["sha"], parents=[sha])
    check_main(sha)
    api("git/refs", "POST", ref=f"refs/heads/{BRANCH}", sha=commit["sha"])
    body = (f"[First catalog release]({release['html_url']}) for #61. "
            "Add the resolver and complete PR 2 before review.\n\n" + notes)
    print(api("pulls", "POST", title=title, base="main", head=BRANCH, draft=True, body=body)["html_url"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["version", "verify", "publish"])
    args = parser.parse_args()
    override = os.environ.get("ALLOW_REMOVALS") == "true"
    if args.action == "version":
        print(version())
    elif args.action == "verify":
        # Only the read-only validation job has generated Python protobuf bindings.
        from build import verify_snapshot
        verify_snapshot(BUILD / "standardebooks.pb.gz", BUILD / "catalog.pb.gz")
        print(verify(BUILD, override)[2])
    else:
        run = f"https://github.com/{manifest.REPO}/actions/runs/{os.environ['GITHUB_RUN_ID']}"
        publish(BUILD, os.environ["GITHUB_SHA"], run, override, os.environ["FINGERPRINT"])

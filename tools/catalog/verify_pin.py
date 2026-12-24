"""Check the resolved release against the committed Standard Ebooks snapshot offline."""

import argparse
import json
from pathlib import Path

import build
import manifest


def verify(pin_path, snapshot, asset):
    pin = manifest.validate(json.loads(pin_path.read_text()))
    manifest.verify_files(pin, asset, snapshot)
    build.verify_snapshot(snapshot, asset)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("asset", type=Path)
    args = parser.parse_args()
    verify(build.HERE.parents[1] / "catalog/manifest.json", build.SNAPSHOT, args.asset)

#!/usr/bin/env bash
set -eu

cd "$(dirname "$0")/.."
gradle=(./gradlew)
if [[ ${1:-} == --offline ]]; then
    gradle+=(--offline)
    shift
fi
if [[ $# != 1 ]]; then
    echo "Usage: $0 [--offline] fixtures|checks|screenshots" >&2
    exit 2
fi

require_catalog_python() {
    if ! (cd tools/catalog && python3 -c 'from morsebook.v1 import book_pb2, snapshot_pb2'); then
        echo 'Install tools/catalog/requirements.txt and generate both Python bindings (see README.md).' >&2
        exit 1
    fi
}

case "$1" in
    fixtures)
        require_catalog_python
        "${gradle[@]}" :buildSrc:test
        (cd tools/catalog && python3 -m unittest)
        ;;
    checks)
        require_catalog_python
        if ! python3 -c 'import numpy'; then
            echo 'Install validator/requirements-dev.txt in the active Python environment.' >&2
            exit 1
        fi
        "${gradle[@]}" check :core:validateCatalog :app:assembleDebug --continue
        python3 tools/catalog/verify_pin.py catalog/build/generated/offlineCatalog/catalog.pb.gz
        ;;
    screenshots)
        "${gradle[@]}" :app:testDebugScreenshotTestDefaultTestSuite
        ;;
    *)
        echo "Unknown host stage: $1" >&2
        exit 2
        ;;
esac

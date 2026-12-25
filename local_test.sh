#!/usr/bin/env bash
# Compatibility entry point. See invoke --list for individual stages.
set -eu
if [[ $# == 0 ]]; then
    exec python3 -m invoke full
elif [[ $# == 1 && $1 == --host-only ]]; then
    exec python3 -m invoke host --offline
fi
echo "Usage: $0 [--host-only]" >&2
exit 2

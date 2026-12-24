#!/usr/bin/env bash
# Requires GNU date and an authenticated GitHub CLI.
set -euo pipefail

if [[ $# != 2 || ! $1 =~ ^[1-9][0-9]*$ ]]; then
    echo "Usage: $0 PR_NUMBER '[YYYY-MM-DD ][H]H:MM'" >&2
    exit 2
fi
pr=$1
command -v gh >/dev/null || { echo "gh is required." >&2; exit 1; }
cd -- "$(dirname -- "$0")/.."

when=$2
if [[ ! $when =~ ^([0-9]{4}-[0-9]{2}-[0-9]{2}\ )?([01]?[0-9]|2[0-3]):[0-5][0-9]$ ]]; then
    echo "Expected H:MM or HH:MM, optionally preceded by YYYY-MM-DD." >&2
    exit 2
fi

target=$(date -d "$when" +%s)
if (( target <= $(date +%s) )); then
    if [[ $when == *" "* ]]; then
        echo "Choose a future date and time." >&2
        exit 2
    fi
    target=$(date -d "tomorrow $when" +%s)
fi

echo "Waiting until $(date -d "@$target" '+%F %R %Z') to comment on PR #$pr. Ctrl+C cancels."
while (( (remaining = target - $(date +%s)) > 0 )); do
    sleep "$((remaining > 60 ? 60 : remaining))"
done
exec gh pr comment "$pr" --body '[**@coderabbitai**](https://github.com/coderabbitai) review'

#!/usr/bin/env bash
set -euo pipefail
root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
if ! command -v node >/dev/null 2>&1; then
    echo "ERROR: Node.js 22 or newer is required on PATH." >&2
    exit 1
fi
exec node "$root/scripts/ci.cjs" "$@"

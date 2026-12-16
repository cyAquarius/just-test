#!/usr/bin/env bash
# Classifies Central status HTTP codes without contacting Central.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=publish-central-modules.sh
source "${root}/scripts/publish-central-modules.sh"

expect() {
  local http_code="$1"
  local body="$2"
  local want="$3"
  local got
  got="$(central_status_disposition "${http_code}" "${body}")"
  if [[ "${got}" != "${want}" ]]; then
    echo "HTTP ${http_code} body <${body}>: expected ${want} but got ${got}" >&2
    exit 1
  fi
}

expect 200 '{"deploymentState":"PUBLISHED"}' published
expect 200 '{"deploymentState":"FAILED"}' failed
expect 200 '{"deploymentState":"PUBLISHING"}' retry
expect 401 '{"error":"unauthorized"}' fatal
expect 403 '' fatal
expect 404 'missing' fatal
expect 500 'unavailable' retry
expect 503 '' retry
expect 429 '' retry
expect 000 '' retry
expect 418 'teapot' fatal

echo "central status disposition ok"

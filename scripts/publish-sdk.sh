#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
env_file="${1:-$repo_root/.env}"

if [[ ! -f "$env_file" ]]; then
  echo "error: $env_file not found; copy .env.example to .env and fill it in." >&2
  exit 1
fi

case "$(basename "$env_file")" in
  .env.example|*.example)
    echo "error: refusing to source example file $env_file; use .env." >&2
    exit 1
    ;;
esac

set -a
# shellcheck disable=SC1090
source "$env_file"
set +a

required=(MAVEN_CENTRAL_USERNAME MAVEN_CENTRAL_PASSWORD MAVEN_SIGNING_PASSWORD)
for name in "${required[@]}"; do
  if [[ -z "${!name:-}" ]]; then
    echo "error: $name is missing from $env_file" >&2
    exit 1
  fi
done

if [[ -z "${MAVEN_SIGNING_KEY:-}" ]]; then
  if [[ -n "${MAVEN_SIGNING_KEY_FILE:-}" && -f "$MAVEN_SIGNING_KEY_FILE" ]]; then
    MAVEN_SIGNING_KEY="$(cat "$MAVEN_SIGNING_KEY_FILE")"
    export MAVEN_SIGNING_KEY
  else
    echo "error: set MAVEN_SIGNING_KEY_FILE to an existing ASCII-armored GPG private key file, or set MAVEN_SIGNING_KEY directly." >&2
    exit 1
  fi
fi

cd "$repo_root"
exec ./gradlew :core:testDebugUnitTest :sdk:assembleRelease publishAggregationToCentralPortal --console=plain

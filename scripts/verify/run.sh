#!/usr/bin/env bash
# End-to-end verification in an isolated Docker Compose project.
#
#   run.sh all      tests + image build (in parallel), start stack, run checks
#   run.sh tests    ./mvnw test with RUN_TC=true
#   run.sh up       build and start a fresh stack
#   run.sh checks   run the HTTP checks against the running stack
#   run.sh down     stop the stack (volumes are never removed)
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

ENV_FILE=.env.verify
LOGS=target/verify
SERVICES=(postgres redis app prometheus)
mkdir -p "$LOGS"

dc() {
  docker compose -p appsec-verify --env-file "$ENV_FILE" \
    -f docker-compose.yml -f scripts/verify/compose.verify.yml "$@"
}

# Development-only keys. The file is git-ignored and its content is never printed.
ensure_keys() {
  grep -q '^TOTP_ENCRYPTION_KEY=' "$ENV_FILE" 2> /dev/null && return
  (umask 077; bash scripts/generate-jwt-keys.sh > "$ENV_FILE.tmp")
  mv "$ENV_FILE.tmp" "$ENV_FILE"
  echo "Generated development JWT keys in $ENV_FILE"
}

run_tests() {
  if RUN_TC=true ./mvnw -B test > "$LOGS/tests.log" 2>&1; then
    echo "PASS  test suite"
  else
    echo "FAIL  test suite (see $LOGS/tests.log)"; return 1
  fi
  grep -E 'Tests run:.*Skipped: [0-9]+$' "$LOGS/tests.log" | tail -1
}

build_image() {
  if dc build app > "$LOGS/build.log" 2>&1; then
    echo "PASS  image build"
  else
    echo "FAIL  image build (see $LOGS/build.log)"; return 1
  fi
}

start() {
  dc down --remove-orphans > "$LOGS/up.log" 2>&1
  if dc up -d --wait --wait-timeout 180 "${SERVICES[@]}" >> "$LOGS/up.log" 2>&1; then
    echo "PASS  stack is healthy"
  else
    dc logs app > "$LOGS/app.log" 2>&1 || true
    echo "FAIL  stack did not start (see $LOGS/up.log and $LOGS/app.log)"; return 1
  fi
}

checks() {
  local py
  for py in python3 python; do
    if "$py" -c '' > /dev/null 2>&1; then "$py" scripts/verify/checks.py; return; fi
  done
  echo "Python 3 is required"; return 1
}

docker info > /dev/null 2>&1 || { echo "Docker is not running"; exit 1; }
ensure_keys

case "${1:-all}" in
  tests)  run_tests ;;
  up)     build_image; start ;;
  checks) checks ;;
  down)   dc down --remove-orphans ;;
  all)
    run_tests & tests_pid=$!
    build_image & build_pid=$!
    status=0
    wait "$build_pid" || status=1
    if [ "$status" -eq 0 ]; then
      { start && checks; } || status=1
    fi
    wait "$tests_pid" || status=1
    exit "$status"
    ;;
  *) echo "Usage: $0 [all|tests|up|checks|down]"; exit 2 ;;
esac

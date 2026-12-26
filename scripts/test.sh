#!/usr/bin/env bash
# Runs every check this repo has. Server checks never need Android tools.
set -uo pipefail
cd "$(dirname "$0")/.."
ROOT=$(pwd)
FAILED=0
SKIPPED=()

step() { printf '\n== %s ==\n' "$1"; }

if command -v node >/dev/null 2>&1; then
  step "Server tests"
  if (cd server && node --test); then :; else FAILED=1; fi
else
  SKIPPED+=("server tests: Node.js not installed")
fi

TOOLS_ENV="/c/Users/shash/android-tools/env.sh"
if [ -f "$TOOLS_ENV" ]; then . "$TOOLS_ENV"; fi

JAVA_OK=0
if command -v java >/dev/null 2>&1; then
  JAVA_MAJOR=$(java -version 2>&1 | awk -F'"' '/version/ {print $2}' | cut -d. -f1)
  if [ "${JAVA_MAJOR:-0}" -ge 17 ]; then JAVA_OK=1; fi
fi

if [ "$JAVA_OK" = "1" ] && [ -x "$ROOT/android/gradlew" ]; then
  step "Android rules and build"
  if (cd android && ./gradlew :core:test :app:assembleDebug --console=plain); then :; else FAILED=1; fi
  (cd android && ./gradlew --stop >/dev/null 2>&1 || true)
else
  SKIPPED+=("Android rules and build: needs a JDK 17+ and the Android SDK 35; see HOME_REPO.md")
fi

printf '\n== Summary ==\n'
if [ ${#SKIPPED[@]} -gt 0 ]; then
  for reason in "${SKIPPED[@]}"; do echo "SKIPPED: $reason"; done
fi
if [ "$FAILED" = "0" ]; then
  echo "PASS: every check that could run here passed."
  exit 0
else
  echo "FAIL: at least one check failed. See above."
  exit 1
fi

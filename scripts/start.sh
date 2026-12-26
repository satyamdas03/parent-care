#!/usr/bin/env bash
# Starts the pilot server. Optionally seeds a made-up demo home.
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT=$(pwd)

DEMO=0
INSTALL=0
for arg in "$@"; do
  case "$arg" in
    --demo) DEMO=1 ;;
    --install) INSTALL=1 ;;
    *) echo "usage: scripts/start.sh [--demo] [--install]" >&2; exit 2 ;;
  esac
done

if ! command -v node >/dev/null 2>&1; then
  echo "Node.js is not installed. Install Node 24 or newer, then run this again." >&2
  exit 1
fi
NODE_MAJOR=$(node -p 'process.versions.node.split(".")[0]')
if [ "$NODE_MAJOR" -lt 24 ]; then
  echo "Node $(node -v) is too old; this uses node:sqlite, which needs Node 24 or newer." >&2
  exit 1
fi

if [ "$DEMO" = "1" ]; then
  export DATA_DIR="$ROOT/server/data-demo"
  echo "Demo mode: made-up data in server/data-demo, never mixed with server/data."
  node server/seed.mjs "$DATA_DIR"
else
  export DATA_DIR="${DATA_DIR:-$ROOT/server/data}"
fi

# A tablet on this computer: reverse the port and install the debug APK if it exists.
if command -v adb >/dev/null 2>&1; then
  DEVICE=$(adb devices | awk 'NR>1 && $2=="device" {print $1; exit}')
  if [ -n "${DEVICE:-}" ]; then
    case "$DEVICE" in
      emulator-*|*:*) AUTO=1 ;;
      *) AUTO=0 ;;
    esac
    if [ "$INSTALL" = "1" ] || [ "$AUTO" = "1" ]; then
      adb -s "$DEVICE" reverse tcp:8787 tcp:8787 >/dev/null && echo "Tablet port reversed: $DEVICE -> 127.0.0.1:8787"
      APK="$ROOT/android/app/build/outputs/apk/debug/app-debug.apk"
      if [ -f "$APK" ]; then
        adb -s "$DEVICE" install -r "$APK" >/dev/null && echo "App installed on $DEVICE."
      else
        echo "No APK yet; build one with: (cd android && ./gradlew :app:assembleDebug)"
      fi
    else
      echo "Found device $DEVICE. Not touching it; run with --install to install on it."
    fi
  else
    echo "No Android device connected; skipping the port reverse and install."
  fi
else
  echo "adb not found; skipping the tablet. The family page still works in a browser."
fi

exec node server/start.mjs

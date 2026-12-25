#!/usr/bin/env bash
set -euo pipefail

SERIAL="${ADB_SERIAL:-aaeb4f94}"
PKG="dev.anomalyy.voyahaudiocenter"
LISTENER="${PKG}/${PKG}.NotifListener"
APK="$(cd "$(dirname "$0")/.." && pwd)/app/build/outputs/apk/debug/app-debug.apk"
DISPLAY_ID="${DISPLAY_ID:-1}"

if [[ ! -f "$APK" ]]; then
  echo "APK not found: $APK"
  echo "Run: ./gradlew :app:assembleDebug"
  exit 1
fi

echo "[1/4] Installing APK on $SERIAL..."
adb -s "$SERIAL" install -r "$APK"

echo "[2/4] Granting NotificationListenerService permission..."
adb -s "$SERIAL" shell "cmd notification allow_listener $LISTENER"

echo "[3/4] Verifying listener registration..."
adb -s "$SERIAL" shell "settings get secure enabled_notification_listeners"

echo "[4/4] Launching Voyah Audio Center on Display $DISPLAY_ID..."
adb -s "$SERIAL" shell "am start -n ${PKG}/.MainActivity --display ${DISPLAY_ID}"

echo "Done."

#!/usr/bin/env bash
# Создаёт AVD для тестов Звёздного гида, не трогая чужие AVD.
set -euo pipefail
SDK="${ANDROID_HOME:-$HOME/Android/sdk}"
NAME="${1:-starguide_api34}"
IMG="system-images;android-34;google_apis;x86_64"
"$SDK/cmdline-tools/latest/bin/sdkmanager" "$IMG" >/dev/null
if "$SDK/cmdline-tools/latest/bin/avdmanager" list avd -c | grep -qx "$NAME"; then
  echo "AVD $NAME уже есть"; exit 0
fi
echo no | "$SDK/cmdline-tools/latest/bin/avdmanager" create avd -n "$NAME" -k "$IMG" -d pixel_7 >/dev/null
CFG="$HOME/.android/avd/$NAME.avd/config.ini"
{
  echo "hw.camera.back=virtualscene"
  echo "hw.camera.front=emulated"
  echo "hw.gpu.enabled=yes"
  echo "hw.gpu.mode=swiftshader_indirect"
  echo "hw.keyboard=yes"
  echo "hw.ramSize=4096"
  echo "disk.dataPartition.size=8G"
} >> "$CFG"
echo "AVD $NAME создан"

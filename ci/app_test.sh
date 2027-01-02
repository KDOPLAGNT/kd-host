#!/usr/bin/env bash
# Installs the real APK and waits for its panel to answer.
set -e
adb install app-x86_64.apk
adb shell am start -n com.kd.host/.MainActivity
adb forward tcp:8127 tcp:8127
for _ in $(seq 60); do
  sleep 5
  if curl -fs http://127.0.0.1:8127/ | grep -q "KD Host"; then echo APP-PANEL-UP; exit 0; fi
done
adb shell run-as com.kd.host cat files/panel.log || true
adb logcat -d | grep -iE "kd.host|AndroidRuntime" | tail -60
exit 1

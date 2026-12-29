#!/bin/bash
# Only on a disposable, offline userdebug emulator with no running TaskBroker.
set -euo pipefail
cd "$(dirname "$0")/../../../.."
source scripts/android-env.sh
serial=${1:?select isolated emulator}
device(){ "$ADB" -s "$serial" "$@"; }
[[ "$serial" = emulator-* && "$(device shell getprop ro.hardware | tr -d '\r')" = ranchu ]]
[[ "$(device shell settings get global airplane_mode_on | tr -d '\r')" = 1 ]]
[[ "$(device shell id -u | tr -d '\r')" = 0 ]]
out=$(mktemp -d)
remote=/data/local/tmp/personal-decision-${out##*/}
trap 'rm -rf "$out"; device shell rm -rf "$remote"' EXIT
tool=system/assistant/out
mkdir -p "$out/classes"
"$JDK/bin/javac" --release 17 -cp "$tool/broker-classes.jar:$ANDROID_JAR" -d "$out/classes" system/memory/tests/personal-decisions/DecisionDriver.java
"$TOOLS/d8" --min-api 36 --lib "$ANDROID_JAR" --classpath "$tool/broker-classes.jar" --output "$out/driver.jar" "$out/classes/org/agentos/lab/DecisionDriver.class"
device shell mkdir "$remote"
device push "$tool/task-broker.jar" "$out/driver.jar" "$remote/"
# On a clean AVD, UID 1000 can read global settings but cannot run the
# first settings migration through the stock Android settings shell command.
device shell "chmod 444 $remote/*.jar"
if ! device shell test -d /data/local/agentos; then
    device shell 'mkdir -p /data/local/agentos/runtime /data/local/agentos/magpie && chown system:system /data/local/agentos /data/local/agentos/runtime /data/local/agentos/magpie'
fi
if [[ "$(device shell settings get global taku_system_ai_config | tr -d '\r')" = null ]]; then
    device shell "env CLASSPATH=$remote/driver.jar:$remote/task-broker.jar app_process /system/bin org.agentos.lab.DecisionDriver --init-system-ai"
fi
echo "Stop via adb -s $serial shell touch $remote/stop"
device shell "chown system:system $remote && chmod 755 $remote && su system env CLASSPATH=$remote/driver.jar:$remote/task-broker.jar app_process /system/bin org.agentos.lab.DecisionDriver $remote/stop"

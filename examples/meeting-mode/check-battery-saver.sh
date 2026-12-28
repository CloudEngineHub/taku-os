#!/bin/bash
# Check that battery saver turns on when a simulated battery drops from 80% to 15%.
# Always restores the real battery state on exit. Exits 0 on a pass and 1 otherwise.
# usage: ./check-battery-saver.sh SERIAL     (see: adb devices)
set -euo pipefail
[ $# -eq 1 ] || { echo "usage: $0 SERIAL   (run 'adb devices' to list serials)" >&2; exit 2; }
S=$1
sh_() { adb -s "$S" shell "$@" </dev/null | tr -d '\r'; }
# Wait up to $2 seconds for low_power to read $1. "null" means it has never been set, so it is off.
wait_for() {
  local end=$((SECONDS + $2))
  while :; do
    state=$(sh_ settings get global low_power); [ "$state" = null ] && state=0
    [ "$state" = "$1" ] && return 0
    [ "$SECONDS" -lt "$end" ] || return 1
    sleep 0.5
  done
}

echo "low_power_trigger_level: $(sh_ settings get global low_power_trigger_level)"
trap 'sh_ dumpsys battery reset; echo "Battery simulation reset"' EXIT
sh_ dumpsys battery unplug
sh_ dumpsys battery set level 80
wait_for 0 10 || { echo "FAIL: battery saver is already on at 80%, so this check proves nothing"; exit 1; }
echo "At 80%: low_power=0"

start=$SECONDS
sh_ dumpsys battery set level 15
wait_for 1 15 || { echo "FAIL: low_power still $state 15 seconds after the drop to 15%"; exit 1; }
echo "At 15%: low_power=1 after about $((SECONDS - start)) s"
echo "PASS"

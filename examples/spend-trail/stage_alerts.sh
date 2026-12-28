#!/bin/bash
# Copy the three synthetic files in data/ into a new input directory in the Taku agent's workspace.
# It does not read or change messages, notifications or settings, and it stops if the
# directory already exists.
# usage: ./stage_alerts.sh SERIAL     (see: adb devices)
set -euo pipefail
[ $# -eq 1 ] || { echo "usage: $0 SERIAL   (run 'adb devices' to list serials)" >&2; exit 2; }
cd "$(dirname "$0")/data"
S=$1; W=/data/local/agentos/work/spend-trail; FILES=(sms.jsonl notifications.jsonl rates.json)
a() { adb -s "$S" "$@"; }
# The workspace belongs to the system user, so these commands go through God Mode.
root() {
  a shell "taku-plugin godmode local '{\"target\":\"local\",\"action\":\"shell\",\"command\":\"$1\"}'" </dev/null |
    python3 -I -c 'import json,sys; print(json.load(sys.stdin)["result"]["output"], end="")'
}

[ "$(wc -l < sms.jsonl | tr -d ' ')" = 90 ] && [ "$(wc -l < notifications.jsonl | tr -d ' ')" = 46 ] ||
  { echo "Expected 90 SMS and 46 notifications in data/" >&2; exit 1; }

T=$(a shell mktemp -d /data/local/tmp/spend-trail.XXXXXX </dev/null | tr -d '\r')
case "$T" in /data/local/tmp/spend-trail.??????) ;; *) echo "Could not create a temporary directory: $T" >&2; exit 1 ;; esac
trap 'a shell "rm -r $T" </dev/null' EXIT
a push "${FILES[@]}" "$T/" >/dev/null

out=$(root "{ [ -d $W ] || { mkdir $W && chown system:system $W && chmod 700 $W; }; } && mkdir $W/input && cp $T/* $W/input/ && chown -R system:system $W/input && chmod 700 $W/input && chmod 600 $W/input/* && echo STAGED")
case "$out" in *STAGED*) ;; *) echo "Not staged. If $W/input already exists, use a new emulator or remove it yourself. $out" >&2; exit 1 ;; esac

want=$(shasum -a 256 "${FILES[@]}" | sort); got=$(root "cd $W/input && sha256sum *" | tr -d '\r' | sort)
[ "$want" = "$got" ] || { echo "Staged files differ from data/" >&2; exit 1; }
echo "Staged 90 synthetic SMS, 46 synthetic notifications and the rates in $W/input"

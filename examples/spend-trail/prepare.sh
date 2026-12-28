#!/bin/sh
# Build the app's import files from data/, the only copy of the example data.
# Runs on your computer and does not contact a device. Needs sqlite3, awk and sha256sum.
# usage: ./prepare.sh
set -eu
cd "$(dirname "$0")"
app=generated/06-budget
mkdir -p "$app/input" "$app/android/assets"
cp data/sms.jsonl data/notifications.jsonl data/rates.json "$app/input/"
sh "$app/build-normalized.sh"
cp "$app/assets/import/normalized.jsonl" "$app/assets/import/analysis.json" \
  "$app/assets/import/manifest.json" "$app/assets/import/rates.json" \
  "$app/merchant-categories.tsv" "$app/schema.sql" "$app/budget-schema.sql" "$app/android/assets/"

# Spend Trail

A budget app that the Taku OS agent built through conversation. It is a native Android app that turns two months of payment alerts into a spending dashboard, and its numbers are checked against an answer key prepared in advance.

<img src="images/dashboard.png" alt="The Spend Trail dashboard" width="320">

All of the payment data is synthetic. No real accounts, cards or messages were used.

## Contents

| Path | What it holds |
| --- | --- |
| `generate_alerts.py` | Writes the 136 alerts and the answer key to `data/` |
| `data/` | The alerts, the exchange rates, and `expected_totals.json`, the answer key |
| `prepare.sh` | Builds the app's import files from `data/`, on your computer |
| `stage_alerts.sh` | Copies the three input files from `data/` into the agent's workspace on an emulator |
| `prompts/` | The prompts, in order. Files with "nudge" in the name are corrections |
| `generated/06-budget/` | The source of the finished app, written by the agent |
| `check_transactions.py`, `check_subscriptions.py` | Compare the app's data with the answer key |

`data/` is the only copy of the example data. `prepare.sh` recreates the app's `input/`, `output/`, `assets/` and `android/assets/` directories from it, and Git ignores them.

The agent's source after each earlier step, and the run logs, are in the [Spend Trail repository](https://github.com/Studio1HQ/taku-spend-trail).

## Environment

| | |
| --- | --- |
| Build | ARM64 nightly `TakuOS1.4.4-20261216180700` |
| Run as | Emulator only |
| Model | GPT-6 Sol |

## Check the results

This needs no device. From `examples/spend-trail`, with `sqlite3`, `awk`, `sha256sum` and Python 3:

```sh
./prepare.sh
TZ=Africa/Lagos python3 check_transactions.py generated/06-budget/output/normalized.jsonl
python3 check_subscriptions.py generated/06-budget/output/analysis.json
```

The expected totals use the Africa/Lagos time zone, because one charge falls in October in UTC and in November in Lagos.

The first check reports no missing alerts and no wrong amounts. Its November debit total, 634.68, is 26.99 above the expected net total because the script does not subtract the Amazon refund. The app does, and shows 607.69. The second check finds all four subscriptions with no false positives.

## Repeat it with the agent

Use a new, disposable emulator and connect a model. The app groups charges by the device time zone, so set that emulator to Africa/Lagos in Settings before you start if you want to match the expected totals. The scripts do not change it.

```sh
./stage_alerts.sh emulator-5580
```

Replace `emulator-5580` with your own serial from `adb devices`. The script copies only the synthetic files `sms.jsonl`, `notifications.jsonl` and `rates.json`. It does not read or change the messages, notifications or settings on the device, and it stops if the input directory already exists.

Then send the prompts in `prompts/` in order. The nudges answer what happened in our run, so yours may need different ones.

`01-scope.txt` is rewritten to use only the staged files. In our original run the alerts were loaded into the emulator's SMS inbox first, and two more nudges dealt with exporting them. The original prompts are in the Spend Trail repository.

## Good to know

- The app works from a snapshot of the alerts and does not read new ones as they arrive.
- On the build we used, the agent could not run the compiler itself, so we ran `build-app.sh` as root. [#283](https://github.com/Taku-OS/taku-os/pull/283) has since fixed this on `main`. We have not repeated the agent run with that fix. The finished app does build, install and show the expected totals on the nightly `TakuOS1.4.4-20261227181246`, using only the staged files.

## Not covered

Physical devices, other models and full-ROM installs.

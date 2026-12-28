# Spend Trail

A budget app that the Taku OS agent built through conversation. It is a native Android app that turns two months of payment alerts into a spending dashboard, and its numbers are checked against an answer key prepared in advance.

<img src="images/dashboard.png" alt="The Spend Trail dashboard" width="320">

All of the payment data is synthetic. No real accounts, cards or messages were used.

## Contents

| Path | What it holds |
| --- | --- |
| `generate_alerts.py` | Writes the 136 alerts and the answer key to `data/` |
| `data/` | The alerts, the exchange rates, and `expected_totals.json`, the answer key |
| `seed_emulator.sh` | Loads the alerts into a Taku OS emulator |
| `stage_alerts.sh` | Copies the alerts into the agent's workspace |
| `prompts/` | Every prompt, in the order we sent them. Files with "nudge" in the name are corrections |
| `generated/06-budget/` | The finished app: the agent's work, unedited |
| `check_transactions.py`, `check_subscriptions.py` | Compare the agent's output with the answer key |

The agent's source after each earlier step, and the run logs, are in the [Spend Trail repository](https://github.com/Studio1HQ/taku-spend-trail).

## Environment

| | |
| --- | --- |
| Build | ARM64 nightly `TakuOS1.4.4-20261216180700` |
| Run as | Emulator only |
| Model | GPT-6 Sol |

## Reproduce

Run these from `examples/spend-trail`, with your own serial from `adb devices`. Use an emulator or a dedicated test device: the scripts use God Mode, which has root access, `seed_emulator.sh` **deletes the SMS messages already on the device**, and it sets the device time zone to Africa/Lagos.

```sh
python3 generate_alerts.py
./seed_emulator.sh emulator-5580
./stage_alerts.sh emulator-5580
```

Then connect a model and send the prompts in `prompts/` in order. The nudges answer what happened in our run, so yours may need different ones.

## Check the results

These checks need only Python. Months follow the time zone of the phone in the example, so set `TZ` as shown:

```sh
TZ=Africa/Lagos python3 check_transactions.py generated/06-budget/output/normalized.jsonl
python3 check_subscriptions.py generated/06-budget/output/analysis.json
```

The first command reports no missing alerts and no wrong amounts. Its November debit total, 634.68, is 26.99 above the expected net total because the script does not subtract the Amazon refund. The app does, and shows 607.69. The second command finds all four subscriptions with no false positives.

## Good to know

- The app works from a snapshot of the alerts and does not read new ones as they arrive.
- On the build we used, the agent could not run the compiler itself, so we ran `build-app.sh` as root. [#283](https://github.com/Taku-OS/taku-os/pull/283) has since fixed this on `main`. We have not repeated the run with that fix.

## Not covered

Physical devices, other models and full-ROM installs.

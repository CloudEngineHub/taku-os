# Meeting mode: one request, checked with adb

One everyday request set up twice: by hand on a stock Samsung phone, and by asking the Taku OS agent. The agent completed the battery rule and did not complete the Do Not Disturb rules. This example has the exact prompts and the `adb` commands that show which parts were really applied, so you can repeat the run on a newer build.

It accompanies the article [Building an Intelligent "Meeting Mode" on Default Android with Taku OS](https://dev.to/studio1hq/building-an-intelligent-meeting-mode-on-default-android-with-taku-os-2jpo).

## The request

1. While a calendar event is in progress, notifications are silenced.
2. Calls and messages from two contacts, Manager and Mum, still get through.
3. Battery saver turns on automatically below 20%.
4. The result is visible in the phone's normal Settings screens.

## Environment

| | Stock Android | Taku OS |
| --- | --- | --- |
| Device | Samsung Galaxy A17, physical | ARM64 emulator on a MacBook Air (M4, 16 GB) |
| Build | Android 16, One UI 8.5 | `v1.4.4-20261202140001`, Android 17 |
| Model | n/a | OpenAI `gpt-5.6-sol` through Magpie |

The Taku OS image was modified. That release did not finish booting ([#257](https://github.com/Taku-OS/taku-os/issues/257)), so we added the missing permission allowlist entry, set `ro.control_privapp_permissions=log` and ran it with SELinux permissive. [#200](https://github.com/Taku-OS/taku-os/pull/200) has since fixed the cause on `main`. We have not repeated the run on a fixed build.

## Reproduce

1. Boot the emulator and connect a model, following the [emulator guide](https://docs.taku.ai/os/install/emulator/).
2. Add two contacts named Manager and Mum, and a calendar event that is in progress now.
3. Send the prompts in [`prompts/`](prompts) in order. The second one was needed because the first reply only listed steps.
4. Check the device instead of relying on the agent's summary. Replace `emulator-5580` with your own serial:

   ```sh
   adb -s emulator-5580 shell settings get global low_power_trigger_level
   adb -s emulator-5580 shell settings get global zen_mode
   adb -s emulator-5580 shell dumpsys notification | grep -oE 'name=[^,]*,zenMode=[A-Z_]*'
   ```

5. Simulate a low battery to test the battery rule, then reset it:

   ```sh
   adb -s emulator-5580 shell dumpsys battery unplug
   adb -s emulator-5580 shell dumpsys battery set level 15
   adb -s emulator-5580 shell settings get global low_power
   adb -s emulator-5580 shell dumpsys battery reset
   ```

## Results

| Check | Value after the run | Meaning |
| --- | --- | --- |
| `low_power_trigger_level` | `20` | The agent set the battery threshold |
| `low_power` at a simulated 15% | `1` | Battery saver turned on about 2 seconds after the drop |
| `zen_mode` | `0` | Do Not Disturb was not active |
| Do Not Disturb rules | Only the default `Sleeping` rule | No meeting rule was created |

| | Stock Android (One UI 8.5) | Taku OS |
| --- | --- | --- |
| User actions | 40 taps and 39 typed characters | 2 typed requests |
| Battery saver below 20% | Yes, through a routine | Yes, set by the agent |
| Two contact exceptions | Yes | Not completed |
| Silence during calendar events | No calendar trigger, so a fixed 09:00–09:30 schedule | Not completed |

The missing calendar trigger is specific to One UI. AOSP has a calendar-event condition for Do Not Disturb.

## Screenshots

| No calendar trigger in One UI | The parts built by hand | The two Taku OS replies |
| --- | --- | --- |
| ![Searching One UI routine conditions for calendar returns no results](screenshots/01-stock-meeting-trigger.png) | ![Contact exceptions, schedule, power saving and battery routine on One UI](screenshots/02-stock-building-blocks.png) | ![The first reply lists steps and the second opens Settings in a workspace](screenshots/03-taku-request.png) |

## Not covered

Physical Taku OS devices, an unmodified image, other models, and sending the notification part as its own request. This was one run on each device.

# Uptime Reporter plugin

A God Mode plugin with one tool, `uptime.get`, which returns how long the device
has been running. The same tool can be run as a pass or fail check, so the
manifest declares both the `tool-provider` and `check-provider` roles.

This is the finished plugin from the tutorial
[How to build your first God Mode plugin for Taku OS](https://dev.to/studio1hq/how-to-build-your-first-god-mode-plugin-for-taku-os-fci).

## Package contents

```text
manifest.json   Plugin identity, roles, launch configuration, and check definition
server.sh       Local MCP service that reads /proc/uptime
```

## Installation and invocation

God Mode plugins run as root without a sandbox. Use an emulator or a dedicated
test device.

```sh
adb push examples/godmode/uptime-reporter /data/local/tmp/uptime-reporter
adb shell
taku-plugin godmode install /data/local/tmp/uptime-reporter
taku-plugin godmode call-tool com.example.uptime-reporter uptime.get '{}'
```

Example response:

```json
{"result":{"content":[{"type":"text","text":"up 0h 0m 15s"}],"structuredContent":{"uptimeSeconds":15,"passed":true,"similarity":100,"summary":"up 0h 0m 15s, minimum 0s","unknowns":[]}},"ok":true}
```

To run it as a check, pass the minimum uptime in seconds. The result contains
`"passed":false` if the device has been running for less time than that.

```sh
taku-plugin godmode run-check com.example.uptime-reporter uptime.get '{"minSeconds":3600}'
```

Remove it with `taku-plugin godmode remove com.example.uptime-reporter`.

## Development checks

```sh
node sdk/plugins/validate.mjs examples/godmode/uptime-reporter/manifest.json
node --test tests/godmode-manifest.test.mjs
```

## Tested on

Taku OS 1.4.4 ARM64 emulator, build `TakuOS1.4.4-20261215110900`, SELinux
enforcing. The scripts and logs for upgrades, rollbacks, timeouts and failed
reloads are in the
[tutorial repository](https://github.com/Studio1HQ/taku-uptime-reporter/tree/main/test).

## Not covered

- Physical devices.
- `server.sh` matches requests by text to keep the example short. It is not a
  general JSON parser and does not reject malformed arguments.
- The package has no Skill, so nothing tells Agent when to call the tool. See
  [`hello-world`](../hello-world) for a plugin that includes one.

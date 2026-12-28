# Provision and check the signed runtime channel

Use the [channel tool](../../scripts/runtime_channel.py) in a protected release
environment with Python 3.10+ and OpenSSL. Both commands run without signing keys,
cloud credentials or device access. They cannot publish or approve a release.
Keep [local QA](qa-channel.md) keys, certificates and overlays out of release inputs.

## Bind the first compatible ROM

The release owner supplies an RSA **public** SubjectPublicKeyInfo file in DER
format, at least 2048 bits. Obtain its independently approved SHA-256 fingerprint
as 64 lowercase hex digits from the release record. Computing both inputs from an
unverified download would defeat this check. Keep the private key on the signing
host. Choose a new directory under an existing protected parent outside the checkout.

```sh
python3 -B scripts/runtime_channel.py bind \
  --public-key "$ROM_PUBLIC_DER" \
  --expected-sha256 "$APPROVED_SPKI_SHA256" \
  --overlay "$FRESH_OVERLAY"
```

This offline step checks the four factory versions against the ROM and npm locks,
validates the public key and writes only
`$FRESH_OVERLAY/adapters/multi-runtime/runtime-channel.json`. It rejects existing
destinations and already pinned configurations. Review the returned fingerprint
and version map. Retain the reviewed public configuration with the release record.

Apply that single file at the same relative path in the isolated ROM build copy
before packaging and signing the image. Verify the copy packaged at
`/system_ext/etc/taku-acp/runtime-channel.json` against the approved configuration.
Use the same public configuration in the protected publisher copy so its key check
agrees with the ROM. Keep the source checkout unchanged. A device with an empty
or different key needs a compatible signed system image. After this initial
provisioning, follow the [release procedure](release.md) to promote each tested
runtime independently. The channel cannot rotate its own key.

## Audit after promotion and daily

Run from the checkout containing the approved ROM configuration. Use the serial
of the latest accepted publication as a lower bound to detect stale delivery.
The default floor is 1. Keep the highest accepted serial in a protected record
across runs. The tool stores no local state.

```sh
python3 -B scripts/runtime_channel.py check \
  --min-serial "$LAST_ACCEPTED_SERIAL" > "$REPORT"
```

For a clean checkout, supply the retained overlay and approved fingerprint
instead. The factory versions must match. An overlay cannot replace a pinned key.

```sh
python3 -B scripts/runtime_channel.py check \
  --overlay "$APPROVED_OVERLAY" --expected-sha256 "$APPROVED_SPKI_SHA256" \
  --min-serial "$LAST_ACCEPTED_SERIAL" > "$REPORT"
```

The check fetches only the [stable v2 catalog](https://nightly.taku.ai/runtimes/stable-v2.json)
and the exact approved delivery paths for its assets. It verifies the RSA signature,
schema, expiry, serial, release layouts and dependency versions before requesting
any payload. It then streams **every distinct artifact** and verifies its size and
SHA-256, including vendor-hosted files. Budget for full downloads. Redirects and
missing lengths fail the check. The tool neither installs nor executes payloads.

Capture the exit status and JSON together. `releaseAuthorized` is always false.

| Exit | Status | Action |
| --- | --- | --- |
| 0 | `prepared` | Review the generated public configuration. No network check has run. |
| 0 | `ok` | Archive the audit with the highest accepted serial. |
| 1 | `failed` | Inspect `stage`, `message` and any `artifact`. Discard partial results. |
| 2 | `unconfigured` | The ROM lacks a public key. No network request was made. |
| 3 | `expiring` | All bytes verified. Renew before `expiresUtc`, within seven days. |

On a complete audit, `runtimes` lists each ROM version, published version,
revision and component versions. A `null` publication means that profile has no
signed entry yet. [Upstream checks](upstream.md) compare against the factory
version for that profile. Check each phone separately for its active version.
Expired catalogs fail even if they expire during
readback. Renew the 30-day catalog through the ordinary approved release process
using an increasing serial. Run this audit again after renewal.

Run `python3 -B tests/runtime-channel.test.py` for temporary-key, offline coverage.

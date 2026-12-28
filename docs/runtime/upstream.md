# Tracking upstream runtimes (TAKU-597)

Deploy the [Linux daily monitor](monitor.md) to run checks independently of
GitHub Actions and phone availability. The timer also catches missed runs,
retries transient errors and audits signed artifacts when provisioned.

Alternatively, the **Runtime upstream preflight** job runs at 00:17 UTC daily after
`.github/workflows/runtime-upstream.yml` reaches `main`. The
[review copy](runtime-upstream.yml.example) alone has no schedule. On the
default branch, run the job manually from Actions to verify delivery.
The job has read-only repository access. Only its inspection step receives
the ephemeral Actions token. It sends that token exclusively to GitHub's
OpenCode and Codex release APIs with redirects disabled. No signing
credentials are required.

The run summary contains the version table and blockers. Markdown, JSON and
regression logs are retained as artifacts for 30 days. Downloads retry
truncated responses and transient errors up to twice. A rate limit beyond
the retry budget blocks that probe and leaves other checks running.

For a local check, run from the repository root with Python 3.10+, Git and OpenSSL.

```sh
python3 -B tests/runtime-upstream.test.py
python3 -B scripts/runtime_upstream.py --output /tmp/runtime-report.json
```

The report separates the ROM pin, the independently published signed version
and upstream. The `current`, `new` and `older` statuses compare upstream to
the signed version if present, falling back to the ROM pin for each missing
runtime. If a probe fails before it discovers a version, its row remains
visible with status `unavailable` and a blank upstream value. A phone can
be running an earlier revision. Host libraries always
use the ROM pin. For Claude Code and DSH, the signed package graph includes
the adapter, SDK and Node versions. Node appears twice when the two profiles
have different baselines.

The default check reads the [ROM public key](../../adapters/multi-runtime/runtime-channel.json).
An empty key displays **unconfigured** and permits ROM-only checks. Once
pinned, the job reads only the [stable v2 catalog](https://nightly.taku.ai/runtimes/stable-v2.json)
without following redirects. It verifies the signature, schema, expiry and
release layout. A rejected catalog blocks the check. Diagnostic ROM comparisons
still run and never count the rejected versions as published.

To inspect a local QA channel, provide both a signed catalog and its matching
DER public key. The report labels these results **local QA**. The command
leaves the ROM key and remote channel untouched.

```sh
python3 -B scripts/runtime_upstream.py \
  --channel /path/to/signed.json --public-key /path/to/qa-public.der \
  --output /tmp/runtime-qa-report.json
```

A nonzero exit indicates incomplete checks or blocked candidates. Unrelated
sources are still inspected. Version drift triggers the host regression suite
even when another candidate fails. A release marked `metadata only` failed
archive verification. Its version remains visible for triage. A successful
check means the preliminary checks passed. The job never approves, publishes
or installs a release. JSON consumers must check `preflightComplete` along
with each archive's `verified` result. `releaseAuthorized` is always false.

## Respond to drift

1. Start the adaptation from the exact run commit. Attach the report and run
   URL to the tracking issue. Compare the [asset pins](../../image/runtime-assets.lock.json)
   and [adapter graph](../../adapters/multi-runtime/package-lock.json) with the
   signed baseline and proposed versions. Keep the working release when a
   check fails.
2. For [Codex](https://registry.npmjs.org/@openai/codex/latest), the job tries the
   plugin transaction patch and panel retirement patch in build order against
   the corresponding upstream Rust tag. For version `X`, stage both
   `plugin-transaction/codex-X.patch` and `retire-panel-tools.patch` under
   `adapters/codex-runtime/candidates/X/`. A partial pair fails. When there
   is no candidate directory, the job tries the ROM patch pair for comparison.
   It checks the matching `rust-vX` ARM64 musl code-mode host against the
   GitHub release size and SHA-256. Even cleanly applied patches leave the
   candidate blocked pending a verified build, device tests and signing.
   Re-pin the source commit, Cargo lock, toolchain and source inputs,
   then rebuild the Taku executable. Run the
   plugin transaction tests and app-server handshake on a dedicated ARM64 test device.
   Never substitute the generic npm executable.
3. For [Claude Code](https://downloads.claude.ai/claude-code-releases/latest),
   inspect the vendor's ARM64 musl manifest, adapter and its exact Claude SDK
   and ACP SDK versions. Verify the executable against the vendor digest. Keep
   the vendor download URL. For [DSH](https://registry.npmjs.org/@deepseek-ai/dsh/latest),
   follow the top-level distribution's exact ACP app, adapter and nested SDK
   versions. Child `latest` tags can be older. Recheck Android session creation
   and migration in the compatibility shim.
4. For [OpenCode](https://api.github.com/repos/anomalyco/opencode/releases/latest),
   the job requires a stable `vX.Y.Z` release from `anomalyco/opencode` and
   exactly one uploaded `opencode-linux-arm64-musl.tar.gz`. It checks the
   release and asset URLs, streams the archive, and verifies its length and
   SHA-256 against GitHub metadata. Replacing the pinned archive under the
   same version blocks the check. Verify the extracted executable on ARM64
   and test ACP sessions, permissions and tools before promotion.
5. Update both npm inputs together. Check the proposed npm tarball integrity
   and entry points, then run a frozen install with scripts disabled. Inspect
   the full dependency and license diff. Rebuild the [ARM64 profile](../../adapters/multi-runtime/README.md).
   The job follows the pinned Node major and Alpine branch. Verify the Node
   musl build digest independently. Changes to the loader, native add-ons,
   system libraries, permissions or broker protocol require a compatible ROM.
6. Run both preinstalled and on-demand profiles, verify real process versions,
   active tasks, history, authentication, tools and rollback. Record the exact
   tested inputs. The host tests cover the checked-in implementation and do
   not run unreviewed upstream code. An HTTP size probe is only an availability
   check. Use [release procedure](release.md) for a tested,
   reviewed package. Verify the immutable public bytes before exposing a signed
   channel update. Never use the upstream report as a phone update manifest.

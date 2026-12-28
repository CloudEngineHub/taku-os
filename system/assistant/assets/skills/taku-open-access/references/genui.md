# On-device NSH GenUI (`genui/*`)

Use the [shell helpers and access rules](../SKILL.md) for these commands (`D=content://org.agentos.assistant.open-access`).

Taku OS compiles model-authored **NSH TSX projects** (with `taku-ui`; `genui/capabilities` names both versions) on the phone inside an isolated non-privileged compiler worker (`org.agentos.nshgenui:compiler`) and renders them natively through `NshView` (`org.agentos.nshgenui`, zero network permissions, inline `SurfaceControlViewHost` embedding for Chat, Panels, and Home Feed plus dedicated full-screen fallback).

## Commands (`content://org.agentos.assistant.open-access`)

```sh
D=content://org.agentos.assistant.open-access
taku_call "$D" genui/capabilities '{}'
taku_call "$D" genui/projects/find '{"presentationRef":"chat:t1:turn2","query":"scoreboard"}'
taku_call "$D" genui/projects/get '{"projectId":"proj-abc","projectRevision":1}'
taku_call "$D" genui/projects/recompile '{"projectId":"proj-abc","projectRevision":1,"artifactKey":"art-abc"}'
taku_call "$D" genui/builds/submit '{"requestId":"req-1","presentationRef":"chat:t1:turn1","expectedProjectRevision":0,"project":{"purpose":"Live basketball scoreboard","entry":"App.tsx","files":{"App.tsx":"..."},"reusable":true,"sourceIndependentOfConversation":true},"params":{"gameId":"g1","homeTeam":"Lakers","awayTeam":"Warriors"}}'
taku_call "$D" genui/builds/submit '{"requestId":"req-2","presentationRef":"chat:t2:turn1","expectedProjectRevision":0,"project":{"projectId":"proj-abc","projectRevision":1},"params":{"gameId":"g2","homeTeam":"Warriors","awayTeam":"Celtics"}}'
taku_call "$D" genui/builds/list '{"presentationRef":"chat:t1:turn1"}'
taku_call "$D" genui/builds/get '{"buildId":"bld-123"}'
taku_call "$D" genui/builds/cancel '{"buildId":"bld-123","requestId":"cancel-1"}'
taku_call "$D" genui/builds/open '{"buildId":"bld-123"}'
taku_call "$D" genui/views/get '{"presentationRef":"chat:t1:turn1"}'
taku_call "$D" genui/views/pushData '{"presentationRef":"chat:t1:turn1","data":{"homeScore":102,"awayScore":98}}'
taku_call "$D" genui/views/dispatch '{"presentationRef":"chat:t1:turn1","projectRevision":1,"requestId":"op-1","operationId":"switchTab","args":{"tab":"box"}}'
taku_call "$D" genui/views/receipts/get '{"receiptId":"rcpt-123"}'
```

## Contract & Reuse Rules

- **Discover before authoring:** Call `genui/projects/find` first. Only revisions owned by the current Android user that are marked `reusable:true`, `sourceIndependentOfConversation:true`, and `mountVerified:true` (confirmed mounted with a rendered frame via `genui/views/get`) are returned.
- **Reuse without recompiling:** Submit `project: {"projectId":"...","projectRevision":N}` to bind an existing revision to a new `presentationRef` with new `params`. Compatible cached artifacts return `reused:true`.
- **Adapt / derive:** Call `genui/projects/get` to read authorized source, then submit modified source with `derivedFrom: {"projectId":"...","projectRevision":N}`. Prior revisions and existing presentation bindings remain untouched.
- **After an update of NSH or `taku-ui`:** Taku Assistant compiles stored projects again by itself, under the same `artifactKey`. A surface that is told a bundle is outdated calls `genui/projects/recompile`, which gives the project another round once its retries are spent. `recompiling:true` means it is being compiled or will be shortly; `false` means there is nothing to wait for: with `compiled:true` it is current, and otherwise its source was refused by this version, or no project of yours has that ID, revision and key. Rounds under way are not repeated.
- **Data vs source revisions:** Business data updates use `genui/views/pushData` (`host.on("taku.data", ...)`), avoiding recompilation. Source or asset changes compile a new `projectRevision` while Chat turn, Panel, and Feed IDs stay stable.
- **A new version takes over once it draws:** `genui/views/get` returns `confirmed:true` after the first frame of the bound project. One that fails before that is replaced by the last version that drew, or by the text fallback, and is named in `refused` with its `code`; fix the source and submit again.
- **Unused projects are deleted:** a project that no view, card or recent build has used for 7 days is marked, except the 64 most recently used reusable ones, and goes a day or more later. Finding, reading or reusing it, or a card that names it, takes the mark away. Nothing is deleted while Home cannot say which cards it holds.
- **`taku-ui`:** Always available from the fixed on-device dependency set (`import { TakuSurface, TakuCard, TakuButton, TakuChip, TakuBadge, TakuInput, TakuTabs, TakuDialog, TakuKeyValue, TakuSectionHeader, TakuEmptyState, TakuDivider, TakuSwitch, TakuSlider, TakuProgress, TakuMetric, TakuRoute, TakuMatrixCell, TakuSegmentedBar, TakuRingGauge, TakuPill, TakuStatRow, TakuMotion, TakuTokens } from "taku-ui"`). Full docs, `.d.ts` declarations, and tokens are returned by `genui/capabilities`.
- **Home Feed publication (`taku-nsh-1`):** `feed/publish` and `feed/generate` require `ui.catalog:"taku-nsh-1"` with `ui.project: {presentationRef, projectId, projectRevision, artifactKey, buildId, params?}`; take them from the compiled build. `feed/publish` also takes `ui.brief` (what the body is for, at most 1000 characters, quoting none of the card) with `ui.params`: the card appears at once with its summary and buttons, and gets a body designed on the phone afterwards. `ui.body:"summary"` instead of a brief wants no body. Home draws the buttons of both below the body, so with `actions` their `layout` must be `span:"full"`, `surface:"card"`. Legacy `taku-feed-1` publication is rejected with `LEGACY_FORMAT_RETIRED`; historical legacy records show their stored readable `summary`.
- **Automatic reminders cards (`feed:rec.connector.*`)** belong to the task service, which compiles their projects itself and publishes them with their reply actions and times (see [services](services.md)). A submit for such a ref without `skipAutoPublish:true` is refused with `RESERVED_PRESENTATION`, and one with it only compiles: these cards have no binding, so `genui/views/get` has no `params` for them. Read what they say with `feed/get`.
- **Card actions:** the body of a card published with `ui.project` runs one of its card's own actions with `host.call("taku.action", {actionId, values?})`; Home checks it like `feed/action` and records it as use of the card (`origin:"gui"`, `via:"card"`). An action that needs the user's own confirmation opens Home's prompt or sheet instead of running.

## Permissions & Errors

- Trusted callers (`UID 0 / 1000 / 2000` and platform-signed components) have direct access. Ordinary third-party apps are governed by `content://org.agentos.assistant.permissions` (default `deny`): `genui/capabilities` requires `taku.control`; all other `genui/*` methods require `taku.root`.
- Common errors: `INVALID_ARGUMENT`, `INVALID_PROJECT`, `INVALID_ASSET`, `REMOTE_IMPORT_FORBIDDEN`, `PROJECT_TOO_LARGE`, `ASSET_TOO_LARGE`, `OUTPUT_TOO_LARGE`, `COMPILE_FAILED`, `COMPILER_TIMEOUT`, `COMPILER_BUSY`, `COMPILER_OUTDATED` (the card compiler and Taku Assistant are of different versions; submit again once both are updated), `VERSION_CONFLICT`, `DATA_REVISION_CONFLICT`, `IDEMPOTENCY_CONFLICT`, `PROJECT_NOT_FOUND`, `BUILD_NOT_FOUND`, `BUILD_NOT_COMPILED`, `VIEW_NOT_FOUND`, `VIEW_NOT_MOUNTED`, `RECEIPT_NOT_FOUND`, `RENDER_HOST_UNAVAILABLE`, `LEGACY_FORMAT_RETIRED`, `RESERVED_PRESENTATION`, `PERMISSION_DENIED`.

## Native Broker Tool (`taku_phone.genui`)

Actions: `capabilities`, `find_projects`, `get_project`, `submit_project`, `list_builds`, `get_build`, `cancel_build`, `open_build`, `get_view`, `push_data`, `dispatch_operation`, `get_receipt`. Interrupting a turn automatically cancels any pending build submitted during that turn.

## Writing the project

### Syntax

- Import primitives from "nsh" ({ host, mount, signal, token, Text, View, Scroll, Canvas, List }) and components from "taku-ui".
- End App.tsx with mount(App); an export default alone renders blank.
- Read a signal with s() and write it with s.set(next) or s.update(fn), never s.value or useState. A component runs once; only JSX expressions that read a signal run again.
- Long lists: <List each={rows} estimatedItemSize={44}>{(item) => <Text>{item().label}</Text>}</List>.
- Charts: import { Plot, Bar, Grid, PlotAxis } from "nsh/base/plot"; <Plot data={rows} xScale={{ type: "band", paddingInner: 0.3, paddingOuter: 0.2 }} yScale={{ type: "linear", domain: [lo, hi] }} style={{ height: 180 }}><Bar value="temp" cornerRadii={4} style={{ fill: token("chart-1") }} /><PlotAxis placement="bottom" /><PlotAxis placement="left" /></Plot>.

### Layout

- One focal point per card: the fact the user came for, largest. At most one primary button (variant="brand"); any other is "secondary" or "ghost".
- TakuBadge marks an exception (late, failed, running low), never a count such as "3 items" or a normal state, and never the brand color for decoration.
- Say each fact once. Delete every sentence the user can act without: what the card is, how it works, where the data came from.
- Color only carries meaning (a state, the one action) and only comes from Taku's classes and tokens: never a hex value, gradient or tint for looks.
- No card inside a card, no border around a filled block, no small label above a title, no 01/02 numbering.
- Hierarchy comes from size, weight and space: at most three text sizes, gap-2 within a group, gap-4 between groups.
- A button names its result: "Reply to Ada", "Pay $12". Never "OK", "Confirm" or "View".

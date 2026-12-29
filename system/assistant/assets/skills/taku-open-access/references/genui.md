# On-device NSH GenUI (`genui/*`)

Use the [shell helpers and access rules](../SKILL.md) for these commands (`D=content://org.agentos.assistant.open-access`).

Taku OS compiles model-authored **NSH TSX projects** (with `taku-ui`; `genui/capabilities` names both versions) on the phone inside an isolated non-privileged compiler worker (`org.agentos.nshgenui:compiler`) and renders them natively through `NshView` (`org.agentos.nshgenui`, zero network permissions, inline `SurfaceControlViewHost` embedding for Chat, Panels, and Home Feed plus dedicated full-screen fallback).

## Commands (`content://org.agentos.assistant.open-access`)

```sh
D=content://org.agentos.assistant.open-access
taku_call "$D" genui/capabilities '{}'
taku_call "$D" genui/projects/find '{"presentationRef":"feed:lakers-tonight","query":"scoreboard"}'
taku_call "$D" genui/projects/get '{"projectId":"proj-abc","projectRevision":1}'
taku_call "$D" genui/projects/recompile '{"projectId":"proj-abc","projectRevision":1,"artifactKey":"art-abc"}'
taku_call "$D" genui/builds/submit '{"requestId":"req-1","presentationRef":"feed:lakers-tonight","layout":{"span":"half","surface":"card"},"expectedProjectRevision":0,"project":{"purpose":"Live basketball scoreboard","entry":"App.tsx","files":{"App.tsx":"..."},"reusable":true,"sourceIndependentOfConversation":true},"params":{"gameId":"g1","homeTeam":"Lakers","awayTeam":"Warriors"}}'
taku_call "$D" genui/builds/submit '{"requestId":"req-2","presentationRef":"panel:season-tracker","expectedProjectRevision":0,"project":{"projectId":"proj-abc","projectRevision":1},"params":{"gameId":"g2","homeTeam":"Warriors","awayTeam":"Celtics"}}'
taku_call "$D" genui/builds/list '{"presentationRef":"feed:lakers-tonight"}'
taku_call "$D" genui/builds/get '{"buildId":"bld-123"}'
taku_call "$D" genui/builds/cancel '{"buildId":"bld-123","requestId":"cancel-1"}'
taku_call "$D" genui/builds/open '{"buildId":"bld-123"}'
taku_call "$D" genui/views/get '{"presentationRef":"feed:lakers-tonight"}'
taku_call "$D" genui/views/pushData '{"presentationRef":"feed:lakers-tonight","data":{"homeScore":102,"awayScore":98}}'
taku_call "$D" genui/views/dispatch '{"presentationRef":"feed:lakers-tonight","projectRevision":1,"requestId":"op-1","operationId":"switchTab","args":{"tab":"box"}}'
taku_call "$D" genui/views/receipts/get '{"receiptId":"rcpt-123"}'
```

## Where a card lives

Every submit names its place in `presentationRef`. Choose by how the user will use it, and tell them where it is.

| `presentationRef` | For |
|---|---|
| `feed:<slug>` | **Home Feed.** Something to see at a glance and act on soon: a flight today, a delivery, a score, the weather, one number with its trend. One focal point, one action at most. |
| `panel:<slug>` | **Panels.** Something the user keeps and comes back to: a tracker, a plan, a dashboard, a calculator, a controller. Several parts, edited again and again. |
| `chat:<threadId>:<turnId>` | Only when the user asks to have it inside the conversation. |

The same slug updates the same card or Panel. When both fit, a thing that is over by tonight goes to the Feed and one that is filled in tomorrow goes to a Panel.

A Feed card also takes a `layout` beside `presentationRef`. Without one it is a full-width card; a new version without one keeps the layout it had.

| `layout` | Shape | Body |
|---|---|---|
| `{"span":"full","surface":"card"}` | Full width, as high as its content, up to 480 | A complete card |
| `{"span":"half","surface":"card"}` | A square tile; two stand side by side | One `TakuMetric`, `TakuRingGauge` or `TakuDotGlyph` and a line below |
| `{"span":"full","surface":"control"}` or `"half"` | A capsule 64 high | `TakuPill` or `TakuRoute variant="pill"` alone |
| `{"span":"full","surface":"media"}` or `"half"` | No frame and no inset of Home's | `TakuRoute variant="card"` (`"tile"` in a half), `TakuSceneCard`, `TakuCard tone="accent"`, a photograph or a Canvas to the edge; in a half tile with `class="flex-1"` |

A smaller shape chooses what matters again: it never holds a full card made small.

## Contract & Reuse Rules

- **Discover before authoring:** Call `genui/projects/find` first. Only revisions owned by the current Android user that are marked `reusable:true`, `sourceIndependentOfConversation:true`, and `mountVerified:true` (confirmed mounted with a rendered frame via `genui/views/get`) are returned.
- **Reuse without recompiling:** Submit `project: {"projectId":"...","projectRevision":N}` to bind an existing revision to a new `presentationRef` with new `params`. Compatible cached artifacts return `reused:true`.
- **Adapt / derive:** Call `genui/projects/get` to read authorized source, then submit modified source with `derivedFrom: {"projectId":"...","projectRevision":N}`. Prior revisions and existing presentation bindings remain untouched.
- **After an update of NSH or `taku-ui`:** Taku Assistant compiles stored projects again by itself, under the same `artifactKey`. A surface that is told a bundle is outdated calls `genui/projects/recompile`, which gives the project another round once its retries are spent. `recompiling:true` means it is being compiled or will be shortly; `false` means there is nothing to wait for: with `compiled:true` it is current, and otherwise its source was refused by this version, or no project of yours has that ID, revision and key. Rounds under way are not repeated.
- **Data vs source revisions:** Business data updates use `genui/views/pushData` (`host.on("taku.data", ...)`), avoiding recompilation. Source or asset changes compile a new `projectRevision` while Chat turn, Panel, and Feed IDs stay stable.
- **State outlives the view:** the last `state` a project reports with `taku.state` is kept for its `presentationRef` and given back as `host.params.state` when the same `projectId` is mounted there again, unless its `params` carry a `state` of their own. Only Panels and ordinary Feed cards are kept: a card in Chat, one of a system service (`feed:rec.connector.*`, `feed:memory.*`, `feed:dining.calendar.*`), and what `taku.ready` reports are not.
- **`className`:** a `.tsx` or `.jsx` file is compiled with React's `className` attribute read as `class`. Write `class`; the declarations know nothing else.
- **A new version takes over once it draws:** `genui/views/get` returns `confirmed:true` after the first frame of the bound project. One that fails before that is replaced by the last version that drew, or by the text fallback, and is named in `refused` with its `code`; fix the source and submit again.
- **Unused projects are deleted:** a project that no view, card or recent build has used for 7 days is marked, except the 64 most recently used reusable ones, and goes a day or more later. Finding, reading or reusing it, or a card that names it, takes the mark away. Nothing is deleted while Home cannot say which cards it holds.
- **`taku-ui`:** Always available from the fixed on-device dependency set (`import { TakuSurface, TakuCard, TakuButton, TakuChip, TakuBadge, TakuInput, TakuTabs, TakuDialog, TakuKeyValue, TakuSectionHeader, TakuEmptyState, TakuDivider, TakuSwitch, TakuSlider, TakuProgress, TakuSceneCard, TakuGlassFrame, TakuMetric, TakuRoute, TakuChange, TakuMatrixCell, TakuSegmentedBar, TakuRingGauge, TakuDotGrid, TakuDotGlyph, TakuIcon, TakuPlane, TakuPill, TakuStatRow, TakuMotion, TakuTokens } from "taku-ui"`). Full docs, `.d.ts` declarations, and tokens are returned by `genui/capabilities`.
- **Home Feed publication (`taku-nsh-1`):** `feed/publish` and `feed/generate` require `ui.catalog:"taku-nsh-1"` with `ui.project: {presentationRef, projectId, projectRevision, artifactKey, buildId, params?}`; take them from the compiled build. `feed/publish` also takes `ui.brief` (what the body is for, at most 1000 characters, quoting none of the card) with `ui.params`: the card appears at once with its summary and buttons, and gets a body designed on the phone afterwards. `ui.body:"summary"` instead of a brief wants no body. Home draws the buttons of both below the body, so with `actions` their `layout` must be `span:"full"`, `surface:"card"`. Legacy `taku-feed-1` publication is rejected with `LEGACY_FORMAT_RETIRED`; historical legacy records show their stored readable `summary`.
- **Automatic reminders cards (`feed:rec.connector.*`)** belong to the task service, which compiles their projects itself and publishes them with their reply actions and times (see [services](services.md)). A submit for such a ref without `skipAutoPublish:true` is refused with `RESERVED_PRESENTATION`, and one with it only compiles: these cards have no binding, so `genui/views/get` has no `params` for them. Read what they say with `feed/get`.
- **Card actions:** the body of a card published with `ui.project` runs one of its card's own actions with `host.call("taku.action", {actionId, values?})`; Home checks it like `feed/action` and records it as use of the card (`origin:"gui"`, `via:"card"`). An action that needs the user's own confirmation opens Home's prompt or sheet instead of running.

## Permissions & Errors

- Trusted callers (`UID 0 / 1000 / 2000` and platform-signed components) have direct access. Ordinary third-party apps are governed by `content://org.agentos.assistant.permissions` (default `deny`): `genui/capabilities` requires `taku.control`; all other `genui/*` methods require `taku.root`.
- Common errors: `INVALID_ARGUMENT`, `INVALID_PROJECT`, `INVALID_ASSET`, `REMOTE_IMPORT_FORBIDDEN`, `PROJECT_TOO_LARGE`, `ASSET_TOO_LARGE`, `OUTPUT_TOO_LARGE`, `COMPILE_FAILED`, `COMPILER_TIMEOUT`, `COMPILER_BUSY`, `COMPILER_OUTDATED` (the card compiler and Taku Assistant are of different versions; submit again once both are updated), `VERSION_CONFLICT`, `DATA_REVISION_CONFLICT`, `IDEMPOTENCY_CONFLICT`, `PROJECT_NOT_FOUND`, `BUILD_NOT_FOUND`, `BUILD_NOT_COMPILED`, `VIEW_NOT_FOUND`, `VIEW_NOT_MOUNTED`, `RECEIPT_NOT_FOUND`, `RENDER_HOST_UNAVAILABLE`, `LEGACY_FORMAT_RETIRED`, `RESERVED_PRESENTATION`, `PERMISSION_DENIED`.

## Native Broker Tool (`taku_phone.genui`)

Actions: `capabilities`, `find_projects`, `get_project`, `submit_project`, `list_builds`, `get_build`, `cancel_build`, `open_build`, `get_view`, `push_data`, `dispatch_operation`, `get_receipt`. `submit_project` without a `presentationRef` is refused with `INVALID_ARGUMENT`. Interrupting a turn automatically cancels any pending build submitted during that turn.

## Writing the project

### Syntax

- Import primitives from "nsh" ({ host, mount, signal, token, Text, View, Scroll, Canvas, List }) and components from "taku-ui". There is no Pressable: use TakuButton, or Button from "nsh/base" around any shape of your own.
- Use class="..." (NEVER className="..."). The root is <TakuSurface>, which gives text its color and the card its inset.
- End App.tsx with mount(App); an export default alone renders blank.
- Read a signal with s() and write it with s.set(next) or s.update(fn), never s.value or useState. A component runs once; only JSX expressions that read a signal run again.
- What the user sets must survive leaving the page: start from host.params?.state and call host.call("taku.state", { state: { ... }, operations: [] }) after every change. The host gives the last state back.
- Long lists: <List each={rows} estimatedItemSize={44}>{(item) => <Text>{item().label}</Text>}</List>.
- Charts: import { Plot, Bar, Grid, PlotAxis } from "nsh/base/plot"; <Plot data={rows} xScale={{ type: "band", paddingInner: 0.3, paddingOuter: 0.2 }} yScale={{ type: "linear", domain: [lo, hi] }} style={{ height: 180 }}><Bar value="temp" cornerRadii={4} style={{ fill: token("chart-1") }} /><PlotAxis placement="bottom" /><PlotAxis placement="left" /></Plot>.
- Motion runs on the UI thread: TakuMotion for an entrance, class="transition-all duration-150" for a state change, createMotion() with style={m.style} and m.play("shake"), createAnimatedValue(0) with x.spring(1) or x.timing(1, { duration: 240 }) in a style or a Canvas, LayoutAnimation before a layout change.

### Layout

- Choose the shape first. Feed layout surface "media" is a card that is a picture: TakuRoute variant="card", TakuSceneCard or TakuCard tone="accent"; with span "half" a square: TakuRoute variant="tile" or a TakuSceneCard class="aspect-square". Surface "control" is one TakuPill or TakuRoute variant="pill". Surface "card" is everything else, plain.
- A scene is for a place or a moment (a flight, a trip, a hotel, tonight's sky): TakuSceneCard scene="sky" (day in light, stars in dark), "sunset", "emerald" or "aurora", its title on the scene and the facts in one TakuGlassFrame, whose footer holds a price or gate and one button. Money, habits, lists and controls stay on the plain surface.
- A flight, train or ride is TakuRoute, never redrawn from text: variant="card" with carrier, number, booked, duration, fact={{ value: "$580", label: "Premium" }}, action={<TakuButton variant="secondary" ... />}. A changed gate, price or time is TakuChange, on TakuCard tone="accent" when it cannot wait.
- Show other data in its own shape, never as a column of text lines: TakuSegmentedBar legend for how a whole divides, TakuRingGauge for one share (variant="half" above a button), TakuDotGrid for progress in days, TakuMatrixCell for a grid the user fills in (tone="brand" for today), TakuDotGlyph for weather, air or charge, TakuStatRow for a list of amounts.
- A card's title is small and quiet (title, icon={<TakuIcon name="locate" />}, trailing="10 min ago"); its content is the headline: one TakuMetric with its unit on the baseline (value="80" unit="/200 GB"), at least twice the size of anything else. At most three text sizes beside it, gap-2 within a group, gap-4 between groups, values on the right edge.
- Color has a job. Ink and grays carry a plain card; #FF5A1F (tone="brand", bg-accent) marks its one part that matters now: the largest share, today, the new gate. Green, yellow and red say how much is left or a state; TakuBadge only an exception. Take colors from classes and tokens, so light and dark both work, unless the user names a palette.
- No box in a box: space before a line, a line before a fill, a fill before a frame. The glass frame of a scene is the one exception, once. No small label above a title, no 01/02 numbering.
- Say each fact once and let the form explain itself. Never write how to use it ("tap to check, tap again to undo"), what it cannot do ("refresh is not supported"), where the data came from, or a disabled button for either.
- At most one main button, named for its result: "Reply to Ada", "Pay $12", "Show boarding pass". Never "OK", "Confirm" or "View". variant="brand" on a plain card, "secondary" on glass, the default on an accent card; any other is "secondary" or "ghost".
- The components are a start, not a limit: for a look, a drawing or a motion the user wants, compose Canvas, Plot, createMotion, createAnimatedValue and transitions. Motion explains a change or an arrival, once, under 300 ms and without overshoot. Nothing loops, and nothing grows from zero.

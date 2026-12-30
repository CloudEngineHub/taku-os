# On-device NSH GenUI (`genui/*`)

Use the [shell helpers and access rules](../SKILL.md) for these commands (`D=content://org.agentos.assistant.open-access`).

Taku OS compiles model-authored **NSH TSX projects** (with `taku-ui`; `genui/capabilities` names both versions) on the phone inside an isolated non-privileged compiler worker (`org.agentos.nshgenui:compiler`) and renders them natively through `NshView` (`org.agentos.nshgenui`, zero network permissions, inline `SurfaceControlViewHost` embedding for Chat, Panels, and Home Feed plus dedicated full-screen fallback).

## Commands (`content://org.agentos.assistant.open-access`)

```sh
D=content://org.agentos.assistant.open-access
taku_call "$D" genui/capabilities '{}'
taku_call "$D" genui/projects/find '{"presentationRef":"panel:lakers-tonight","query":"scoreboard"}'
taku_call "$D" genui/projects/get '{"projectId":"proj-abc","projectRevision":1}'
taku_call "$D" genui/projects/recompile '{"projectId":"proj-abc","projectRevision":1,"artifactKey":"art-abc"}'
taku_call "$D" genui/builds/submit '{"requestId":"req-1","presentationRef":"chat:THREAD_ID","threadId":"THREAD_ID","expectedProjectRevision":0,"project":{"purpose":"Live basketball scoreboard","entry":"App.tsx","files":{"App.tsx":"..."},"reusable":true,"sourceIndependentOfConversation":true},"params":{"gameId":"g1","homeTeam":"Lakers","awayTeam":"Warriors"}}'
taku_call "$D" genui/builds/submit '{"requestId":"req-2","presentationRef":"panel:season-tracker","expectedProjectRevision":0,"project":{"projectId":"proj-abc","projectRevision":1},"params":{"gameId":"g2","homeTeam":"Warriors","awayTeam":"Celtics"}}'
taku_call "$D" genui/builds/list '{"presentationRef":"panel:lakers-tonight"}'
taku_call "$D" genui/builds/get '{"buildId":"bld-123"}'
taku_call "$D" genui/builds/cancel '{"buildId":"bld-123","requestId":"cancel-1"}'
taku_call "$D" genui/builds/open '{"buildId":"bld-123"}'
taku_call "$D" genui/views/get '{"presentationRef":"panel:lakers-tonight"}'
taku_call "$D" genui/views/pushData '{"presentationRef":"panel:lakers-tonight","data":{"homeScore":102,"awayScore":98}}'
taku_call "$D" genui/views/dispatch '{"presentationRef":"panel:lakers-tonight","projectRevision":1,"requestId":"op-1","operationId":"switchTab","args":{"tab":"box"}}'
taku_call "$D" genui/views/receipts/get '{"receiptId":"rcpt-123"}'
```

## Where a card lives

Every submit names its place in `presentationRef`.

| `presentationRef` | For |
|---|---|
| `chat:<threadId>` | **Chat, the default.** Every card that answers the user, right under the answer in that conversation. Nobody has to ask for it to be shown there. Each turn has a card of its own: a submit with its `turnId` (without one, the turn under way) is for `chat:<threadId>:<turnId>`, which the answer returns, and starts at `expectedProjectRevision` 0. `genui/views/*` for `chat:<threadId>` means the card of the turn under way, else the one of the conversation that changed last. |
| `panel:<slug>` | **Panels.** A collection of cards on one subject that the user keeps and comes back to: a trip, a plan, a tracker, a dashboard, a calculator. The Agent adds a card that belongs in one by itself and says which Panel it was added to, and always adds one when the user asks. |
| `feed:<slug>` | **Home Feed.** An inbox of events, filled by Taku's Feed agent and the system's own services, which decide what deserves a reminder and when it expires. A conversation cannot add to it: a submit that carries a `threadId` is refused with `FEED_NOT_FROM_CHAT`. |

The same slug updates the same card or Panel. To put a card of the conversation in a Panel, submit the same `{projectId, projectRevision}` for `panel:<slug>`; to add to a Panel that exists, read its project with `genui/views/get` and `genui/projects/get` and submit a revision that has the new card beside the ones already there.

A Feed publisher also gives its card a `layout` beside `presentationRef`. Without one it is a full-width card; a new version without one keeps the layout it had.

| `layout` | Shape | Body |
|---|---|---|
| `{"span":"full","surface":"card"}` | Full width, as high as its content, up to 640 | A complete card |
| `{"span":"half","surface":"card"}` | A square tile; two tiles stand side by side | One `TakuMetric`, `TakuRingGauge` or `TakuDotGlyph` and a line below |
| `{"span":"full","surface":"control"}` | A capsule 64 high in a row of its own, never beside a tile | `TakuPill`, `TakuRoute variant="pill"` or a slider alone |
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
- **`taku-ui`:** Always available from the fixed on-device dependency set (`import { TakuSurface, TakuCard, TakuButton, TakuPressable, TakuChip, TakuBadge, TakuInput, TakuTabs, TakuSegmented, TakuDialog, TakuKeyValue, TakuSectionHeader, TakuEmptyState, TakuDivider, TakuSwitch, TakuSlider, TakuProgress, TakuSceneCard, TakuGlassFrame, TakuMetric, TakuRollingNumber, TakuTextRoll, TakuRoute, TakuChange, TakuMatrixCell, TakuSegmentedBar, TakuRingGauge, TakuDotGrid, TakuDotGlyph, TakuIcon, TakuBrandMark, TakuPlane, TakuPill, TakuStatRow, TakuMotion, TakuTokens } from "taku-ui"`). Full docs, `.d.ts` declarations, and tokens are returned by `genui/capabilities`.
- **Home Feed publication (`taku-nsh-1`):** `feed/publish` and `feed/generate` require `ui.catalog:"taku-nsh-1"` with `ui.project: {presentationRef, projectId, projectRevision, artifactKey, buildId, params?}`; take them from the compiled build. `feed/publish` also takes `ui.brief` (what the body is for, at most 1000 characters, quoting none of the card) with `ui.params`: the card appears at once with its summary and buttons, and gets a body designed on the phone afterwards. `ui.body:"summary"` instead of a brief wants no body. Home draws the buttons of both below the body, so with `actions` their `layout` must be `span:"full"`, `surface:"card"`. Legacy `taku-feed-1` publication is rejected with `LEGACY_FORMAT_RETIRED`; historical legacy records show their stored readable `summary`.
- **Pinned to the top:** the user can keep a card as a pill above the Feed. `pin: {"label":"HND → KIX","value":"18:20","glyph":"plane"}` beside `layout` in `genui/builds/submit` says what is left of it there; without it Taku Assistant takes them from the title and the summary. The glyphs: `bag`, `bolt`, `book`, `bowl`, `calendar`, `car`, `chat`, `check`, `cloud`, `cup`, `dumbbell`, `heart`, `home`, `list`, `lock`, `moon`, `music`, `photo`, `pin`, `plane`, `spark`, `sun`, `timer`, `train`, `trophy`, `wallet`.
- **Automatic reminders cards (`feed:rec.connector.*`)** belong to the task service, which compiles their projects itself and publishes them with their reply actions and times (see [services](services.md)). A submit for such a ref without `skipAutoPublish:true` is refused with `RESERVED_PRESENTATION`, and one with it only compiles: these cards have no binding, so `genui/views/get` has no `params` for them. Read what they say with `feed/get`.
- **Card actions:** the body of a card published with `ui.project` runs one of its card's own actions with `host.call("taku.action", {actionId, values?})`; Home checks it like `feed/action` and records it as use of the card (`origin:"gui"`, `via:"card"`). An action that needs the user's own confirmation opens Home's prompt or sheet instead of running.

## Permissions & Errors

- Trusted callers (`UID 0 / 1000 / 2000` and platform-signed components) have direct access. Ordinary third-party apps are governed by `content://org.agentos.assistant.permissions` (default `deny`): `genui/capabilities` requires `taku.control`; all other `genui/*` methods require `taku.root`.
- Common errors: `INVALID_ARGUMENT`, `INVALID_PROJECT`, `INVALID_ASSET`, `REMOTE_IMPORT_FORBIDDEN`, `PROJECT_TOO_LARGE`, `ASSET_TOO_LARGE`, `OUTPUT_TOO_LARGE`, `INVALID_PROPS` (a `taku-ui` component is given a prop it does not have, or not one it needs; the message names the line, the prop and all that it takes), `COMPILE_FAILED`, `COMPILER_TIMEOUT`, `COMPILER_BUSY`, `COMPILER_OUTDATED` (the card compiler and Taku Assistant are of different versions; submit again once both are updated), `VERSION_CONFLICT`, `DATA_REVISION_CONFLICT`, `IDEMPOTENCY_CONFLICT`, `PROJECT_NOT_FOUND`, `BUILD_NOT_FOUND`, `BUILD_NOT_COMPILED`, `VIEW_NOT_FOUND`, `VIEW_NOT_MOUNTED`, `RECEIPT_NOT_FOUND`, `RENDER_HOST_UNAVAILABLE`, `LEGACY_FORMAT_RETIRED`, `RESERVED_PRESENTATION`, `FEED_NOT_FROM_CHAT` (the Home Feed takes no cards from a conversation; use `chat:` or `panel:`), `PERMISSION_DENIED`.

## Native Broker Tool (`taku_phone.genui`)

Actions: `capabilities`, `find_projects`, `get_project`, `submit_project`, `list_builds`, `get_build`, `cancel_build`, `open_build`, `get_view`, `push_data`, `dispatch_operation`, `get_receipt`. `submit_project` without a `presentationRef` is refused with `INVALID_ARGUMENT`, and one for `feed:<slug>` with `FEED_NOT_FROM_CHAT`. Interrupting a turn automatically cancels any pending build submitted during that turn.

## Writing the project

### Syntax

- Import primitives from "nsh" ({ host, mount, signal, token, Text, View, Scroll, Canvas, List }) and components from "taku-ui". There is no Pressable: use TakuButton, or TakuPressable around any shape of your own.
- Use class="..." (NEVER className="..."). The root is <TakuSurface>, which gives text its color and the card its inset.
- End App.tsx with mount(App); an export default alone renders blank.
- Read a signal with s() and write it with s.set(next) or s.update(fn), never s.value or useState. A component runs once; only JSX expressions that read a signal run again.
- What the user sets must survive leaving the page: start from host.params?.state and call host.call("taku.state", { state: { ... }, operations: [] }) after every change. The host gives the last state back.
- Long lists: <List each={rows} estimatedItemSize={44}>{(item) => <Text>{item().label}</Text>}</List>.
- Charts: import { Plot, Bar, Grid, PlotAxis } from "nsh/base/plot"; <Plot data={rows} xScale={{ type: "band", paddingInner: 0.3, paddingOuter: 0.2 }} yScale={{ type: "linear", domain: [lo, hi] }} style={{ height: 180 }}><Bar value="temp" cornerRadii={4} style={{ fill: token("chart-1") }} /><PlotAxis placement="bottom" /><PlotAxis placement="left" /></Plot>.
- Motion runs on the UI thread, and the components bring theirs: give them the new value and do not animate it yourself. TakuRollingNumber and TakuTextRoll do it for text of your own. For the rest: TakuMotion for an entrance, class="transition-all duration-200" for a state change, createMotion() with style={m.style} and m.play("shake"), createAnimatedValue(0) with x.spring(1) or x.timing(1, { duration: 300 }) in a style or a Canvas.

### Layout

- Choose the shape first. Feed layout surface "media" is a card that is a picture: TakuRoute variant="card", TakuSceneCard or TakuCard tone="accent"; with span "half" a square: TakuRoute variant="tile" or a TakuSceneCard class="aspect-square". Surface "control" is one TakuPill, TakuRoute variant="pill" or a slider, over the full width: span "half" pairs two squares only. Surface "card" is everything else, plain.
- A scene is for a place or a moment (a flight, a trip, a hotel, tonight's sky): TakuSceneCard scene="sky" (day in light, stars in dark), "sunset", "emerald" or "aurora", its title on the scene and the facts in one TakuGlassFrame, whose footer holds a price or gate and one button.
- A flight, train or ride is TakuRoute, never redrawn from text: variant="card" with from and to ({ code: "HND", label: "东京羽田", time: "08:10" }), carrier (the airline's or line's own name, whose mark is drawn by itself; left out when unknown, never "航班" or "Flight"), number, booked?: string | boolean ("已值机", or true for "Flight booked"; left out or false until it is), duration, fact={{ value: "$580", label: "Premium" }}. Look the times up first; one that stays unknown is left out, and the code is the large line. The card always holds something to press: times={[{ from: "08:10", to: "09:25", label: "Morning" }, ...]} with onChoose={({ index }) => ...} for real departures to choose from (index counts in times; the choice also changes number and duration to that departure's), else action={<TakuButton variant="secondary" ... />}. A changed gate, price or time is TakuChange, on TakuCard tone="accent" when it cannot wait.
- Show other data in its own shape, never as a column of text lines: TakuSegmentedBar at its full height of 64 for how a whole divides (total keeps what is left as the hatched end; never a thin bar with a legend), TakuSlider for an amount the user sets, with the TakuMetric it changes above it, TakuRingGauge for one share (variant="half" above a button), TakuDotGrid for progress in days, TakuMatrixCell for a grid the user fills in (tone="brand" for today), TakuDotGlyph for a sign, TakuStatRow for a list of amounts, TakuSegmented to choose a size, a unit or a range. Something with several sides (habits, a trip, a plan) is a Panel of two or three cards, each with one of them: the days as a TakuDotGrid, the week as TakuMatrixCell to fill in, the share done as a TakuRingGauge, all from the same signals.
- TakuDotGlyph is one sign made of dots, to lead a pill or stand beside a large number. Its names: sun, partly-cloudy, cloud, rain, snow, bolt, wind, fog, moon (a clear night), sunrise, sunset; sleep, heart, focus; humidity, leaf (air), flame (heating), energy, lamp, air-conditioner; ball, golf, hockey, racing, trophy, run, walk; plane, train, car, pin; file, lock, quote (a summary). A charge is power-low, power-medium or power-high, each in its own color, or a bolt with an exact level.
- A card's header is small and quiet: the app, publisher or service its data is from, by name and with its mark (icon={<TakuBrandMark name="Starbucks" />}, or a logo that is a file of the project: import logo from "./assets/logo.png", icon={logo}), or the subject (title, the TakuIcon that means it, trailing="10 min ago"). Name only a source you know. One thing in the card draws the eye: a cover, a drawing, a grid, a sentence, or for an amount or a measure one large TakuMetric (value="80" unit="/200 GB"). At most three text sizes beside it, gap-2 within a group, gap-4 between groups, values on the right edge.
- Color has a job. Ink and grays carry the controls; #FF5A1F (tone="brand", bg-accent) marks the one part that matters now: the largest share, today, the new gate, or a whole card that cannot wait. Green, yellow and red say how much is left or a state; TakuBadge only an exception. Controls, text and grounds take classes and tokens, so light and dark both work; a cover, a photograph, a map, a brand and data keep colors of their own, as does a palette the user names.
- Never put a whole card in a card. Space groups first; where a part has to stand apart, a quoted message, a chart, a map, give it one neutral ground inside the card (bg-muted with rounded-md, rounded-lg or rounded-xl), or on a scene the glass frame. No small label above a title, no 01/02 numbering.
- Say each fact once and let the form explain itself. Never write how to use it ("tap to check, tap again to undo"), what it cannot do ("refresh is not supported"), or a disabled button for either.
- At most one main button, named for its result: "Reply to Ada", "Pay $12", "Show boarding pass". Never "OK", "Confirm" or "View". TakuButton takes variant?: "primary" | "secondary", also "ghost", "destructive" and "brand", and no "default": the main one leaves it out or says "primary", black in light and white in dark; on glass "secondary". Any other is "secondary" or "ghost". variant="brand" is only for what cannot wait.
- The components are a start, not a limit: for a look, a drawing, an interaction or a style of the user's own, compose Canvas, Plot, createMotion, createAnimatedValue and transitions freely. Motion says what changed: a digit turns, a fill slides, a route is drawn, dots light up one after the other, a small spring or pulse lands it. An entrance or a demonstration plays once; only what is going on now, music or a timer, may loop, and stops with it. With reduceMotion() all is where it ends at once.

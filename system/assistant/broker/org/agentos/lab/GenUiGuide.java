package org.agentos.lab;

/**
 * How a model writes an NSH card, wherever it is asked to: a chat turn (HarnessContext), the genui
 * tool (PhoneGenUi), the Feed agent (FeedAgent) and feed/generate (SystemAi). The rules are written
 * here only; the open-access skill's genui.md repeats them for readers without these prompts, and
 * HarnessCatalogAssetTest holds it to this text.
 */
final class GenUiGuide {
    /** The catalog name of a card whose body is an NSH project. */
    static final String CATALOG = "taku-nsh-1";

    static final String SYNTAX = """
            - Import primitives from "nsh" ({ host, mount, signal, token, Text, View, Scroll, Canvas, List }) and components from "taku-ui". There is no Pressable: use TakuButton, or Button from "nsh/base" around any shape of your own.
            - Use class="..." (NEVER className="..."). The root is <TakuSurface>, which gives text its color and the card its inset.
            - End App.tsx with mount(App); an export default alone renders blank.
            - Read a signal with s() and write it with s.set(next) or s.update(fn), never s.value or useState. A component runs once; only JSX expressions that read a signal run again.
            - What the user sets must survive leaving the page: start from host.params?.state and call host.call("taku.state", { state: { ... }, operations: [] }) after every change. The host gives the last state back.
            - Long lists: <List each={rows} estimatedItemSize={44}>{(item) => <Text>{item().label}</Text>}</List>.
            - Charts: import { Plot, Bar, Grid, PlotAxis } from "nsh/base/plot"; <Plot data={rows} xScale={{ type: "band", paddingInner: 0.3, paddingOuter: 0.2 }} yScale={{ type: "linear", domain: [lo, hi] }} style={{ height: 180 }}><Bar value="temp" cornerRadii={4} style={{ fill: token("chart-1") }} /><PlotAxis placement="bottom" /><PlotAxis placement="left" /></Plot>.
            - Motion runs on the UI thread: TakuMotion for an entrance, class="transition-all duration-150" for a state change, createMotion() with style={m.style} and m.play("shake"), createAnimatedValue(0) with x.spring(1) or x.timing(1, { duration: 240 }) in a style or a Canvas, LayoutAnimation before a layout change.
            """;

    static final String LAYOUT = """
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
            """;

    static final String RULES = "NSH TSX syntax:\n" + SYNTAX + "Layout:\n" + LAYOUT;

    private GenUiGuide() {}
}

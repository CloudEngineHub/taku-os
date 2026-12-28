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
            - One focal point per card: the fact the user came for, in TakuMetric or class="font-display text-5xl tabular-nums", at least twice the size of anything else. The rest is quiet: text-sm, text-muted-foreground.
            - Show data in its own shape, never as a column of text lines: TakuRoute for a trip, TakuMatrixCell for habits by day or seats, TakuSegmentedBar for how a whole divides, TakuRingGauge for one share, TakuStatRow for a list of amounts, TakuPill for one line of state.
            - The components are a start, not a limit. When the user wants a look, a drawing or a motion of their own, compose it freely with Canvas, Plot, createMotion, createAnimatedValue and transitions.
            - Keep nine tenths of a card in ink on its surface. The signal color #FF5A1F (tone="brand", bg-accent) marks the single thing that matters now; green, yellow and red only say a state. Take colors from classes and tokens, so light and dark both work, unless the user names a palette.
            - Hierarchy comes from size, weight and space: at most three text sizes beside the focal one, gap-2 within a group, gap-4 or more between groups. Values line up on the right edge, names on the left.
            - No box in a box: space before a line, a line before a fill, a fill before a frame. No border around a filled block, no small label above a title, no 01/02 numbering.
            - Say each fact once and let the form explain itself. Never write how to use it ("tap to check, tap again to undo"), what it cannot do ("refresh is not supported"), where the data came from, or a disabled button for either.
            - At most one primary button (variant="brand"), named for its result: "Reply to Ada", "Pay $12". Never "OK", "Confirm" or "View". Any other is "secondary" or "ghost".
            - TakuBadge marks an exception (late, failed, running low), never a count such as "3 items" or a normal state.
            - Motion explains a change or an arrival, once, under 300 ms and without overshoot. Nothing loops, and nothing grows from zero.
            """;

    static final String RULES = "NSH TSX syntax:\n" + SYNTAX + "Layout:\n" + LAYOUT;

    private GenUiGuide() {}
}

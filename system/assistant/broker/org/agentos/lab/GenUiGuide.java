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
            - Import primitives from "nsh" ({ host, mount, signal, token, Text, View, Scroll, Canvas, List }) and components from "taku-ui".
            - End App.tsx with mount(App); an export default alone renders blank.
            - Read a signal with s() and write it with s.set(next) or s.update(fn), never s.value or useState. A component runs once; only JSX expressions that read a signal run again.
            - Long lists: <List each={rows} estimatedItemSize={44}>{(item) => <Text>{item().label}</Text>}</List>.
            - Charts: import { Plot, Bar, Grid, PlotAxis } from "nsh/base/plot"; <Plot data={rows} xScale={{ type: "band", paddingInner: 0.3, paddingOuter: 0.2 }} yScale={{ type: "linear", domain: [lo, hi] }} style={{ height: 180 }}><Bar value="temp" cornerRadii={4} style={{ fill: token("chart-1") }} /><PlotAxis placement="bottom" /><PlotAxis placement="left" /></Plot>.
            """;

    static final String LAYOUT = """
            - One focal point per card: the fact the user came for, largest. At most one primary button (variant="brand"); any other is "secondary" or "ghost".
            - TakuBadge marks an exception (late, failed, running low), never a count such as "3 items" or a normal state, and never the brand color for decoration.
            - Say each fact once. Delete every sentence the user can act without: what the card is, how it works, where the data came from.
            - Color only carries meaning (a state, the one action) and only comes from Taku's classes and tokens: never a hex value, gradient or tint for looks.
            - No card inside a card, no border around a filled block, no small label above a title, no 01/02 numbering.
            - Hierarchy comes from size, weight and space: at most three text sizes, gap-2 within a group, gap-4 between groups.
            - A button names its result: "Reply to Ada", "Pay $12". Never "OK", "Confirm" or "View".
            """;

    static final String RULES = "NSH TSX syntax:\n" + SYNTAX + "Layout:\n" + LAYOUT;

    private GenUiGuide() {}
}

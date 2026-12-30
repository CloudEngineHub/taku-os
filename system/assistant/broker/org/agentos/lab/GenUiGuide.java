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
            - Import primitives from "nsh" ({ host, mount, signal, token, Text, View, Scroll, Canvas, List }) and components from "taku-ui". There is no Pressable: use TakuButton, or TakuPressable around any shape of your own.
            - Use class="..." (NEVER className="..."). The root is <TakuSurface>, which gives text its color and the card its inset.
            - End App.tsx with mount(App); an export default alone renders blank.
            - Read a signal with s() and write it with s.set(next) or s.update(fn), never s.value or useState. A component runs once; only JSX expressions that read a signal run again.
            - What the user sets must survive leaving the page: start from host.params?.state and call host.call("taku.state", { state: { ... }, operations: [] }) after every change. The host gives the last state back.
            - Long lists: <List each={rows} estimatedItemSize={44}>{(item) => <Text>{item().label}</Text>}</List>.
            - Charts: import { Plot, Bar, Grid, PlotAxis } from "nsh/base/plot"; <Plot data={rows} xScale={{ type: "band", paddingInner: 0.3, paddingOuter: 0.2 }} yScale={{ type: "linear", domain: [lo, hi] }} style={{ height: 180 }}><Bar value="temp" cornerRadii={4} style={{ fill: token("chart-1") }} /><PlotAxis placement="bottom" /><PlotAxis placement="left" /></Plot>.
            - Motion runs on the UI thread, and the components bring theirs: give them the new value and do not animate it yourself. TakuRollingNumber and TakuTextRoll do it for text of your own. For the rest: TakuMotion for an entrance, class="transition-all duration-200" for a state change, createMotion() with style={m.style} and m.play("shake"), createAnimatedValue(0) with x.spring(1) or x.timing(1, { duration: 300 }) in a style or a Canvas.
            """;

    static final String LAYOUT = """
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
            """;

    static final String RULES = "NSH TSX syntax:\n" + SYNTAX + "Layout:\n" + LAYOUT;

    private GenUiGuide() {}
}

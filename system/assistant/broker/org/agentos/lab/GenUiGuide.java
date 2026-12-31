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
            - Import primitives from "nsh" ({ host, mount, signal, token, Text, View, Image, Scroll, Canvas, List }) and components from "taku-ui". There is no Pressable: use TakuButton, or TakuPressable around any shape of your own.
            - Use class="..." (NEVER className="..."). The root is <TakuSurface>, which gives text its color and the card its inset.
            - End App.tsx with mount(App); an export default alone renders blank.
            - Read a signal with s() and write it with s.set(next) or s.update(fn), never s.value or useState. A component runs once; only JSX expressions that read a signal run again.
            - Report what the user sets: start from host.params?.state and call host.call("taku.state", { state: { ... }, operations: [] }) after every change. The host gives the last state back only on a Panel or an ordinary Feed card, where the same presentationRef shows the same projectId again; a params.state that is not empty comes before it. In Chat and on feed:rec.connector.*, feed:memory.* and feed:dining.calendar.* cards the state is temporary. An edit there that has to last must be written to the authoritative store of its data; say that it is saved only once that store has confirmed it.
            - Long lists: <List each={rows} estimatedItemSize={44}>{(item) => <Text>{item().label}</Text>}</List>.
            - A picture is a file of the project, since a card has no network. fetch_card_image answers with { image: "taku-media://cache/...", format: "jpg" }; project.assets names that under a path ending in the format, { "assets/cover.jpg": { "imageRef": "taku-media://cache/..." } }, at most six; the source has import cover from "./assets/cover.jpg" and <Image src={cover} class="w-full h-40 rounded-lg object-cover" accessibilityLabel="..." />. A reference is good for a day; a picture that is gone is drawn as plain gray and named in the build's warnings. Without a reference, or a tool to get one, draw the card without the picture: never write a web address of one into the source.
            - Charts: import { Plot, Bar, Grid, PlotAxis } from "nsh/base/plot"; <Plot data={rows} xScale={{ type: "band", paddingInner: 0.3, paddingOuter: 0.2 }} yScale={{ type: "linear", domain: [lo, hi] }} style={{ height: 180 }}><Bar value="temp" cornerRadii={4} style={{ fill: token("chart-1") }} /><PlotAxis placement="bottom" /><PlotAxis placement="left" /></Plot>.
            - Motion runs on the UI thread, and the components bring theirs: give them the new value and do not animate it yourself. TakuRollingNumber and TakuTextRoll do it for text of your own. For the rest: TakuMotion for an entrance, class="transition-all duration-200" for a state change, createMotion() with style={m.style} and m.play("shake"), createAnimatedValue(0) with x.spring(1) or x.timing(1, { duration: 300 }) in a style or a Canvas.
            """;

    static final String DESIGN = """
            - Size. Large: full width (380), as high as its content; for reading, a list, a comparison, a chart with controls, several steps. Medium: half width, a 182 square (Feed layout span "half"); one value or one small task, no paragraph, at most one action. A pill: one line of state over the full width, one TakuPill or TakuRoute variant="pill" (Feed surface "control"). A card that is a picture to its edge (TakuSceneCard, TakuCoverText, TakuRoute variant="card" or "tile", TakuCard tone="accent") is Feed surface "media"; any other is "card".
            - One focus: a picture, a drawing, a chart, a sentence or one large TakuMetric. Say each fact once, leave out what is not known, and let a list be as high as its rows. Numbers, states and chart shares come from the same records. A message or an article keeps its key words as written. No placeholder, sample or how-to text; no middle dot, dash or semicolon between facts.
            - Header: one small quiet row. The source the data is from, by its mark and name (TakuBrandMark or an imported logo; several: TakuAvatars size={16}), or for a card of Taku's own a TakuIcon and a short title; state, time or place on the right. Never guess a source.
            - Type: font-display only for the large number, code or short title; the rest needs no class. At most three sizes. A unit is small, on its value's baseline and never wraps away from it; "This week" goes on its own line.
            - Space: gap-2 within a group, gap-4 between groups. A part that stands apart gets one bg-muted ground (rounded-md to rounded-xl); never a card in a card, no line or label for decoration.
            - Color: ink and grays carry the card; #FF5A1F (bg-accent, tone="brand") marks the one part that matters now; green, yellow and red only say a state. A chosen option shows by its shape, its place and a short label; filled, it is bg-accent with text-accent-foreground. Use classes and tokens, so light and dark both work; pictures, maps, brands and data keep their colors.
            - Data takes its own shape, never a column of text: a value TakuMetric, a share TakuRingGauge, parts of a whole TakuSegmentedBar, a trend TakuDotTrend or Plot, a score TakuRangeScale, progress TakuDotGrid or TakuSteps, goals TakuRings, amounts TakuStatRow, messages, meetings and stops TakuListRow, tasks TakuCheckRow, a week TakuWeekStrip, a trip TakuRoute, a change TakuChange, posts and pictures TakuPhotoStack, music TakuCover, a headline on a photograph TakuCoverText (shade is the picture's own color), a place TakuSceneCard. Their props are in taku-ui's README.
            - Dots: TakuDotGlyph is one large sign, as beside a large number, in the weather sentence or leading a pill. A sign it has no name for is rows: nine rows of nine characters (a middle dot or stroke) or ten of ten (paired columns), "#" a dot, "." none, one plain silhouette.
            - Actions: a card leads to one next step; one that only informs has no button. Text buttons, at most one primary, named for its result ("Pay $12", never "OK"); a second one is secondary, on its left. A date and a whole task row are pressed as one (TakuPressable around a row of your own). A button is loading while its action runs. What cannot be done now is left out, not disabled; no page dots without pages. An icon only where it is the control (play, pause); a check mark only for what is done. No button, slider or note that only explains or simulates.
            - The components are a start, not a limit: for a look, a drawing, an interaction or a style of the user's own, compose Canvas, Plot, createMotion, createAnimatedValue and transitions freely. Motion says what changed: a digit turns, a fill slides, a route is drawn, dots light up one after the other, a small spring or pulse lands it. An entrance or a demonstration plays once; only what is going on now, music or a timer, may loop, and stops with it. With reduceMotion() all is where it ends at once.
            """;

    static final String RULES = "NSH TSX syntax:\n" + SYNTAX + "Design:\n" + DESIGN;

    private GenUiGuide() {}
}

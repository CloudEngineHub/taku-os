# taku-ui

The Taku design system for NSH TSX projects compiled on the phone. Import from `"taku-ui"`; it is part of the
device's fixed dependency set. `index.d.ts` has every component's props, `tokens.json` every token.

| Component | Use it for |
|---|---|
| `TakuSurface` | The root. Its inset and background fit the surface that shows the project, and text inside takes its color. |
| `TakuCard` | The plain card. `title`, `icon` and `trailing` are one small quiet row; the content is the headline. In the Feed the host draws the frame, and inside another card there is none, so it never makes a box in a box. `tone="accent"` fills it with the brand color for the one thing that cannot wait. |
| `TakuSceneCard` | A card that shows a place: `scene="sky"` (a photograph, day in light and a starry night in dark), `"sunset"`, `"emerald"`, `"aurora"`. Its `title`, `icon` and `trailing` stand on the scene. |
| `TakuGlassFrame` | The frosted frame in a scene card, for its facts. `footer` is the brighter band along the bottom: a price or gate and one `secondary` button. |
| `TakuRoute` | A flight, train or ride: `from` and `to` with `code`, `time`, `date`, `label`; `carrier`, `number`, `duration`, `booked`, `status`, `meta` for a seat or a booking, and `progress` once it is under way. `variant="card"` is the whole scene card with `fact` and `action`, `"tile"` a square for half the width, `"pill"` one line, led by a plane or your `leading`; without one, only the two ends and the arc. |
| `TakuChange` | Something that is now something else, `from` and `to`: a gate, a price, a time. |
| `TakuMetric` | The number the card is about: `value`, a small `unit` on its baseline ("/200 GB"), `size="xl"` for a card that is only this. |
| `TakuSegmentedBar` | How a whole divides, as blocks in a tray: `segments`, `total` (what is left is hatched), `legend`. `variant="ticks"` is a fine scale for one share. |
| `TakuRingGauge` | One share of a whole as a ring with its number inside, colored by how much there is; `variant="half"` is an arch, above a button. |
| `TakuDotGrid` | Progress as dots, `value` of `total`: days, sessions, pages. The last one done takes the brand color. |
| `TakuMatrixCell` | One dot of a grid the user fills in: habits by day, seats, slots. `tone="brand"` marks today, checked or not. Never a grid of buttons. |
| `TakuDotGlyph` | A sign made of dots: `sun`, `partly-cloudy`, `cloud`, `rain`, `wind`, `moon`, `bolt` (with `level`), `leaf`. Leads a pill, or stands beside a large number. |
| `TakuIcon`, `TakuPlane` | A 16 high line glyph for a title row; the airliner that leads a pill about a flight. |
| `TakuStatRow` | A list of amounts: names on the left edge, values on the right, with an optional thin `progress`. |
| `TakuPill` | One line of state, 64 high, with a `leading` sign and a `trailing` value ("23°") or control. It fills a Feed card published as a control. |
| `TakuMotion` | Brings its content in once. Give groups a `delay` of 0, 40, 80 to arrive in order. |
| `TakuButton` | An action. `variant="brand"` for the one the card is for, `secondary` or `ghost` for the rest, `destructive` for a loss. `loading` while it runs; `compact` in a dense row. |
| `TakuChip` | One choice of a few, with `selected`. |
| `TakuTabs` | Two to four views of the same thing. |
| `TakuInput` | A line of text, with `label` and `error`. |
| `TakuSwitch` | A setting that takes effect at once: `checked`, `onChange={({ checked }) => ...}`, `label`. |
| `TakuSlider`, `TakuProgress` | A value in a range; how far something is, from 0 to 100, with `tone` and `height`. |
| `TakuBadge` | An exceptional state: `tone="warning"`, `"destructive"`, ... |
| `TakuKeyValue`, `TakuSectionHeader`, `TakuDivider`, `TakuEmptyState` | Facts, a group's title, a separation space cannot make, nothing to show. |
| `TakuDialog` | A decision that cannot be undone. |

## Styling your own views

Write `class="..."`; NSH has no `className`. Classes read the design system's tokens and follow light and dark by themselves.

- **Type:** `font-display` (Space Grotesk) for the one large number or code, with `tracking-tight`; it has one weight, so size it
  and do not embolden it, and its `tabular-nums` 1 has a foot, so leave that to small figures in columns. Everything else is Hanken Grotesk without a class. `font-mono` for identifiers.
- **Text:** `text-xs` 12, `text-sm` 14, `text-base` 16, `text-xl` 20, `text-3xl` 28, `text-5xl` 40, `text-6xl` 48, with
  `font-medium` or `font-semibold`. `text-foreground` for content, `text-muted-foreground` for the rest.
- **Surfaces:** `bg-muted` for an inset block, `bg-secondary` for a control, `border-border` for a hairline.
- **Scene:** the parts of `TakuSceneCard` for a drawing of your own: `bg-scene-glass-fill` with `border border-scene-glass-rim`, `bg-scene-glass-inner`
  for the band, and `token("scene-sky-high")`, `-middle`, `-low` for a gradient. The text on a scene keeps its usual classes.
- **Signal:** `bg-accent` with `text-accent-foreground` for the one thing that matters now. `bg-status-positive`,
  `bg-status-warning`, `bg-status-critical` and `text-labels-destructive` only say a state.
- **Space:** `gap-1` inside a control, `gap-2` between related items, `gap-4` between groups. **Corners:** `rounded-md`,
  `rounded-lg`, `rounded-xl`, `rounded-full`; an inner corner is the outer one minus the padding.
- **Where no class goes** (a Canvas, a chart's `fill`): `token("chart-1")` to `token("chart-5")` from `"nsh"`, or `TakuTokens`.

## Your own drawings and motion

The components are a start. When the user wants a look of their own, build it: `Canvas` for any drawing, `Plot` from
`"nsh/base/plot"` for charts, `Button` from `"nsh/base"` to make any shape pressable.

- **A state change:** `class="transition-all duration-150 ease-out"`, and `activeStyle={{ transform: [{ scale: 0.97 }] }}` under a finger.
- **An entrance or an accent:** `const m = createMotion({ enter: "fadeInUp" })` with `style={m.style}`, then `m.play("shake")`.
- **A value that moves:** `const x = createAnimatedValue(0)`, bound in a `style` or used as a number in a Canvas, then `x.spring(1)` or
  `x.timing(1, { duration: 240 })`. **A layout that changes:** `LayoutAnimation.easeInEaseOut()` before the change.

All of it runs on the UI thread. Move `transform` and `opacity`, start from `scale` 0.95 and never from 0, stay under 300 ms, and
use `reduceMotion()` to hold still a value you drive yourself.

## What the user sets has to last

A card is mounted again whenever its surface comes back to it. The host keeps the last `state` a project reported and gives it
back as `host.params.state`: read it once at the start, and report after every change.

## Example

```tsx
import { host, mount, signal, Text, View } from "nsh";
import { TakuCard, TakuIcon, TakuMatrixCell, TakuMetric, TakuSegmentedBar, TakuSurface } from "taku-ui";

const HABITS = ["Run", "Read"];
const DAYS = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];

function App() {
  const saved = host.params?.state as { done?: string[] } | undefined;
  const done = signal(saved?.done ?? []);
  const toggle = (cell: string) => {
    done.update((all) => (all.includes(cell) ? all.filter((other) => other !== cell) : [...all, cell]));
    void host.call("taku.state", { state: { done: done() }, operations: [] });
  };
  const share = () => Math.round((done().length * 100) / (HABITS.length * DAYS.length));
  return (
    <TakuSurface>
      <TakuCard title="Habits" icon={<TakuIcon name="check" />} trailing="This week">
        <TakuMetric value={share()} unit="%" size="xl" />
        <TakuSegmentedBar variant="ticks" total={100} segments={[{ value: share() }]} accessibilityLabel={`${share()} % done`} />
        <View class="gap-2">
          {HABITS.map((habit) => (
            <View class="gap-1">
              <Text class="text-sm text-muted-foreground">{habit}</Text>
              <View class="flex-row justify-between">
                {DAYS.map((day) => (
                  <TakuMatrixCell
                    label={day.slice(0, 2)}
                    checked={done().includes(`${habit} ${day}`)}
                    accessibilityLabel={`${habit} ${day}`}
                    onPress={() => toggle(`${habit} ${day}`)}
                  />
                ))}
              </View>
            </View>
          ))}
        </View>
      </TakuCard>
    </TakuSurface>
  );
}

mount(App);
```

# taku-ui

The Taku design system for NSH TSX projects compiled on the phone. Import from `"taku-ui"`; it is part of the
device's fixed dependency set. `index.d.ts` has every component's props, `tokens.json` every token.

| Component | Use it for |
|---|---|
| `TakuSurface` | The root. Its inset and background fit the surface that shows the project; leave them alone. |
| `TakuCard` | The card, with `title`, `subtitle` and `trailing`. In the Feed the host draws the frame, and inside another card there is none, so it never makes a box in a box. |
| `TakuButton` | An action. `variant="brand"` for the one the card is for, `secondary` or `ghost` for the rest, `destructive` for a loss. `loading` while it runs; `compact` in a dense row. |
| `TakuChip` | One choice of a few, with `selected`. |
| `TakuTabs` | Two to four views of the same thing. |
| `TakuInput` | A line of text, with `label` and `error`. |
| `TakuSwitch` | A setting that takes effect at once: `checked`, `onChange={({ checked }) => ...}`, `label`. |
| `TakuSlider`, `TakuProgress` | A value in a range; how far something is, from 0 to 100. |
| `TakuBadge` | An exceptional state: `tone="warning"`, `"destructive"`, ... |
| `TakuKeyValue`, `TakuSectionHeader`, `TakuDivider`, `TakuEmptyState` | Facts, a group's title, a separation space cannot make, nothing to show. |
| `TakuDialog` | A decision that cannot be undone. |

## Styling your own views

Classes read the design system's tokens and follow light and dark by themselves. Never write a color value.

- **Text:** `text-xs` 12, `text-sm` 14, `text-base` 16, `text-xl` 20, `text-3xl` 28, `text-5xl` 40, with
  `font-medium` or `font-semibold`. `text-foreground` for content, `text-muted-foreground` for the rest.
- **Surfaces:** `bg-muted` for an inset block, `bg-secondary` for a control, `border-border` for a hairline.
- **Meaning only:** `bg-status-positive`, `bg-status-warning`, `bg-status-critical`, `text-labels-destructive`, `bg-accents-brand`.
- **Space:** `gap-1` inside a control, `gap-2` between related items, `gap-4` between groups. **Corners:** `rounded-md`, `rounded-lg`, `rounded-xl`, `rounded-full`.
- **Where no class goes** (a Canvas, a chart's `fill`): `token("chart-1")` to `token("chart-5")` from `"nsh"`, or `TakuTokens`.

## Example

```tsx
import { host, mount, signal, Text, View } from "nsh";
import { TakuButton, TakuCard, TakuSurface } from "taku-ui";

function App() {
  const unit = signal<"F" | "C">("F");
  void host.call("taku.state", { state: { unit: unit() }, operations: [] });
  return (
    <TakuSurface>
      <TakuCard title="San Francisco">
        <View class="gap-1">
          <Text class="text-5xl text-foreground">{unit() === "F" ? "58°" : "14°"}</Text>
          <Text class="text-sm text-muted-foreground">Fog until noon, then clear</Text>
        </View>
        <TakuButton
          label={unit() === "F" ? "Show °C" : "Show °F"}
          variant="secondary"
          onPress={() => unit.set(unit() === "F" ? "C" : "F")}
        />
      </TakuCard>
    </TakuSurface>
  );
}

mount(App);
```

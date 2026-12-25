import { host, mount, signal, Text, token, View } from "nsh";
import {
  TAKU_UI_VERSION, TakuBadge, TakuButton, TakuCard, TakuChip, TakuDialog, TakuInput, TakuProgress, TakuSlider, TakuSurface,
  TakuSwitch, TakuTabs, TakuTokens,
} from "taku-ui";

/** One of each control, reporting what it was asked to do. */
function App() {
  const log = signal<string[]>([]);
  const did = (what: string) => log.update((all) => [...all, what]);
  const tab = signal("day");
  const on = signal(false);
  const name = signal("");
  const asking = signal(false);
  const saving = signal(false);
  return (
    <TakuSurface>
      <TakuCard title="Outer" class="self-stretch">
        <Text>{`version ${TAKU_UI_VERSION}`}</Text>
        <TakuCard title="Inner">
          <Text testID="ink" style={{ color: TakuTokens.colors.textPrimary }}>{`ink ${TakuTokens.colors.textPrimary}`}</Text>
        </TakuCard>
        <TakuButton label="Go" variant="brand" onPress={() => did("go")} />
        <TakuButton label="Sending…" loading onPress={() => did("sent twice")} />
        <TakuButton label="Off" disabled compact onPress={() => did("off")} />
        <TakuChip label="Tall" selected onPress={() => did("tall")} />
        <TakuBadge label="Late" tone="warning" />
        <TakuTabs items={[{ id: "day", label: "Day" }, { id: "week", label: "Week" }]} value={tab()} onChange={(id) => { tab.set(id); did(id); }} />
        <TakuSwitch label="Alerts" checked={on()} onChange={({ checked }) => { on.set(checked); did(`alerts ${checked}`); }} />
        <TakuInput label="Name" value={name()} onChange={name.set} error={name() ? undefined : "Enter a name"} />
        <TakuSlider value={20} accessibilityLabel="Share" />
        <TakuProgress value={40} accessibilityLabel="Charge" />
        <TakuButton label="Delete plan" variant="destructive" onPress={() => asking.set(true)} />
        <TakuButton label="Save plan" onPress={() => saving.set(true)} />
        <View testID="ground" style={{ height: token("size-divider"), backgroundColor: token("card") }} />
      </TakuCard>
      <TakuDialog open={asking()} title="Delete this plan?" confirmLabel="Delete" destructive
        onConfirm={() => { did("deleted"); asking.set(false); }} onClose={() => { did("kept"); asking.set(false); }} />
      <TakuDialog open={saving()} title="Save this plan?" onConfirm={() => { did("saved"); saving.set(false); }} />
      <Text>{`did ${log().join(", ")}`}</Text>
      <Text>{`on ${String(host.params.surface)}`}</Text>
    </TakuSurface>
  );
}

mount(App);

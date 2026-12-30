import { host, mount, signal, Text, View } from "nsh";
import {
  TakuAvatars, TakuBrandMark, TakuButton, TakuCard, TakuCheckRow, TakuDotGlyph, TakuIcon, TakuListRow, TakuMetric, TakuProgress, TakuSteps, TakuSurface, TakuWeekStrip,
} from "taku-ui";

const TASKS = ["Apply for a visa", "Prepare SIM card", "Pack the luggage"];
const WEEK = ["S", "M", "T", "W", "T", "F", "S"].map((label, index) => ({ label, date: 8 + index, marked: index === 0 || index === 3 }));
const MEETINGS: Record<number, string> = { 0: "Feed scope review", 3: "Design handoff" };

/** The cards of the design's Panel page, each composed of the library's rows and small parts. */
function App() {
  const saved = host.params?.state as { done?: string[]; day?: number } | undefined;
  const done = signal(saved?.done ?? [TASKS[0]!]);
  const day = signal(saved?.day ?? 0);
  const keep = () => void host.call("taku.state", { state: { done: done(), day: day() }, operations: [] });
  const act = (actionId: string) => () => void host.call("taku.action", { actionId });
  const meeting = () => MEETINGS[day()];
  return (
    <TakuSurface class="gap-3">
      <TakuCard title="Slack" icon={<TakuBrandMark name="Slack" />} trailing="Message 2/3">
        <TakuListRow flag="Relevant" title="Mary" meta="10:42 AM" trailing="#Product" leading={<TakuAvatars items={[{ name: "Mary" }]} size={32} shape="square" />}
          body="The Feed scope is still open for today's review. We need to decide whether the travel flow is part of this prototype." />
        <View class="flex-row gap-2">
          <View class="flex-1"><TakuButton variant="secondary" label="Add to tasks" onPress={act("add-task")} /></View>
          <View class="flex-1"><TakuButton icon="sparkles" label="Reply" onPress={act("reply")} /></View>
        </View>
      </TakuCard>
      <TakuCard title="Ramen Zen" icon={<TakuIcon name="locate" />} trailing="Order 77">
        <View class="gap-1">
          <Text class="font-display text-2xl tracking-tighter">Arriving in <Text class="text-accents-brand">8</Text> min</Text>
          <Text class="text-sm text-labels-secondary">Bubble Tea x1</Text>
        </View>
        <TakuSteps current={2} items={[{ label: "Cooking", icon: "chef-hat" }, { label: "Packed", icon: "package" }, { label: "On the way", icon: "truck" }, { label: "Home", icon: "home" }]} />
      </TakuCard>
      <TakuCard title="Itinerary" icon={<TakuIcon name="map" />}>
        <View>
          <TakuListRow step={1} steps={3} tag="Day 1" title="Gion" detail="Kiyomizu, Ninenzaka, tea at 15:00" trailing={<TakuAvatars size={16} items={[{ name: "Instagram" }, { name: "TikTok" }]} />} />
          <TakuListRow step={2} steps={3} tag="Day 2" title="Arashiyama" detail="Bamboo grove early, Tenryu-ji" />
          <TakuListRow step={3} steps={3} tag="Day 3" title="Nara" detail="Day trip · 45 min by train" />
        </View>
      </TakuCard>
      <TakuCard title="Today" icon={<TakuIcon name="checklist" />} trailing="Kyoto trip">
        <TakuMetric size="xl" value={done().length} unit={`/${TASKS.length} done`} />
        {TASKS.map((task) => (
          <TakuCheckRow label={task} checked={done().includes(task)} onChange={({ checked }) => { done.update((all) => (checked ? [...all, task] : all.filter((other) => other !== task))); keep(); }} />
        ))}
        <TakuProgress value={(done().length * 100) / TASKS.length} height={8} tone="positive" accessibilityLabel="Done" />
      </TakuCard>
      <TakuCard title="Halifax" icon={<TakuIcon name="locate" />} trailing="10 min ago">
        <Text class="font-display text-5xl tracking-tighter">
          <Text class="text-accents-brand">23°</Text>
          <Text class="font-sans text-4xl tracking-tight text-muted-foreground"> now, feels </Text>19° <TakuDotGlyph name="rain" tone="brand" />{"\n"}rain
          <Text class="font-sans text-4xl tracking-tight text-muted-foreground"> from </Text>3 pm
        </Text>
        <View class="flex-row justify-between">
          <Text class="text-sm text-muted-foreground">High 24°</Text>
          <Text class="text-sm text-muted-foreground">Low 14°</Text>
        </View>
      </TakuCard>
      <TakuCard title="Google Calendar" icon={<TakuBrandMark name="Google Calendar" />}>
        <View class="gap-2">
          <TakuWeekStrip title="Nov 2026" days={WEEK} selected={day()} onChange={({ index }) => { day.set(index); keep(); }} />
          <If when={meeting()}>{(title) => <TakuListRow title={title()} detail="6:30 PM · Mary" leading={<TakuAvatars items={[{ name: "Kim" }, { name: "Alex" }, { name: "Mary" }]} />} />}</If>
        </View>
      </TakuCard>
    </TakuSurface>
  );
}

mount(App);

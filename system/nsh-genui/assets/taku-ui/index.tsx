/**
 * taku-ui: the Taku design system for NSH projects compiled on the phone.
 *
 * Every color, length, typeface and text size is a token of tokens.json, which the render host sets as
 * the theme, so a card follows the appearance of the surface around it. Behavior, focus and screen
 * reader semantics come from `nsh/base`. Everything that moves runs on the UI thread, changes only what
 * the compositor draws, never blocks a touch, and holds still for a user who asks for less motion.
 */
import { Canvas, context, createAnimatedValue, createMotion, effect, host, Path2D, reduceMotion, Text, token, View } from "nsh";
import type { CanvasRenderingContext2D, Easing, JSX, MotionSpec, Tokens } from "nsh";
import { Button, Checkbox, Dialog, Input, Progress, Slider, Switch, Tab, Tabs } from "nsh/base";
import type { ProgressProps, SliderProps, SwitchProps } from "nsh/base";
import manifest from "./package.json";

export const TAKU_UI_VERSION: string = manifest.version;

/** Token values for a `style`, a Canvas or a chart. Read them where they are used: they follow light and dark. */
export const TakuTokens = {
  colors: {
    get canvas(): string { return token("background"); },
    get surfaceDefault(): string { return token("card"); },
    get surfaceSecondary(): string { return token("muted"); },
    get foreground(): string { return token("labels-solid"); },
    get textPrimary(): string { return token("foreground"); },
    get textSecondary(): string { return token("labels-secondary"); },
    get textTertiary(): string { return token("muted-foreground"); },
    get brand(): string { return token("accents-brand"); },
    get positive(): string { return token("status-positive"); },
    get destructive(): string { return token("labels-destructive"); },
    get strokeHairline(): string { return token("border"); },
    get onInverse(): string { return token("primary-foreground"); },
  },
  radius: {
    get sm(): number { return token("radius-sm"); },
    get md(): number { return token("radius-md"); },
    get lg(): number { return token("radius-lg"); },
    get xl(): number { return token("radius-xl"); },
    get pill(): number { return token("radius-full"); },
  },
  /** Text without a family has `body`. As classes: `font-sans`, `font-display`, `font-mono`. */
  fonts: {
    /** Space Grotesk, for the number or code a card is about. It has one weight: size it, do not embolden it. */
    get display(): string { return token("font-display"); },
    /** Hanken Grotesk, with the phone's own Noto Sans for Chinese. */
    get body(): string { return token("font-sans"); },
    /** JetBrains Mono, for identifiers and code. */
    get mono(): string { return token("font-mono"); },
  },
  spacing: {
    get xs(): number { return token("space-tight"); },
    get sm(): number { return token("space-small"); },
    get md(): number { return token("space-regular"); },
    get lg(): number { return token("space-standard"); },
    get xl(): number { return token("space-relaxed"); },
    get xxl(): number { return token("space-section"); },
  },
};

const FOCUS_RING = "focus-visible:ring-(length:--space-extra-tight) focus-visible:ring-ring";

/** Settles without overshoot. */
const SETTLE: Easing = [0.22, 1, 0.36, 1];
const TRANSITION = "transition-all duration-150 ease-out motion-reduce:transition-none";
/** A control gives under the finger. The smaller it is, the further it has to for the eye to see it. */
const pressed = (scale: number) => ({ opacity: token("opacity-pressed"), transform: [{ scale }] });
const PRESSED_CONTROL = 0.97;
const PRESSED_CELL = 0.92;

/** What a fill says. `primary` says nothing: it is the ink. */
export type TakuTone = "primary" | "brand" | "positive" | "warning" | "destructive";
const TONE = {
  primary: "primary",
  brand: "accents-brand",
  positive: "status-positive",
  warning: "status-warning",
  destructive: "status-critical",
} as const satisfies Record<TakuTone, keyof Tokens>;

/**
 * True on a fill of the brand color, which has one ink in light and dark. An accessor, because the
 * component that draws the fill may change its tone while what stands on it stays.
 */
const OnAccent = context<() => boolean>(() => false);

/**
 * The colors to draw with where a component stands. Call it while the component is set up, and read each
 * color where it is drawn, so it follows the ground.
 */
function inks() {
  const onAccent = OnAccent();
  return {
    onAccent,
    strong: () => (onAccent() ? "text-accent-foreground" : "text-foreground"),
    quiet: () => (onAccent() ? "text-accent-foreground/80" : "text-muted-foreground"),
    /** The fill of [tone]: on the brand color itself only its ink stands out. */
    fill: (tone: TakuTone): string => token(onAccent() && (tone === "primary" || tone === "brand") ? "accent-foreground" : TONE[tone]),
  };
}

const percent = (value: number | undefined) => Math.min(100, Math.max(0, value ?? 0));

/** Extends a control lower than the touch target to it, without changing its look. */
const touchSlop = (height: number) => {
  const slop = Math.max(0, (token("size-touch-target") - height) / 2);
  return { top: slop, bottom: slop };
};

const shownIn = (...surfaces: string[]) => surfaces.includes(String(host.params.surface));
/** True below a card's own frame, where another frame would be a box in a box. */
const InsideCard = context(false);

export interface TakuSurfaceProps {
  children?: JSX.Element;
  /** Around the content. By default none in the Feed, whose card already has it. */
  padding?: number;
  gap?: number;
  class?: string;
}

/**
 * The root of a project. It paints a background only on a screen of its own; elsewhere the host's shows.
 * Text inside takes its color, where text outside any surface is black in light and dark alike.
 */
export function TakuSurface(props: TakuSurfaceProps): JSX.Element {
  return (
    <View
      class={`flex-1 text-foreground ${shownIn("chat", "panels", "feed", "inline") ? "" : "bg-background"} ${props.class ?? ""}`}
      style={{
        padding: props.padding ?? token(shownIn("feed") ? "space-none" : "space-standard"),
        gap: props.gap ?? token("space-regular"),
      }}
    >
      {props.children}
    </View>
  );
}

export interface TakuCardProps {
  children?: JSX.Element;
  title?: string;
  subtitle?: string;
  /**
   * `accent` fills the card with the brand color, for the one thing that cannot wait; `subtle` sets a part
   * apart. In the Feed publish an `accent` card with `layout.surface: "media"`, so it reaches the frame's edge.
   */
  tone?: "default" | "accent" | "subtle";
  /** At the end of the title row: a badge or one compact control. */
  trailing?: JSX.Element;
  padding?: number;
  gap?: number;
  class?: string;
}

const CARD_FILL = { default: "bg-card", accent: "bg-accent", subtle: "bg-muted" };
const CARD_INK = { default: "text-foreground", accent: "text-accent-foreground", subtle: "" };

/** One card. In the Feed, and inside another card, one without a tone keeps its content and draws no second frame. */
export function TakuCard(props: TakuCardProps): JSX.Element {
  const inside = InsideCard();
  const groundOnAccent = OnAccent();
  const tone = () => props.tone ?? "default";
  const framed = () => tone() !== "default" || (!inside && !shownIn("feed"));
  // A part of a card has the corner that is concentric with the card's.
  const corner = inside ? "rounded-(--radius-medium-elements)" : "rounded-(--radius-cards-and-menus)";
  return (
    <OnAccent.Provider value={() => tone() === "accent" || (tone() === "subtle" && groundOnAccent())}>
      <InsideCard.Provider value={true}>
        <View
          class={`${CARD_INK[tone()]} ${framed() ? `${corner} ${CARD_FILL[tone()]}` : ""} ${props.class ?? ""}`}
          style={{
            padding: props.padding ?? token(!framed() ? "space-none" : inside ? "space-regular" : "space-standard"),
            gap: props.gap ?? token("space-regular"),
          }}
        >
          <If when={props.title || props.subtitle || props.trailing}>
            <CardHeader title={props.title} subtitle={props.subtitle} trailing={props.trailing} />
          </If>
          {props.children}
        </View>
      </InsideCard.Provider>
    </OnAccent.Provider>
  );
}

function CardHeader(props: Pick<TakuCardProps, "title" | "subtitle" | "trailing">): JSX.Element {
  const { strong, quiet } = inks();
  return (
    <View class="flex-row items-center justify-between gap-(--space-regular)">
      <View class="flex-1 gap-(--space-extra-tight)">
        <If when={props.title}>
          <Text role="header" class={`text-base font-semibold ${strong()}`}>{props.title}</Text>
        </If>
        <If when={props.subtitle}>
          <Text class={`text-sm ${quiet()}`}>{props.subtitle}</Text>
        </If>
      </View>
      {props.trailing}
    </View>
  );
}

/** `brand` is the one action a card is for; `primary` the plain commit; the others stay quiet. */
export type TakuButtonVariant = "primary" | "brand" | "secondary" | "ghost" | "destructive";
const BUTTON_FILL: Record<TakuButtonVariant, string> = {
  primary: "bg-primary disabled:bg-fills-tag-background",
  brand: "bg-accent disabled:bg-fills-tag-background",
  secondary: "bg-secondary disabled:bg-fills-tag-background",
  ghost: "",
  destructive: "bg-destructive disabled:bg-fills-tag-background",
};
const BUTTON_LABEL: Record<TakuButtonVariant, string> = {
  primary: "text-primary-foreground",
  brand: "text-accent-foreground",
  secondary: "text-secondary-foreground",
  ghost: "text-foreground",
  destructive: "text-destructive-foreground",
};

export interface TakuButtonProps {
  /** What happens, in one to three words: "Reply", "Pay $12". */
  label: string;
  onPress?: () => void;
  variant?: TakuButtonVariant;
  disabled?: boolean;
  /** Its action is running: it takes no presses and screen readers say it is busy. Say so in `label` ("Sending…"). */
  loading?: boolean;
  /** 32 high instead of 40; it still takes presses over the full touch target. */
  compact?: boolean;
  accessibilityLabel?: string;
}

export function TakuButton(props: TakuButtonProps): JSX.Element {
  const { onAccent, strong } = inks();
  // The brand color does not show on itself.
  const variant = () => (onAccent() && props.variant === "brand" ? "primary" : props.variant ?? "primary");
  const ink = () => (onAccent() && (variant() === "secondary" || variant() === "ghost") ? strong() : BUTTON_LABEL[variant()]);
  const height = () => token(props.compact ? "size-button-compact" : "size-button-default");
  return (
    <Button
      disabled={props.disabled || props.loading}
      busy={props.loading}
      onPress={() => props.onPress?.()}
      accessibilityLabel={props.accessibilityLabel ?? props.label}
      hitSlop={touchSlop(height())}
      class={`group flex-row items-center justify-center rounded-full px-(--space-regular) ${TRANSITION} ${FOCUS_RING} ${BUTTON_FILL[variant()]}`}
      style={{ minHeight: height() }}
      activeStyle={pressed(PRESSED_CONTROL)}
    >
      <Text
        class={`truncate font-medium ${props.compact ? "text-sm" : "text-base"} ${ink()} group-disabled:text-labels-placeholder`}
      >
        {props.label}
      </Text>
    </Button>
  );
}

export interface TakuChipProps {
  label: string;
  selected?: boolean;
  disabled?: boolean;
  onPress?: () => void;
  accessibilityLabel?: string;
}

/** One choice of a few, or a filter. Not a label: a chip answers a press. */
export function TakuChip(props: TakuChipProps): JSX.Element {
  return (
    <Button
      selected={props.selected}
      disabled={props.disabled}
      onPress={() => props.onPress?.()}
      accessibilityLabel={props.accessibilityLabel ?? props.label}
      hitSlop={touchSlop(token("size-button-compact"))}
      class={`group min-h-(--size-button-compact) flex-row items-center justify-center rounded-full bg-secondary px-(--space-regular) selected:bg-primary disabled:bg-fills-tag-background ${TRANSITION} ${FOCUS_RING}`}
      activeStyle={pressed(PRESSED_CONTROL)}
    >
      <Text
        class="truncate text-sm font-medium text-secondary-foreground group-selected:text-primary-foreground group-disabled:text-labels-placeholder"
      >
        {props.label}
      </Text>
    </Button>
  );
}

export type TakuBadgeTone = "neutral" | "brand" | "positive" | "warning" | "destructive";
const BADGE_DOT: Record<Exclude<TakuBadgeTone, "neutral">, string> = {
  brand: "bg-accents-brand",
  positive: "bg-status-positive",
  warning: "bg-status-warning",
  destructive: "bg-status-critical",
};

export interface TakuBadgeProps {
  label: string;
  tone?: TakuBadgeTone;
}

/** A state worth noticing: late, failed, low. The words say it; the dot's color only repeats it. */
export function TakuBadge(props: TakuBadgeProps): JSX.Element {
  const dot = () => (props.tone && props.tone !== "neutral" ? BADGE_DOT[props.tone] : null);
  return (
    <View class="flex-row">
      <View class="flex-row items-center gap-(--space-tight) rounded-full bg-secondary px-(--space-small) py-(--space-extra-tight)">
        <If when={dot()}>
          <View class={`size-(--size-status-dot) rounded-full ${dot()}`} />
        </If>
        <Text class="truncate text-xs font-medium text-labels-secondary">{props.label}</Text>
      </View>
    </View>
  );
}

export interface TakuInputProps {
  value: string;
  onChange: (value: string) => void;
  onSubmit?: () => void;
  /** An example value; `label` names the field. */
  placeholder?: string;
  label?: string;
  /** What is wrong and how to fix it. */
  error?: string;
  disabled?: boolean;
}

export function TakuInput(props: TakuInputProps): JSX.Element {
  return (
    <View class="gap-(--space-small)" style={{ opacity: props.disabled ? token("opacity-disabled") : 1 }}>
      <If when={props.label}>
        <Text class="text-xs text-labels-secondary">{props.label}</Text>
      </If>
      <Input
        value={props.value}
        disabled={props.disabled}
        onChange={({ value }) => props.onChange(value)}
        onSubmit={() => props.onSubmit?.()}
        placeholder={props.placeholder}
        accessibilityLabel={props.label ?? props.placeholder}
        accessibilityState={{ invalid: Boolean(props.error) }}
        class="min-h-(--size-field-height) rounded-full bg-input px-(--space-standard) py-(--space-regular) text-base text-foreground caret-ring placeholder:text-labels-placeholder"
      />
      <If when={props.error}>
        <Text accessibilityLiveRegion="polite" class="text-xs text-labels-destructive">{props.error}</Text>
      </If>
    </View>
  );
}

export interface TakuTabItem {
  id: string;
  label: string;
}

export interface TakuTabsProps {
  items: TakuTabItem[];
  value: string;
  onChange: (id: string) => void;
}

/** Two to four views of the same thing. */
export function TakuTabs(props: TakuTabsProps): JSX.Element {
  return (
    <Tabs
      class="flex-row rounded-full bg-secondary p-(--space-tight)"
      indicatorClass="inset-y-(--space-tight) rounded-full bg-backgrounds-primary"
    >
      <Each of={props.items} key={(item) => item.id}>
        {(item) => (
          <Tab
            selected={item().id === props.value}
            onPress={() => {
              if (item().id !== props.value) props.onChange(item().id);
            }}
            hitSlop={touchSlop(token("size-button-compact"))}
            class={`group min-h-(--size-button-compact) flex-1 items-center justify-center rounded-full px-(--space-small) ${FOCUS_RING}`}
            activeStyle={{ opacity: token("opacity-pressed") }}
          >
            <Text class="truncate text-sm font-medium text-muted-foreground group-selected:text-foreground">
              {item().label}
            </Text>
          </Tab>
        )}
      </Each>
    </Tabs>
  );
}

export interface TakuDialogProps {
  open: boolean;
  /** The decision: "Delete this plan?". */
  title: string;
  /** Only a consequence the title does not say. */
  body?: string;
  /** The result, as a verb: "Delete". */
  confirmLabel?: string;
  cancelLabel?: string;
  destructive?: boolean;
  /** The confirmed action is running. */
  loading?: boolean;
  /** Without it the dialog only closes. */
  onConfirm?: () => void;
  onClose?: () => void;
  children?: JSX.Element;
}

export function TakuDialog(props: TakuDialogProps): JSX.Element {
  return (
    <Dialog
      open={props.open}
      animation="fade"
      role={props.destructive ? "alertdialog" : "dialog"}
      accessibilityLabel={props.title}
      accessibilityDescription={props.body}
      onOpenChange={({ open }) => {
        if (!open) props.onClose?.();
      }}
      backdropClass="bg-overlays-scrim"
      class="m-auto w-(--size-dialog-width) max-w-full gap-(--space-standard) rounded-(--radius-sheets) bg-popover p-(--space-standard)"
    >
      <Text role="header" class="text-center text-base font-medium text-popover-foreground">{props.title}</Text>
      <If when={props.body}>
        <Text class="text-base text-labels-secondary">{props.body}</Text>
      </If>
      {props.children}
      <View class="flex-row gap-(--space-small)">
        <If when={props.onClose}>
          <View class="flex-1">
            <TakuButton label={props.cancelLabel ?? "Cancel"} variant="secondary" onPress={() => props.onClose?.()} />
          </View>
        </If>
        <If when={props.onConfirm}>
          <View class="flex-1">
            <TakuButton
              label={props.confirmLabel ?? "Confirm"}
              variant={props.destructive ? "destructive" : "primary"}
              loading={props.loading}
              onPress={() => props.onConfirm?.()}
            />
          </View>
        </If>
      </View>
    </Dialog>
  );
}

export interface TakuSectionHeaderProps {
  title: string;
  detail?: string;
}

export function TakuSectionHeader(props: TakuSectionHeaderProps): JSX.Element {
  const { strong, quiet } = inks();
  return (
    <View class="flex-row items-baseline justify-between gap-(--space-small)">
      <Text role="header" class={`text-sm font-medium ${strong()}`}>{props.title}</Text>
      <If when={props.detail}>
        <Text class={`text-xs tabular-nums ${quiet()}`}>{props.detail}</Text>
      </If>
    </View>
  );
}

export interface TakuKeyValueProps {
  label: string;
  value: string;
  /** The one row the reader came for: a heavier value, not a colored one. */
  accent?: boolean;
}

export function TakuKeyValue(props: TakuKeyValueProps): JSX.Element {
  const { strong, quiet } = inks();
  return (
    <View class="flex-row items-baseline justify-between gap-(--space-standard)">
      <Text class={`text-sm ${quiet()}`}>{props.label}</Text>
      <Text class={`shrink text-right text-sm tabular-nums ${strong()} ${props.accent ? "font-semibold" : ""}`}>{props.value}</Text>
    </View>
  );
}

/** Between groups that space alone does not separate. */
export function TakuDivider(): JSX.Element {
  return <View class="h-(--size-divider) bg-border" />;
}

export interface TakuEmptyStateProps {
  title: string;
  message?: string;
}

export function TakuEmptyState(props: TakuEmptyStateProps): JSX.Element {
  return (
    <View class="items-center gap-(--space-tight) py-(--space-section)">
      <Text class="text-center text-base font-medium text-foreground">{props.title}</Text>
      <If when={props.message}>
        <Text class="text-center text-sm text-muted-foreground">{props.message}</Text>
      </If>
    </View>
  );
}

export interface TakuSwitchProps extends Pick<SwitchProps, "checked" | "disabled" | "onChange" | "accessibilityLabel"> {
  /** Before the switch, on one row that answers a press anywhere. Without it, give `accessibilityLabel`. */
  label?: string;
}

/** A setting that takes effect at once: `checked`, and `onChange={({ checked }) => ...}`. */
export function TakuSwitch(props: TakuSwitchProps): JSX.Element {
  return (
    <Switch
      checked={props.checked}
      disabled={props.disabled}
      onChange={(event) => props.onChange?.(event)}
      accessibilityLabel={props.accessibilityLabel ?? props.label}
      hitSlop={touchSlop(token(props.label ? "size-touch-target" : "size-toggle-medium-height"))}
      class={`${props.label ? "min-h-(--size-touch-target) flex-row-reverse items-center justify-between gap-(--space-regular)" : ""} rounded-full ${FOCUS_RING}`}
      disabledStyle={{ opacity: token("opacity-toggle-disabled") }}
      trackClass="h-(--size-toggle-medium-height) w-(--size-toggle-medium-width) rounded-full bg-separators-default p-(--space-tight) transition-colors checked:bg-accents-brand motion-reduce:transition-none"
      thumbClass="size-(--size-toggle-medium-thumb) rounded-full bg-backgrounds-primary transition-transform checked:translate-x-(--size-toggle-medium-thumb) checked:bg-labels-solid motion-reduce:transition-none"
    >
      <If when={props.label}>
        <Text class="shrink text-base text-foreground">{props.label}</Text>
      </If>
    </Switch>
  );
}

export interface TakuSliderProps extends Pick<SliderProps, "min" | "max" | "step" | "disabled" | "accessibilityLabel"> {
  value: number;
  /** Many times during a drag. */
  onChange?: (event: { value: number }) => void;
  /** Once, where the user let go: save here. */
  onChangeEnd?: (event: { value: number }) => void;
}

export function TakuSlider(props: TakuSliderProps): JSX.Element {
  return (
    <Slider
      value={props.value}
      min={props.min}
      max={props.max}
      step={props.step}
      disabled={props.disabled}
      accessibilityLabel={props.accessibilityLabel}
      onChange={({ value }) => props.onChange?.({ value: Number(value) })}
      onChangeEnd={({ value }) => props.onChangeEnd?.({ value: Number(value) })}
      disabledStyle={{ opacity: token("opacity-disabled") }}
      trackClass="h-(--size-touch-target) justify-center"
      indicatorClass="h-(--space-tight) rounded-full bg-secondary"
      rangeClass="rounded-full bg-primary"
      thumbClass={`size-(--space-relaxed) rounded-full bg-primary ${FOCUS_RING}`}
    />
  );
}

export interface TakuProgressProps extends Pick<ProgressProps, "value" | "accessibilityLabel"> {
  tone?: TakuTone;
  /** In points; by default a thin line. */
  height?: number;
}

/** How far something is, from 0 to 100. */
export function TakuProgress(props: TakuProgressProps): JSX.Element {
  const { fill } = inks();
  return (
    <Progress
      value={props.value}
      accessibilityLabel={props.accessibilityLabel}
      trackClass="overflow-hidden rounded-full bg-secondary"
      trackStyle={{ height: props.height ?? token("space-tight") }}
      // Full width and clipped to the value: a change moves the clip and lays nothing out.
      indicatorClass={`h-full w-full ${TRANSITION}`}
      indicatorStyle={{ backgroundColor: fill(props.tone ?? "primary"), clipPath: `inset(0% ${100 - percent(props.value)}% 0% 0% round ${token("radius-full")}px)` }}
    />
  );
}

export type TakuMotionEnter = "fadeIn" | "fadeInUp" | "scaleIn";

export interface TakuMotionProps {
  children?: JSX.Element;
  enter?: TakuMotionEnter;
  /** Milliseconds; 40 more for each next group makes them arrive in order. */
  delay?: number;
  duration?: number;
  class?: string;
}

/** Brings its content in once, when it is first shown. For an effect of your own use `createMotion`. */
export function TakuMotion(props: TakuMotionProps): JSX.Element {
  const enters: Record<TakuMotionEnter, MotionSpec["keyframes"]> = {
    fadeIn: { opacity: [0, 1] },
    fadeInUp: { opacity: [0, 1], translateY: [token("space-small"), 0] },
    scaleIn: { opacity: [0, 1], scale: [0.96, 1] },
  };
  const motion = createMotion({
    enter: { keyframes: enters[props.enter ?? "fadeInUp"], easing: SETTLE },
    duration: props.duration ?? 240,
    delay: props.delay,
  });
  return <View class={props.class} style={motion.style}>{props.children}</View>;
}

const METRIC_SIZE = { md: "text-3xl", lg: "text-5xl", xl: "text-6xl" };
const METRIC_INK = { default: "", brand: "text-accents-brand", destructive: "text-labels-destructive" };

export interface TakuMetricProps {
  value: string | number;
  /** Small, on the number's baseline: "%", "km", "日元". */
  unit?: string;
  /** What is counted, above the number. Leave it out where the card's title says it. */
  label?: string;
  /** What it means or compares with, below. */
  detail?: string;
  size?: "md" | "lg" | "xl";
  /** Only for a number that is itself the news. */
  tone?: "default" | "brand" | "destructive";
}

/** The one number a card is about. */
export function TakuMetric(props: TakuMetricProps): JSX.Element {
  const { onAccent, strong, quiet } = inks();
  const ink = () => (!onAccent() && METRIC_INK[props.tone ?? "default"]) || strong();
  return (
    <View accessible accessibilityLabel={[props.label, `${props.value}${props.unit ? ` ${props.unit}` : ""}`, props.detail].filter(Boolean).join(", ")}>
      <If when={props.label}>
        <Text class={`text-sm ${quiet()}`}>{props.label}</Text>
      </If>
      <View class="flex-row items-baseline gap-(--space-tight)">
        <Text class={`shrink font-display tracking-tight tabular-nums ${METRIC_SIZE[props.size ?? "lg"]} ${ink()}`}>{String(props.value)}</Text>
        <If when={props.unit}>
          <Text class={`text-base ${quiet()}`}>{props.unit}</Text>
        </If>
      </View>
      <If when={props.detail}>
        <Text class={`text-sm tabular-nums ${quiet()}`}>{props.detail}</Text>
      </If>
    </View>
  );
}

export interface TakuRouteStop {
  /** The short name, largest: "PVG", "上海虹桥". */
  code: string;
  /** The place in full. */
  label?: string;
  time?: string;
  /** Terminal, gate, platform. */
  detail?: string;
}

export interface TakuRouteProps {
  from: TakuRouteStop;
  to: TakuRouteStop;
  /** Under the line: "准点", "晚 12 分钟". */
  status?: string;
  /** Under the line, before the status: "3h 7m". */
  duration?: string;
  /** How much of the way is done, from 0 to 100; leave it out for a trip that is not under way. */
  progress?: number;
  icon?: "plane" | "dot";
  /** One line below: the flight, the seat, the booking. */
  meta?: string;
}

/** A plane seen from above, flying right, around (0, 0). */
const PLANE = "M8 0C8-1 6.6-1.3 5.4-1.3L2-1.3-1.6-7-3.4-7-1.7-1.3-4.8-1.3-6.2-3.2-7.6-3.2-6.7 0-7.6 3.2-6.2 3.2-4.8 1.3-1.7 1.3-3.4 7-1.6 7 2 1.3 5.4 1.3C6.6 1.3 8 1 8 0Z";

/** From one place to another: a flight, a train, a ride. */
export function TakuRoute(props: TakuRouteProps): JSX.Element {
  const { strong, quiet, fill } = inks();
  const said = (stop: TakuRouteStop) => [stop.code, stop.label, stop.time, stop.detail].filter(Boolean).join(" ");
  const line = (left: string | undefined, middle: string | undefined, right: string | undefined, look: string, center = quiet()) => (
    <If when={left || middle || right}>
      <View class="flex-row items-baseline gap-(--space-small)">
        <Text class={`flex-1 ${look}`}>{left ?? ""}</Text>
        <If when={middle}>
          <Text class={`text-center text-xs tabular-nums ${center}`}>{middle}</Text>
        </If>
        <Text class={`flex-1 text-right ${look}`}>{right ?? ""}</Text>
      </View>
    </If>
  );
  return (
    <View
      accessible
      accessibilityLabel={[`${said(props.from)} → ${said(props.to)}`, props.duration, props.status, props.meta].filter(Boolean).join(", ")}
      class="gap-(--space-regular)"
    >
      <View class="gap-(--space-extra-tight)">
        <View class="flex-row items-center gap-(--space-regular)">
          <Text class={`font-display text-3xl tracking-tight ${strong()}`}>{props.from.code}</Text>
          <Canvas
            class="h-(--space-relaxed) flex-1"
            draw={(cx, { width, height }) => drawRail(cx, width, height, props.progress, props.icon ?? "plane", fill("primary"), fill("brand"))}
          />
          <Text class={`font-display text-3xl tracking-tight ${strong()}`}>{props.to.code}</Text>
        </View>
        {line(props.from.label, props.duration, props.to.label, `text-xs ${quiet()}`)}
      </View>
      <View class="gap-(--space-extra-tight)">
        {line(props.from.time, props.status, props.to.time, `text-xl font-semibold tabular-nums ${strong()}`, `font-medium ${strong()}`)}
        {line(props.from.detail, undefined, props.to.detail, `text-xs ${quiet()}`)}
      </View>
      <If when={props.meta}>
        <Text class={`text-xs ${quiet()}`}>{props.meta}</Text>
      </If>
    </View>
  );
}

/** The way between two stops: dashed ahead, solid behind, and the vehicle where it is, or halfway before it leaves. */
function drawRail(cx: CanvasRenderingContext2D, width: number, height: number, progress: number | undefined, icon: "plane" | "dot", ink: string, live: string) {
  const underWay = progress !== undefined;
  const middle = height / 2;
  const stop = token("space-extra-tight");
  const clear = icon === "plane" ? token("space-regular") : token("space-compact");
  const start = stop * 2;
  const end = width - stop * 2;
  const vehicle = start + clear + ((end - start - clear * 2) * (underWay ? percent(progress) : 50)) / 100;
  const leg = (from: number, to: number, done: boolean) => {
    if (to <= from) return;
    cx.globalAlpha = done ? 1 : 0.32;
    cx.setLineDash(done ? [] : [stop, stop * 2]);
    cx.beginPath();
    cx.moveTo(from, middle);
    cx.lineTo(to, middle);
    cx.stroke();
  };
  cx.strokeStyle = ink;
  cx.lineWidth = stop * 0.75;
  cx.lineCap = "round";
  leg(start + stop, vehicle - clear, underWay);
  leg(vehicle + clear, end - stop, false);
  cx.globalAlpha = 1;
  cx.fillStyle = ink;
  for (const x of [start, end]) {
    cx.beginPath();
    cx.arc(x, middle, stop, 0, Math.PI * 2);
    cx.fill();
  }
  cx.fillStyle = underWay ? live : ink;
  cx.translate(vehicle, middle);
  if (icon === "plane") return cx.fill(new Path2D(PLANE));
  cx.beginPath();
  cx.arc(0, 0, stop * 2, 0, Math.PI * 2);
  cx.fill();
}

const CELL_CHECKED = { brand: "checked:bg-accent", positive: "checked:bg-status-positive", primary: "checked:bg-primary" };
const CELL_INK = { brand: "accent-foreground", positive: "labels-on-attention", primary: "primary-foreground" } as const;

export interface TakuMatrixCellProps {
  checked: boolean;
  /** Its row and its column: "周一 早起". The state is said for you. */
  accessibilityLabel: string;
  onPress?: () => void;
  /** One or two characters shown in place of the check: a day, a seat. */
  label?: string;
  tone?: "brand" | "positive" | "primary";
  disabled?: boolean;
}

/** One square of a grid the user fills in: a habit's day, a seat, a slot. Put a row of them in `flex-row justify-between`. */
export function TakuMatrixCell(props: TakuMatrixCellProps): JSX.Element {
  const tone = () => props.tone ?? "brand";
  return (
    <Checkbox
      checked={props.checked}
      disabled={props.disabled}
      onChange={() => props.onPress?.()}
      accessibilityLabel={props.accessibilityLabel}
      hitSlop={(token("size-button-comfortable") - token("size-button-default")) / 2}
      class={`group items-center justify-center rounded-(--radius-medium-elements) ${TRANSITION} ${FOCUS_RING}`}
      activeStyle={{ transform: [{ scale: PRESSED_CELL }] }}
      disabledStyle={{ opacity: token("opacity-disabled") }}
      indicatorClass={`size-(--size-button-default) items-center justify-center rounded-(--radius-medium-elements) bg-muted ${CELL_CHECKED[tone()]} ${TRANSITION}`}
      indicator={props.label !== undefined ? (
        <Text class="text-sm font-medium tabular-nums" style={{ color: token(props.checked ? CELL_INK[tone()] : "muted-foreground") }}>{props.label}</Text>
      ) : (
        <Canvas
          class={`size-(--space-standard) scale-50 opacity-0 group-checked:scale-100 group-checked:opacity-100 ${TRANSITION}`}
          draw={(cx, { width, height }) => {
            cx.strokeStyle = token(CELL_INK[tone()]);
            cx.lineWidth = token("space-extra-tight");
            cx.lineCap = "round";
            cx.lineJoin = "round";
            cx.beginPath();
            cx.moveTo(width * 0.16, height * 0.54);
            cx.lineTo(width * 0.4, height * 0.76);
            cx.lineTo(width * 0.84, height * 0.26);
            cx.stroke();
          }}
        />
      )}
    />
  );
}

export interface TakuSegment {
  value: number;
  label?: string;
  /** The value as the legend shows it: "¥18,000". */
  detail?: string;
  tone?: TakuTone;
}

export interface TakuSegmentedBarProps {
  segments: TakuSegment[];
  /** What a full bar is; the rest of it stays empty. By default the segments fill it. */
  total?: number;
  /** `ticks` draws a scale of fine strokes in place of solid parts. */
  variant?: "bar" | "ticks";
  /** Names the segments below the bar. Leave it out where rows below already do. */
  legend?: boolean;
  height?: number;
  accessibilityLabel?: string;
}

/** The order that keeps neighbors apart, the brand color first and once. */
const SEGMENT_TONES: TakuTone[] = ["brand", "primary", "warning", "positive", "destructive"];

/** How a whole divides: a budget, storage, a day. */
export function TakuSegmentedBar(props: TakuSegmentedBarProps): JSX.Element {
  const { strong, quiet, fill } = inks();
  const color = (index: number) => fill(props.segments[index]?.tone ?? SEGMENT_TONES[index % SEGMENT_TONES.length]!);
  /** Where each segment ends, as a share of the bar. */
  const ends = () => {
    let sum = 0;
    const sums = props.segments.map((segment) => (sum += Math.max(0, segment.value)));
    const whole = Math.max(props.total ?? 0, sum) || 1;
    return sums.map((end) => end / whole);
  };
  return (
    <View class="gap-(--space-regular)">
      <Canvas
        accessible
        role="image"
        accessibilityLabel={props.accessibilityLabel ?? props.segments.map((segment) => [segment.label, segment.detail ?? segment.value].filter((part) => part !== undefined).join(" ")).join(", ")}
        class="w-full"
        style={{ height: props.height ?? token(props.variant === "ticks" ? "space-section" : "space-regular") }}
        draw={(cx, { width, height }) => {
          const empty = token("secondary");
          if (props.variant === "ticks") drawTicks(cx, width, height, ends(), color, empty);
          else drawParts(cx, width, height, ends(), color, empty);
        }}
      />
      <If when={props.legend}>
        <View class="flex-row flex-wrap gap-x-(--space-standard) gap-y-(--space-small)">
          {props.segments.map((segment, index) => (
            <View class="flex-row items-center gap-(--space-compact)">
              <View class="size-(--space-small) rounded-full" style={{ backgroundColor: color(index) }} />
              <Text class={`text-xs ${quiet()}`}>{segment.label ?? ""}</Text>
              <If when={segment.detail}>
                <Text class={`text-xs font-medium tabular-nums ${strong()}`}>{segment.detail}</Text>
              </If>
            </View>
          ))}
        </View>
      </If>
    </View>
  );
}

function drawParts(cx: CanvasRenderingContext2D, width: number, height: number, ends: number[], color: (index: number) => string, empty: string) {
  const gap = token("space-extra-tight");
  const inner = Math.min(height / 2, token("radius-minimal"));
  const part = (from: number, to: number, paint: string) => {
    const left = from === 0 ? 0 : from * width + gap / 2;
    const right = to === 1 ? width : to * width - gap / 2;
    if (right <= left) return;
    const [outerLeft, outerRight] = [from === 0 ? height / 2 : inner, to === 1 ? height / 2 : inner];
    cx.fillStyle = paint;
    cx.beginPath();
    cx.roundRect(left, 0, right - left, height, [outerLeft, outerRight, outerRight, outerLeft]);
    cx.fill();
  };
  ends.forEach((end, index) => part(ends[index - 1] ?? 0, end, color(index)));
  const last = ends[ends.length - 1] ?? 0;
  if (last < 1) part(last, 1, empty);
}

function drawTicks(cx: CanvasRenderingContext2D, width: number, height: number, ends: number[], color: (index: number) => string, empty: string) {
  const stroke = token("space-extra-tight");
  const count = Math.max(2, Math.floor((width + stroke) / (stroke * 3)));
  const step = (width - stroke) / (count - 1);
  for (let tick = 0; tick < count; tick++) {
    const index = ends.findIndex((end) => (tick + 0.5) / count <= end);
    // Every fifth is taller, so the eye can count.
    const tall = tick % 5 === 0 ? height : height * 0.7;
    cx.fillStyle = index < 0 ? empty : color(index);
    cx.beginPath();
    cx.roundRect(tick * step, (height - tall) / 2, stroke, tall, stroke / 2);
    cx.fill();
  }
}

export interface TakuRingGaugeProps {
  /** From 0 to 100. */
  value: number;
  /** Shown in place of the rounded value: "7.2". */
  display?: string;
  unit?: string;
  /** What it measures, under the number. */
  label?: string;
  size?: number;
  strokeWidth?: number;
  tone?: TakuTone;
}

/** One share of a whole as a ring, with its number inside: a day's goal, a battery. */
export function TakuRingGauge(props: TakuRingGaugeProps): JSX.Element {
  const { strong, quiet, fill } = inks();
  const size = () => props.size ?? token("space-screen") * 2;
  const roomy = () => size() >= token("space-screen") * 1.5;
  const shown = () => props.display ?? String(Math.round(percent(props.value)));
  const unit = () => props.unit ?? (props.display === undefined ? "%" : undefined);
  // It starts at its value and sweeps only to a new one.
  const swept = createAnimatedValue(percent(props.value));
  effect(() => {
    const to = percent(props.value);
    if (reduceMotion()) swept.set(to);
    else void swept.timing(to, { duration: 240, easing: SETTLE });
  });
  const quarter = Math.PI / 2;
  return (
    <View
      accessible
      role="progressbar"
      accessibilityLabel={[props.label, `${shown()}${unit() ? ` ${unit()}` : ""}`].filter(Boolean).join(", ")}
      class="items-center justify-center"
      style={{ width: size(), height: size() }}
    >
      <Canvas
        class="absolute inset-(--space-none)"
        draw={(cx, { width, height }) => {
          const stroke = props.strokeWidth ?? token("space-intermediate");
          const ring = (from: number, to: Parameters<CanvasRenderingContext2D["arc"]>[4], paint: string) => {
            cx.strokeStyle = paint;
            cx.beginPath();
            cx.arc(width / 2, height / 2, (Math.min(width, height) - stroke) / 2, from, to);
            cx.stroke();
          };
          cx.lineWidth = stroke;
          cx.lineCap = "round";
          ring(0, quarter * 4, token("secondary"));
          // A round cap would show an empty ring as a dot.
          if (percent(props.value) > 0) {
            ring(-quarter, swept.interpolate({ inputRange: [0, 100], outputRange: [-quarter, quarter * 3] }), fill(props.tone ?? "brand"));
          }
        }}
      />
      <View class="flex-row items-baseline gap-(--space-extra-tight)">
        <Text class={`font-display tracking-tight tabular-nums ${roomy() ? "text-3xl" : "text-xl"} ${strong()}`}>{shown()}</Text>
        <If when={unit()}>
          <Text class={`text-xs ${quiet()}`}>{unit()}</Text>
        </If>
      </View>
      <If when={props.label && roomy()}>
        <Text class={`text-xs ${quiet()}`}>{props.label}</Text>
      </If>
    </View>
  );
}

export interface TakuPillProps {
  title: string;
  subtitle?: string;
  /** Up to 40 high: an image, a ring, a dot. */
  leading?: JSX.Element;
  /** A value, or one compact control. */
  trailing?: JSX.Element;
  tone?: "default" | "brand";
  onPress?: () => void;
}

/** One line of state that fills a Feed card published with `layout.surface: "control"`, 64 high; elsewhere a capsule. */
export function TakuPill(props: TakuPillProps): JSX.Element {
  const inside = InsideCard();
  const groundOnAccent = OnAccent();
  const brand = () => props.tone === "brand";
  const ground = () => (brand() ? "bg-accent" : inside ? "bg-secondary" : shownIn("feed") ? "" : "bg-card");
  const look = () => `min-h-(--size-list-row-min-height) flex-row items-center gap-(--space-regular) rounded-full ${ground()}`;
  const inset = () => ({
    paddingLeft: token(props.leading ? "space-small" : "space-standard"),
    paddingRight: token(props.trailing ? "space-small" : "space-standard"),
  });
  return (
    <OnAccent.Provider value={() => brand() || groundOnAccent()}>
      {props.onPress ? (
        <Button
          onPress={() => props.onPress?.()}
          accessibilityLabel={[props.title, props.subtitle].filter(Boolean).join(", ")}
          class={`${look()} ${TRANSITION} ${FOCUS_RING}`}
          style={inset()}
          activeStyle={pressed(PRESSED_CONTROL)}
        >
          <PillContent title={props.title} subtitle={props.subtitle} leading={props.leading} trailing={props.trailing} />
        </Button>
      ) : (
        <View class={look()} style={inset()}>
          <PillContent title={props.title} subtitle={props.subtitle} leading={props.leading} trailing={props.trailing} />
        </View>
      )}
    </OnAccent.Provider>
  );
}

function PillContent(props: Pick<TakuPillProps, "title" | "subtitle" | "leading" | "trailing">): JSX.Element {
  const { strong, quiet } = inks();
  return (
    <>
      {props.leading}
      <View class="flex-1">
        <Text class={`truncate text-base font-medium tabular-nums ${strong()}`}>{props.title}</Text>
        <If when={props.subtitle}>
          <Text class={`truncate text-xs tabular-nums ${quiet()}`}>{props.subtitle}</Text>
        </If>
      </View>
      {props.trailing}
    </>
  );
}

export interface TakuStatRowProps {
  label: string;
  value: string | number;
  /** Beside the value, quieter: "36%", "上周 5.2". */
  detail?: string;
  /** From 0 to 100, as a thin line below. */
  progress?: number;
  tone?: TakuTone;
}

/** One line of a list of amounts: names share a left edge and values a right one. */
export function TakuStatRow(props: TakuStatRowProps): JSX.Element {
  const { strong, quiet } = inks();
  return (
    <View class="gap-(--space-compact)">
      <View class="flex-row items-baseline justify-between gap-(--space-standard)">
        <Text class={`shrink text-sm ${strong()}`}>{props.label}</Text>
        <View class="flex-row items-baseline gap-(--space-small)">
          <If when={props.detail}>
            <Text class={`text-xs tabular-nums ${quiet()}`}>{props.detail}</Text>
          </If>
          <Text class={`text-right text-base font-medium tabular-nums ${strong()}`}>{String(props.value)}</Text>
        </View>
      </View>
      <If when={props.progress !== undefined}>
        <TakuProgress value={props.progress} tone={props.tone} accessibilityLabel={props.label} />
      </If>
    </View>
  );
}

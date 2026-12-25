/**
 * taku-ui: the Taku design system for NSH projects compiled on the phone.
 *
 * Every color, length and text size is a token of tokens.json, which the render host sets as the
 * theme, so a card follows the appearance of the surface around it. Behavior, focus and screen
 * reader semantics come from `nsh/base`.
 */
import { context, host, Text, token, View } from "nsh";
import type { JSX } from "nsh";
import { Button, Dialog, Input, Progress, Slider, Switch, Tab, Tabs } from "nsh/base";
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

/** The root of a project. It paints a background only on a screen of its own; elsewhere the host's shows. */
export function TakuSurface(props: TakuSurfaceProps): JSX.Element {
  return (
    <View
      class={`flex-1 ${shownIn("chat", "panels", "feed", "inline") ? "" : "bg-background"} ${props.class ?? ""}`}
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
  /** At the end of the title row: a badge or one compact control. */
  trailing?: JSX.Element;
  padding?: number;
  gap?: number;
  class?: string;
}

/** One card. In the Feed, and inside another card, it keeps its content and draws no second frame. */
export function TakuCard(props: TakuCardProps): JSX.Element {
  const framed = !InsideCard() && !shownIn("feed");
  return (
    <InsideCard.Provider value={true}>
      <View
        class={`${framed ? "rounded-(--radius-cards-and-menus) bg-card" : ""} ${props.class ?? ""}`}
        style={{
          padding: props.padding ?? token(framed ? "space-standard" : "space-none"),
          gap: props.gap ?? token("space-regular"),
        }}
      >
        <If when={props.title || props.subtitle || props.trailing}>
          <View class="flex-row items-center justify-between gap-(--space-regular)">
            <View class="flex-1 gap-(--space-extra-tight)">
              <If when={props.title}>
                <Text role="header" class="text-base font-semibold text-foreground">{props.title}</Text>
              </If>
              <If when={props.subtitle}>
                <Text class="text-sm text-muted-foreground">{props.subtitle}</Text>
              </If>
            </View>
            {props.trailing}
          </View>
        </If>
        {props.children}
      </View>
    </InsideCard.Provider>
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
  const variant = () => props.variant ?? "primary";
  const height = () => token(props.compact ? "size-button-compact" : "size-button-default");
  return (
    <Button
      disabled={props.disabled || props.loading}
      busy={props.loading}
      onPress={() => props.onPress?.()}
      accessibilityLabel={props.accessibilityLabel ?? props.label}
      hitSlop={touchSlop(height())}
      class={`group flex-row items-center justify-center rounded-full px-(--space-regular) ${FOCUS_RING} ${BUTTON_FILL[variant()]}`}
      style={{ minHeight: height() }}
      activeStyle={{ opacity: token("opacity-pressed") }}
    >
      <Text
        class={`truncate font-medium ${props.compact ? "text-sm" : "text-base"} ${BUTTON_LABEL[variant()]} group-disabled:text-labels-placeholder`}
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
      class={`group min-h-(--size-button-compact) flex-row items-center justify-center rounded-full bg-secondary px-(--space-regular) selected:bg-primary disabled:bg-fills-tag-background ${FOCUS_RING}`}
      activeStyle={{ opacity: token("opacity-pressed") }}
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
  return (
    <View class="flex-row items-baseline justify-between gap-(--space-small)">
      <Text role="header" class="text-sm font-medium text-labels-secondary">{props.title}</Text>
      <If when={props.detail}>
        <Text class="text-xs text-muted-foreground">{props.detail}</Text>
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
  return (
    <View class="flex-row items-baseline justify-between gap-(--space-standard)">
      <Text class="text-sm text-muted-foreground">{props.label}</Text>
      <Text class={`shrink text-right text-sm text-foreground ${props.accent ? "font-semibold" : ""}`}>{props.value}</Text>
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

export type TakuProgressProps = Pick<ProgressProps, "value" | "accessibilityLabel">;

/** How far something is, from 0 to 100. */
export function TakuProgress(props: TakuProgressProps): JSX.Element {
  return (
    <Progress
      value={props.value}
      accessibilityLabel={props.accessibilityLabel}
      trackClass="h-(--space-tight) overflow-hidden rounded-full bg-secondary"
      indicatorClass="h-full rounded-full bg-primary"
    />
  );
}

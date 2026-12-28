// Generated from index.tsx by system/nsh-genui/tests/check-tsx.py --write. Do not edit.
import type { JSX } from "nsh";
import type { ProgressProps, SliderProps, SwitchProps } from "nsh/base";
export declare const TAKU_UI_VERSION: string;
/** Token values for a `style`, a Canvas or a chart. Read them where they are used: they follow light and dark. */
export declare const TakuTokens: {
    colors: {
        readonly canvas: string;
        readonly surfaceDefault: string;
        readonly surfaceSecondary: string;
        readonly foreground: string;
        readonly textPrimary: string;
        readonly textSecondary: string;
        readonly textTertiary: string;
        readonly brand: string;
        readonly positive: string;
        readonly destructive: string;
        readonly strokeHairline: string;
        readonly onInverse: string;
    };
    radius: {
        readonly sm: number;
        readonly md: number;
        readonly lg: number;
        readonly xl: number;
        readonly pill: number;
    };
    /** Text without a family has `body`. As classes: `font-sans`, `font-display`, `font-mono`. */
    fonts: {
        /** Space Grotesk, for the number or code a card is about. It has one weight: size it, do not embolden it. */
        readonly display: string;
        /** Hanken Grotesk, with the phone's own Noto Sans for Chinese. */
        readonly body: string;
        /** JetBrains Mono, for identifiers and code. */
        readonly mono: string;
    };
    spacing: {
        readonly xs: number;
        readonly sm: number;
        readonly md: number;
        readonly lg: number;
        readonly xl: number;
        readonly xxl: number;
    };
};
/** What a fill says. `primary` says nothing: it is the ink. */
export type TakuTone = "primary" | "brand" | "positive" | "warning" | "destructive";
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
export declare function TakuSurface(props: TakuSurfaceProps): JSX.Element;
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
/** One card. In the Feed, and inside another card, one without a tone keeps its content and draws no second frame. */
export declare function TakuCard(props: TakuCardProps): JSX.Element;
/** `brand` is the one action a card is for; `primary` the plain commit; the others stay quiet. */
export type TakuButtonVariant = "primary" | "brand" | "secondary" | "ghost" | "destructive";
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
export declare function TakuButton(props: TakuButtonProps): JSX.Element;
export interface TakuChipProps {
    label: string;
    selected?: boolean;
    disabled?: boolean;
    onPress?: () => void;
    accessibilityLabel?: string;
}
/** One choice of a few, or a filter. Not a label: a chip answers a press. */
export declare function TakuChip(props: TakuChipProps): JSX.Element;
export type TakuBadgeTone = "neutral" | "brand" | "positive" | "warning" | "destructive";
export interface TakuBadgeProps {
    label: string;
    tone?: TakuBadgeTone;
}
/** A state worth noticing: late, failed, low. The words say it; the dot's color only repeats it. */
export declare function TakuBadge(props: TakuBadgeProps): JSX.Element;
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
export declare function TakuInput(props: TakuInputProps): JSX.Element;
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
export declare function TakuTabs(props: TakuTabsProps): JSX.Element;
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
export declare function TakuDialog(props: TakuDialogProps): JSX.Element;
export interface TakuSectionHeaderProps {
    title: string;
    detail?: string;
}
export declare function TakuSectionHeader(props: TakuSectionHeaderProps): JSX.Element;
export interface TakuKeyValueProps {
    label: string;
    value: string;
    /** The one row the reader came for: a heavier value, not a colored one. */
    accent?: boolean;
}
export declare function TakuKeyValue(props: TakuKeyValueProps): JSX.Element;
/** Between groups that space alone does not separate. */
export declare function TakuDivider(): JSX.Element;
export interface TakuEmptyStateProps {
    title: string;
    message?: string;
}
export declare function TakuEmptyState(props: TakuEmptyStateProps): JSX.Element;
export interface TakuSwitchProps extends Pick<SwitchProps, "checked" | "disabled" | "onChange" | "accessibilityLabel"> {
    /** Before the switch, on one row that answers a press anywhere. Without it, give `accessibilityLabel`. */
    label?: string;
}
/** A setting that takes effect at once: `checked`, and `onChange={({ checked }) => ...}`. */
export declare function TakuSwitch(props: TakuSwitchProps): JSX.Element;
export interface TakuSliderProps extends Pick<SliderProps, "min" | "max" | "step" | "disabled" | "accessibilityLabel"> {
    value: number;
    /** Many times during a drag. */
    onChange?: (event: {
        value: number;
    }) => void;
    /** Once, where the user let go: save here. */
    onChangeEnd?: (event: {
        value: number;
    }) => void;
}
export declare function TakuSlider(props: TakuSliderProps): JSX.Element;
export interface TakuProgressProps extends Pick<ProgressProps, "value" | "accessibilityLabel"> {
    tone?: TakuTone;
    /** In points; by default a thin line. */
    height?: number;
}
/** How far something is, from 0 to 100. */
export declare function TakuProgress(props: TakuProgressProps): JSX.Element;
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
export declare function TakuMotion(props: TakuMotionProps): JSX.Element;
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
export declare function TakuMetric(props: TakuMetricProps): JSX.Element;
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
/** From one place to another: a flight, a train, a ride. */
export declare function TakuRoute(props: TakuRouteProps): JSX.Element;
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
export declare function TakuMatrixCell(props: TakuMatrixCellProps): JSX.Element;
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
/** How a whole divides: a budget, storage, a day. */
export declare function TakuSegmentedBar(props: TakuSegmentedBarProps): JSX.Element;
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
export declare function TakuRingGauge(props: TakuRingGaugeProps): JSX.Element;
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
export declare function TakuPill(props: TakuPillProps): JSX.Element;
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
export declare function TakuStatRow(props: TakuStatRowProps): JSX.Element;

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
    spacing: {
        readonly xs: number;
        readonly sm: number;
        readonly md: number;
        readonly lg: number;
        readonly xl: number;
        readonly xxl: number;
    };
};
export interface TakuSurfaceProps {
    children?: JSX.Element;
    /** Around the content. By default none in the Feed, whose card already has it. */
    padding?: number;
    gap?: number;
    class?: string;
}
/** The root of a project. It paints a background only on a screen of its own; elsewhere the host's shows. */
export declare function TakuSurface(props: TakuSurfaceProps): JSX.Element;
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
export type TakuProgressProps = Pick<ProgressProps, "value" | "accessibilityLabel">;
/** How far something is, from 0 to 100. */
export declare function TakuProgress(props: TakuProgressProps): JSX.Element;

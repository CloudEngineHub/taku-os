/** Photograph treatment for TakuCoverText. */
/** How far white text has to stand from what is behind it: WCAG AA for normal text, which the design asks of the large title too. */
export const COVER_CONTRAST = 4.5;
/** The tint is optional. Without it the blurred photograph supplies all the color. */
export function coverTint(shade: unknown): number[] {
  const rgb = shadeOf(shade);
  return rgb ? [...rgb.map((channel) => channel / 255), 1] : [0, 0, 0, 0];
}

// Sample the blurred photograph before drawing text. Leave the sharp area alone. In the
// caption, roll off just the highlights, keeping their hue and a little rounding headroom
// below the white-text luminance ceiling (1.05 / 4.5 - 0.05). No photo readback.
export const COVER_EFFECT = `
struct Uniforms { tint: vec4f, start: f32, caption: f32, }
fn shade(uv: vec2f) -> vec4f {
  let photo = sample_content(uv);
  if (uv.y < uniforms.start) { return photo; }
  let ramp = smoothstep(uniforms.start, max(uniforms.start + 0.001, uniforms.caption), uv.y);
  let depth = max(0.0, uv.y - uniforms.caption) / max(0.001, 1.0 - uniforms.caption);
  let white = smoothstep(0.87, 0.99, min(photo.r, min(photo.g, photo.b)));
  let amount = mix(0.40, 0.59, depth) * uniforms.tint.a * (1.0 - white);
  let color = mix(photo.rgb, uniforms.tint.rgb, amount);
  let offset = vec3f(0.055);
  let linear = pow((color + offset) / 1.055, vec3f(2.4));
  let light = dot(linear, vec3f(0.2126, 0.7152, 0.0722));
  let excess = max(0.0, light - 0.14);
  let ceiling = min(light, 0.14) + 0.04 * excess / (0.04 + excess);
  let gain = pow(ceiling / max(light, 0.0001), 1.0 / 2.4);
  let readable = max(vec3f(0.0), (color + offset) * gain - offset);
  return vec4f(mix(photo.rgb, readable, ramp), photo.a);
}
`;

// Only for renderers without shader support, where the photo cannot be sampled.
/** How much more of the wash there is at the lower edge than where the text begins: the design's 40% and 62%. */
export const COVER_RISE = 0.22;
/** Darker than this a color has no hue left to keep. */
const DARKEST = 0.06;
/**
 * What may lie behind the text. A picture's representative color says nothing of its brightest part, and a bright
 * patch stays bright when it is out of focus, so the wash is made for white: it then does for any picture.
 */
const BRIGHTEST: Rgb = [255, 255, 255];
/** A picture nothing is known of gets a wash without a hue. */
const NEUTRAL: Rgb = [128, 128, 128];

export type Rgb = [number, number, number];

export interface CoverWash {
  /** Six digits, the picture's hue. */
  color: string;
  /** Its share where the text begins, from 0 to 1, and at the lower edge. */
  text: number;
  end: number;
}

/** The color "#7A5C3E" or "7a5c3e" names; nothing for anything else. */
export function shadeOf(shade: unknown): Rgb | undefined {
  const digits = typeof shade === "string" ? /^#?([0-9a-f]{6})$/i.exec(shade.trim())?.[1] : undefined;
  return digits ? [0, 2, 4].map((at) => parseInt(digits.slice(at, at + 2), 16)) as Rgb : undefined;
}

const hex = (color: Rgb) => `#${color.map((part) => Math.round(part).toString(16).padStart(2, "0")).join("")}`;

/** WCAG's relative luminance. */
export function luminance(color: Rgb): number {
  const [red, green, blue] = color.map((part) => {
    const share = part / 255;
    return share <= 0.04045 ? share / 12.92 : ((share + 0.055) / 1.055) ** 2.4;
  }) as Rgb;
  return 0.2126 * red + 0.7152 * green + 0.0722 * blue;
}

/** How far white text stands from [ground], from 1 to 21. */
export const onWhite = (ground: Rgb): number => 1.05 / (luminance(ground) + 0.05);

/** [over] at [alpha] on [under], as the screen blends them. */
export const blend = (over: Rgb, under: Rgb, alpha: number): Rgb => over.map((part, at) => part * alpha + under[at]! * (1 - alpha)) as Rgb;

/** Hue in turns, saturation and lightness from 0 to 1. */
export function hsl([red, green, blue]: Rgb): [number, number, number] {
  const [r, g, b] = [red / 255, green / 255, blue / 255];
  const [most, least] = [Math.max(r, g, b), Math.min(r, g, b)];
  const lightness = (most + least) / 2;
  const spread = most - least;
  if (spread === 0) return [0, 0, lightness];
  const saturation = spread / (1 - Math.abs(2 * lightness - 1));
  const hue = most === r ? ((g - b) / spread + 6) % 6 : most === g ? (b - r) / spread + 2 : (r - g) / spread + 4;
  return [hue / 6, saturation, lightness];
}

function rgb(hue: number, saturation: number, lightness: number): Rgb {
  const chroma = (1 - Math.abs(2 * lightness - 1)) * saturation;
  const part = (shift: number) => {
    const k = (shift + hue * 12) % 12;
    return (lightness - (chroma / 2) * Math.max(-1, Math.min(k - 3, 9 - k, 1))) * 255;
  };
  return [part(0), part(8), part(4)];
}

/**
 * The wash for a picture whose representative color is [shade]. It keeps the picture's hue and is no lighter than
 * the picture. There is as little of it as white text needs where it begins, were the picture white there, and of
 * the colors that do at that share it is the lightest: so the text is read on any picture and the most is left of it.
 */
export function coverWash(shade: unknown): CoverWash {
  const [hue, saturation, lightness] = hsl(shadeOf(shade) ?? NEUTRAL);
  // In hundredths, so that what is found is what is said: the wash is made of whole steps of both.
  const tint = (light: number) => rgb(hue, saturation, light / 100).map(Math.round) as Rgb;
  const reads = (light: number, share: number) => onWhite(blend(tint(light), BRIGHTEST, share / 100)) >= COVER_CONTRAST;
  const lightest = Math.round(Math.min(lightness, 0.5) * 100);
  const darkest = Math.min(lightest, Math.round(DARKEST * 100));
  let [text, light] = [0, lightest];
  // All of the darkest color is far more than the text needs, so both of these end.
  while (!reads(darkest, text)) text += 2;
  while (!reads(light, text)) light--;
  return { color: hex(tint(light)), text: text / 100, end: (text + Math.round(COVER_RISE * 100)) / 100 };
}

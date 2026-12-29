/**
 * How a number turns to its next value: what room each of its characters has at every moment, worked out before
 * anything moves. All of it follows one progress from 0 to 1, and the number is laid out as wide as its places are
 * then. So what stands beside it, in the number's own row or in one around it, is never out of step with it, and a
 * place that comes or goes is never drawn over another.
 */

/** How wide each of some texts is laid out, see `extents`. */
export type Widths = Readonly<Record<string, number>>;

/** A character and its place on the reel it stands on. The reel shows the slot it is at, and turns up to higher ones. */
export interface Glyph {
  slot: number;
  text: string;
}

/** A value at each of `KNOTS`, and in a straight line between them. */
export type Course = readonly number[];

/** One place of a number: a digit, a separator between them, or all that is printed before or after it. */
export interface Place {
  /**
   * Where it is counted from the decimal point, which has 0 whether it is written or not, so that the same place of two
   * numbers has the same key. What is printed around the number is without end away from it.
   */
  key: number;
  glyphs: Glyph[];
  /** The slot the reel shows when it sets off, and when it is there. */
  from: number;
  to: number;
  /** Of its room, and of its ink. A place that comes has all its room before it is seen, and one that goes keeps it until it is not. */
  width: Course;
  alpha: Course;
}

/** What goes is gone in the first third, and what comes is seen in the last: never both. */
const GONE = 0.35;
const KNOTS: Course = [0, GONE, 1 - GONE, 1];

/** From [from] to [to], both kept outside of the stretch from [start] to [end], which are knots. */
const between = (from: number, to: number, start = 0, end = 1): Course =>
  KNOTS.map((knot) => from + (to - from) * Math.min(1, Math.max(0, (knot - start) / (end - start))));

/** The value of [course] at [progress]. */
export function along(course: Course, progress: number): number {
  const next = Math.min(KNOTS.length - 1, Math.max(1, KNOTS.findIndex((knot) => knot >= progress)));
  const [start, end] = [KNOTS[next - 1]!, KNOTS[next]!];
  return course[next - 1]! + ((course[next]! - course[next - 1]!) * (progress - start)) / (end - start);
}

/** How far the curve of a CSS `cubic-bezier` is once [part] of its time has gone. */
export function eased([x1, y1, x2, y2]: readonly [number, number, number, number], part: number): number {
  const at = (one: number, two: number, way: number) => 3 * one * way * (1 - way) ** 2 + 3 * two * way ** 2 * (1 - way) + way ** 3;
  let [low, high] = [0, 1];
  for (let halving = 0; halving < 20; halving++) {
    const middle = (low + high) / 2;
    if (at(x1, x2, middle) < part) low = middle;
    else high = middle;
  }
  return at(y1, y2, high);
}

/** A number and what is printed around it: "¥", "45,000", " GB". Nothing for a text without a digit. */
export function numeral(text: string) {
  const [, before = "", number, after = ""] = /^(\D*)(\d(?:[^]*\d)?)(\D*)$/.exec(text) ?? [];
  if (number === undefined) return undefined;
  const plain = /^[\d,]*(?:\.(\d+))?$/.exec(number);
  const value = plain ? Number(number.replaceAll(",", "")) * (/[-−]\s*\D?$/.test(before) ? -1 : 1) : undefined;
  return { before, number, after, value, decimals: plain?.[1]?.length ?? 0 };
}

const isDigit = (character: string | undefined) => character !== undefined && /^\d$/.test(character);

/** The places [text] is made of, from its first to its last. */
function pieces(text: string): { key: number; text: string }[] {
  const { before, number, after, decimals } = numeral(text)!;
  const point = decimals > 0 ? number.length - 1 - decimals : number.length;
  return [
    { key: Infinity, text: before },
    ...[...number].map((character, index) => ({ key: point - index, text: character })),
    { key: -Infinity, text: after },
  ].filter((piece) => piece.text !== "");
}

/** Whether one number can turn to the other: with the same around them, and nothing between their digits but separators. */
export function alike(shown: string, next: string): boolean {
  const [old, now] = [numeral(shown), numeral(next)];
  return !!old && !!now && old.before === now.before && old.after === now.after && !/[^\d,.:/]/.test(old.number + now.number);
}

/**
 * The texts to lay out to know where each place of [text] stands in it: each alone, and with all that leads up to it.
 * A character's own width does not say how far on the next one is, since that is also a matter of the letter spacing,
 * which a line has only between its characters, and of the two characters that meet.
 */
export function extents(text: string): string[] {
  let led = "";
  return pieces(text).flatMap((piece) => [piece.text, (led += piece.text)]);
}

/** The places of [text] with the room each has in it: up to where the next one begins. */
function placed(text: string, widths: Widths) {
  let led = "";
  const standing = pieces(text).map((piece) => ({ ...piece, start: widths[(led += piece.text)]! - widths[piece.text]! }));
  return new Map(standing.map(({ key, text: piece, start }, index) => [key, { text: piece, room: (standing[index + 1]?.start ?? widths[text]!) - start }] as const));
}

/** A place at rest, as it stands in a text. */
const still = (key: number, text: string, room: number): Place => (
  { key, glyphs: [{ slot: 0, text }], from: 0, to: 0, width: [room, room, room, room], alpha: [1, 1, 1, 1] }
);

/**
 * [place] where it is at [progress], with nothing on its reel but what is in its window then. That can be nothing at
 * all, where the place was on its way in or out: then only what is left of its room still counts.
 */
function halted(place: Place, progress: number): Place {
  const at = place.from + (place.to - place.from) * progress;
  const [width, alpha] = [along(place.width, progress), along(place.alpha, progress)];
  return {
    key: place.key,
    glyphs: place.glyphs.filter(({ slot }) => Math.abs(slot - at) < 1),
    from: at,
    to: at,
    width: [width, width, width, width],
    alpha: [alpha, alpha, alpha, alpha],
  };
}

/** Sends the reel of [place] on to [digit], up or down, past the digits between them where the number [passes] those. */
function sendOn(place: Place, digit: string, rises: boolean, passes: boolean): Place {
  const step = rises ? 1 : -1;
  const ahead = place.glyphs.find(({ slot, text }) => text === digit && (slot - place.from) * step >= 0);
  if (ahead) return { ...place, to: ahead.slot };
  const glyphs = [...place.glyphs];
  let last = glyphs.reduce((end, glyph) => ((glyph.slot - end.slot) * step > 0 ? glyph : end));
  do {
    const next = passes && isDigit(last.text) ? String((Number(last.text) + step + 10) % 10) : digit;
    last = { slot: last.slot + step, text: next };
    glyphs.push(last);
  } while (last.text !== digit);
  return { ...place, glyphs, to: last.slot };
}

/**
 * From the number [shown], or from where [running] is at [progress], to [next], which is `alike`, in the order the places
 * stand. [widths] has the `extents` of [next], and of [shown] where nothing runs. Nothing where a separator would take
 * the place of another one, or of a digit: that is printed at once.
 */
export function turnTo(shown: string, next: string, widths: Widths, passes: boolean, running?: { places: Place[]; progress: number }): Place[] | undefined {
  const [old, now] = [numeral(shown)!, numeral(next)!];
  const will = placed(next, widths);
  const rises = old.value === undefined || now.value === undefined || now.value >= old.value;
  // Below zero a number that rises counts down.
  const up = now.value !== undefined && now.value < 0 ? !rises : rises;
  const before = new Map(running
    ? running.places.map((place) => [place.key, halted(place, running.progress)] as const)
    : [...placed(shown, widths)].map(([key, { text, room }]) => [key, still(key, text, room)] as const));
  const places: Place[] = [];
  for (const key of [...new Set([...before.keys(), ...will.keys()])].sort((one, other) => (one < other ? 1 : -1))) {
    const [stood, comes] = [before.get(key), will.get(key)];
    if (comes === undefined) {
      const [width, alpha] = [stood!.width[0]!, stood!.alpha[0]!];
      const leaves = isDigit(stood!.glyphs[0]?.text) ? stood!.from + (up ? 1 : -1) : stood!.from;
      places.push({ ...stood!, to: leaves, width: between(width, 0, GONE), alpha: between(alpha, 0, 0, GONE) });
      continue;
    }
    const { text, room: full } = comes;
    /** There before anything more of the place is seen. */
    const opened = (room: number): Course => [...between(room, Math.max(room, full), 0, 1 - GONE).slice(0, -1), full];
    if (!stood?.glyphs.length) {
      places.push({ key, glyphs: [{ slot: 0, text }], from: isDigit(text) ? (up ? -1 : 1) : 0, to: 0, width: opened(stood?.width[0] ?? 0), alpha: between(0, 1, 1 - GONE) });
      continue;
    }
    if (!isDigit(text) && !stood.glyphs.some((glyph) => glyph.text === text)) return undefined;
    const [width, alpha] = [stood.width[0]!, stood.alpha[0]!];
    const complete = alpha === 1;
    places.push({
      ...(isDigit(text) ? sendOn(stood, text, up, passes) : stood),
      width: complete ? between(width, full) : opened(width),
      alpha: between(alpha, 1, 1 - GONE),
    });
  }
  return places;
}

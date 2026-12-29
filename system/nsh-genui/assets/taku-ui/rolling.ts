/**
 * How a number turns to its next value: where each of its characters is at every moment, worked out before
 * anything moves. All of it follows one progress from 0 to 1, so a place that opens or closes, the digits after it
 * and the unit behind them can never be out of step, and a place that comes or goes is never drawn over another.
 */

/** What each character of a number takes in the text it is set in. */
export type Widths = Readonly<Record<string, number>>;
export const MEASURED = [..."0123456789,.:/"];

/** A character and its place on the reel it stands on. The reel shows the slot it is at, and turns up to higher ones. */
export interface Glyph {
  slot: number;
  text: string;
}

/** A value at each of `KNOTS`, and in a straight line between them. */
export type Course = readonly number[];

/** One place of a number: a digit, or a separator between them. */
export interface Place {
  /** Where it is counted from the decimal point, which has 0 whether it is written or not, so that the same place of two numbers has the same key. */
  key: number;
  glyphs: Glyph[];
  /** The slot the reel shows when it sets off, and when it is there. */
  from: number;
  to: number;
  /** Of its room, and of its ink. A place that comes has all its room before it is seen, and one that goes keeps it until it is not. */
  width: Course;
  alpha: Course;
}

export interface Turn {
  places: Place[];
  /** Between the first and the last character. */
  width: Course;
}

/** What goes is gone in the first third, and what comes is seen in the last: never both. */
const GONE = 0.35;
export const KNOTS: Course = [0, GONE, 1 - GONE, 1];

/** The value of [course] at [progress]. */
export function along(course: Course, progress: number): number {
  const next = Math.min(KNOTS.length - 1, Math.max(1, KNOTS.findIndex((knot) => knot >= progress)));
  const [start, end] = [KNOTS[next - 1]!, KNOTS[next]!];
  return course[next - 1]! + ((course[next]! - course[next - 1]!) * (progress - start)) / (end - start);
}

/** A number and what is printed around it: "¥", "45,000", " GB". Nothing for a text without a digit. */
export function numeral(text: string) {
  const [, before = "", number, after = ""] = /^(\D*)(\d(?:[^]*\d)?)(\D*)$/.exec(text) ?? [];
  if (number === undefined) return undefined;
  const plain = /^[\d,]*(?:\.(\d+))?$/.exec(number);
  const value = plain ? Number(number.replaceAll(",", "")) * (/[-−]\s*\D?$/.test(before) ? -1 : 1) : undefined;
  return { before, number, after, value, decimals: plain?.[1]?.length ?? 0 };
}

const isDigit = (character: string | undefined) => character !== undefined && character >= "0" && character <= "9";

/** The characters of a number by their places. */
const placed = (number: string, decimals: number) => {
  const point = decimals > 0 ? number.length - 1 - decimals : number.length;
  return new Map([...number].map((character, index) => [point - index, character] as const));
};

/** A place at rest, as it stands in a text. */
const still = (key: number, text: string, widths: Widths): Place => {
  const width = widths[text]!;
  return { key, glyphs: [{ slot: 0, text }], from: 0, to: 0, width: [width, width, width, width], alpha: [1, 1, 1, 1] };
};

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
 * From the number [shown], or from where [running] is at [progress], to [next]. Nothing where the two are not the same
 * kind of number: a sign, a currency or a separator that another one takes the place of is printed at once.
 */
export function turnTo(shown: string, next: string, widths: Widths, passes: boolean, running?: { turn: Turn; progress: number }): Turn | undefined {
  const [old, now] = [numeral(shown), numeral(next)];
  if (!old || !now || old.before !== now.before || old.after !== now.after) return undefined;
  if ([...old.number, ...now.number].some((character) => widths[character] === undefined)) return undefined;
  const [was, will] = [placed(old.number, old.decimals), placed(now.number, now.decimals)];
  const rises = old.value === undefined || now.value === undefined || now.value >= old.value;
  // Below zero a number that rises counts down.
  const up = now.value !== undefined && now.value < 0 ? !rises : rises;
  const before = new Map(running
    ? running.turn.places.map((place) => [place.key, halted(place, running.progress)] as const)
    : [...was].map(([key, text]) => [key, still(key, text, widths)] as const));
  const places: Place[] = [];
  for (const key of [...new Set([...before.keys(), ...will.keys()])].sort((one, other) => other - one)) {
    const [stood, text] = [before.get(key), will.get(key)];
    if (text === undefined) {
      const [width, alpha] = [stood!.width[0]!, stood!.alpha[0]!];
      const leaves = isDigit(stood!.glyphs[0]?.text) ? stood!.from + (up ? 1 : -1) : stood!.from;
      places.push({ ...stood!, to: leaves, width: [width, width, 0, 0], alpha: [alpha, 0, 0, 0] });
      continue;
    }
    const full = widths[text]!;
    if (!stood?.glyphs.length) {
      const room = stood?.width[0] ?? 0;
      places.push({ key, glyphs: [{ slot: 0, text }], from: isDigit(text) ? (up ? -1 : 1) : 0, to: 0, width: [room, room, Math.max(room, full), full], alpha: [0, 0, 0, 1] });
      continue;
    }
    const standing = stood.glyphs.some((glyph) => glyph.text === text);
    if (!isDigit(text) && !standing) return undefined;
    const [width, alpha] = [stood.width[0]!, stood.alpha[0]!];
    const complete = alpha === 1;
    places.push({
      ...(isDigit(text) ? sendOn(stood, text, up, passes) : stood),
      width: complete ? KNOTS.map((knot) => width + (full - width) * knot) : [width, width, Math.max(width, full), full],
      alpha: complete ? [1, 1, 1, 1] : [alpha, alpha, alpha, 1],
    });
  }
  return { places, width: KNOTS.map((_, knot) => places.reduce((sum, place) => sum + place.width[knot]!, 0)) };
}

/** Where each place of [turn] begins, from the left edge of the first. */
export function edges(turn: Turn): Course[] {
  const reached = KNOTS.map(() => 0);
  return turn.places.map((place) => {
    const edge = [...reached];
    place.width.forEach((width, knot) => (reached[knot] = reached[knot]! + width));
    return edge;
  });
}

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
  /** How wide it is laid out alone. */
  width: number;
}

/** What a value is at some moments of the progress, the first at 0 and the last at 1, and in a straight line between them. */
export type Course = readonly (readonly [progress: number, value: number])[];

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
  /** How much farther on than its character is wide the next place begins, as it sets off and when it is there. */
  gap: readonly [from: number, to: number];
  /** Of its room, and of its ink. A place that comes has all its room before it is seen, and one that goes keeps it until it is not. */
  width: Course;
  alpha: Course;
}

/** What goes is gone in the first third, and what comes is seen in the last: never both. */
const GONE = 0.35;
/** The part of the window's height in which characters come and go, above and below where any of them reaches. */
export const SOFT_EDGE = 0.12;
/** So many slots away from the one the reel is at, nothing of a character is in the window. */
const UNSEEN = 1 - SOFT_EDGE;
/** The part of a digit's width that it leaves blank at its end. */
const BLANK = 0.04;

/** From [from] to [to], both kept outside of the stretch from [start] to [end]. */
const between = (from: number, to: number, start: number, end: number): Course => [[0, from], [start, from], [end, to], [1, to]];

const mixed = (from: number, to: number, part: number) => from + (to - from) * part;

/** The value of [course] at [progress]. */
export function along(course: Course, progress: number): number {
  const next = Math.min(course.length - 1, Math.max(1, course.findIndex(([at]) => at >= progress)));
  const [[start, from], [end, to]] = [course[next - 1]!, course[next]!];
  return start === end ? to : mixed(from, to, (progress - start) / (end - start));
}

/** The lowest way from [first] to [last] that is nowhere below any of [points] and never turns up again once it bends down. */
function over(first: Course[number], points: Course, last: Course[number]): Course {
  const within = points.filter(([at]) => at > first[0] && at < last[0]).sort(([one, low], [other, high]) => one - other || low - high);
  const way = [first];
  for (const point of [...within, last]) {
    while (way.length > 1) {
      const [[start, from], [at, value]] = [way.at(-2)!, way.at(-1)!];
      if ((at - start) * (point[1] - from) < (value - from) * (point[0] - start)) break;
      way.pop();
    }
    way.push(point);
  }
  return way;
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
 * The texts to lay out to know where each place of [text] stands in it: each alone, and with all that leads up to it. And
 * every digit where the number [passes] those between, since each of them is to have its room as it goes by.
 * A character's own width does not say how far on the next one is, since that is also a matter of the letter spacing,
 * which a line has only between its characters, and of the two characters that meet.
 */
export function extents(text: string, passes: boolean): string[] {
  let led = "";
  return [...pieces(text).flatMap((piece) => [piece.text, (led += piece.text)]), ...(passes ? "0123456789" : "")];
}

/** The places of [text] with the room each has in it: up to where the next one begins. */
function placed(text: string, widths: Widths) {
  let led = "";
  const standing = pieces(text).map((piece) => ({ ...piece, start: widths[(led += piece.text)]! - widths[piece.text]! }));
  return new Map(standing.map(({ key, text: piece, start }, index) => [key, { text: piece, room: (standing[index + 1]?.start ?? widths[text]!) - start }] as const));
}

/** A place at rest, as it stands in a text. */
function still(key: number, text: string, room: number, width: number): Place {
  const gap = room - width;
  return { key, glyphs: [{ slot: 0, text, width }], from: 0, to: 0, gap: [gap, gap], width: [[0, room], [1, room]], alpha: [[0, 1], [1, 1]] };
}

/**
 * [place] where it is at [progress], with nothing on its reel but what is in its window then. That can be nothing at
 * all, where the place was on its way in or out: then only what is left of its room still counts.
 */
function halted(place: Place, progress: number): Place {
  const at = mixed(place.from, place.to, progress);
  const [gap, width, alpha] = [mixed(...place.gap, progress), along(place.width, progress), along(place.alpha, progress)];
  return {
    key: place.key,
    glyphs: place.glyphs.filter(({ slot }) => Math.abs(slot - at) < 1),
    from: at,
    to: at,
    gap: [gap, gap],
    width: [[0, width], [1, width]],
    alpha: [[0, alpha], [1, alpha]],
  };
}

/**
 * The room the characters on a reel need, from when each comes into the window to when it has left it, but not before
 * [since]. Between two digits that turn straight to each other the blank at their end will do: what is asked for more
 * than that is not seen, but would add up over the places of a number.
 */
function needs({ glyphs, from, to, gap }: Pick<Place, "glyphs" | "from" | "to" | "gap">, since: number): Course {
  if (from === to) return [];
  const blank = Math.abs(to - from) > 1 ? 0 : BLANK;
  return glyphs.flatMap(({ slot, width }) => {
    const [one, other] = [(slot - UNSEEN - from) / (to - from), (slot + UNSEEN - from) / (to - from)];
    const [comes, leaves] = [Math.max(since, Math.min(one, other)), Math.min(1, Math.max(one, other))];
    return comes < leaves ? [comes, leaves].map((at) => [at, width * (1 - blank) + mixed(...gap, at)] as const) : [];
  });
}

/** Sends the reel of [place] on to [digit], up or down, past the digits between them where the number [passes] those. */
function sendOn(place: Place, digit: string, widths: Widths, rises: boolean, passes: boolean): Place {
  const step = rises ? 1 : -1;
  const ahead = place.glyphs.find(({ slot, text }) => text === digit && (slot - place.from) * step >= 0);
  if (ahead) return { ...place, to: ahead.slot };
  const glyphs = [...place.glyphs];
  let last = glyphs.reduce((end, glyph) => ((glyph.slot - end.slot) * step > 0 ? glyph : end));
  do {
    const next = passes && isDigit(last.text) ? String((Number(last.text) + step + 10) % 10) : digit;
    last = { slot: last.slot + step, text: next, width: widths[next]! };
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
    : [...placed(shown, widths)].map(([key, { text, room }]) => [key, still(key, text, room, widths[text]!)] as const));
  const seen = (key: number) => {
    const place = before.get(key);
    return place !== undefined && along(place.alpha, 0) > 0;
  };
  /** Room that one place gives and another takes changes hands while neither is seen, so the number is never wider than at both its ends. */
  const trades = [...before.keys()].some((key) => !will.has(key)) && [...will.keys()].some((key) => !seen(key));
  const [opens, closed] = trades ? [GONE, 1 - GONE] : [0, 1];
  const places: Place[] = [];
  for (const key of [...new Set([...before.keys(), ...will.keys()])].sort((one, other) => (one < other ? 1 : -1))) {
    const [stood, comes] = [before.get(key), will.get(key)];
    const [width, alpha] = stood ? [along(stood.width, 0), along(stood.alpha, 0)] : [0, 0];
    if (comes === undefined) {
      const leaves = isDigit(stood!.glyphs[0]?.text) ? stood!.from + (up ? 1 : -1) : stood!.from;
      places.push({ ...stood!, to: leaves, width: between(width, 0, GONE, closed), alpha: between(alpha, 0, 0, GONE) });
      continue;
    }
    const { text, room: full } = comes;
    if (stood?.glyphs.length && !isDigit(text) && !stood.glyphs.some((glyph) => glyph.text === text)) return undefined;
    const own = widths[text]!;
    const reel = !stood?.glyphs.length
      ? { glyphs: [{ slot: 0, text, width: own }], from: isDigit(text) ? (up ? -1 : 1) : 0, to: 0 }
      : isDigit(text) ? sendOn(stood, text, widths, up, passes) : stood;
    const gap = [stood?.gap[0] ?? full - own, full - own] as const;
    // What is not seen yet has all its room before anything of it is.
    const room = seen(key)
      ? over([0, width], needs({ ...reel, gap }, 0), [1, full])
      : [[0, width] as const, ...over([opens, width], [[1 - GONE, Math.max(width, full)], ...needs({ ...reel, gap }, 1 - GONE)], [1, full])];
    places.push({ key, glyphs: reel.glyphs, from: reel.from, to: reel.to, gap, width: room, alpha: between(alpha, 1, 1 - GONE, 1) });
  }
  return places;
}

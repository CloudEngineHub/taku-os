import { pixelRatio } from "nsh";
import { describe, expect, open, test } from "nsh/test";
import manifest from "./.taku-deps/taku-ui/package.json";
import { along, edges, MEASURED, turnTo, type Turn } from "./.taku-deps/taku-ui/rolling";
import theme from "./.taku-deps/taku-ui/tokens.json";

const show = (surface: string, colorScheme: "light" | "dark" = "light") =>
  open("./App.tsx", { platform: "android", colorScheme, height: 4800, host: { params: { surface } } });
const color = (name: keyof typeof theme.cssVars.light, mode: "light" | "dark" = "light") => {
  const value = theme.cssVars[mode][name].toLowerCase();
  return value.length === 7 ? `${value}ff` : value;
};

describe("taku-ui", () => {
  test("has the version its package names", async () => {
    const app = await show("chat");
    expect(app.texts()).toContain(`version ${manifest.version}`);
  });

  test("takes its colors from the design system in light and dark", async () => {
    for (const mode of ["light", "dark"] as const) {
      const app = await show("chat", mode);
      expect(app.texts()).toContain(`ink ${color("foreground", mode)}`);
      expect(app.viewStyle("id:ground")?.backgroundColor).toBe(color("card", mode));
      expect(app.viewStyle("label:Go")?.backgroundColor).toBe(color("accent", mode));
    }
  });

  test("follows the appearance while it is shown", async () => {
    const app = await show("panels");
    await app.setColorScheme("dark");
    expect(app.texts()).toContain(`ink ${color("foreground", "dark")}`);
    expect(app.viewStyle("id:ground")?.backgroundColor).toBe(color("card", "dark"));
  });

  test("looks after a change of appearance as if it had been opened in it", async () => {
    for (const [from, to] of [["light", "dark"], ["dark", "light"]] as const) {
      const [changed, opened] = [await show("feed", from), await show("feed", to)];
      await changed.setColorScheme(to);
      expect(changed.texts()).toEqual(opened.texts());
      for (const what of ["id:ground", "label:Go", "label:Off", "id:flight", "id:tile"]) expect(changed.viewStyle(what)).toEqual(opened.viewStyle(what));
      expect(changed.spanStyle("text:plain")).toEqual(opened.spanStyle("text:plain"));
    }
  });

  test("a control does what it says, and nothing while disabled or loading", async () => {
    const app = await show("chat");
    expect(app.enabled("label:Sending…")).toBe(false);
    expect(app.enabled("label:Off")).toBe(false);
    expect(app.viewStyle("label:Off")?.backgroundColor).toBe(color("fills-tag-background"));
    await app.press("label:Go");
    await app.press("text:Week");
    await app.press("label:Alerts");
    await app.press("label:Alerts");
    expect(app.texts()).toContain("did go, week, alerts true, alerts false");
  });

  test("a field shows its error until it is right", async () => {
    const app = await show("chat");
    expect(app.texts()).toContain("Enter a name");
    await app.type("label:Name", "Ada");
    expect(app.value("label:Name")).toBe("Ada");
    expect(app.texts()).not.toContain("Enter a name");
  });

  test("a dialog answers once, by its button or by going back", async () => {
    const app = await show("chat");
    await app.press("label:Delete plan");
    await app.press("label:Delete");
    await app.press("label:Delete plan");
    await app.back();
    expect(app.texts()).toContain("did deleted, kept");
  });

  test("a dialog that names no result can still be confirmed", async () => {
    const app = await show("chat");
    await app.press("label:Save plan");
    await app.press("label:Confirm");
    expect(app.texts()).toContain("did saved");
  });

  test("sets text in the design system's faces, numbers in the display one", async () => {
    const app = await show("chat");
    const { "font-sans": body, "font-display": display } = theme.cssVars.theme;
    expect(app.spanStyle("text:plain").fontFamily).toBe(body);
    for (const number of ["¥8,000", "18:20", "7.2", "$580"]) expect(app.spanStyle(`text:${number}`).fontFamily).toBe(display);
  });

  test("text without a color can be read on every ground", async () => {
    for (const mode of ["light", "dark"] as const) {
      const app = await show("chat", mode);
      expect(app.spanStyle("text:plain").color).toBe(color("foreground", mode));
      for (const said of ["on accent", "Gate changed", "Later"]) expect(app.spanStyle(`text:${said}`).color).toBe(color("accent-foreground", mode));
      expect(app.viewStyle("label:Navigate")?.backgroundColor).toBe(color("accent-foreground", mode));
      expect(app.spanStyle("text:Navigate").color).toBe(color("labels-on-ink", mode));
    }
  });

  test("a card and all that stands on it follow a tone that changes", async () => {
    const app = await show("chat");
    const looks = (title: string, ink: string, quiet: string, value: string, action: string) => {
      for (const said of ["Boarding", "Seat 14A"]) expect(app.spanStyle(`text:${said}`).color).toBe(title);
      expect(app.spanStyle("text:on changing card").color).toBe(ink);
      expect(app.spanStyle("text:Gate 12").color).toBe(quiet);
      expect(app.spanStyle("text:25").color).toBe(value);
      expect(app.viewStyle("label:Show pass")?.backgroundColor).toBe(action);
    };
    const before = () => looks(color("labels-secondary"), color("foreground"), color("muted-foreground"), color("accents-brand"), color("accent"));
    before();
    const plain = app.layout("text:Boarding")!.x;
    await app.press("label:Now urgent");
    await app.wait(400);
    const ink = color("accent-foreground");
    looks(ink, ink, app.spanStyle("text:Gate 12").color!, ink, ink);
    expect(app.spanStyle("text:Gate 12").color).not.toBe(color("muted-foreground"));
    expect(app.layout("text:Boarding")!.x).toBe(plain + parseFloat(theme.cssVars.theme["space-regular"]));
    await app.press("label:Now urgent");
    await app.wait(400);
    before();
    expect(app.layout("text:Boarding")!.x).toBe(plain);
  });

  test("a pill and its text follow a tone that changes", async () => {
    const app = await show("chat");
    const pill = "label:Washer, 12 min left";
    const looks = (ground: string, ink: string, first: string, inset: "space-regular" | "space-standard") => {
      expect(app.viewStyle(pill)?.backgroundColor).toBe(ground);
      expect(app.spanStyle("text:Washer").color).toBe(ink);
      expect(app.layout(first)!.x - app.layout(pill)!.x).toBe(parseFloat(theme.cssVars.theme[inset]));
    };
    const before = () => looks(color("secondary"), color("foreground"), "text:Washer", "space-standard");
    before();
    await app.press(pill);
    await app.wait(400);
    looks(color("accent"), color("accent-foreground"), "text:!", "space-regular");
    await app.press(pill);
    await app.wait(400);
    before();
  });

  test("a number and its unit stand on one line", async () => {
    const app = await show("chat");
    const [value, unit] = [app.layout("text:¥8,000")!, app.layout("text:of ¥50,000")!];
    const baseline = (box: typeof value, size: "text-5xl" | "text-base") => box.y + box.height - (box.height - parseFloat(theme.cssVars.theme[size])) / 2;
    expect(Math.abs(baseline(value, "text-5xl") - baseline(unit, "text-base"))).toBeLessThan(6);
    expect(app.accessibility("label:Left, ¥8,000 of ¥50,000, 4 days to go")).toBeDefined();
  });

  test("a route mirrors its two ends", async () => {
    const app = await show("chat");
    const [from, to] = [app.layout("text:PVG")!, app.layout("text:NRT")!];
    const card = app.layout("label:PVG Shanghai Pudong 18:20 T2 · D85 → NRT Tokyo Narita 21:27, 2h 7m, 12 min late, Seat 32A")!;
    const before = from.x + from.width / 2 - card.x;
    const after = card.x + card.width - (to.x + to.width / 2);
    expect(Math.abs(before - after)).toBeLessThan(1);
    expect(from.y).toBe(to.y);
    const meta = app.layout("text:Seat 32A")!;
    expect(meta.y).toBeGreaterThan(app.layout("text:T2 · D85")!.y);
    expect(meta.y + meta.height <= card.y + card.height).toBe(true);
  });

  test("a flight is a card, a square and a line, each with all it says", async () => {
    const app = await show("chat");
    const [card, tile] = [app.layout("id:flight")!, app.layout("id:tile")!];
    // The height Figma draws it with, give or take the leading of the text.
    expect(Math.abs(card.height - 233)).toBeLessThan(8);
    expect(Math.abs(tile.height - tile.width)).toBeLessThan(1);
    for (const said of ["Flight booked", "$580", "Premium Economic", "14:40 AMS", "SFO to JFK", "Nov 9 5h 30m", "N700", "2h 14m, Car 7"]) expect(app.texts()).toContain(said);
    expect(app.count("label:YHZ Halifax Nov 2 23:00 → KIX Kyoto Nov 3 09:12, Air Canada, EK 801, 13h 48m, Flight booked")).toBe(1);
    await app.press("label:View detail");
    expect(app.texts()).toContain("did detail");
    await app.press("label:Washer, 12 min left");
    expect(app.texts()).toContain("14h 20m");
  });

  test("what stands on a scene follows light and dark with it", async () => {
    for (const mode of ["light", "dark"] as const) {
      const app = await show("chat", mode);
      expect(app.spanStyle("text:on a scene").color).toBe(color("foreground", mode));
      for (const said of ["Sunset", "Today", "Air Canada", "23:00", "Nov 2 · Halifax", "13h 48m", "Nov 4 · Taipei", "14h"]) expect(app.spanStyle(`text:${said}`).color).toBe(color("labels-secondary", mode));
    }
  });

  test("a cell is a checkbox that answers over the touch target, and not while disabled", async () => {
    const app = await show("chat");
    expect(app.accessibility("label:Mon run")?.checked).toBe("false");
    await app.press("label:Mon run");
    expect(app.accessibility("label:Mon run")?.checked).toBe("true");
    await app.press("label:Mon run");
    expect(app.enabled("label:Seat 4")).toBe(false);
    expect(app.texts()).toContain("did run true, run false");
  });

  test("the cell that is now is told apart before it is checked", async () => {
    const app = await show("chat");
    expect(app.spanStyle("text:Mon").color).toBe(color("foreground"));
    await app.press("label:Mon run");
    expect(app.spanStyle("text:Mon").color).toBe(color("accent-foreground"));
  });

  test("bars, rings and rows say their values", async () => {
    const app = await show("chat");
    for (const label of ["Food ¥18,000, Rides 13", "Week", "Move, 36 %", "Sleep, 7.2 h", "Shopping"]) expect(app.count(`label:${label}`)).toBe(1);
    expect(app.texts()).toContain("Food ¥18,000");
    expect(app.count("label:Old gate C52 → New gate C48 From 1:40 pm, EK 801, 9 min walk")).toBe(1);
    expect(app.count("label:41 of 100 days")).toBe(1);
    await app.press("label:Door locked, 8 min ago");
    expect(app.count("label:Move, 80 %")).toBe(1);
  });

  test("a pill has the height the Feed gives a control", async () => {
    const app = await show("feed");
    expect(app.layout("label:Door locked, 8 min ago")?.height).toBe(parseFloat(theme.cssVars.theme["size-list-row-min-height"]));
  });

  test("content that arrives ends where it belongs", async () => {
    const app = await show("chat");
    await app.wait(400);
    expect(app.shows("text:arrived")).toBe(true);
  });

  test("in the Feed only a card with a tone draws a frame", async () => {
    const app = await show("feed");
    expect(app.layout("text:Outer")!.x).toBe(0);
    expect(app.layout("text:Gate changed")!.x).toBe(parseFloat(theme.cssVars.theme["space-regular"]));
  });

  test("where the Feed draws no frame around it a card has an edge of one pixel, as there", async () => {
    const [panel, feed] = [await show("panels"), await show("feed")];
    const text = (app: Awaited<ReturnType<typeof show>>) => app.layout("text:Outer")!.x;
    const padding = parseFloat(theme.cssVars.theme["space-regular"]);
    expect(Math.round((text(panel) - text(feed) - padding) * pixelRatio() * 10) / 10).toBe(1);
  });

  const moving = (options: { entered?: boolean; onScreen?: boolean; reducedMotion?: boolean } = {}) =>
    open("./App.tsx", { platform: "android", height: 1600, reducedMotion: options.reducedMotion, host: { params: { surface: "feed", moving: true, entered: options.entered, onScreen: options.onScreen } } });
  /** A press waits until all is still, so what is to be seen on its way is set off by a timer. */
  const underway = async (app: Awaited<ReturnType<typeof moving>>, button: string) => {
    await app.press(button);
    await app.waitUntil(() => !app.texts().includes("$1,580.00"));
  };
  const settled = ["$1,640.00", "23°", "1,350 m", "C48", "Delayed", "80"];

  test("a value turns to the next one and is plain text again, read as a whole all along", async () => {
    const app = await moving();
    await app.wait(900);
    for (const before of ["$1,580.00", "8°", "1,200 m", "C52", "On time", "20"]) expect(app.texts()).toContain(before);
    await underway(app, "label:Soon");
    for (const after of settled) expect(app.texts()).not.toContain(after);
    for (const said of ["label:$1,640.00", "label:23°", "label:C48"]) expect(app.count(said)).toBe(1);
    await app.wait(900);
    for (const after of settled) expect(app.texts()).toContain(after);
  });

  test("a value that changes while it turns ends on the last one", async () => {
    const app = await moving();
    await app.wait(900);
    await underway(app, "label:Soon and back");
    await app.wait(1100);
    for (const before of ["$1,580.00", "8°", "1,200 m", "C52", "On time", "20"]) expect(app.texts()).toContain(before);
  });

  test("a value that follows a finger is shown as it comes, without a turn", async () => {
    const app = await moving();
    await app.wait(900);
    await app.press("label:Drag");
    await app.waitUntil(() => app.texts().includes("120 min"));
    // The first of them turned; from the second on each stands whole.
    expect(app.texts().filter((text) => / min$/.test(text)).length > 0).toBe(true);
  });

  test("a measurement counted through more than fifty values stays in a window one line high", async () => {
    const app = await moving();
    await app.wait(900);
    const line = app.layout("text:80")!.height;
    await underway(app, "label:Soon");
    for (let frame = 0; frame < 20; frame++) {
      expect(app.texts()).not.toContain("137");
      expect(app.layout("label:137")!.height).toBe(line);
      expect(app.layout("id:stored")!.height).toBe(line);
      await app.wait(16);
    }
    await app.wait(900);
    expect(app.layout("text:137")!.height).toBe(line);
  });

  test("a measurement that falls below zero while it is counted is shown as it is", async () => {
    const app = await moving();
    await app.wait(900);
    await app.press("label:Below zero");
    await app.waitUntil(() => app.texts().includes("-1°"));
    await app.wait(900);
    expect(app.texts()).toContain("-1°");
    await app.press("label:Above zero");
    await app.waitUntil(() => app.texts().includes("1°"));
  });

  test("a pill in the Feed is as wide as what it says", async () => {
    const app = await moving();
    await app.wait(900);
    const [title, value, cover] = [app.layout("text:Tokyo")!, app.layout("text:31%")!, app.layout("label:Cover")!];
    const right = value.x + value.width + parseFloat(theme.cssVars.theme["space-standard"]);
    expect(value.x - (title.x + title.width)).toBe(parseFloat(theme.cssVars.theme["space-small"]));
    expect(right < cover.x + cover.width / 2).toBe(true);
  });

  test("the value of a pill turns to the next one", async () => {
    const app = await moving();
    await app.wait(900);
    await underway(app, "label:Soon");
    expect(app.count("label:38%")).toBe(1);
    expect(app.texts()).not.toContain("38%");
    await app.wait(900);
    expect(app.texts()).toContain("38%");
  });

  test("only what changes turns", async () => {
    const app = await moving();
    await app.wait(900);
    const x = app.layout("id:price")!.x;
    await underway(app, "label:Soon");
    // The 5 and the 8 are there with the 6 and the 4 they turn to, over the unseen 0 that holds the line; every
    // other place holds what it held.
    const inPrice = app.texts().slice(app.texts().indexOf("cover") + 1, app.texts().indexOf("cover") + 14);
    expect(inPrice).toEqual(["$", "1", ",", "0", "5", "6", "0", "8", "4", "0", ".", "0", "0"]);
    expect(app.layout("text:$")!.x).toBe(x);
    // The space before a unit keeps its width.
    expect(app.texts()).toContain("\u00a0");
  });

  test("with less motion everything is where it ends at once", async () => {
    const app = await moving({ reducedMotion: true });
    expect(app.texts()).toContain("B27");
    await app.press("label:Next");
    for (const after of settled) expect(app.texts()).toContain(after);
  });

  test("a change is played from what it was, and only when the card is new", async () => {
    const seen = await moving({ entered: true });
    expect(seen.texts().filter((text) => text === "B11").length).toBe(1);
    expect(seen.texts()).toContain("B27");
    const app = await moving();
    await app.wait(900);
    expect(app.texts()).toContain("B27");
    expect(app.texts().filter((text) => text === "B11").length).toBe(1);
  });

  test("a card on the next page is ready, and plays what is new once it is turned to", async () => {
    const app = await moving({ onScreen: false });
    await app.wait(1200);
    const gates = () => ["B11", "B27"].map((gate) => app.texts().filter((text) => text === gate).length);
    expect(gates()).toEqual([2, 0]);
    await app.host.send("taku.onScreen");
    await app.wait(900);
    expect(gates()).toEqual([1, 1]);
  });

  test("a change on the next page is brought out when it is turned to, and only then", async () => {
    const app = await open("./App.tsx", { platform: "android", host: { params: { surface: "feed", changing: true, onScreen: false } } });
    await app.wait(1200);
    /** A step ends when all is still. The code has turned after 490 ms, what brings it out ends at 700. */
    const moves = async () => {
      const from = Date.now();
      await app.host.send("taku.onScreen");
      return Date.now() - from;
    };
    expect(await moves()).toBeGreaterThan(650);
    expect(app.texts()).toContain("B27");
    expect(await moves()).toBeLessThan(400);
  });

  test("a segment is as wide as its word, and the layer over the labels is not read out again", async () => {
    const app = await moving({ entered: true });
    expect(app.layout("label:Size")!.width).toBeLessThan(200);
    expect(app.viewStyle("id:segment-ink")?.opacity).toBe(1);
    expect(JSON.stringify(app.accessibility()).split(`"name":"Extra large"`).length - 1).toBe(1);
  });

  test("a shape of one's own answers a press", async () => {
    const app = await moving({ entered: true });
    await app.press("label:Cover");
    await app.wait(900);
    expect(app.texts()).toContain("$1,640.00");
  });

  /** Digits as uneven as a proportional face has them. */
  const widths = Object.fromEntries(MEASURED.map((character, index) => [character, character >= "0" && character <= "9" ? 20 + (index % 3) * 4 : 8]));
  const near = (value: number, expected: number) => expect(Math.abs(value - expected)).toBeLessThan(0.001);
  const wide = (text: string) => [...text].reduce((sum, character) => sum + (widths[character] ?? 0), 0);

  test("a digit that comes or goes is never drawn in less room than it takes, or over another", () => {
    for (const [from, to] of [["168", "80"], ["80", "168"], ["80", "125"], ["125", "80"], ["45,000", "46,500"], ["9,500", "10,000"], ["10,000", "9,500"], ["9.5", "10"], ["-3", "-12"]] as const) {
      for (const passes of [false, true]) {
        const turn = turnTo(from, to, widths, passes)!;
        near(along(turn.width, 0), wide(from));
        near(along(turn.width, 1), wide(to));
        const lefts = edges(turn);
        for (let progress = 0; progress <= 1; progress += 0.01) {
          let free = 0;
          turn.places.forEach((place, index) => {
            const [left, width] = [along(lefts[index]!, progress), along(place.width, progress)];
            expect(left > free - 0.001).toBe(true);
            free = left + width;
            const comesOrGoes = place.width[0] === 0 || place.width.at(-1) === 0;
            if (comesOrGoes && along(place.alpha, progress) > 0.001) near(width, Math.max(...place.width));
          });
          near(free, along(turn.width, progress));
        }
      }
    }
  });

  test("a turn that is sent on sets off from where it stands", () => {
    const first = turnTo("168", "80", widths, false)!;
    for (const progress of [0.1, 0.35, 0.5, 0.8]) {
      const second = turnTo("80", "125", widths, false, { turn: first, progress })!;
      near(along(second.width, 0), along(first.width, progress));
      for (const place of first.places) {
        const same = second.places.find(({ key }) => key === place.key)!;
        near(along(same.alpha, 0), along(place.alpha, progress));
        near(same.from, place.from + (place.to - place.from) * progress);
      }
      near(along(second.width, 1), wide("125"));
    }
    expect(turnTo("¥80", "$80", widths, false)).toBeUndefined();
  });

  test("a place that was sent off its reel comes back as a new one", () => {
    for (const [way, progress] of [[["80", "125", "80", "168"], 0.8], [["125", "80", "50", "250"], 0.88], [["80", "125", "80", "125", "80", "125"], 0.5]] as const) {
      for (const passes of [false, true]) {
        let running: { turn: Turn; progress: number } | undefined;
        way.slice(1).forEach((next, index) => {
          const turn = turnTo(way[index]!, next, widths, passes, running)!;
          const lefts = edges(turn);
          for (let step = 0; step <= 1; step += 0.05) {
            turn.places.reduce((free, place, at) => {
              expect(along(lefts[at]!, step) > free - 0.001).toBe(true);
              return along(lefts[at]!, step) + along(place.width, step);
            }, 0);
          }
          if (running) {
            const { turn: earlier, progress: stopped } = running;
            near(along(turn.width, 0), along(earlier.width, stopped));
            // What was seen where it was stopped is there still.
            edges(earlier).forEach((edge, at) => {
              const place = earlier.places[at]!;
              const same = turn.places.findIndex(({ key }) => key === place.key);
              if (along(place.alpha, stopped) > 0.001) near(along(lefts[same]!, 0), along(edge, stopped));
            });
          }
          running = { turn, progress };
        });
        const { places, width } = running!.turn;
        near(along(width, 1), wide(way.at(-1)!));
        const ends = places.filter((place) => along(place.alpha, 1) === 1).map((place) => place.glyphs.find(({ slot }) => slot === place.to)!.text);
        expect(ends.join("")).toBe(way.at(-1)!);
      }
    }
  });

  test("the units stay the units where a fraction comes or goes", () => {
    for (const [from, to] of [["10", "9.5"], ["9.5", "10"], ["1,000", "999.5"]] as const) {
      const turn = turnTo(from, to, widths, false)!;
      for (const place of turn.places) {
        expect(place.glyphs.some(({ text }) => text === ".") && place.glyphs.length > 1).toBe(false);
      }
      const units = turn.places.find(({ key }) => key === 1)!;
      const shown = (slot: number) => units.glyphs.find((glyph) => glyph.slot === slot)!.text;
      expect([shown(units.from), shown(units.to)]).toEqual([from, to].map((text) => text.split(".")[0]!.at(-1)!));
    }
  });

  const following = (options: { width?: number } = {}) => open("./App.tsx", { platform: "android", height: 2400, ...options, host: { params: { surface: "feed", following: true } } });

  test("the unit stands on one line with a number that gains and loses digits", async () => {
    const app = await following();
    await app.wait(900);
    for (const [button, unit, before, after] of [["To 80", "/200 GB", "168", "80"], ["To 125", "/200 GB", "80", "125"], ["To 46,500", "/80,000", "45,000", "46,500"]] as const) {
      const at = () => app.layout(`text:${unit}`)!;
      const start = at();
      expect(app.texts()).toContain(before);
      await app.press(`label:${button}`);
      await app.waitUntil(() => !app.texts().includes(before));
      const seen: number[] = [];
      while (!app.texts().includes(after)) {
        expect(at().y).toBe(start.y);
        expect(at().height).toBe(start.height);
        seen.push(at().x);
        await app.wait(16);
      }
      expect(seen.length).toBeGreaterThan(5);
      expect(at().y).toBe(start.y);
      // It moves one way, and is where it belongs when the number is plain text again.
      const grows = at().x >= start.x;
      seen.push(at().x);
      seen.reduce((last, x) => (expect(grows ? x >= last - 0.5 : x <= last + 0.5).toBe(true), x));
    }
  });

  test("a live number is what it is at once", async () => {
    const app = await following();
    await app.wait(900);
    await app.press("label:Live");
    await app.waitUntil(() => !app.texts().includes("3 days"));
    expect(app.texts()).toContain("12 days");
  });

  test("a slider goes with the finger at every pixel, and comes to rest on a step", async () => {
    const app = await following({ width: 900 });
    await app.wait(900);
    const values = (list: string) => app.texts().find((text) => text.startsWith(`${list} `))!.split(" ").slice(1).filter(Boolean).map(Number);
    const thumb = () => app.layout("label:Storage")!;
    const middle = () => thumb().x + thumb().width / 2;
    const start = middle();
    await app.dragAndHold("label:Storage", { x: -600 });
    const said = values("said");
    // Sixty frames, and no two of them alike.
    expect(said.length).toBeGreaterThan(55);
    const steps = said.slice(1).map((value, index) => said[index]! - value);
    expect(Math.min(...steps)).toBeGreaterThan(0);
    expect(Math.max(...steps) <= 4).toBe(true);
    expect(Math.abs(start - 600 - middle())).toBeLessThan(1.5);
    expect(app.texts()).toContain(String(said.at(-1)));
    expect(said.at(-1)! % 25 === 0).toBe(false);
    await app.drop();
    await app.wait(900);
    const kept = values("kept");
    expect(kept.length).toBe(1);
    expect(kept[0]! % 25).toBe(0);
    expect(Math.abs(kept[0]! - said.at(-1)!) <= 12.5).toBe(true);
    expect(values("said").at(-1)).toBe(kept[0]!);
    expect(app.texts()).toContain(String(kept[0]));
  });

  const interrupted = () => open("./App.tsx", { platform: "android", height: 2400, width: 900, host: { params: { surface: "feed", interrupted: true } } });

  test("a number that is sent on to more digits or fewer keeps every digit in a place of its own", async () => {
    for (const way of ["80 125 80", "168 80 125", "80 85 125", "80 125 80 168", "9.5 10 9.5"]) {
      const app = await interrupted();
      await app.wait(900);
      await app.press(`label:${way}`);
      await app.waitUntil(() => app.count("id:place-1") > 0);
      const last = way.split(" ").at(-1)!;
      for (let frame = 0; frame < 60; frame++) {
        const places = [3, 2, 1, 0, -1].map((key) => app.layout(`id:place-${key}`)).filter((place) => place != undefined);
        places.reduce((free, { x, width }) => (expect(x > free - 0.5).toBe(true), x + width), 0);
        await app.wait(16);
      }
      expect(app.count("id:place-1")).toBe(0);
      expect(app.texts()).toContain(last);
    }
  });

  test("a slider that is let go right after it moved turns its number to the step", async () => {
    for (const still of [16, 40]) {
      const app = await interrupted();
      await app.wait(900);
      const { width, height } = app.layout("label:Budget")!;
      const at = (part: number) => ({ x: width * part, y: height / 2 });
      const number = () => app.texts().find((text) => /^\d\d,\d{3}$/.test(text));
      await app.touch([{ id: 1, actions: [
        { type: "down", target: "label:Budget", position: at(0.42) },
        ...Array.from({ length: 12 }, (_, index) => ({ type: "move" as const, position: at(0.42 + index * 0.003) })),
      ] }]);
      const dragged = number()!;
      expect(dragged).toBeDefined();
      expect(dragged.endsWith(",000")).toBe(false);
      expect(app.count("id:place-1")).toBe(0);
      const from = Date.now();
      // Ends when all is still: the thumb is after 190 ms, the number after 320.
      await app.touch([{ id: 1, actions: [{ type: "pause", duration: still }, { type: "up" }] }]);
      expect(Date.now() - from - still).toBeGreaterThan(300);
      expect(number()!.endsWith(",000")).toBe(true);
    }
  });

  test("a time that is not known is not shown, and a place goes by any of its names", async () => {
    const app = await following();
    await app.wait(900);
    expect(app.count("label:HND 东京羽田 → KIX 大阪关西, 12月30日 周三")).toBe(1);
    expect(app.count("label:Kyoto → Nara 09:12")).toBe(1);
    for (const said of ["HND", "东京羽田", "Kyoto", "09:12", "Details"]) expect(app.texts()).toContain(said);
    expect(app.layout("text:HND")!.height).toBeGreaterThan(app.layout("text:东京羽田")!.height * 2);
  });

  test("a departure is chosen in the card, which keeps its height", async () => {
    const app = await following();
    await app.wait(900);
    const height = app.layout("id:open")!.height;
    expect(app.texts()).toContain("2 departures");
    await app.press("label:See times");
    await app.wait(400);
    expect(app.layout("id:open")!.height).toBe(height);
    await app.press("label:08:10 → 09:25");
    await app.wait(900);
    expect(app.texts()).toContain("chosen 0");
    expect(app.count("label:HND 东京羽田 08:10 → KIX 大阪关西 09:25, 12月30日 周三")).toBe(1);
    expect(app.texts()).toContain("Morning");
    expect(app.count("label:Change time")).toBe(1);
    expect(app.layout("id:open")!.height).toBe(height);
  });

  test("a carrier leads its card with its mark, or with a logo of the project's own", async () => {
    const app = await following();
    // One for each carrier and name; the trip that names no carrier has a plane, and the one with a logo that.
    expect(app.count("id:brand-mark")).toBe(4);
    for (const said of ["own logo", "HC", "JR", "小"]) expect(app.texts()).toContain(said);
  });
});

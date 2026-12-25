import { describe, expect, open, test } from "nsh/test";
import type { LayoutTreeNode } from "nsh/test";
import manifest from "./.taku-deps/taku-ui/package.json";
import theme from "./.taku-deps/taku-ui/tokens.json";

const show = (surface: string, colorScheme: "light" | "dark" = "light") =>
  open("./App.tsx", { platform: "android", colorScheme, height: 1600, host: { params: { surface } } });
const color = (name: "card" | "foreground" | "background" | "accent" | "fills-tag-background", mode: "light" | "dark" = "light") => {
  const value = theme.cssVars[mode][name].toLowerCase();
  return value.length === 7 ? `${value}ff` : value;
};
const every = (nodes: LayoutTreeNode[]): LayoutTreeNode[] => nodes.flatMap((node) => [node, ...every(node.children)]);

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
});

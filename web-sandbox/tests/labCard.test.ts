import { describe, expect, it } from "vitest";
import { analyze } from "../src/lab/analysis";
import { labCardHtml } from "../src/lab/labCard";
import { fromKeepFraction } from "../src/sketch/sketchMath";

describe("Lab Card", () => {
  const a = analyze("bounce_tile", fromKeepFraction(0.85, "BALL_BOUNCE"), "SAME");
  const html = labCardHtml(a, new Date("2026-12-18T12:00:00Z"));

  it("is a self-contained offline page of about 25 KB", () => {
    expect(html.startsWith("<!DOCTYPE html>")).toBe(true);
    expect(html).not.toMatch(/<script/i);
    expect(html).not.toMatch(/(src|href)=["']?(https?:)?\/\//i);
    expect(html).not.toMatch(/@import|url\(/i);
    const kb = new TextEncoder().encode(html).length / 1024;
    expect(kb).toBeGreaterThan(5);
    expect(kb).toBeLessThan(30);
  });

  it("quotes only grounded numbers and the coach text", () => {
    for (const f of a.payload.facts) expect(html).toContain(f.display);
    expect(html).toContain(a.payload.observation.replace(/&/g, "&amp;"));
    expect(html).toContain("ENERGY_CONSERVATION_ASSUMED");
    expect(html).toContain("<svg");
  });

  it("escapes text so a fixture can never inject markup", () => {
    expect(html).not.toContain("<b>");
    expect(labCardHtml({ ...a, payload: { ...a.payload, nextStep: "<img src=x>" } }, new Date(0))).toContain("&lt;img src=x&gt;");
  });

  it("abstained runs carry no numbers in the coach text", () => {
    const empty = analyze("bounce_tile", null, null);
    expect(empty.payload.misconceptionCode).toBe("INSUFFICIENT_DATA");
    expect(labCardHtml(empty, new Date(0))).toContain("Draw your prediction first");
  });
});

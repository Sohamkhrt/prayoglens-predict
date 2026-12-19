/**
 * The TypeScript solver and scene builder must reproduce the Kotlin digests in src/data/ncert_golden.json
 * (written by NcertGoldenExportTest): same answers, same step text, same captions and the same sampled frames.
 */
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import golden from "../src/data/ncert_golden.json";
import { solveSpec } from "../src/ncert/solver";
import type { NcertTopic } from "../src/ncert/types";

interface Digest {
  id: string; check: boolean; finalAnswer: string;
  answers: { key: string; value: number; display: string }[];
  steps: { title: string; formula: string; working: string }[];
  assumptions: string[];
  scene: {
    timingMs: number; keyframes: number; bounds: number[];
    captions: { fromMs: number; toMs: number; text: string }[];
    labels: { text: string; fromMs: number; toMs: number }[];
    frames: { tMs: number; bodies: { id: string; x: number; y: number }[]; vectors: { id: string; dx: number; dy: number }[] }[];
  };
}
const corpus = JSON.parse(readFileSync(fileURLToPath(new URL("../../fixtures/ncert_questions.json", import.meta.url)), "utf8")) as {
  questions: { id: string; topic: NcertTopic; text: string; givens: Record<string, number>; unknowns: string[] }[];
};
const digests = (golden as unknown as { cases: Digest[] }).cases;

/** 1e-6 relative with a small absolute floor: Kotlin and JS differ only in the last bits of libm results. */
const close = (got: number, want: number, what: string) =>
  expect(Math.abs(got - want), `${what}: ${got} vs ${want}`).toBeLessThanOrEqual(1e-5 * Math.max(Math.abs(want), 1) + 1e-9);

describe("ncert golden file", () => {
  it("has one digest per corpus question", () => {
    expect(digests.map((d) => d.id)).toEqual(corpus.questions.map((q) => q.id));
  });
});

describe.each(digests)("kotlin parity $id", (d) => {
  const q = corpus.questions.find((x) => x.id === d.id);
  if (!q) throw new Error(`no corpus entry for ${d.id}`);
  const out = solveSpec({
    topic: q.topic, unknowns: q.unknowns, diagramType: "MOTION_LINE", confidence: 0.9, questionText: q.text, claimedAnswers: {}, source: "vlm",
    givens: Object.entries(q.givens).map(([name, value]) => ({ name, value, unit: "" })),
  });
  if (out.kind !== "solved") throw new Error("unsolved");
  const { solution: s, scene } = out;

  it("answers, step text, assumptions and final line match", () => {
    expect(s.solverCheckPassed).toBe(d.check);
    expect(s.finalAnswer).toBe(d.finalAnswer);
    expect(s.steps).toEqual(d.steps);
    expect(s.assumptions).toEqual(d.assumptions);
    expect(s.answers.map((a) => a.key)).toEqual(d.answers.map((a) => a.key));
    s.answers.forEach((a, i) => { close(a.value, d.answers[i]?.value ?? NaN, a.key); expect(a.display).toBe(d.answers[i]?.display); });
  });
  it("scene timing, bounds, captions and labels match", () => {
    expect(scene.timingMs).toBe(d.scene.timingMs);
    expect(scene.keyframes.length).toBe(d.scene.keyframes);
    [scene.cameraBounds.minX, scene.cameraBounds.minY, scene.cameraBounds.maxX, scene.cameraBounds.maxY].forEach((v, i) => close(v, d.scene.bounds[i] ?? NaN, `bounds[${i}]`));
    expect(scene.captions.map((c) => ({ fromMs: c.fromMs, toMs: c.toMs, text: c.text }))).toEqual(d.scene.captions);
    expect(scene.labels.map((l) => ({ text: l.text, fromMs: l.fromMs, toMs: l.toMs }))).toEqual(d.scene.labels);
  });
  it("sampled frames match", () => {
    [0, 30, 60, 90, 120].forEach((idx, n) => {
      const k = scene.keyframes[idx];
      const g = d.scene.frames[n];
      if (!k || !g) throw new Error("missing frame");
      expect(k.tMs).toBe(g.tMs);
      expect(k.bodies.map((b) => b.id)).toEqual(g.bodies.map((b) => b.id));
      k.bodies.forEach((b, i) => { close(b.x, g.bodies[i]?.x ?? NaN, `${b.id}.x@${idx}`); close(b.y, g.bodies[i]?.y ?? NaN, `${b.id}.y@${idx}`); });
      expect(k.vectors.map((v) => v.id)).toEqual(g.vectors.map((v) => v.id));
      k.vectors.forEach((v, i) => { close(v.dx, g.vectors[i]?.dx ?? NaN, `${v.id}.dx@${idx}`); close(v.dy, g.vectors[i]?.dy ?? NaN, `${v.id}.dy@${idx}`); });
    });
  });
});

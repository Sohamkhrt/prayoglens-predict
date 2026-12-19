/**
 * Scan-a-question (NCERT Class 9-12) parity: the TypeScript solver, extractor, bridge and scene sampler
 * must agree with the Kotlin ones (android/core-physics, com.prayoglens.ncert) on the shared corpus
 * fixtures/ncert_questions.json, and every scene must be valid, deterministic and animatable.
 */
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { extract } from "../src/ncert/extract";
import { RETAKE_PROMPT, solveThroughBridge } from "../src/ncert/bridge";
import { PlayerClock, captionIndexAt, frameAt, validateScene } from "../src/ncert/scene";
import { solveSpec, symbolsFor } from "../src/ncert/solver";
import type { ExtractedProblemSpec, NcertTopic } from "../src/ncert/types";

interface Case {
  id: string; classLevel: number; topic: NcertTopic; text: string;
  givens: Record<string, number>; unknowns: string[]; answers: Record<string, number>; extractable: boolean;
}
const corpus = JSON.parse(readFileSync(fileURLToPath(new URL("../../fixtures/ncert_questions.json", import.meta.url)), "utf8")) as { questions: Case[] };
const cases = corpus.questions;

function specOf(c: Case): ExtractedProblemSpec {
  return {
    topic: c.topic, unknowns: c.unknowns, diagramType: "MOTION_LINE", confidence: 0.95, questionText: c.text, claimedAnswers: {}, source: "fixture",
    givens: Object.entries(c.givens).map(([name, value]) => ({ name, value, unit: "" })),
  };
}

describe("corpus", () => {
  it("covers every topic and classes 9 to 11", () => {
    expect(new Set(cases.map((c) => c.topic)).size).toBe(9);
    expect(new Set(cases.map((c) => c.classLevel))).toEqual(new Set([9, 10, 11]));
    expect(cases.length).toBeGreaterThanOrEqual(30);
  });
});

describe.each(cases)("solver $id", (c) => {
  const out = solveSpec(specOf(c));
  it("solves, passes its independent check and matches the closed form within 0.5%", () => {
    expect(out.kind).toBe("solved");
    if (out.kind !== "solved") return;
    expect(out.solution.solverCheckPassed).toBe(true);
    for (const [key, want] of Object.entries(c.answers)) {
      const got = out.solution.answers.find((a) => a.key === key)?.value;
      expect(got, `${c.id}.${key}`).toBeDefined();
      expect(Math.abs((got as number) - want)).toBeLessThanOrEqual(0.005 * Math.max(Math.abs(want), 1e-9) + 1e-9);
    }
  });
  it("builds a valid, deterministic scene whose labels and captions use only solved numbers", () => {
    if (out.kind !== "solved") throw new Error("unsolved");
    expect(validateScene(out.scene)).toEqual([]);
    const again = solveSpec(specOf(c));
    expect(again.kind === "solved" && JSON.stringify(again.scene)).toBe(JSON.stringify(out.scene));
    expect(out.scene.keyframes.length).toBe(121);
    expect(out.scene.captions.length).toBe(out.solution.steps.length + 1);
  });
});

describe.each(cases.filter((c) => c.extractable))("extractor $id", (c) => {
  it("finds the topic and solves to the same answers", () => {
    const spec = extract(c.text);
    expect(spec, c.text).not.toBeNull();
    if (!spec) return;
    expect(spec.topic).toBe(c.topic);
    const out = solveThroughBridge(spec);
    expect(out.kind).toBe("solved");
    if (out.kind !== "solved") return;
    for (const [key, want] of Object.entries(c.answers)) {
      const got = out.solution.answers.find((a) => a.key === key)?.value;
      if (got === undefined && !spec.unknowns.includes(key)) continue; // the extractor chose a narrower target
      expect(got, `${c.id}.${key}`).toBeDefined();
      expect(Math.abs((got as number) - want)).toBeLessThanOrEqual(0.005 * Math.max(Math.abs(want), 1e-9) + 1e-9);
    }
  });
});

describe("bridge", () => {
  const base = cases.find((c) => c.id === "kin_car_accel") as Case;
  it("abstains below 0.5 with a retake prompt", () => {
    let seen = -1;
    const out = solveThroughBridge({ ...specOf(base), confidence: 0.3 }, { onAbstain: (c) => { seen = c; } });
    expect(out.kind).toBe("abstain");
    if (out.kind === "abstain") expect(out.message).toBe(RETAKE_PROMPT);
    expect(seen).toBe(0.3);
  });
  it("records a reader number that disagrees beyond 2% and shows the solver's number", () => {
    let logged = 0;
    const out = solveThroughBridge({ ...specOf(base), claimedAnswers: { s: 130, v: 20.1 } }, { onDisagreement: (d) => { logged = d.length; } });
    expect(out.kind).toBe("solved");
    if (out.kind !== "solved") return;
    expect(out.solution.disagreements.map((d) => d.key)).toEqual(["s"]);
    expect(out.solution.answers.find((a) => a.key === "s")?.value).toBeCloseTo(100, 6);
    expect(logged).toBe(1);
  });
  it("refuses a question with too few numbers instead of guessing", () => {
    const out = solveThroughBridge({ ...specOf(base), givens: [{ name: "a", value: 2, unit: "" }] });
    expect(out.kind).toBe("unsolvable");
  });
  it("never reads bounce questions as free fall", () => {
    expect(extract("A ball is dropped from 2 m and the coefficient of restitution is 0.8. Find the rebound height.")).toBeNull();
  });
  it("scales read confidence by OCR confidence so a blurry photo leads to the retake prompt", () => {
    const text = (cases.find((c) => c.id === "kin_car_accel") as Case).text;
    const sharp = extract(text, 1.0);
    const blurry = extract(text, 0.4);
    expect(sharp?.confidence ?? 0).toBeGreaterThanOrEqual(0.8);
    expect(blurry?.confidence ?? 1).toBeCloseTo((sharp?.confidence ?? 0) * 0.4, 9);
    expect(solveThroughBridge(blurry as ExtractedProblemSpec).kind).toBe("abstain");
  });
  it("reads unrelated or too-short text as nothing", () => {
    expect(extract("hello")).toBeNull();
    expect(extract("Write an essay about the French Revolution in 500 words.")).toBeNull();
  });
  it("knows the symbols of every topic", () => {
    for (const t of new Set(cases.map((c) => c.topic))) expect(symbolsFor(t).length).toBeGreaterThan(0);
  });
});

describe("player clock and sampler", () => {
  const out = solveSpec(specOf(cases.find((c) => c.id === "kin_car_accel") as Case));
  if (out.kind !== "solved") throw new Error("unsolved");
  const scene = out.scene;
  it("interpolates between keyframes and clamps outside the timeline", () => {
    expect(frameAt(scene, -50).tMs).toBe(0);
    expect(frameAt(scene, scene.timingMs + 500).tMs).toBe(scene.timingMs);
    const mid = frameAt(scene, scene.timingMs / 2);
    expect(mid.bodies[0]?.x ?? NaN).toBeGreaterThan(frameAt(scene, 0).bodies[0]?.x ?? NaN);
  });
  it("clamps a long hitch to 64 ms, scrubs, and halves speed", () => {
    const c = new PlayerClock(scene);
    c.advance(1000);
    c.advance(5000);
    expect(c.positionMs).toBe(64);
    c.toggleSpeed();
    c.advance(5032);
    expect(c.positionMs).toBe(80);
    c.seekTo(scene.timingMs / 2);
    expect(c.positionMs).toBe(Math.trunc(scene.timingMs / 2));
  });
  it("pauses, finishes, and replays from the start", () => {
    const c = new PlayerClock(scene);
    c.pause();
    c.advance(10); c.advance(20);
    expect(c.positionMs).toBe(0);
    c.seekTo(scene.timingMs);
    expect(c.finished).toBe(true);
    c.play();
    expect(c.positionMs).toBe(0);
  });
  it("holds a step caption while narration is still speaking", () => {
    const c = new PlayerClock(scene);
    const first = scene.captions[0];
    if (!first) throw new Error("no captions");
    c.seekTo(first.toMs - 10);
    c.advance(0); c.advance(60, true);
    expect(c.positionMs).toBeLessThan(first.toMs);
    expect(captionIndexAt(scene, c.positionMs)).toBe(0);
    c.advance(120, false);
    expect(c.positionMs).toBeGreaterThanOrEqual(first.toMs - 1);
  });
});

/**
 * Scan-a-question parity: the TypeScript parser and solver must agree with the Kotlin ones
 * (android/core-physics, com.prayoglens.textbook) on the shared corpus fixtures/textbook_questions.json.
 */
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import {
  canSolve,
  editQuestion,
  normalize,
  parseQuestion,
  solveQuestion,
  type Goal,
  type Quantity,
} from "../src/textbook/textbook";

interface Case {
  id: string;
  text: string;
  experiment: "BALL_BOUNCE" | "DAMPED_PENDULUM" | null;
  status: string;
  knowns: Partial<Record<Quantity, number>>;
  goals: Goal[];
  answers: Record<string, number>;
}

const corpus = JSON.parse(
  readFileSync(fileURLToPath(new URL("../../fixtures/textbook_questions.json", import.meta.url)), "utf8"),
) as { questions: Case[] };

const close = (got: number, want: number, tol = 0.005) =>
  want === 0 ? Math.abs(got) < 1e-9 : Math.abs(got - want) / Math.abs(want) <= tol;

describe("textbook corpus", () => {
  it("has the shared questions", () => {
    expect(corpus.questions.length).toBeGreaterThanOrEqual(17);
  });

  for (const c of corpus.questions) {
    describe(c.id, () => {
      const q = parseQuestion(c.text);

      it("parses experiment, status, knowns and goals", () => {
        expect(q.status).toBe(c.status);
        expect(q.experiment).toBe(c.experiment);
        for (const [k, v] of Object.entries(c.knowns)) {
          const got = [...q.knowns].reverse().find((x) => x.quantity === k);
          expect(got, `${k} missing`).toBeDefined();
          expect(close(got!.value, v!), `${k}: ${got!.value} vs ${v}`).toBe(true);
        }
        expect([...q.goals].sort()).toEqual([...c.goals].sort());
      });

      if (Object.keys(c.answers).length > 0) {
        it("solves to the closed-form answers and passes the lab-solver check", () => {
          const s = solveQuestion(q);
          expect(s).not.toBeNull();
          const got = new Map(s!.answers.map((a) => [a.key, a.value]));
          for (const [k, v] of Object.entries(c.answers)) {
            expect(got.has(k), `${k} missing from ${[...got.keys()].join(",")}`).toBe(true);
            expect(close(got.get(k)!, v), `${k}: ${got.get(k)} vs ${v}`).toBe(true);
          }
          expect(s!.check.passed, s!.check.lines.join("\n")).toBe(true);
          const facts = s!.payload.facts.map((f) => f.value);
          for (const a of s!.answers) expect(facts).toContain(a.value);
          expect(s!.payload.headline.toLowerCase()).not.toMatch(/\bwrong\b|you failed/);
        });
      }
    });
  }
});

describe("parser details", () => {
  it("fixes common OCR slips", () => {
    expect(normalize("height of 2.O m, e = O,6")).toContain("2.0 m");
    expect(normalize("1O m")).toBe("10 m");
  });

  it("says honestly when a question is outside the two experiments", () => {
    const q = parseQuestion("A projectile is fired at 30 m/s at 45 degrees. Find its range.");
    expect(q.status).toBe("UNSUPPORTED");
    expect(canSolve(q)).toBe(false);
    expect(solveQuestion(q)).toBeNull();
  });

  it("lets the student fill a missing value", () => {
    const q = parseQuestion("A ball is dropped from 4 m. Find the height after the second bounce.");
    expect(q.status).toBe("NEEDS_VALUES");
    const fixed = editQuestion(q, "BALL_BOUNCE", { DROP_HEIGHT: 4, RESTITUTION: 0.5, BOUNCE_COUNT: 2 }, q.goals);
    expect(fixed.status).toBe("READY");
    const s = solveQuestion(fixed)!;
    expect(close(s.answers.find((a) => a.key === "heightAfterN")!.value, 4 * 0.5 ** 4)).toBe(true);
  });

  it("passes the lab-solver cross-check over random bounces and pendulums", () => {
    let seed = 7;
    const rnd = () => ((seed = (seed * 1103515245 + 12345) % 2 ** 31) / 2 ** 31);
    for (let i = 0; i < 12; i++) {
      const h = (0.5 + rnd() * 4).toFixed(2);
      const e = (0.2 + rnd() * 0.75).toFixed(2);
      const b = solveQuestion(parseQuestion(`A ball is dropped from a height of ${h} m with coefficient of restitution ${e}. Find the height after the 2nd bounce.`));
      expect(b?.check.passed, b?.check.lines.join("\n")).toBe(true);
      const L = (0.3 + rnd() * 1.5).toFixed(2);
      const p = solveQuestion(parseQuestion(`A simple pendulum of length ${L} m swings. Find its time period.`));
      expect(p?.check.passed, p?.check.lines.join("\n")).toBe(true);
    }
  });
});

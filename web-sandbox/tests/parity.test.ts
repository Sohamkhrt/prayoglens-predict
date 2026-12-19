/**
 * Parity with the Kotlin pipeline: the TypeScript port must reproduce GoldenExportTest's outputs
 * (android/core-audio-dsp) for every dataset and every prediction case.
 */
import { describe, expect, it } from "vitest";
import golden from "../src/data/golden.json";
import type {
  GroundedFact,
  MassProbeAnswer,
  MisconceptionCode,
  PhysicsResult,
  Point2D,
  SketchPrediction,
  SocraticPromptPayload,
} from "../src/contracts";
import { BouncePhysicsSolver } from "../src/physics/bounce";
import { MisconceptionDiagnoser } from "../src/physics/diagnoser";
import { buildSocraticPayload } from "../src/physics/payload";
import { DATASETS, measure, type DatasetId } from "../src/data/datasets";

interface GoldenCase {
  name: string;
  sketch: SketchPrediction | null;
  massProbe: MassProbeAnswer | null;
  sketchRmse: number | null;
  misconceptionCode: MisconceptionCode;
  measurementWarnings: string[];
  payload: SocraticPromptPayload;
}
interface GoldenDataset {
  id: string;
  fixture: string | null;
  raw: PhysicsResult;
  cases: GoldenCase[];
  impactTimesSec?: number[];
}

const datasets = (golden as unknown as { datasets: GoldenDataset[] }).datasets;
const REL = 1e-9;

function close(actual: number | null, expected: number | null, label: string): void {
  if (expected === null) {
    expect(actual, label).toBeNull();
    return;
  }
  expect(actual, label).not.toBeNull();
  const tol = REL * Math.max(1, Math.abs(expected));
  expect(Math.abs(actual! - expected), `${label}: ${actual} vs ${expected}`).toBeLessThanOrEqual(tol);
}

/** Curve points are Kotlin Floats; the port rounds with Math.fround, so they must be identical floats. */
function sameCurve(actual: Point2D[], expected: Point2D[], label: string): void {
  expect(actual.length, `${label} length`).toBe(expected.length);
  let worst = 0;
  actual.forEach((p, i) => {
    const e = expected[i]!;
    worst = Math.max(worst, Math.abs(p.x - Math.fround(e.x)), Math.abs(p.y - Math.fround(e.y)));
  });
  // One float ulp near 1.0 is ~1.2e-7; allow a couple for transcendental-function differences.
  expect(worst, `${label} worst point difference`).toBeLessThanOrEqual(3e-7);
}

function sameResult(actual: PhysicsResult, expected: PhysicsResult, label: string): void {
  expect(actual.experimentType).toBe(expected.experimentType);
  for (const key of [
    "gMeasured",
    "restitutionE",
    "energyLossPct",
    "dampingGamma",
    "releaseAngleDeg",
    "periodMeasuredSec",
    "periodIdealSec",
    "rSquared",
    "sketchRmse",
    "confidenceScore",
  ] as const) {
    close(actual[key], expected[key], `${label}.${key}`);
  }
  expect(actual.misconceptionCode).toBe(expected.misconceptionCode);
  expect(actual.measurementWarnings).toEqual(expected.measurementWarnings);
  sameCurve(actual.measuredCurvePoints, expected.measuredCurvePoints, `${label}.measured`);
  sameCurve(actual.idealCurvePoints, expected.idealCurvePoints, `${label}.ideal`);
}

function sameFacts(actual: GroundedFact[], expected: GroundedFact[], label: string): void {
  expect(actual.map((f) => [f.key, f.unit, f.display])).toEqual(expected.map((f) => [f.key, f.unit, f.display]));
  actual.forEach((f, i) => close(f.value, expected[i]!.value, `${label}.facts.${f.key}`));
}

function rawFor(ds: GoldenDataset): PhysicsResult {
  if (ds.id === "bounce_abstain") {
    return new BouncePhysicsSolver().solve({ impactTimesSec: ds.impactTimesSec ?? [] });
  }
  return measure(ds.id as DatasetId);
}

describe("golden file", () => {
  it("covers every bundled dataset plus an abstention", () => {
    const ids = datasets.map((d) => d.id).sort();
    expect(ids).toEqual([...Object.keys(DATASETS), "bounce_abstain"].sort());
    for (const ds of datasets) {
      if (ds.fixture !== null) expect(DATASETS[ds.id as DatasetId].fixtureFile).toBe(ds.fixture);
    }
  });
});

describe.each(datasets.map((d) => [d.id, d] as const))("%s", (_id, ds) => {
  const raw = rawFor(ds);

  it("solver matches Kotlin", () => {
    sameResult(raw, ds.raw, ds.id);
  });

  const diagnoser = new MisconceptionDiagnoser();
  it.each(ds.cases.map((c) => [c.name, c] as const))("diagnosis and coach payload: %s", (_name, c) => {
    const diagnosed = diagnoser.diagnose(raw, c.sketch, c.massProbe);
    expect(diagnosed.misconceptionCode).toBe(c.misconceptionCode);
    close(diagnosed.sketchRmse, c.sketchRmse, `${ds.id}/${c.name}.sketchRmse`);
    expect(diagnosed.measurementWarnings).toEqual(c.measurementWarnings);

    const payload = buildSocraticPayload(diagnosed);
    const { facts, confidenceScore, ...text } = payload;
    const { facts: goldenFacts, confidenceScore: goldenConfidence, ...goldenText } = c.payload;
    expect(text).toEqual(goldenText);
    close(confidenceScore, goldenConfidence, `${ds.id}/${c.name}.confidence`);
    sameFacts(facts, goldenFacts, `${ds.id}/${c.name}`);
  });
});

/**
 * The real datasets bundled with the sandbox. Trajectories come straight from the repo's
 * `fixtures/` (deterministic generator, see fixtures/MANIFEST.json). Bounce impact times are what
 * the Kotlin AcousticBounceDetector heard in each WAV (exported by GoldenExportTest), so the web
 * app runs the same audio-first pipeline as Demo Replay Mode on Android.
 */
import type { AcousticImpactEvent, ExperimentType, PhysicsResult, TrajectoryFixture } from "../contracts";
import bounceTile from "../../../fixtures/bounce_pingpong_trajectory.json";
import bounceCarpet from "../../../fixtures/bounce_pingpong_carpet_trajectory.json";
import pendulumLarge from "../../../fixtures/pendulum_large_angle.json";
import pendulumSmall from "../../../fixtures/pendulum_small_angle.json";
import acoustic from "./acoustic_impacts.json";
import { BouncePhysicsSolver } from "../physics/bounce";
import { PendulumPhysicsSolver } from "../physics/pendulum";

export type DatasetId = "bounce_tile" | "bounce_carpet" | "pendulum_large" | "pendulum_small";

export interface Dataset {
  id: DatasetId;
  experimentType: ExperimentType;
  /** Short label for buttons and pills. */
  label: string;
  /** One line on what was recorded. */
  description: string;
  fixtureFile: string;
  fixture: TrajectoryFixture;
  /** Acoustic impacts heard by :core-audio-dsp (bounce only). */
  impacts: AcousticImpactEvent[];
}

const impactsOf = (id: "bounce_tile" | "bounce_carpet"): AcousticImpactEvent[] =>
  (acoustic as unknown as Record<string, AcousticImpactEvent[]>)[id] ?? [];

export const DATASETS: Readonly<Record<DatasetId, Dataset>> = {
  bounce_tile: {
    id: "bounce_tile",
    experimentType: "BALL_BOUNCE",
    label: "Tile floor",
    description: "40 mm ping-pong ball dropped from 1 m onto tile, 60 FPS track plus microphone.",
    fixtureFile: "bounce_pingpong_trajectory.json",
    fixture: bounceTile as unknown as TrajectoryFixture,
    impacts: impactsOf("bounce_tile"),
  },
  bounce_carpet: {
    id: "bounce_carpet",
    experimentType: "BALL_BOUNCE",
    label: "Carpet floor",
    description: "Same ball and drop onto carpet. The soft floor muffles later bounces, so the camera takes over.",
    fixtureFile: "bounce_pingpong_carpet_trajectory.json",
    fixture: bounceCarpet as unknown as TrajectoryFixture,
    impacts: impactsOf("bounce_carpet"),
  },
  pendulum_large: {
    id: "pendulum_large",
    experimentType: "DAMPED_PENDULUM",
    label: "28° release",
    description: "ID-badge lanyard pendulum (0.75 m) released from 28° after a one-second still lock.",
    fixtureFile: "pendulum_large_angle.json",
    fixture: pendulumLarge as unknown as TrajectoryFixture,
    impacts: [],
  },
  pendulum_small: {
    id: "pendulum_small",
    experimentType: "DAMPED_PENDULUM",
    label: "10° release",
    description: "The same lanyard pendulum released from 10°, inside the small-angle range.",
    fixtureFile: "pendulum_small_angle.json",
    fixture: pendulumSmall as unknown as TrajectoryFixture,
    impacts: [],
  },
};

export const DEFAULT_DATASET: Readonly<Record<ExperimentType, DatasetId>> = {
  BALL_BOUNCE: "bounce_tile",
  DAMPED_PENDULUM: "pendulum_large",
};

/** The other dataset of the same experiment (What-If swap). */
export function alternateDataset(id: DatasetId): DatasetId {
  switch (id) {
    case "bounce_tile":
      return "bounce_carpet";
    case "bounce_carpet":
      return "bounce_tile";
    case "pendulum_large":
      return "pendulum_small";
    case "pendulum_small":
      return "pendulum_large";
  }
}

const bounceSolver = new BouncePhysicsSolver();
const pendulumSolver = new PendulumPhysicsSolver();
const cache = new Map<DatasetId, PhysicsResult>();

/** Runs the deterministic solver on a dataset (memoized; solvers are pure). */
export function measure(id: DatasetId): PhysicsResult {
  const hit = cache.get(id);
  if (hit !== undefined) return hit;
  const ds = DATASETS[id];
  const fx = ds.fixture;
  const result =
    ds.experimentType === "BALL_BOUNCE"
      ? bounceSolver.solve({
          impactTimesSec: ds.impacts.map((e) => e.timestampSec),
          trajectory: fx.samples,
          pxPerMeter: fx.pxPerMeter,
          floorYPx: fx.floorYPx,
          fps: fx.fps,
        })
      : pendulumSolver.solve({ samples: fx.samples, pivotPx: fx.pivotPx, pxPerMeter: fx.pxPerMeter });
  cache.set(id, result);
  return result;
}

/** Real-time length of the recording (s), for playback. */
export function recordingSeconds(id: DatasetId): number {
  const s = DATASETS[id].fixture.samples;
  return s.length > 1 ? s[s.length - 1]!.tSec - s[0]!.tSec : 0;
}

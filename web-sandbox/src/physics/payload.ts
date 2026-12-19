/**
 * Port of android/core-physics/.../physics/SocraticPayloadBuilder.kt.
 *
 * Turns a diagnosed PhysicsResult into the grounded, shame-free coach payload. Every number in the
 * text comes from a GroundedFact; abstained results produce text with no digits at all.
 */
import type { GroundedFact, PhysicsResult, SocraticPromptPayload } from "../contracts";
import { formatFixed, roundToInt } from "./format";

export const HEADLINE = "Your Intuition vs. Nature";

export const TONE_RULES: readonly string[] = [
  "Never call the prediction wrong, bad or a failure; frame gaps as Intuition vs. Nature.",
  "Ask, don't tell: end with a question the student can test.",
  "Only say numbers listed in facts, using their display form.",
  "Keep each sentence under 25 words; plain language first, terms second.",
];

const fmt = formatFixed;
const pct = (v: number): string => `${roundToInt(v)}%`;

/** The whitelist of speakable numbers for [result]. */
export function factsOf(result: PhysicsResult): GroundedFact[] {
  const facts: GroundedFact[] = [];
  const { gMeasured, restitutionE: e, energyLossPct, dampingGamma, releaseAngleDeg } = result;
  if (gMeasured !== null) facts.push({ key: "gMeasured", value: gMeasured, unit: "m/s²", display: `${fmt(gMeasured, 2)} m/s²` });
  if (e !== null) {
    facts.push({ key: "restitutionE", value: e, unit: "", display: fmt(e, 2) });
    facts.push({ key: "heightRetainedPct", value: e * e * 100, unit: "%", display: pct(e * e * 100) });
  }
  if (energyLossPct !== null) facts.push({ key: "energyLossPct", value: energyLossPct, unit: "%", display: pct(energyLossPct) });
  if (dampingGamma !== null) facts.push({ key: "dampingGamma", value: dampingGamma, unit: "1/s", display: fmt(dampingGamma, 3) });
  if (releaseAngleDeg !== null) {
    facts.push({ key: "releaseAngleDeg", value: releaseAngleDeg, unit: "°", display: `${roundToInt(releaseAngleDeg)}°` });
  }
  const tm = result.periodMeasuredSec;
  const ti = result.periodIdealSec;
  if (tm !== null) facts.push({ key: "periodMeasuredSec", value: tm, unit: "s", display: `${fmt(tm, 2)} s` });
  if (ti !== null) facts.push({ key: "periodIdealSec", value: ti, unit: "s", display: `${fmt(ti, 2)} s` });
  if (tm !== null && ti !== null && ti > 0) {
    const dev = (tm / ti - 1) * 100;
    facts.push({ key: "periodDeviationPct", value: dev, unit: "%", display: `${fmt(dev, 1)}%` });
  }
  return facts;
}

export function buildSocraticPayload(result: PhysicsResult): SocraticPromptPayload {
  const abstained = result.confidenceScore < 0.5 || result.measuredCurvePoints.length === 0;
  if (abstained) return abstainPayload(result);

  const facts = factsOf(result);
  const byKey = new Map(facts.map((f) => [f.key, f]));
  const d = (key: string): string => {
    const f = byKey.get(key);
    if (f === undefined) throw new Error(`No grounded fact "${key}" for ${result.misconceptionCode}`);
    return f.display;
  };

  let observation: string;
  let questions: string[];
  let nextStep: string;
  switch (result.misconceptionCode) {
    case "LINEAR_BOUNCE_DECAY":
      observation =
        "You expected each bounce to lose the same amount of height. Nature kept the same fraction instead: " +
        `each bounce kept ${d("heightRetainedPct")} of the height before it, so ${d("energyLossPct")} of the energy left at every impact.`;
      questions = [
        `If every bounce keeps ${d("heightRetainedPct")} of the last height, what happens to the gaps between bounces?`,
        "Where could the missing energy go when the ball squashes against the floor?",
      ];
      nextStep = "Drop again and tap your guess for the third bounce using a fraction of the second one.";
      break;
    case "ENERGY_CONSERVATION_ASSUMED":
      observation =
        `You expected the ball to climb back almost to where it started. Nature measured a restitution of ${d("restitutionE")}, ` +
        `so ${d("energyLossPct")} of the energy left at each impact.`;
      questions = [
        "What did you hear at each bounce, and what does that sound need to be made?",
        "Would a softer floor keep more or less of the energy?",
      ];
      nextStep = "Try the same drop on a different surface and predict which one keeps more height.";
      break;
    case "MASS_FALL_FALLACY":
      observation =
        `You guessed a heavier object would move faster. In this run gravity measured ${byKey.get("gMeasured")?.display ?? "the same pull for every object"} ` +
        "and that pull speeds up light and heavy objects by the same amount.";
      questions = [
        "If gravity pulls twice as hard on a ball that is twice as heavy, what happens to how fast it speeds up?",
        "What would you need to change, other than mass, to make it fall faster?",
      ];
      nextStep = "Repeat the run with a heavier object of the same size and compare the timing.";
      break;
    case "LARGE_ANGLE_SHM_BREAKDOWN":
      observation =
        `You released the pendulum from ${d("releaseAngleDeg")}. The textbook formula predicts a swing of ${d("periodIdealSec")}, ` +
        `but nature took ${d("periodMeasuredSec")}, ${d("periodDeviationPct")} longer. The formula assumes small angles.`;
      questions = [
        "Why might a wide swing take a little longer than the formula says?",
        "What release angle would make the formula and nature agree more closely?",
      ];
      nextStep = "Release again from below fifteen degrees and predict whether the gap shrinks.";
      break;
    case "UNDAMPED_IDEAL_EXPECTATION":
      observation =
        "You expected every swing to stay the same size. Nature's swings shrank steadily: " +
        `the damping rate was ${d("dampingGamma")} per second.`;
      questions = [
        "What pushes back on the badge as it moves through the air?",
        "If you made the lanyard heavier but kept its shape, would the swings shrink faster or slower?",
      ];
      nextStep = "Watch ten swings and predict how big the tenth one will be before you release.";
      break;
    case "ACCURATE_INTUITION":
      observation =
        result.experimentType === "BALL_BOUNCE"
          ? `Your prediction tracked nature closely. The ball kept a restitution of ${d("restitutionE")}, losing ${d("energyLossPct")} of its energy per bounce.`
          : `Your prediction tracked nature closely. The swing took ${d("periodMeasuredSec")} and shrank at ${d("dampingGamma")} per second.`;
      questions = [
        "What single change to the setup do you think would surprise your intuition most?",
        "Can you explain the shape of your curve to a friend in one sentence?",
      ];
      nextStep = "Change one thing, such as the surface, height or angle, and predict before you test.";
      break;
    case "INSUFFICIENT_DATA":
      observation = "Here is what nature did in this run. Draw your prediction first next time so we can compare.";
      questions = ["What shape do you think the curve will have before you watch it?"];
      nextStep = "Sketch your prediction, then run the experiment again.";
      break;
  }

  return {
    experimentType: result.experimentType,
    misconceptionCode: result.misconceptionCode,
    confidenceScore: result.confidenceScore,
    headline: HEADLINE,
    observation,
    socraticQuestions: questions,
    nextStep,
    facts,
    toneRules: [...TONE_RULES],
  };
}

function abstainPayload(result: PhysicsResult): SocraticPromptPayload {
  return {
    experimentType: result.experimentType,
    misconceptionCode: "INSUFFICIENT_DATA",
    confidenceScore: result.confidenceScore,
    headline: HEADLINE,
    observation: "Nature was hard to see clearly this time, so we will not guess at numbers.",
    socraticQuestions: ["What could make the next run easier for the camera and microphone to follow?"],
    nextStep: "Try again with steady lighting, a quiet room and the whole motion inside the frame.",
    facts: [],
    toneRules: [...TONE_RULES],
  };
}

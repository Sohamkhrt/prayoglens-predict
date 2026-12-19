import { solveSpec } from "./solver";
import type { BridgeResult, Disagreement, ExtractedProblemSpec } from "./types";

/** Mirror of NcertSolverBridge.kt: deterministic solver first, abstain when unsure, solver wins on disagreement. */
export const ABSTAIN_BELOW = 0.5;
export const RETAKE_PROMPT =
  "I am not sure I read this question correctly. Could you retake the photo a little closer in even light, or crop to just the numbers and the question line? I would rather ask than guess.";

export interface BridgeTelemetry {
  onAbstain?(confidence: number, source: string): void;
  onDisagreement?(diffs: Disagreement[]): void;
  onSolved?(topic: string, checkPassed: boolean): void;
}

export function solveThroughBridge(spec: ExtractedProblemSpec, telemetry: BridgeTelemetry = {}, tolerance = 0.02): BridgeResult {
  if (spec.confidence < ABSTAIN_BELOW) {
    telemetry.onAbstain?.(spec.confidence, spec.source);
    return { kind: "abstain", confidence: spec.confidence, message: RETAKE_PROMPT };
  }
  const out = solveSpec(spec);
  if (out.kind === "unsolvable") return { kind: "unsolvable", message: out.message };
  const sol = out.solution;
  telemetry.onSolved?.(sol.topic, sol.solverCheckPassed);
  if (!sol.solverCheckPassed) {
    return { kind: "unsolvable", message: "My own double-check did not agree with the first answer, so I will not show a number. Please check the values or crop the equation and retake the photo." };
  }
  const diffs: Disagreement[] = [];
  for (const [key, claimed] of Object.entries(spec.claimedAnswers)) {
    const truth = sol.answers.find((a) => a.key === key)?.value;
    if (truth === undefined) continue;
    if (Math.abs(claimed - truth) > tolerance * Math.max(Math.abs(truth), 1e-9)) diffs.push({ key, vlmValue: claimed, solverValue: truth });
  }
  if (diffs.length) telemetry.onDisagreement?.(diffs);
  return { kind: "solved", solution: { ...sol, disagreements: diffs }, scene: out.scene };
}

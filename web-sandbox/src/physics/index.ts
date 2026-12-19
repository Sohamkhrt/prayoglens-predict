export { BouncePhysicsSolver, sanitizeImpacts, type BounceInput } from "./bounce";
export { PendulumPhysicsSolver, LARGE_ANGLE_DEG, largeAngleFactor, type PendulumInput, type ReleaseLock } from "./pendulum";
export { MisconceptionDiagnoser, extractPeaks } from "./diagnoser";
export { buildSocraticPayload, factsOf, HEADLINE, TONE_RULES } from "./payload";
export { formatFixed, roundToInt } from "./format";
export { STANDARD_G } from "./numerics";

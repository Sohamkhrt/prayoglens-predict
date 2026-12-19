/**
 * Typed-question solver: a TypeScript port of the app's `com.prayoglens.textbook` package
 * (QuestionParser + TextbookSolver). Both sides are tested against the same corpus,
 * `fixtures/textbook_questions.json`, so the web and the phone read a question the same way.
 *
 * Deterministic: every number comes from the question text or from closed-form physics, and the
 * answer is cross-checked by the sandbox's port of the lab's measurement solvers.
 */
import type { ExperimentType, GroundedFact, MisconceptionCode, Point2D, SocraticPromptPayload, TrajectorySample } from "../contracts";
import { BouncePhysicsSolver } from "../physics/bounce";
import { formatFixed } from "../physics/format";
import { HEADLINE, TONE_RULES } from "../physics/payload";
import { LARGE_ANGLE_DEG, PendulumPhysicsSolver, largeAngleFactor } from "../physics/pendulum";

export type Quantity =
  | "DROP_HEIGHT" | "REBOUND_HEIGHT" | "RESTITUTION" | "BOUNCE_COUNT" | "TARGET_HEIGHT"
  | "LENGTH" | "ANGLE_DEG" | "FINAL_ANGLE_DEG" | "PERIOD" | "DAMPING_GAMMA" | "ELAPSED_TIME" | "MASS" | "GRAVITY";

export type Goal =
  | "HEIGHT_AFTER_BOUNCES" | "RESTITUTION" | "ENERGY_LOSS" | "IMPACT_SPEED" | "TOTAL_DISTANCE" | "TOTAL_TIME" | "BOUNCES_TO_HEIGHT"
  | "PERIOD" | "FREQUENCY" | "LENGTH" | "GRAVITY" | "MAX_SPEED" | "MAX_HEIGHT" | "ENERGY" | "AMPLITUDE_AFTER_TIME" | "DAMPING_RATE" | "MASS_EFFECT";

export type ParseStatus = "READY" | "NEEDS_VALUES" | "UNSUPPORTED" | "UNREADABLE";

export const QUANTITY_LABEL: Record<Quantity, string> = {
  DROP_HEIGHT: "Drop height h₀", REBOUND_HEIGHT: "First rebound height h₁", RESTITUTION: "Coefficient of restitution e",
  BOUNCE_COUNT: "Number of bounces n", TARGET_HEIGHT: "Height to stay below", LENGTH: "String length L",
  ANGLE_DEG: "Release angle θ₀", FINAL_ANGLE_DEG: "Later amplitude θ", PERIOD: "Period T", DAMPING_GAMMA: "Damping rate γ",
  ELAPSED_TIME: "Elapsed time t", MASS: "Mass m", GRAVITY: "Gravity g",
};
export const QUANTITY_UNIT: Record<Quantity, string> = {
  DROP_HEIGHT: "m", REBOUND_HEIGHT: "m", RESTITUTION: "", BOUNCE_COUNT: "", TARGET_HEIGHT: "m", LENGTH: "m", ANGLE_DEG: "°",
  FINAL_ANGLE_DEG: "°", PERIOD: "s", DAMPING_GAMMA: "1/s", ELAPSED_TIME: "s", MASS: "kg", GRAVITY: "m/s²",
};
const GOAL_REQUIRES: Record<Goal, Quantity[]> = {
  HEIGHT_AFTER_BOUNCES: ["DROP_HEIGHT", "RESTITUTION"], RESTITUTION: ["RESTITUTION"], ENERGY_LOSS: ["RESTITUTION"],
  IMPACT_SPEED: ["DROP_HEIGHT"], TOTAL_DISTANCE: ["DROP_HEIGHT", "RESTITUTION"], TOTAL_TIME: ["DROP_HEIGHT", "RESTITUTION"],
  BOUNCES_TO_HEIGHT: ["DROP_HEIGHT", "RESTITUTION", "TARGET_HEIGHT"], PERIOD: ["LENGTH"], FREQUENCY: ["LENGTH"], LENGTH: ["PERIOD"],
  GRAVITY: ["LENGTH", "PERIOD"], MAX_SPEED: ["LENGTH", "ANGLE_DEG"], MAX_HEIGHT: ["LENGTH", "ANGLE_DEG"],
  ENERGY: ["LENGTH", "ANGLE_DEG", "MASS"], AMPLITUDE_AFTER_TIME: ["ANGLE_DEG", "DAMPING_GAMMA", "ELAPSED_TIME"],
  DAMPING_RATE: ["DAMPING_GAMMA"], MASS_EFFECT: ["LENGTH"],
};
export const GOAL_TITLE: Record<Goal, string> = {
  HEIGHT_AFTER_BOUNCES: "Height after n bounces", RESTITUTION: "Coefficient of restitution", ENERGY_LOSS: "Energy lost per bounce",
  IMPACT_SPEED: "Speed at impact and rebound", TOTAL_DISTANCE: "Total distance before stopping", TOTAL_TIME: "Total time before stopping",
  BOUNCES_TO_HEIGHT: "Bounces until below a height", PERIOD: "Period of the pendulum", FREQUENCY: "Frequency of the pendulum",
  LENGTH: "Length from the period", GRAVITY: "g from length and period", MAX_SPEED: "Speed at the lowest point",
  MAX_HEIGHT: "Height the bob rises", ENERGY: "Energy of the swing", AMPLITUDE_AFTER_TIME: "Amplitude after time t",
  DAMPING_RATE: "Damping rate", MASS_EFFECT: "Does mass change the period?",
};

export interface Known { quantity: Quantity; value: number; source: string }

export interface ParsedQuestion {
  text: string;
  experiment: ExperimentType | null;
  knowns: Known[];
  goals: Goal[];
  status: ParseStatus;
  confidence: number;
  notes: string[];
  unassignedNumbers: string[];
  unsupportedTopic: string | null;
}

export const DEFAULT_G = 9.8;
const LOW_CONFIDENCE = 0.6;
export const isLowConfidence = (q: ParsedQuestion) => q.confidence < LOW_CONFIDENCE;

function isValid(q: Quantity, v: number): boolean {
  if (!Number.isFinite(v)) return false;
  switch (q) {
    case "RESTITUTION": return v > 0 && v <= 1;
    case "BOUNCE_COUNT": return v >= 1 && v <= 50 && Number.isInteger(v);
    case "ANGLE_DEG": case "FINAL_ANGLE_DEG": return v > 0 && v < 180;
    case "GRAVITY": return v > 0.5 && v < 50;
    case "DAMPING_GAMMA": return v >= 0 && v < 50;
    default: return v > 0 && v < 1e5;
  }
}

// ------------------------------------------------------------------ formatting (Kotlin Fmt)

export function num(v: number): string {
  if (!Number.isFinite(v)) return "—";
  if (v === 0) return "0";
  const a = Math.abs(v);
  const decimals = a >= 100 ? 0 : Math.min(6, Math.max(0, 2 - Math.floor(Math.log10(a))));
  return formatFixed(v, decimals);
}
export function withUnit(v: number, unit: string): string {
  if (unit === "") return num(v);
  if (unit === "°" || unit === "%") return num(v) + unit;
  return `${num(v)} ${unit}`;
}

// ------------------------------------------------------------------ parser

export function normalize(raw: string): string {
  let t = raw
    .replace(/\u2212|\u2013|\u2014/g, "-").replace(/[º˚ᵒ]/g, "°")
    .replace(/²/g, "^2").replace(/⁻¹/g, "^-1").replace(/⁻²/g, "^-2")
    .replace(/[’‘]/g, "'").replace(/[“”]/g, '"');
  t = t.replace(/(?<=\d)[Oo](?=\d)/g, "0")
    .replace(/(?<=\d)[lI|](?=\d)/g, "1")
    .replace(/(?<=\d)O(?![A-Za-z])/g, "0")
    .replace(/(?<![\w.])[Oo](?=\.\d)/g, "0")
    .replace(/(?<=\d\.)[Oo]/g, "0")
    .replace(/(?<=\d),(?=\d{1,2}(?!\d))/g, ".")
    .replace(/(?<=\d)\s?o(?=[\s,.;:)]|$)/g, "°");
  t = t.replace(/(\p{L})-\s*\n\s*(\p{L})/gu, "$1$2");
  return t.replace(/\s+/g, " ").trim();
}

const BOUNCE_WORDS: [RegExp, number][] = [
  [/\bball/, 1], [/\bbounc|\brebound/, 3], [/restitution/, 3], [/\bdropped|\bdrops|\bfalls?\b|released from/, 1],
  [/\bfloor|\bground/, 1], [/collision|impact/, 1],
];
const PENDULUM_WORDS: [RegExp, number][] = [
  [/pendulum/, 4], [/\bbob\b/, 2], [/\bstring|\bthread|\bcord\b|lanyard/, 1], [/oscillat/, 2], [/\bswing/, 2],
  [/\bperiod/, 1], [/\bshm\b|simple harmonic/, 2], [/amplitude/, 1],
];
const UNSUPPORTED_TOPICS: [string, RegExp][] = [
  ["a projectile question", /projectile|angle of projection|thrown (horizontally|at an angle)|horizontal range|maximum range/],
  ["a spring–mass oscillator question", /spring constant|attached to a spring|on a spring|\bk\s*=\s*\d/],
  ["an inclined-plane question", /inclined|\bincline\b|\bslope\b/],
  ["a circular-motion question", /circular motion|centripetal|revolutions per/],
  ["an electricity question", /resist(or|ance)|\bcurrent\b|voltage|circuit|\bohm|capacitor/],
  ["an optics question", /\blens|\bmirror|refract|focal length/],
  ["a heat question", /temperature|specific heat|calorimet/],
];
const COUNT_WORDS: Record<string, number> = {
  first: 1, second: 2, third: 3, fourth: 4, fifth: 5, sixth: 6, seventh: 7, eighth: 8, ninth: 9, tenth: 10,
  one: 1, two: 2, three: 3, four: 4, five: 5, six: 6, seven: 7, eight: 8, nine: 9, ten: 10,
};
const FRACTION_WORDS: Record<string, number> = {
  half: 0.5, "one-half": 0.5, "one-third": 1 / 3, "two-thirds": 2 / 3, "one-fourth": 0.25, "one-quarter": 0.25,
  "a-quarter": 0.25, "three-fourths": 0.75, "three-quarters": 0.75,
};

type UnitKind = "LENGTH" | "ANGLE" | "TIME" | "ACCEL" | "SPEED" | "MASS" | "FREQUENCY" | "RATE" | "PERCENT";
const unit = (kind: UnitKind, factor: number, re: string) => ({ kind, factor, pattern: new RegExp(`^\\s*(?:${re})`, "i") });
const UNITS = [
  unit("ANGLE", 1, String.raw`°|degrees?\b|deg\b`),
  unit("ACCEL", 1, String.raw`m\s*/\s*s\s*\^?\s*2|m\s*/\s*s\s*/\s*s|m\s*/\s*sec\s*\^?\s*2|m\s*s\s*\^\s*-\s*2|ms\s*\^?\s*-\s*2|m\s*/\s*s2\b`),
  unit("SPEED", 1, String.raw`m\s*/\s*s\b|m\s*s\s*\^\s*-\s*1|ms\s*\^?\s*-\s*1|met(?:er|re)s? per second|km\s*/\s*h`),
  unit("LENGTH", 0.01, String.raw`cm\b|centimet(?:er|re)s?\b`),
  unit("LENGTH", 0.001, String.raw`mm\b|millimet(?:er|re)s?\b`),
  unit("LENGTH", 1000, String.raw`km\b|kilomet(?:er|re)s?\b`),
  unit("LENGTH", 1, String.raw`m\b|met(?:er|re)s?\b`),
  unit("MASS", 1, String.raw`kg\b|kilograms?\b`),
  unit("MASS", 0.001, String.raw`(?:g|gm|gms|grams?)\b(?!\s*=)`),
  unit("FREQUENCY", 1, String.raw`hz\b|hertz\b`),
  unit("RATE", 1, String.raw`s\s*\^\s*-\s*1|/\s*s\b|per second\b`),
  unit("TIME", 1, String.raw`s\b|sec\b|secs\b|seconds?\b`),
  unit("TIME", 60, String.raw`min\b|mins\b|minutes?\b`),
  unit("PERCENT", 1, String.raw`%|percent\b|per\s*cent\b`),
];
const BOUNCE_LENGTH_CUES: [string, RegExp][] = [
  ["rebound", /rebound\w*|bounces? (back )?(up )?(to|by)|rises? (back )?(up )?to|reaches|comes back|goes back|returns|bounce height|first bounce/g],
  ["target", /\bbelow\b|less than|lower than|\bunder\b/g],
  ["drop", /height|dropped|\bfalls?\b|released|\bfrom\b/g],
];
const PENDULUM_LENGTH_CUES: [string, RegExp][] = [
  ["length", /length|long\b|string|thread|cord|wire|lanyard|pendulum/g],
  ["amplitude", /amplitude|displaced|pulled (aside|sideways)/g],
  ["height", /height|rises|raised/g],
];
const TIME_CUES: [string, RegExp][] = [
  ["period", /period|one oscillation|one complete|one swing|to and fro|one full|ticks?/g],
  ["elapsed", /\bafter\b|\bin\b|\bfor\b|within/g],
];

function nearest(before: string, groups: [string, RegExp][]): string | null {
  let best: string | null = null;
  let bestPos = -1;
  for (const [name, re] of groups) {
    for (const m of before.matchAll(re)) {
      const end = (m.index ?? 0) + m[0].length - 1;
      if (end > bestPos) { bestPos = end; best = name; }
    }
  }
  return best;
}

const score = (lower: string, words: [RegExp, number][]) => words.reduce((s, [re, w]) => s + (re.test(lower) ? w : 0), 0);
const experimentName = (t: ExperimentType) => (t === "BALL_BOUNCE" ? "ball-bounce" : "pendulum");

export function parseQuestion(rawText: string, ocrConfidence = 1): ParsedQuestion {
  const text = normalize(rawText);
  const lower = text.toLowerCase();
  const ocr = Math.min(1, Math.max(0, ocrConfidence));
  const base = { text, knowns: [], goals: [], confidence: 0, unassignedNumbers: [] };
  const words = [...lower.matchAll(/\p{L}{2,}/gu)].length;
  if (words < 4) {
    return {
      ...base, experiment: null, status: "UNREADABLE", unsupportedTopic: null,
      notes: ["I could not read enough words to understand the question. Try a sharper photo, or type it in."],
    };
  }
  const bounceScore = score(lower, BOUNCE_WORDS);
  const pendulumScore = score(lower, PENDULUM_WORDS);
  const topic = UNSUPPORTED_TOPICS.find(([, re]) => re.test(lower))?.[0] ?? null;
  const experiment: ExperimentType | null =
    bounceScore === 0 && pendulumScore === 0 ? null : bounceScore >= pendulumScore ? "BALL_BOUNCE" : "DAMPED_PENDULUM";
  const strongest = Math.max(bounceScore, pendulumScore);
  if (experiment === null || (topic !== null && strongest < 3)) {
    const what = topic ?? "a topic PrayogLens does not cover yet";
    return {
      ...base, experiment: null, status: "UNSUPPORTED", unsupportedTopic: what,
      notes: [
        `This looks like ${what}. PrayogLens solves ball-bounce and pendulum questions only, ` +
          "so it will not invent an answer here. You can edit the text if the photo was misread.",
      ],
    };
  }
  const notes: string[] = [];
  if (topic !== null) notes.push(`Parts of this question look like ${topic}; only the ${experimentName(experiment)} part is solved.`);
  const { knowns, unassigned } = extract(text, lower, experiment, notes);
  const goals = detectGoals(lower, experiment, knowns);
  const margin = bounceScore > 0 && pendulumScore > 0 ? Math.abs(bounceScore - pendulumScore) / strongest : 1;
  return evaluate(text, experiment, knowns, goals, ocr, notes, unassigned, margin, false);
}

/** Re-evaluates after the student typed values or picked goals (typed values count as confirmed). */
export function editQuestion(parsed: ParsedQuestion, experiment: ExperimentType, values: Partial<Record<Quantity, number>>, goals: Goal[]): ParsedQuestion {
  const knowns: Known[] = [];
  for (const [q, v] of Object.entries(values) as [Quantity, number][]) {
    if (!quantityBelongs(q, experiment) || !isValid(q, v)) continue;
    const old = parsed.knowns.find((k) => k.quantity === q);
    knowns.push(old && old.value === v ? old : { quantity: q, value: v, source: "entered by you" });
  }
  const own = [...new Set(goals.filter((g) => goalExperiment(g) === experiment))];
  return evaluate(parsed.text, experiment, knowns, own, 1, [], [], 1, true);
}

export const goalExperiment = (g: Goal): ExperimentType =>
  ["HEIGHT_AFTER_BOUNCES", "RESTITUTION", "ENERGY_LOSS", "IMPACT_SPEED", "TOTAL_DISTANCE", "TOTAL_TIME", "BOUNCES_TO_HEIGHT"].includes(g) ? "BALL_BOUNCE" : "DAMPED_PENDULUM";
export const quantityBelongs = (q: Quantity, t: ExperimentType) =>
  q === "MASS" || q === "GRAVITY" || (["DROP_HEIGHT", "REBOUND_HEIGHT", "RESTITUTION", "BOUNCE_COUNT", "TARGET_HEIGHT"].includes(q) ? t === "BALL_BOUNCE" : t === "DAMPED_PENDULUM");

function missingFor(goal: Goal, knowns: Known[], available: Set<Quantity>): Quantity[] {
  if (goal === "GRAVITY") {
    const given = new Set(knowns.map((k) => k.quantity));
    return (["LENGTH", "PERIOD"] as Quantity[]).filter((q) => !given.has(q));
  }
  return GOAL_REQUIRES[goal].filter((q) => !available.has(q));
}

function evaluate(
  text: string, experiment: ExperimentType, knowns: Known[], goals: Goal[], ocr: number, notes: string[],
  unassigned: string[], margin: number, confirmed: boolean,
): ParsedQuestion {
  const out = [...notes];
  const available = new Set(closure(knowns).keys());
  const missing = [...new Set(goals.flatMap((g) => missingFor(g, knowns, available)))];
  const status: ParseStatus = goals.length > 0 && missing.length === 0 ? "READY" : "NEEDS_VALUES";
  if (goals.length === 0) {
    out.push("I could not tell exactly what the question asks for, so I'll explain everything these values show. Pick what to find if you want a step-by-step answer.");
  }
  if (missing.length > 0) out.push(`To finish, I still need: ${missing.map((q) => QUANTITY_LABEL[q]).join(", ")}. Add it below.`);
  if (unassigned.length > 0) out.push(`I was not sure what ${unassigned.join(", ")} refers to. Check the values below.`);
  let parseScore = 1 - Math.min(0.45, 0.15 * unassigned.length);
  if (margin < 0.34) parseScore -= 0.2;
  if (goals.length === 0) parseScore -= 0.25;
  if (missing.length > 0) parseScore -= 0.2;
  const confidence = Math.min(1, Math.max(0, confirmed ? parseScore : ocr * parseScore));
  if (!confirmed && ocr < LOW_CONFIDENCE) out.push("The photo was hard to read, so please check the text and values before trusting the answer.");
  return { text, experiment, knowns, goals, status, confidence, notes: out, unassignedNumbers: unassigned, unsupportedTopic: null };
}

function extract(text: string, lower: string, experiment: ExperimentType, notes: string[]): { knowns: Known[]; unassigned: string[] } {
  const knowns: Known[] = [];
  const consumed: [number, number][] = [];
  const unassigned: string[] = [];
  const has = (q: Quantity) => knowns.some((k) => k.quantity === q);
  const add = (q: Quantity, v: number, source: string) => {
    if (!isValid(q, v)) {
      notes.push(`"${source.trim()}" does not look like a usable ${QUANTITY_LABEL[q].toLowerCase()}, so I left it out.`);
      return;
    }
    if (!has(q)) knowns.push({ quantity: q, value: v, source: source.trim() });
  };
  const take = (a: number, b: number) => consumed.push([a, b]);
  const free = (a: number, b: number) => consumed.every(([x, y]) => !(x <= b && a <= y));

  for (const m of lower.matchAll(/(\d+(?:\.\d+)?)\s*(?:complete\s+|full\s+)?(?:oscillations?|swings?|vibrations?|cycles?)\s+in\s+(\d+(?:\.\d+)?)\s*(s|sec|secs|seconds?|min|mins|minutes?)\b/g)) {
    const i = m.index ?? 0;
    const n = Number(m[1]);
    const secs = Number(m[2]) * (m[3]!.startsWith("m") ? 60 : 1);
    if (n > 0) add("PERIOD", secs / n, text.slice(i, i + m[0].length));
    take(i, i + m[0].length - 1);
  }
  for (const m of lower.matchAll(/\b(first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|one|two|three|four|five|six|seven|eight|nine|ten|\d+)(?:st|nd|rd|th)?\s+(?:bounces?|rebounds?|collisions?|impacts?|hits?)\b/g)) {
    const i = m.index ?? 0;
    const e = i + m[0].length - 1;
    if (!free(i, e)) continue;
    const n = COUNT_WORDS[m[1]!] ?? (/^\d+$/.test(m[1]!) ? Number(m[1]) : undefined);
    if (n !== undefined) { add("BOUNCE_COUNT", n, text.slice(i, e + 1)); take(i, e); }
  }
  for (const m of lower.matchAll(/\b(half|one[- ]half|one[- ]third|two[- ]thirds|one[- ]fourth|one[- ]quarter|a quarter|three[- ]fourths|three[- ]quarters|(\d+)\s*\/\s*(\d+))\s+(?:of\s+)?(?:its|the)?\s*(?:original\s+|initial\s+|previous\s+|initial\s+)?(height|energy|kinetic energy|speed|velocity)/g)) {
    const i = m.index ?? 0;
    let f: number | undefined = FRACTION_WORDS[m[1]!.replace(/ /g, "-")];
    if (f === undefined && m[2] !== undefined && m[3] !== undefined && Number(m[3]) > 0) f = Number(m[2]) / Number(m[3]);
    if (f === undefined) continue;
    const window = lower.slice(Math.max(0, i - 40), i);
    const lost = /los(e|es|t|ing)|dissipat/.test(window);
    const kept = lost ? 1 - f : f;
    const e = m[4] === "height" || m[4] === "energy" || m[4] === "kinetic energy" ? Math.sqrt(Math.min(1, Math.max(0, kept))) : kept;
    if (experiment === "BALL_BOUNCE") {
      add("RESTITUTION", e, `${text.slice(i, i + m[0].length)} → e = ${num(e)}`);
      take(i, i + m[0].length - 1);
    }
  }
  const labelled = (re: RegExp, q: Quantity, onlyBounce = false, withUnit = false) => {
    for (const m of lower.matchAll(re)) {
      const start = (m.index ?? 0) + m[0].lastIndexOf(m[1]!);
      const end = start + m[1]!.length - 1;
      if (!free(start, end) || (onlyBounce && experiment !== "BALL_BOUNCE")) continue;
      add(q, Number(m[1]), text.slice(m.index ?? 0, (m.index ?? 0) + m[0].length));
      take(start, end);
      if (withUnit) {
        const tail = lower.slice(end + 1, end + 21);
        const u = /^\s*m\s*\/?\s*s\s*(?:\^?\s*-?\s*2)?/.exec(tail);
        if (u) take(end + 1, end + u[0].length);
      }
    }
  };
  labelled(/\b(?:acceleration due to gravity|g)\s*(?:=|:|is|as|equal to|equals)\s*(\d+(?:\.\d+)?)/g, "GRAVITY", false, true);
  labelled(/\b(?:coefficient of restitution|restitution|e)\s*(?:\(\s*e\s*\))?\s*(?:=|:|is|of|as|equal to|equals)?\s*(0?\.\d+|1(?:\.0+)?|0)(?!\d)(?!\.\d)/g, "RESTITUTION");
  labelled(/\bn\s*=\s*(\d+)/g, "BOUNCE_COUNT", true);

  for (const m of lower.matchAll(/(?<![\w.^/])(\d+(?:\.\d+)?|\.\d+)(?!\d)/g)) {
    const start = m.index ?? 0;
    const end = start + m[0].length;
    if (!free(start, end - 1)) continue;
    const tail = lower.slice(end, end + 28);
    const before = lower.slice(Math.max(0, start - 70), start);
    const u = UNITS.find((x) => x.pattern.test(tail));
    const unitEnd = u ? end + (u.pattern.exec(tail)?.[0].length ?? 0) : end;
    const ws = [...before.matchAll(/\S+/g)].slice(-5);
    const srcStart = ws.length > 0 ? start - before.length + (ws[0]!.index ?? 0) : start;
    const src = text.slice(Math.max(0, srcStart), Math.min(text.length, unitEnd)).trim();
    const v = Number(m[0]) * (u?.factor ?? 1);
    let placed = false;
    switch (u?.kind) {
      case "LENGTH": placed = placeLength(v, before, src); break;
      case "ANGLE":
        if (experiment === "DAMPED_PENDULUM") { add(has("ANGLE_DEG") ? "FINAL_ANGLE_DEG" : "ANGLE_DEG", v, src); placed = true; }
        break;
      case "TIME": placed = placeTime(v, before, src); break;
      case "ACCEL": add("GRAVITY", v, src); placed = true; break;
      case "MASS": add("MASS", v, src); placed = true; break;
      case "FREQUENCY": if (v > 0) { add("PERIOD", 1 / v, `${src} → T = ${num(1 / v)} s`); placed = true; } break;
      case "RATE": if (experiment === "DAMPED_PENDULUM") { add("DAMPING_GAMMA", v, src); placed = true; } break;
      case "PERCENT": placed = placePercent(v, before, tail, src); break;
      case "SPEED": notes.push(`The question gives a speed (${src.trim()}); speeds are worked out here, not used as inputs.`); placed = true; break;
      default: placed = ignorableBare(start, end, lower);
    }
    if (!placed) unassigned.push(src || m[0]);
  }
  return { knowns, unassigned: [...new Set(unassigned)] };

  function placeLength(v: number, before: string, src: string): boolean {
    if (experiment === "DAMPED_PENDULUM") {
      switch (nearest(before, PENDULUM_LENGTH_CUES)) {
        case "amplitude": notes.push(`An amplitude given as a distance (${src}) is not used. Enter the release angle instead.`); return true;
        case "height": return false;
        default: if (!has("LENGTH")) { add("LENGTH", v, src); return true; } return false;
      }
    }
    let q: Quantity;
    switch (nearest(before, BOUNCE_LENGTH_CUES)) {
      case "rebound": q = "REBOUND_HEIGHT"; break;
      case "target": q = "TARGET_HEIGHT"; break;
      case "drop": q = has("DROP_HEIGHT") ? "REBOUND_HEIGHT" : "DROP_HEIGHT"; break;
      default:
        if (!has("DROP_HEIGHT")) q = "DROP_HEIGHT";
        else if (!has("REBOUND_HEIGHT")) q = "REBOUND_HEIGHT";
        else return false;
    }
    if (has(q)) return false;
    add(q, v, src);
    return true;
  }
  function placeTime(v: number, before: string, src: string): boolean {
    if (experiment !== "DAMPED_PENDULUM") return false;
    const window = before.slice(-60);
    if (/\bhal(f|ves|ved)\b/.test(window) && !has("DAMPING_GAMMA")) {
      add("DAMPING_GAMMA", Math.LN2 / v, `${src} (amplitude halves) → γ = ln 2 / t = ${num(Math.LN2 / v)} /s`);
      return true;
    }
    if (/1\s*\/\s*e\b/.test(window) && !has("DAMPING_GAMMA")) {
      add("DAMPING_GAMMA", 1 / v, `${src} (amplitude falls to 1/e) → γ = 1 / t`);
      return true;
    }
    if (nearest(before, TIME_CUES) === "period") {
      if (!has("PERIOD")) { add("PERIOD", v, src); return true; }
      return false;
    }
    if (!has("ELAPSED_TIME")) { add("ELAPSED_TIME", v, src); return true; }
    return false;
  }
  function placePercent(p: number, before: string, after: string, src: string): boolean {
    if (experiment !== "BALL_BOUNCE" || p < 0 || p > 100) return false;
    const f = p / 100;
    const w = before.slice(-60);
    const lost = /los(e|es|t|ing)|dissipat|reduc|decreas/.test(w);
    const subject = /energy|height|speed|velocity/.exec(after)?.[0] ?? [...w.matchAll(/energy|height|speed|velocity/g)].pop()?.[0];
    const kept = lost ? 1 - f : f;
    let e: number;
    if (subject === "speed" || subject === "velocity") e = kept;
    else if (subject === "energy" || subject === "height") e = Math.sqrt(kept);
    else return false;
    add("RESTITUTION", e, `${src} → e = ${num(e)}`);
    return true;
  }
}

function ignorableBare(start: number, end: number, lower: string): boolean {
  const prev = lower.slice(Math.max(0, start - 2), start);
  const next = lower.slice(end, end + 2);
  if (start <= 2 && (next.startsWith(".") || next.startsWith(")"))) return true;
  if (prev.endsWith("(") && next.startsWith(")")) return true;
  return prev.endsWith("q") || prev.endsWith("q.");
}

function detectGoals(lower: string, experiment: ExperimentType, knowns: Known[]): Goal[] {
  const cue = /\b(find|calculate|determine|compute|what|how|estimate|obtain|deduce|work out)\b/.exec(lower);
  const q = cue ? lower.slice(cue.index) : lower;
  const given = new Set(knowns.map((k) => k.quantity));
  const goals: Goal[] = [];
  const add = (g: Goal) => { if (!goals.includes(g)) goals.push(g); };
  const on = (re: RegExp) => re.test(q);
  if (experiment === "BALL_BOUNCE") {
    if (on(/how many (bounces|times|rebounds)|number of (bounces|rebounds)|after how many/)) add("BOUNCES_TO_HEIGHT");
    if (on(/total distance|distance (travel+ed|covered|moved)/)) add("TOTAL_DISTANCE");
    if (on(/total time|time (taken )?(before|until|till|to come to rest|to stop)|comes? to rest/) && on(/time/)) add("TOTAL_TIME");
    if (on(/\b(speed|velocity)\b/)) add("IMPACT_SPEED");
    if (on(/coefficient of restitution|value of e\b|\brestitution\b/) && !given.has("RESTITUTION")) add("RESTITUTION");
    if (on(/energy/)) add("ENERGY_LOSS");
    if (on(/height|how high|\brise|rebound/) && !goals.includes("BOUNCES_TO_HEIGHT") && !goals.includes("TOTAL_DISTANCE")) {
      if (given.has("REBOUND_HEIGHT") && !given.has("BOUNCE_COUNT")) {
        if (!given.has("RESTITUTION")) add("RESTITUTION");
      } else {
        add("HEIGHT_AFTER_BOUNCES");
      }
    }
  } else {
    if (on(/frequency/)) add("FREQUENCY");
    if (on(/period|time for one|time of one|time taken for one|oscillation time/) && !given.has("PERIOD")) add("PERIOD");
    if (on(/length/) && given.has("PERIOD") && !given.has("LENGTH")) add("LENGTH");
    if (on(/acceleration due to gravity|value of g\b|\bg\b/) && !given.has("GRAVITY")) add("GRAVITY");
    if (on(/\b(speed|velocity)\b/)) add("MAX_SPEED");
    if (on(/height|how high|\brise/)) add("MAX_HEIGHT");
    if (on(/energy/)) add("ENERGY");
    if (on(/amplitude/) && !given.has("FINAL_ANGLE_DEG") && given.has("ELAPSED_TIME")) add("AMPLITUDE_AFTER_TIME");
    if (on(/damping|decay (constant|rate)/) || (given.has("FINAL_ANGLE_DEG") && on(/\bhow fast|rate/))) add("DAMPING_RATE");
    if (/mass[^.?]{0,60}\b(doubled|tripled|halved|increased|decreased|changed|replaced)|\bheavier\b|\blighter\b|twice as heavy|does (the )?mass/.test(lower)) {
      add("MASS_EFFECT");
      const i = goals.indexOf("PERIOD");
      if (i >= 0) goals.splice(i, 1);
    }
  }
  return goals;
}

// ------------------------------------------------------------------ derivation + kinematics

interface Derived { value: number; how: string | null }

function closure(knowns: Known[]): Map<Quantity, Derived> {
  const m = new Map<Quantity, Derived>();
  for (const k of knowns) m.set(k.quantity, { value: k.value, how: null });
  if (!m.has("GRAVITY")) m.set("GRAVITY", { value: DEFAULT_G, how: null });
  const h0 = m.get("DROP_HEIGHT")?.value;
  const h1 = m.get("REBOUND_HEIGHT")?.value;
  const e = m.get("RESTITUTION")?.value;
  if (e === undefined && h0 !== undefined && h1 !== undefined && h1 <= h0) {
    const v = Math.sqrt(h1 / h0);
    m.set("RESTITUTION", { value: v, how: `e = √(h₁/h₀) = √(${num(h1)} / ${num(h0)}) = ${num(v)}` });
  }
  if (h0 === undefined && h1 !== undefined && e !== undefined && e > 0) {
    m.set("DROP_HEIGHT", { value: h1 / (e * e), how: `h₀ = h₁ / e² = ${num(h1 / (e * e))} m` });
  }
  const g = m.get("GRAVITY")!.value;
  const period = m.get("PERIOD")?.value;
  if (!m.has("LENGTH") && period !== undefined) {
    const l = (g * period * period) / (4 * Math.PI * Math.PI);
    m.set("LENGTH", { value: l, how: `L = gT²/4π² = ${num(l)} m` });
  }
  const a0 = m.get("ANGLE_DEG")?.value;
  const a1 = m.get("FINAL_ANGLE_DEG")?.value;
  const t = m.get("ELAPSED_TIME")?.value;
  if (!m.has("DAMPING_GAMMA") && a0 !== undefined && a1 !== undefined && t !== undefined && a1 < a0 && t > 0) {
    const gamma = Math.log(a0 / a1) / t;
    m.set("DAMPING_GAMMA", { value: gamma, how: `γ = ln(θ₀/θ) / t = ${num(gamma)} /s` });
  }
  return m;
}

export class BounceKinematics {
  readonly impactTimes: number[];
  constructor(readonly h0: number, readonly e: number, readonly g: number, maxImpacts = 12) {
    const fall = Math.sqrt((2 * h0) / g);
    const out = [fall];
    let k = 1;
    while (out.length < maxImpacts) {
      const flight = 2 * e ** k * fall;
      if (flight < 1e-3) break;
      out.push(out[out.length - 1]! + flight);
      k++;
    }
    this.impactTimes = out;
  }
  apexHeight(n: number) { return this.h0 * this.e ** (2 * n); }
  heightAt(t: number): number {
    if (t <= 0) return this.h0;
    const first = this.impactTimes[0]!;
    if (t < first) return this.h0 - 0.5 * this.g * t * t;
    for (let i = 0; i < this.impactTimes.length - 1; i++) {
      const a = this.impactTimes[i]!;
      const b = this.impactTimes[i + 1]!;
      if (t < b) {
        const v = (this.g * (b - a)) / 2;
        const tau = t - a;
        return Math.max(0, v * tau - 0.5 * this.g * tau * tau);
      }
    }
    return 0;
  }
}

export class PendulumKinematics {
  private readonly table: Float64Array;
  private readonly dt = 1e-3;
  constructor(readonly lengthM: number, readonly theta0Deg: number, readonly g: number, readonly gamma: number, readonly durationSec: number) {
    const steps = Math.floor(durationSec / this.dt) + 2;
    this.table = new Float64Array(steps);
    let th = (theta0Deg * Math.PI) / 180;
    let om = 0;
    const dt = this.dt;
    const acc = (t: number, o: number) => -(g / lengthM) * Math.sin(t) - 2 * gamma * o;
    for (let i = 0; i < steps; i++) {
      this.table[i] = th;
      const k1t = om, k1o = acc(th, om);
      const k2t = om + 0.5 * dt * k1o, k2o = acc(th + 0.5 * dt * k1t, om + 0.5 * dt * k1o);
      const k3t = om + 0.5 * dt * k2o, k3o = acc(th + 0.5 * dt * k2t, om + 0.5 * dt * k2o);
      const k4t = om + dt * k3o, k4o = acc(th + dt * k3t, om + dt * k3o);
      th += (dt / 6) * (k1t + 2 * k2t + 2 * k3t + k4t);
      om += (dt / 6) * (k1o + 2 * k2o + 2 * k3o + k4o);
    }
  }
  angleAt(t: number): number {
    if (t <= 0) return this.table[0]!;
    const x = t / this.dt;
    const i = Math.floor(x);
    if (i >= this.table.length - 1) return this.table[this.table.length - 1]!;
    const f = x - i;
    return this.table[i]! * (1 - f) + this.table[i + 1]! * f;
  }
}

// ------------------------------------------------------------------ solver

export interface SolvedValue { key: string; label: string; value: number; unit: string; display: string }
export interface SolutionStep { title: string; formula: string; working: string }
export interface TextbookSolution {
  experiment: ExperimentType;
  mode: "MATCHED" | "TUTOR";
  goals: Goal[];
  answers: SolvedValue[];
  extras: SolvedValue[];
  steps: SolutionStep[];
  assumptions: string[];
  /** Normalised like the lab curves: x = time / windowSec, y = height / h₀ or θ / θ₀. */
  curve: Point2D[];
  idealCurve: Point2D[];
  windowSec: number;
  apexHeights: number[];
  /** What the labelled diagram draws: the drop and bounce heights, or the string, release angle and period. */
  diagram:
    | { kind: "bounce"; h0: number; e: number | null; impactSpeed: number }
    | { kind: "pendulum"; lengthM: number; thetaDeg: number; angleGiven: boolean; periodSec: number; massKg: number | null; gamma: number };
  trap: MisconceptionCode;
  payload: SocraticPromptPayload;
  check: { passed: boolean; lines: string[] };
}

const sv = (key: string, label: string, value: number, unit: string): SolvedValue => ({ key, label, value, unit, display: withUnit(value, unit) });
const fact = (s: SolvedValue): GroundedFact => ({ key: s.key, value: s.value, unit: s.unit, display: s.display });
const CHECK_TOLERANCE = 0.02;
const rel = (a: number, b: number) => (b === 0 ? Math.abs(a) : Math.abs(a - b) / Math.abs(b));

export function canSolve(q: ParsedQuestion): boolean {
  if (q.experiment === null || q.status === "UNSUPPORTED" || q.status === "UNREADABLE") return false;
  const v = closure(q.knowns);
  return q.experiment === "BALL_BOUNCE" ? v.has("DROP_HEIGHT") : v.has("LENGTH");
}

const given = (q: ParsedQuestion, k: Quantity) => [...q.knowns].reverse().find((x) => x.quantity === k)?.value;

export function solveQuestion(q: ParsedQuestion): TextbookSolution | null {
  if (q.experiment === null || !canSolve(q)) return null;
  const v = closure(q.knowns);
  const assumptions: string[] = [];
  if (given(q, "GRAVITY") === undefined && !q.goals.includes("GRAVITY")) assumptions.push(`g = ${num(DEFAULT_G)} m/s² (the question did not give it).`);
  for (const d of v.values()) if (d.how) assumptions.push(d.how);
  const goals = q.goals.filter((g) => missingFor(g, q.knowns, new Set(v.keys())).length === 0);
  const mode = goals.length > 0 && goals.length === q.goals.length ? "MATCHED" : "TUTOR";
  return q.experiment === "BALL_BOUNCE" ? solveBounce(q, v, goals, mode, assumptions) : solvePendulum(q, v, goals, mode, assumptions);
}

function curveOf(window: number, n: number, f: (t: number) => number): Point2D[] {
  return Array.from({ length: n }, (_, i) => {
    const t = (window * i) / (n - 1);
    return { x: t / window, y: f(t) };
  });
}

function solveBounce(q: ParsedQuestion, v: Map<Quantity, Derived>, goals: Goal[], mode: "MATCHED" | "TUTOR", assumptions: string[]): TextbookSolution {
  const h0 = v.get("DROP_HEIGHT")!.value;
  const e = v.get("RESTITUTION")?.value;
  const g = v.get("GRAVITY")!.value;
  const answers: SolvedValue[] = [];
  const extras: SolvedValue[] = [];
  const steps: SolutionStep[] = [];
  const ans = (goal: Goal, s: SolvedValue) => (goals.includes(goal) ? answers : extras).push(s);
  const v0 = Math.sqrt(2 * g * h0);
  const t0 = Math.sqrt((2 * h0) / g);
  ans("IMPACT_SPEED", sv("impactSpeed", "Speed just before the first impact", v0, "m/s"));
  if (goals.includes("IMPACT_SPEED")) steps.push({ title: "Speed at impact", formula: "v = √(2gh₀)", working: `v = √(2 × ${num(g)} × ${num(h0)}) = ${withUnit(v0, "m/s")}` });
  if (e === undefined) {
    const k = new BounceKinematics(h0, 0.0001, g, 2);
    const window = k.impactTimes[0]! * 1.4;
    const impact = [...answers, ...extras].find((s) => s.key === "impactSpeed")!;
    const payload: SocraticPromptPayload = {
      experimentType: "BALL_BOUNCE", misconceptionCode: "MASS_FALL_FALLACY", confidenceScore: q.confidence, headline: HEADLINE,
      observation: `Intuition says a heavier ball falls faster. Nature says every ball dropped from ${withUnit(h0, "m")} reaches the floor at ${impact.display}, whatever its mass.`,
      socraticQuestions: ["How high do you think it will bounce back, and what would that tell you about the floor?"],
      nextStep: "Add the coefficient of restitution or the rebound height to see every bounce.",
      facts: [sv("dropHeight", "h", h0, "m"), impact, ...answers].map(fact), toneRules: [...TONE_RULES],
    };
    return {
      experiment: "BALL_BOUNCE", mode, goals, answers, extras: extras.filter((x) => !answers.some((a) => a.key === x.key)), steps,
      assumptions: [...new Set(assumptions)], curve: curveOf(window, 120, (t) => k.heightAt(t) / h0), idealCurve: [], windowSec: window,
      apexHeights: [h0], diagram: { kind: "bounce", h0, e: null, impactSpeed: v0 }, trap: "MASS_FALL_FALLACY", payload, check: { passed: true, lines: ["Only the fall is known, so there are no bounces to cross-check yet."] },
    };
  }
  if (goals.includes("IMPACT_SPEED")) {
    answers.push(sv("reboundSpeed", "Speed just after the first impact", e * v0, "m/s"));
    steps.push({ title: "Speed after impact", formula: "v₁ = e·v", working: `v₁ = ${num(e)} × ${num(v0)} = ${withUnit(e * v0, "m/s")}` });
  }
  const h1Given = given(q, "REBOUND_HEIGHT");
  ans("RESTITUTION", sv("restitutionE", "Coefficient of restitution e", e, ""));
  if (goals.includes("RESTITUTION")) {
    steps.push(h1Given !== undefined
      ? { title: "Restitution from the two heights", formula: "e = √(h₁ / h₀)", working: `e = √(${num(h1Given)} / ${num(h0)}) = ${num(e)}` }
      : { title: "Restitution", formula: "e is given (or read from the percentage)", working: `e = ${num(e)}` });
  }
  const kept = e * e * 100;
  ans("ENERGY_LOSS", sv("energyLossPct", "Energy lost per bounce", 100 - kept, "%"));
  extras.push(sv("heightRetainedPct", "Height kept per bounce", kept, "%"));
  if (goals.includes("ENERGY_LOSS")) steps.push({ title: "Energy lost per bounce", formula: "loss = (1 − e²) × 100%", working: `loss = (1 − ${num(e)}²) × 100% = ${withUnit(100 - kept, "%")}` });
  const n = Math.trunc(v.get("BOUNCE_COUNT")?.value ?? (goals.includes("HEIGHT_AFTER_BOUNCES") ? 1 : 3));
  if (goals.includes("HEIGHT_AFTER_BOUNCES") && given(q, "BOUNCE_COUNT") === undefined) assumptions.push("The question did not say which bounce, so this is the first bounce (n = 1).");
  const hn = h0 * e ** (2 * n);
  ans("HEIGHT_AFTER_BOUNCES", sv("heightAfterN", `Height after bounce ${n}`, hn, "m"));
  if (goals.includes("HEIGHT_AFTER_BOUNCES")) {
    steps.push({ title: `Height after ${n} bounce${n === 1 ? "" : "s"}`, formula: "hₙ = e²ⁿ · h₀ (each bounce keeps e² of the height)", working: `h${n} = ${num(e)}^${2 * n} × ${num(h0)} = ${withUnit(hn, "m")}` });
  }
  if (e < 1) {
    const dist = (h0 * (1 + e * e)) / (1 - e * e);
    const time = (t0 * (1 + e)) / (1 - e);
    ans("TOTAL_DISTANCE", sv("totalDistance", "Total distance travelled", dist, "m"));
    ans("TOTAL_TIME", sv("totalTime", "Total time until it stops", time, "s"));
    if (goals.includes("TOTAL_DISTANCE")) steps.push({ title: "Total distance", formula: "D = h₀ (1 + e²) / (1 − e²) (geometric series)", working: `D = ${num(h0)} × (1 + ${num(e * e)}) / (1 − ${num(e * e)}) = ${withUnit(dist, "m")}` });
    if (goals.includes("TOTAL_TIME")) steps.push({ title: "Total time", formula: "T = √(2h₀/g) · (1 + e) / (1 − e)", working: `T = ${num(t0)} × (1 + ${num(e)}) / (1 − ${num(e)}) = ${withUnit(time, "s")}` });
  } else if (goals.includes("TOTAL_DISTANCE") || goals.includes("TOTAL_TIME")) {
    assumptions.push("With e = 1 the ball never stops, so the total distance and time are unlimited.");
  }
  const hT = v.get("TARGET_HEIGHT")?.value;
  if (hT !== undefined && e < 1 && hT < h0) {
    const count = Math.max(1, Math.ceil(Math.log(hT / h0) / (2 * Math.log(e)) + 1e-9));
    ans("BOUNCES_TO_HEIGHT", sv("bouncesToHeight", `Bounces until below ${withUnit(hT, "m")}`, count, ""));
    if (goals.includes("BOUNCES_TO_HEIGHT")) steps.push({ title: "Bounces needed", formula: "smallest n with e²ⁿ · h₀ < h", working: `n > ln(${num(hT)} / ${num(h0)}) / (2 ln ${num(e)}) → n = ${num(count)}` });
  }
  const kin = new BounceKinematics(h0, e, g);
  const shown = kin.impactTimes.slice(0, 6);
  const last = shown[shown.length - 1]!;
  const window = last + (shown.length > 1 ? (last - shown[shown.length - 2]!) * 0.6 : t0);
  const ideal = new BounceKinematics(h0, 1, g);
  const apex = Array.from({ length: Math.min(6, Math.max(n, 3)) + 1 }, (_, i) => kin.apexHeight(i));
  const energyFirst = goals.some((x) => x === "RESTITUTION" || x === "ENERGY_LOSS" || x === "IMPACT_SPEED") &&
    !goals.some((x) => x === "HEIGHT_AFTER_BOUNCES" || x === "BOUNCES_TO_HEIGHT");
  const trap: MisconceptionCode = energyFirst ? "ENERGY_CONSERVATION_ASSUMED" : "LINEAR_BOUNCE_DECAY";
  const eV = sv("restitutionE", "e", e, "");
  const keptV = sv("heightRetainedPct", "kept", kept, "%");
  const lostV = sv("energyLossPct", "lost", 100 - kept, "%");
  const hs = apex.slice(0, 3).map((h, i) => sv(`apexHeight${i}`, `h${i}`, h, "m"));
  const speed = sv("impactSpeed", "v", v0, "m/s");
  const [observation, questions] = energyFirst
    ? [
      `Intuition says a good bounce gives back all of its energy. Nature says otherwise: with e = ${eV.display}, the ball keeps ${keptV.display} of its height and ${lostV.display} of the energy leaves at every impact. It hits the floor at ${speed.display}.`,
      ["Where could the missing energy go when the ball squashes against the floor?", "Would a softer floor give a bigger or a smaller e?"],
    ]
    : [
      `Intuition says a ball loses the same amount of height on every bounce. Nature keeps the same fraction instead: with e = ${eV.display}, each bounce keeps ${keptV.display} of the height before it, so ${hs[0]!.display} becomes ${hs[1]!.display}, then ${hs[2]!.display}.`,
      [`If every bounce keeps ${keptV.display} of the last height, do the gaps between bounces grow or shrink?`, "What would the bounces look like if no energy were lost at all?"],
    ];
  const facts = dedupe([eV, keptV, lostV, speed, ...hs, ...answers]).map(fact);
  return {
    experiment: "BALL_BOUNCE", mode, goals, answers, extras: dedupe(extras).filter((x) => !answers.some((a) => a.key === x.key)), steps,
    assumptions: [...new Set(assumptions)], curve: curveOf(window, 240, (t) => kin.heightAt(t) / h0),
    idealCurve: curveOf(window, 240, (t) => ideal.heightAt(t) / h0), windowSec: window, apexHeights: apex, diagram: { kind: "bounce", h0, e, impactSpeed: v0 }, trap,
    payload: {
      experimentType: "BALL_BOUNCE", misconceptionCode: trap, confidenceScore: q.confidence, headline: HEADLINE, observation,
      socraticQuestions: questions as string[],
      nextStep: "Open the Ball bounce lab, drop a real ping-pong ball, and see how close nature comes to these numbers.",
      facts, toneRules: [...TONE_RULES],
    },
    check: checkBounce(h0, e, g),
  };
}

function dedupe(list: SolvedValue[]): SolvedValue[] {
  const seen = new Set<string>();
  return list.filter((s) => (seen.has(s.key) ? false : (seen.add(s.key), true)));
}

function checkBounce(h0: number, e: number, g: number): { passed: boolean; lines: string[] } {
  if (e >= 0.999) return { passed: true, lines: ["Perfectly elastic (e = 1): nothing to cross-check for losses."] };
  const minFall = 0.1 / (2 * e * e);
  const hCheck = Math.min(Math.max(h0, 0.5 * g * minFall * minFall * 1.05), Math.max(h0, 50));
  const kin = new BounceKinematics(hCheck, e, g, 7);
  const all = kin.impactTimes;
  let audible = 1;
  while (audible < all.length && all[audible]! - all[audible - 1]! >= 0.1) audible++;
  const impacts = all.slice(0, audible);
  const audio = impacts.length >= 3 ? impacts : [];
  const until = (audio.length === 0 ? all[all.length - 1]! : impacts[impacts.length - 1]!) + 0.02;
  const ppm = 600 / hCheck;
  const floorY = 700;
  const r = 0.02;
  const fps = 240;
  const trajectory: TrajectorySample[] = Array.from({ length: Math.floor(until * fps) }, (_, i) => ({
    frameIndex: i, tSec: i / fps, xPx: 320, yPx: floorY - (kin.heightAt(i / fps) + r) * ppm,
  }));
  const res = new BouncePhysicsSolver().solve({ impactTimesSec: audio, trajectory, pxPerMeter: ppm, floorYPx: floorY, fps });
  const lines: string[] = [];
  if (hCheck > h0 * 1.001) lines.push(`Replayed from ${withUnit(hCheck, "m")} so the lab microphone can time three bounces (e and g do not depend on the height).`);
  let ok = true;
  if (res.restitutionE === null) {
    ok = false;
    lines.push("The lab solver could not measure e from this motion.");
  } else {
    const good = rel(res.restitutionE, e) <= CHECK_TOLERANCE;
    ok &&= good;
    lines.push(`Lab bounce solver measured e = ${num(res.restitutionE)} from the simulated ${audio.length === 0 ? "camera track" : "bounce timing"} (${good ? "agrees" : "does not agree"}).`);
  }
  if (res.gMeasured !== null) {
    const good = rel(res.gMeasured, g) <= CHECK_TOLERANCE;
    ok &&= good;
    lines.push(`It measured g = ${num(res.gMeasured)} m/s² from the simulated camera track (${good ? "agrees" : "does not agree"}).`);
  }
  return { passed: ok, lines };
}

function solvePendulum(q: ParsedQuestion, v: Map<Quantity, Derived>, goals: Goal[], mode: "MATCHED" | "TUTOR", assumptions: string[]): TextbookSolution {
  const answers: SolvedValue[] = [];
  const extras: SolvedValue[] = [];
  const steps: SolutionStep[] = [];
  const ans = (goal: Goal, s: SolvedValue) => (goals.includes(goal) ? answers : extras).push(s);
  const thetaDeg = v.get("ANGLE_DEG")?.value;
  const factor = thetaDeg !== undefined ? largeAngleFactor((thetaDeg * Math.PI) / 180) : 1;
  const large = thetaDeg !== undefined && thetaDeg > LARGE_ANGLE_DEG;
  let g: number;
  let lengthM: number;
  if (goals.includes("GRAVITY")) {
    const L = given(q, "LENGTH")!;
    const T = given(q, "PERIOD")!;
    const t0g = T / factor;
    g = (4 * Math.PI * Math.PI * L) / (t0g * t0g);
    lengthM = L;
    answers.push(sv("gravity", "Acceleration due to gravity g", g, "m/s²"));
    steps.push({ title: "g from length and period", formula: large ? "g = 4π²L / T₀², with T₀ = T / (1 + θ₀²/16 + …)" : "g = 4π²L / T²", working: `g = 4π² × ${num(L)} / ${num(t0g)}² = ${withUnit(g, "m/s²")}` });
  } else {
    g = v.get("GRAVITY")!.value;
    lengthM = v.get("LENGTH")!.value;
  }
  const t0 = 2 * Math.PI * Math.sqrt(lengthM / g);
  const tTrue = t0 * factor;
  if (goals.includes("LENGTH")) {
    answers.push(sv("length", "Length of the pendulum L", lengthM, "m"));
    steps.push({ title: "Length from the period", formula: "L = gT² / 4π²", working: `L = ${num(g)} × ${num(given(q, "PERIOD")!)}² / 4π² = ${withUnit(lengthM, "m")}` });
  }
  const periodValue = sv("periodIdealSec", "Small-angle period T = 2π√(L/g)", t0, "s");
  const periodAsked = goals.includes("PERIOD") || goals.includes("MASS_EFFECT");
  (periodAsked ? answers : extras).push(periodValue);
  if (periodAsked) steps.push({ title: "Period", formula: "T = 2π√(L/g)", working: `T = 2π × √(${num(lengthM)} / ${num(g)}) = ${withUnit(t0, "s")}` });
  if (large) {
    ans("PERIOD", sv("periodLargeAngleSec", `Period at ${withUnit(thetaDeg!, "°")}`, tTrue, "s"));
    if (goals.includes("PERIOD")) steps.push({ title: "Wide-swing correction", formula: "T ≈ T₀ (1 + θ₀²/16 + 11θ₀⁴/3072 + …), θ₀ in radians", working: `T ≈ ${num(t0)} × ${formatFixed(factor, 4)} = ${withUnit(tTrue, "s")}` });
  }
  ans("FREQUENCY", sv("frequency", "Frequency f = 1/T", 1 / tTrue, "Hz"));
  if (goals.includes("FREQUENCY")) steps.push({ title: "Frequency", formula: "f = 1 / T", working: `f = 1 / ${num(tTrue)} = ${withUnit(1 / tTrue, "Hz")}` });
  if (goals.includes("MASS_EFFECT")) {
    steps.push({ title: "Does mass matter?", formula: "Mass does not appear in T = 2π√(L/g)", working: `Gravity pulls a heavier bob harder, but it is equally harder to speed up, so the period stays ${withUnit(t0, "s")}.` });
  }
  if (thetaDeg !== undefined) {
    const rise = lengthM * (1 - Math.cos((thetaDeg * Math.PI) / 180));
    const vmax = Math.sqrt(2 * g * rise);
    ans("MAX_HEIGHT", sv("riseHeight", "Height the bob rises above the lowest point", rise, "m"));
    ans("MAX_SPEED", sv("maxSpeed", "Speed at the lowest point", vmax, "m/s"));
    if (goals.some((x) => x === "MAX_HEIGHT" || x === "MAX_SPEED" || x === "ENERGY")) {
      steps.push({ title: "Height above the lowest point", formula: "h = L (1 − cos θ₀)", working: `h = ${num(lengthM)} × (1 − cos ${num(thetaDeg)}°) = ${withUnit(rise, "m")}` });
    }
    if (goals.includes("MAX_SPEED")) steps.push({ title: "Speed at the bottom", formula: "½mv² = mgh → v = √(2gh)", working: `v = √(2 × ${num(g)} × ${num(rise)}) = ${withUnit(vmax, "m/s")}` });
    const m = v.get("MASS")?.value;
    if (m !== undefined) {
      const energy = m * g * rise;
      ans("ENERGY", sv("swingEnergy", "Energy of the swing (mgh)", energy, "J"));
      if (goals.includes("ENERGY")) steps.push({ title: "Energy", formula: "E = mgh", working: `E = ${num(m)} × ${num(g)} × ${num(rise)} = ${withUnit(energy, "J")}` });
    }
  }
  const gamma = v.get("DAMPING_GAMMA")?.value;
  const elapsed = v.get("ELAPSED_TIME")?.value;
  if (gamma !== undefined) {
    ans("DAMPING_RATE", sv("dampingGamma", "Damping rate γ", gamma, "1/s"));
    if (goals.includes("DAMPING_RATE")) {
      const th0 = given(q, "ANGLE_DEG");
      const th1 = given(q, "FINAL_ANGLE_DEG");
      const t = given(q, "ELAPSED_TIME");
      steps.push(th0 !== undefined && th1 !== undefined && t !== undefined
        ? { title: "Damping rate", formula: "θ = θ₀ e^(−γt) → γ = ln(θ₀/θ) / t", working: `γ = ln(${num(th0)} / ${num(th1)}) / ${num(t)} = ${withUnit(gamma, "1/s")}` }
        : { title: "Damping rate", formula: "θ = θ₀ e^(−γt)", working: `γ = ${withUnit(gamma, "1/s")}` });
    }
    if (thetaDeg !== undefined && elapsed !== undefined) {
      const later = thetaDeg * Math.exp(-gamma * elapsed);
      ans("AMPLITUDE_AFTER_TIME", sv("amplitudeAfter", `Amplitude after ${withUnit(elapsed, "s")}`, later, "°"));
      if (goals.includes("AMPLITUDE_AFTER_TIME")) steps.push({ title: "Amplitude later", formula: "θ = θ₀ e^(−γt)", working: `θ = ${num(thetaDeg)}° × e^(−${num(gamma)} × ${num(elapsed)}) = ${withUnit(later, "°")}` });
    }
    if (gamma > 0) extras.push(sv("halfLife", "Time for the swing to halve", Math.LN2 / gamma, "s"));
  }
  const simAngle = Math.min(thetaDeg ?? 10, 170);
  if (thetaDeg === undefined) assumptions.push("No release angle was given, so the simulation swings from 10°.");
  const window = Math.min(40, Math.max(2, tTrue * 4));
  const kin = new PendulumKinematics(lengthM, simAngle, g, gamma ?? 0, window);
  const ideal = new PendulumKinematics(lengthM, 1, g, 0, window);
  const th0r = (simAngle * Math.PI) / 180;
  const trap: MisconceptionCode = large ? "LARGE_ANGLE_SHM_BREAKDOWN" : gamma !== undefined && gamma > 0 ? "UNDAMPED_IDEAL_EXPECTATION" : "MASS_FALL_FALLACY";
  const period = sv("periodIdealSec", "T", t0, "s");
  const facts: SolvedValue[] = [period];
  let observation: string;
  let questions: string[];
  if (trap === "LARGE_ANGLE_SHM_BREAKDOWN") {
    const angle = sv("releaseAngleDeg", "θ", thetaDeg!, "°");
    const wide = sv("periodLargeAngleSec", "T", tTrue, "s");
    facts.push(angle, wide);
    observation = `Intuition says the textbook formula always gives the swing time. At ${angle.display} the swing is wide, so nature takes a little longer: ${wide.display} instead of ${period.display}.`;
    questions = ["Why might a wider swing take longer than the small-angle formula says?", "Below what release angle would you trust the simple formula?"];
  } else if (trap === "UNDAMPED_IDEAL_EXPECTATION") {
    const gv = sv("dampingGamma", "γ", gamma!, "1/s");
    facts.push(gv);
    const later = [...answers, ...extras].find((s) => s.key === "amplitudeAfter");
    let decay = "the swing shrinks a little on every pass";
    if (later && thetaDeg !== undefined && elapsed !== undefined) {
      const a = sv("releaseAngleDeg", "θ", thetaDeg, "°");
      const t = sv("elapsedSec", "t", elapsed, "s");
      facts.push(a, t, later);
      decay = `the swing shrinks from ${a.display} to ${later.display} after ${t.display}`;
    }
    observation = `Intuition says a pendulum keeps swinging the same way forever. Nature has air drag: with a damping rate of ${gv.display}, ${decay}, while each swing still takes about ${period.display}.`;
    questions = ["Where does the swing's energy go as the amplitude shrinks?", "Does a smaller swing take noticeably less time, or about the same?"];
  } else {
    observation = `Intuition says a heavier bob should swing faster. Nature says mass never appears in the period: this pendulum takes ${period.display} per swing whatever its mass, because gravity pulls a heavier bob harder but it is also harder to move.`;
    questions = ["If you made the string four times longer, how would the swing time change?", "What would change on the Moon, where gravity is weaker?"];
  }
  return {
    experiment: "DAMPED_PENDULUM", mode, goals, answers, extras: dedupe(extras).filter((x) => !answers.some((a) => a.key === x.key)), steps,
    assumptions: [...new Set(assumptions)],
    curve: curveOf(window, 360, (t) => Math.max(-1, Math.min(1, kin.angleAt(t) / th0r))),
    idealCurve: curveOf(window, 360, (t) => ideal.angleAt(t) / ((1 * Math.PI) / 180)),
    windowSec: window, apexHeights: [],
    diagram: { kind: "pendulum", lengthM, thetaDeg: simAngle, angleGiven: thetaDeg !== undefined, periodSec: tTrue, massKg: v.get("MASS")?.value ?? null, gamma: gamma ?? 0 },
    trap,
    payload: {
      experimentType: "DAMPED_PENDULUM", misconceptionCode: trap, confidenceScore: q.confidence, headline: HEADLINE, observation,
      socraticQuestions: questions,
      nextStep: "Open the Pendulum lab, swing an ID card on a lanyard, and see how close nature comes to these numbers.",
      facts: dedupe([...facts, ...answers]).map(fact), toneRules: [...TONE_RULES],
    },
    check: checkPendulum(lengthM, simAngle, g, gamma ?? 0, tTrue),
  };
}

function checkPendulum(lengthM: number, thetaDeg: number, g: number, gamma: number, tTrue: number): { passed: boolean; lines: string[] } {
  const duration = Math.min(40, Math.max(6, tTrue * 6));
  const kin = new PendulumKinematics(lengthM, thetaDeg, g, gamma, duration);
  const ppm = 600 / lengthM;
  const pivot = { x: 640, y: 80 };
  const r = lengthM * ppm;
  const fps = 120;
  const samples: TrajectorySample[] = Array.from({ length: Math.floor((1 + duration) * fps) }, (_, i) => {
    const t = i / fps;
    const th = t < 1 ? kin.angleAt(0) : kin.angleAt(t - 1);
    return { frameIndex: i, tSec: t, xPx: pivot.x + r * Math.sin(th), yPx: pivot.y + r * Math.cos(th) };
  });
  const res = new PendulumPhysicsSolver().solve({ samples, pivotPx: pivot, pxPerMeter: ppm, lengthM });
  if (res.confidenceScore < 0.5 || res.gMeasured === null) {
    return { passed: false, lines: ["The lab pendulum solver could not follow this motion (it may die out too fast), so the answer is from the formulas only."] };
  }
  const lines: string[] = [];
  const gGood = rel(res.gMeasured, g) <= CHECK_TOLERANCE;
  let ok = gGood;
  lines.push(`Lab pendulum solver measured g = ${num(res.gMeasured)} m/s² from a simulated swing (${gGood ? "agrees" : "does not agree"}).`);
  if (res.periodMeasuredSec !== null) {
    const good = rel(res.periodMeasuredSec, tTrue) <= CHECK_TOLERANCE;
    ok &&= good;
    lines.push(`It timed one swing at ${withUnit(res.periodMeasuredSec, "s")} (${good ? "agrees" : "does not agree"}).`);
  }
  if (gamma > 0 && res.dampingGamma !== null) {
    const good = Math.abs(res.dampingGamma - gamma) <= Math.max(0.05 * gamma, 0.002);
    ok &&= good;
    lines.push(`It measured a damping rate of ${withUnit(res.dampingGamma, "1/s")} (${good ? "agrees" : "does not agree"}).`);
  }
  return { passed: ok, lines };
}

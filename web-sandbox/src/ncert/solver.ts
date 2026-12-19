/**
 * TypeScript port of android/core-physics/.../ncert/NcertSolver.kt + NcertScenes.kt. Same formulas,
 * same step text, same scenes: the parity tests compare both against fixtures/ncert_questions.json and
 * against scene digests the Kotlin tests write to src/data/ncert_golden.json.
 */
import type { AnimationSceneSpec, AnswerValue, DiagramType, ExtractedProblemSpec, NcertTopic, SolutionStepSpec, SolveOutcome, VerifiedSolution } from "./types";
import { SceneBuilder, bs, num, vs, withUnit } from "./scene";

class NeedsMore extends Error {}
const n = num;
const rel = (a: number, b: number) => (a === b ? 0 : Math.abs(a - b) / Math.max(Math.abs(b), 1e-12));
const sign = (x: number) => (x > 0 ? 1 : x < 0 ? -1 : 0);
const rad = (d: number) => (d * Math.PI) / 180;
const MORE = " Please check the numbers or crop the equation and retake the photo.";

export function symbolsFor(topic: NcertTopic): string[] {
  switch (topic) {
    case "KINEMATICS_1D": return ["u", "v", "a", "t", "s"];
    case "FREE_FALL": return ["u", "v", "t", "h", "g"];
    case "PROJECTILE": return ["u", "theta", "h0", "g"];
    case "SHM_PENDULUM": return ["L", "T", "g", "theta0"];
    case "WORK_ENERGY": return ["m", "v", "h", "F", "d", "theta", "t", "KE", "W", "g"];
    case "CIRCULAR_MOTION": return ["r", "v", "T", "f", "omega", "rpm", "m"];
    case "OPTICS_MIRROR": case "OPTICS_LENS": return ["u", "v", "f", "R", "ho"];
    case "VECTORS": return ["A", "B", "angle"];
  }
}

export function defaultDiagram(topic: NcertTopic): DiagramType {
  switch (topic) {
    case "KINEMATICS_1D": return "MOTION_LINE";
    case "FREE_FALL": return "FREE_FALL";
    case "PROJECTILE": return "PROJECTILE_ARC";
    case "SHM_PENDULUM": return "PENDULUM";
    case "WORK_ENERGY": return "ENERGY_SLIDE";
    case "CIRCULAR_MOTION": return "CIRCLE";
    case "OPTICS_MIRROR": case "OPTICS_LENS": return "RAY_DIAGRAM";
    case "VECTORS": return "VECTOR_TRIANGLE";
  }
}

class Worked {
  givens: AnswerValue[] = [];
  results = new Map<string, AnswerValue>();
  steps: SolutionStepSpec[] = [];
  assumptions: string[] = [];
  constructor(readonly topic: NcertTopic, readonly spec: ExtractedProblemSpec) {}
  given(key: string, label: string, v: number, unit: string) { this.givens.push({ key, label, value: v, unit, display: withUnit(v, unit) }); }
  result(key: string, label: string, v: number, unit: string) { this.results.set(key, { key, label, value: v, unit, display: withUnit(v, unit) }); }
  step(title: string, formula: string, working: string) { this.steps.push({ title, formula, working }); }
  finish(check: boolean, scene: (steps: SolutionStepSpec[], answer: string) => AnimationSceneSpec, wanted: string[] = this.spec.unknowns): SolveOutcome {
    const chosen = wanted.length === 0 ? [...this.results.values()] : wanted.map((w) => {
      const r = this.results.get(w);
      if (!r) throw new NeedsMore(`I could not work out ${w} from the numbers I read.${MORE}`);
      return r;
    });
    if (chosen.length === 0) throw new NeedsMore("I could not tell what the question asks for. Please crop the question line and retake the photo.");
    const finalAnswer = chosen.map((a) => `${a.key} = ${a.display}`).join("; ");
    const solution: VerifiedSolution = {
      topic: this.topic, givens: this.givens, answers: chosen, steps: [...this.steps], finalAnswer, units: chosen[0]?.unit ?? "",
      solverCheckPassed: check, assumptions: [...this.assumptions], disagreements: [],
    };
    return { kind: "solved", solution, scene: scene(this.steps, finalAnswer) };
  }
}

export function solveSpec(spec: ExtractedProblemSpec): SolveOutcome {
  const bad = spec.givens.find((g) => !Number.isFinite(g.value));
  if (bad) return { kind: "unsolvable", message: `The value for ${bad.name} could not be read as a number. Please crop the numbers and retake the photo.` };
  const known: Record<string, number> = {};
  spec.givens.forEach((g) => { known[g.name] = g.value; });
  try {
    switch (spec.topic) {
      case "KINEMATICS_1D": return kinematics(spec, known, false);
      case "FREE_FALL": return kinematics(spec, known, true);
      case "PROJECTILE": return projectile(spec, known);
      case "SHM_PENDULUM": return pendulum(spec, known);
      case "WORK_ENERGY": return workEnergy(spec, known);
      case "CIRCULAR_MOTION": return circular(spec, known);
      case "OPTICS_MIRROR": return optics(spec, known, false);
      case "OPTICS_LENS": return optics(spec, known, true);
      case "VECTORS": return vectors(spec, known);
    }
  } catch (e) {
    if (e instanceof NeedsMore) return { kind: "unsolvable", message: e.message };
    throw e;
  }
}

function need(k: Record<string, number>, ...keys: string[]) {
  const missing = keys.filter((x) => !(x in k));
  if (missing.length) throw new NeedsMore(`I need ${missing.join(" and ")} to solve this.${MORE}`);
}

// ---------------------------------------------------------------- kinematics

type K = Record<string, number | undefined>;
/** Solved SUVAT values; the five named symbols are always present once the solver has run. */
interface Known { u: number; v: number; a: number; t: number; s: number; [key: string]: number }
const at = <T,>(xs: readonly T[], i: number): T => xs[i] as T;
interface Rule { target: string; needs: string[]; formula: string; compute: (k: Known) => number | null }
const sq = (x: number) => x * x;
const RULES: Rule[] = [
  { target: "v", needs: ["u", "a", "t"], formula: "v = u + at", compute: (k) => k.u + k.a * k.t },
  { target: "u", needs: ["v", "a", "t"], formula: "u = v − at", compute: (k) => k.v - k.a * k.t },
  { target: "a", needs: ["u", "v", "t"], formula: "a = (v − u) / t", compute: (k) => (k.t !== 0 ? (k.v - k.u) / k.t : null) },
  { target: "t", needs: ["u", "v", "a"], formula: "t = (v − u) / a", compute: (k) => (k.a !== 0 ? (k.v - k.u) / k.a : null) },
  { target: "s", needs: ["u", "v", "t"], formula: "s = (u + v) t / 2", compute: (k) => ((k.u + k.v) * k.t) / 2 },
  { target: "t", needs: ["u", "v", "s"], formula: "t = 2s / (u + v)", compute: (k) => (k.u + k.v !== 0 ? (2 * k.s) / (k.u + k.v) : null) },
  { target: "u", needs: ["v", "s", "t"], formula: "u = 2s/t − v", compute: (k) => (k.t !== 0 ? (2 * k.s) / k.t - k.v : null) },
  { target: "v", needs: ["u", "s", "t"], formula: "v = 2s/t − u", compute: (k) => (k.t !== 0 ? (2 * k.s) / k.t - k.u : null) },
  { target: "s", needs: ["u", "a", "t"], formula: "s = ut + ½at²", compute: (k) => k.u * k.t + 0.5 * k.a * sq(k.t) },
  { target: "a", needs: ["u", "s", "t"], formula: "a = 2(s − ut) / t²", compute: (k) => (k.t !== 0 ? (2 * (k.s - k.u * k.t)) / (k.t * k.t) : null) },
  { target: "u", needs: ["a", "s", "t"], formula: "u = s/t − ½at", compute: (k) => (k.t !== 0 ? k.s / k.t - 0.5 * k.a * k.t : null) },
  { target: "s", needs: ["v", "a", "t"], formula: "s = vt − ½at²", compute: (k) => k.v * k.t - 0.5 * k.a * sq(k.t) },
  { target: "s", needs: ["u", "v", "a"], formula: "s = (v² − u²) / 2a", compute: (k) => (k.a !== 0 ? (sq(k.v) - sq(k.u)) / (2 * k.a) : null) },
  { target: "a", needs: ["u", "v", "s"], formula: "a = (v² − u²) / 2s", compute: (k) => (k.s !== 0 ? (sq(k.v) - sq(k.u)) / (2 * k.s) : null) },
  {
    target: "t", needs: ["u", "a", "s"], formula: "s = ut + ½at²  (smallest positive t)",
    compute: (k) => {
      const { u, a, s } = k;
      if (a === 0) return u !== 0 && s / u > 0 ? s / u : null;
      const disc = u * u + 2 * a * s;
      if (disc < 0) return null;
      const roots = [(-u - Math.sqrt(disc)) / a, (-u + Math.sqrt(disc)) / a].filter((r) => r > 1e-12);
      return roots.length ? Math.min(...roots) : null;
    },
  },
  {
    target: "v", needs: ["u", "a", "s"], formula: "v² = u² + 2as",
    compute: (k) => {
      const { u, a, s } = k;
      const q = u * u + 2 * a * s;
      if (q < 0) return null;
      const turned = a * u < 0 && Math.abs(s) > Math.abs((u * u) / (2 * a));
      const dir = u !== 0 ? sign(u) : sign(a);
      return (turned ? -dir : dir) * Math.sqrt(q);
    },
  },
  {
    target: "u", needs: ["v", "a", "s"], formula: "u² = v² − 2as",
    compute: (k) => {
      const q = k.v * k.v - 2 * k.a * k.s;
      return q < 0 ? null : (k.v !== 0 ? sign(k.v) : 1) * Math.sqrt(q);
    },
  },
];

function integrate(u: number, a: number, t: number): [number, number] {
  const steps = 20000, dt = t / steps;
  let x = 0, v = u;
  for (let i = 0; i < steps; i++) { x += v * dt + 0.5 * a * dt * dt; v += a * dt; }
  return [x, v];
}

function kinematics(spec: ExtractedProblemSpec, input: K, free: boolean): SolveOutcome {
  const g = input.g ?? 9.8;
  const sym: Record<string, string> = free ? { s: "h", a: "g" } : { s: "s", a: "a" };
  const k: Record<string, number> = {};
  for (const key of ["u", "v", "a", "t", "s"]) {
    const src = free ? (key === "s" ? "h" : key === "a" ? "g" : key) : key;
    const v = input[src];
    if (v !== undefined) k[key] = v;
  }
  const w = new Worked(spec.topic, spec);
  if (free) {
    if (!("u" in k)) { k.u = 0; w.assumptions.push("Dropped from rest: u = 0."); }
    k.a = g;
    if (input.g === undefined) w.assumptions.push("g = 9.8 m/s² (NCERT value).");
    w.assumptions.push("Downward is positive; air resistance ignored.");
  }
  if (Object.keys(k).length < 3) throw new NeedsMore(`I need three of u, v, a, t and s to solve this.${MORE}`);
  const unitOf: Record<string, string> = { u: "m/s", v: "m/s", a: "m/s²", t: "s", s: "m" };
  const label: Record<string, string> = { u: "Initial speed u", v: "Final speed v", a: free ? "Acceleration g" : "Acceleration a", t: "Time t", s: free ? "Height h" : "Displacement s" };
  Object.entries(k).forEach(([key, v]) => w.given(sym[key] ?? key, label[key] ?? key, v, unitOf[key] ?? ""));
  const solved: Record<string, number> = { ...k };
  let progress = true, guard = 0;
  while (progress && Object.keys(solved).length < 5 && guard++ < 10) {
    progress = false;
    for (const target of ["t", "v", "u", "a", "s"]) {
      if (target in solved) continue;
      const rule = RULES.find((r) => r.target === target && r.needs.every((x) => x in solved));
      if (!rule) continue;
      const value = rule.compute(solved as Known);
      if (value === null) continue;
      solved[target] = value;
      const shown = sym[target] ?? target;
      const args = rule.needs.map((nm) => `${sym[nm] ?? nm} = ${n(solved[nm] ?? NaN)}`).join(", ");
      const formula = free ? rule.formula.replace(/\ba\b/g, "g").replace(/\bs\b/g, "h") : rule.formula;
      w.step(`Find ${shown}`, formula, `${args} → ${shown} = ${n(value)} ${unitOf[target] ?? ""}`);
      w.result(shown, label[target] ?? target, value, unitOf[target] ?? "");
      progress = true;
    }
  }
  if (Object.keys(solved).length < 5) throw new NeedsMore("These numbers do not give a real solution (for example the object never reaches that point). Please check them and retake the photo.");
  const done = solved as Known; // all five symbols are present (checked above)
  const { u, a, t } = done;
  if (t <= 0) throw new NeedsMore("The time came out zero or negative, so these numbers do not describe a forward motion. Please check them and retake the photo.");
  const [pos, vel] = integrate(u, a, t);
  const ok = rel(pos, done.s) < 0.005 + 1e-9 && Math.abs(vel - done.v) <= 0.005 * Math.max(Math.abs(vel), 1.0);
  const wanted = spec.unknowns.length ? spec.unknowns : ["u", "v", "a", "t", "s"].filter((x) => !(x in k)).map((x) => sym[x] ?? x);
  return w.finish(ok, (steps, answer) => {
    const dur = Math.trunc(Math.min(Math.max(Math.abs(t) * 1000, 3000), 7000));
    return free ? fallScene(done, g, dur, steps, answer) : lineScene(done, dur, steps, answer);
  }, wanted);
}

// ---------------------------------------------------------------- projectile

function projectile(spec: ExtractedProblemSpec, k: K): SolveOutcome {
  need(k as Record<string, number>, "u");
  const w = new Worked(spec.topic, spec);
  const u = k.u!, th = k.theta ?? 0, h0 = k.h0 ?? 0, g = k.g ?? 9.8;
  if (u <= 0 || g <= 0 || h0 < 0 || th < -90 || th > 90) throw new NeedsMore("Those values do not describe a projectile (speed must be positive, angle between −90° and 90°). Please check them.");
  if (k.theta === undefined) w.assumptions.push("Launched horizontally (θ = 0°).");
  if (k.g === undefined) w.assumptions.push("g = 9.8 m/s² (NCERT value).");
  w.assumptions.push("Air resistance ignored; flat ground.");
  w.given("u", "Launch speed u", u, "m/s"); w.given("theta", "Angle θ", th, "°");
  if (h0 > 0) w.given("h0", "Launch height h₀", h0, "m");
  const r = rad(th);
  const ux = u * Math.cos(r), uy = u * Math.sin(r);
  w.step("Split the velocity", "uₓ = u cosθ,  u_y = u sinθ", `uₓ = ${n(u)} × cos ${n(th)}° = ${n(ux)} m/s;  u_y = ${n(uy)} m/s`);
  const tf = (uy + Math.sqrt(uy * uy + 2 * g * h0)) / g;
  w.step("Time of flight", h0 > 0 ? "T = (u_y + √(u_y² + 2gh₀)) / g" : "T = 2u sinθ / g", `T = ${n(tf)} s`);
  const range = ux * tf;
  w.step("Range", "R = uₓ T", `R = ${n(ux)} × ${n(tf)} = ${n(range)} m`);
  const hmax = h0 + (uy > 0 ? (uy * uy) / (2 * g) : 0);
  w.step("Greatest height", "H = h₀ + u_y² / 2g", `H = ${n(hmax)} m`);
  w.result("T", "Time of flight T", tf, "s"); w.result("R", "Range R", range, "m"); w.result("H", "Maximum height H", hmax, "m");
  const dt = tf / 200000;
  let x = 0, y = h0, vy = uy, tt = 0, yMax = h0;
  while (y >= 0 && tt < tf * 1.5) { vy -= g * dt; y += vy * dt; x += ux * dt; tt += dt; yMax = Math.max(yMax, y); }
  const ok = rel(tt, tf) < 0.005 && rel(x, range) < 0.005 && Math.abs(yMax - hmax) <= 0.005 * Math.max(hmax, 1e-3);
  return w.finish(ok, (steps, answer) => projectileScene(u, th, h0, g, tf, steps, answer));
}

// ---------------------------------------------------------------- pendulum

function pendulum(spec: ExtractedProblemSpec, k: K): SolveOutcome {
  const w = new Worked(spec.topic, spec);
  const g = k.g ?? 9.8;
  if (k.g === undefined) w.assumptions.push("g = 9.8 m/s² (NCERT value).");
  w.assumptions.push("Small-angle swings: T = 2π√(L/g).");
  let len = k.L, per = k.T;
  if (len !== undefined) w.given("L", "Length L", len, "m");
  if (per !== undefined) w.given("T", "Period T", per, "s");
  if (len === undefined && per === undefined) throw new NeedsMore("I need the length L or the period T of the pendulum. Please crop the numbers and retake the photo.");
  let gOut = g;
  if (len !== undefined && per !== undefined && k.g === undefined) {
    gOut = (4 * Math.PI * Math.PI * len) / (per * per);
    w.step("Find g", "g = 4π²L / T²", `g = 4π² × ${n(len)} / ${n(per)}² = ${n(gOut)} m/s²`);
    w.result("g", "Gravity g", gOut, "m/s²");
  } else if (per === undefined) {
    per = 2 * Math.PI * Math.sqrt(len! / g);
    w.step("Find T", "T = 2π√(L/g)", `T = 2π × √(${n(len!)} / ${n(g)}) = ${n(per)} s`);
  } else if (len === undefined) {
    len = (g * per * per) / (4 * Math.PI * Math.PI);
    w.step("Find L", "L = gT² / 4π²", `L = ${n(g)} × ${n(per)}² / 4π² = ${n(len)} m`);
    w.result("L", "Length L", len, "m");
  }
  const period = per ?? 2 * Math.PI * Math.sqrt(len! / gOut);
  const length = len ?? (gOut * period * period) / (4 * Math.PI * Math.PI);
  w.result("T", "Period T", period, "s");
  const omega = (2 * Math.PI) / period;
  w.step("Frequency", "f = 1 / T,  ω = 2π / T", `f = 1 / ${n(period)} = ${n(1 / period)} Hz;  ω = ${n(omega)} rad/s`);
  w.result("f", "Frequency f", 1 / period, "Hz"); w.result("omega", "Angular frequency ω", omega, "rad/s");
  const th0 = k.theta0;
  if (th0 !== undefined && th0 > 0 && th0 < 90) {
    w.given("theta0", "Amplitude θ₀", th0, "°");
    const vmax = Math.sqrt(2 * gOut * length * (1 - Math.cos(rad(th0))));
    w.step("Speed at the lowest point", "v = √(2gL(1 − cosθ₀))", `v = √(2 × ${n(gOut)} × ${n(length)} × (1 − cos ${n(th0)}°)) = ${n(vmax)} m/s`);
    w.result("vmax", "Speed at the lowest point", vmax, "m/s");
  }
  const dt = period / 200000;
  let x = 1, v = 0, tt = 0, crossings = 0, prev = x;
  while (crossings < 1 && tt < period * 3) {
    v -= (gOut / length) * x * dt; x += v * dt; tt += dt;
    if ((prev > 0 && x <= 0) || (prev < 0 && x >= 0)) crossings++;
    prev = x;
  }
  const ok = rel(tt * 4, period) < 0.005;
  const th = th0 !== undefined && th0 > 0 && th0 < 90 ? th0 : 10;
  if (th0 === undefined || th0 <= 0 || th0 >= 90) w.assumptions.push("Animation uses a 10° swing; the period does not depend on it for small angles.");
  return w.finish(ok, (steps, answer) => pendulumScene(length, th, period, steps, answer));
}

// ---------------------------------------------------------------- work, energy, power

function workEnergy(spec: ExtractedProblemSpec, k: K): SolveOutcome {
  const w = new Worked(spec.topic, spec);
  const g = k.g ?? 9.8, m = k.m;
  if (k.g === undefined) w.assumptions.push("g = 9.8 m/s² (NCERT value).");
  if (k.m !== undefined) w.given("m", "Mass m", k.m, "kg");
  if (k.v !== undefined) w.given("v", "Speed v", k.v, "m/s");
  if (k.h !== undefined) w.given("h", "Height h", k.h, "m");
  if (k.F !== undefined) w.given("F", "Force F", k.F, "N");
  if (k.d !== undefined) w.given("d", "Distance d", k.d, "m");
  if (k.t !== undefined) w.given("t", "Time t", k.t, "s");
  if (k.W !== undefined) w.given("W", "Work W", k.W, "J");
  if (k.KE !== undefined) w.given("KE", "Kinetic energy", k.KE, "J");
  let work = k.W;
  if (work === undefined && k.F !== undefined && k.d !== undefined) {
    const th = k.theta ?? 0;
    work = k.F * k.d * Math.cos(rad(th));
    w.step("Work done", "W = F d cosθ", `W = ${n(k.F)} × ${n(k.d)} × cos ${n(th)}° = ${n(work)} J`);
    w.result("W", "Work done W", work, "J");
  }
  let ke = k.KE;
  if (ke === undefined && m !== undefined && k.v !== undefined) {
    ke = 0.5 * m * k.v * k.v;
    w.step("Kinetic energy", "KE = ½ m v²", `KE = ½ × ${n(m)} × ${n(k.v)}² = ${n(ke)} J`);
    w.result("KE", "Kinetic energy", ke, "J");
  }
  if (m !== undefined && k.h !== undefined) {
    const pe = m * g * k.h;
    w.step("Potential energy", "PE = m g h", `PE = ${n(m)} × ${n(g)} × ${n(k.h)} = ${n(pe)} J`);
    w.result("PE", "Potential energy", pe, "J");
  }
  let speed = k.v;
  if (speed === undefined) {
    if (ke !== undefined && m !== undefined) { speed = Math.sqrt((2 * ke) / m); w.step("Speed from energy", "v = √(2 KE / m)", `v = √(2 × ${n(ke)} / ${n(m)}) = ${n(speed)} m/s`); }
    else if (k.h !== undefined) { speed = Math.sqrt(2 * g * k.h); w.step("Speed after falling h", "v = √(2 g h)", `v = √(2 × ${n(g)} × ${n(k.h)}) = ${n(speed)} m/s`); }
    else if (work !== undefined && m !== undefined && work >= 0) { speed = Math.sqrt((2 * work) / m); w.step("Work–energy theorem (from rest)", "v = √(2W / m)", `v = √(2 × ${n(work)} / ${n(m)}) = ${n(speed)} m/s`); }
    if (speed !== undefined) w.result("v", "Speed v", speed, "m/s");
  }
  if (k.h === undefined && k.v !== undefined && k.KE === undefined && m === undefined) {
    const hh = (k.v * k.v) / (2 * g);
    w.step("Height reached", "h = v² / 2g", `h = ${n(k.v)}² / (2 × ${n(g)}) = ${n(hh)} m`);
    w.result("h", "Height h", hh, "m");
  }
  if (work !== undefined && k.t !== undefined && k.t > 0) {
    const p = work / k.t;
    w.step("Power", "P = W / t", `P = ${n(work)} / ${n(k.t)} = ${n(p)} W`);
    w.result("P", "Power P", p, "W");
  } else if (k.F !== undefined && speed !== undefined) {
    const p = k.F * speed;
    w.step("Power", "P = F v", `P = ${n(k.F)} × ${n(speed)} = ${n(p)} W`);
    w.result("P", "Power P", p, "W");
  }
  if (w.results.size === 0) throw new NeedsMore(`I could not find enough values for work, energy or power.${MORE}`);
  const ok = [...w.results.values()].every((r) => {
    switch (r.key) {
      case "KE": return speed === undefined || m === undefined || rel(r.value, 0.5 * m * speed * speed) < 0.005;
      case "PE": return m === undefined || k.h === undefined || rel(r.value, m * g * k.h) < 0.005;
      case "v": return k.h === undefined || rel((r.value * r.value) / (2 * g), k.h) < 0.005 || ke !== undefined;
      case "W": return k.F === undefined || k.d === undefined || rel(r.value, k.F * k.d * Math.cos(rad(k.theta ?? 0))) < 0.005;
      default: return true;
    }
  });
  const mode = k.h !== undefined ? 0 : k.F !== undefined && k.d !== undefined ? 1 : 2;
  return w.finish(ok, (steps, answer) => energyScene(mode, k, speed, work, steps, answer));
}

// ---------------------------------------------------------------- circular motion

function circular(spec: ExtractedProblemSpec, k: K): SolveOutcome {
  const w = new Worked(spec.topic, spec);
  let r = k.r, v = k.v, per = k.T, f = k.f, om = k.omega;
  const m = k.m;
  if (k.rpm !== undefined) { f = f ?? k.rpm / 60; w.step("Convert rpm", "f = rpm / 60", `f = ${n(k.rpm)} / 60 = ${n(k.rpm / 60)} Hz`); }
  if (r !== undefined) w.given("r", "Radius r", r, "m");
  if (v !== undefined) w.given("v", "Speed v", v, "m/s");
  if (per !== undefined) w.given("T", "Period T", per, "s");
  if (f !== undefined) w.given("f", "Frequency f", f, "Hz");
  if (om !== undefined) w.given("omega", "Angular speed ω", om, "rad/s");
  if (m !== undefined) w.given("m", "Mass m", m, "kg");
  if (per === undefined) per = f !== undefined ? 1 / f : om !== undefined ? (2 * Math.PI) / om : undefined;
  if (om === undefined) om = per !== undefined ? (2 * Math.PI) / per : v !== undefined && r !== undefined ? v / r : undefined;
  if (per === undefined && om !== undefined) per = (2 * Math.PI) / om;
  if (f === undefined && per !== undefined) f = 1 / per;
  if (v === undefined && om !== undefined && r !== undefined) { v = om * r; w.step("Speed", "v = ω r", `v = ${n(om)} × ${n(r)} = ${n(v)} m/s`); w.result("v", "Speed v", v, "m/s"); }
  if (r === undefined && v !== undefined && om !== undefined) { r = v / om; w.step("Radius", "r = v / ω", `r = ${n(v)} / ${n(om)} = ${n(r)} m`); w.result("r", "Radius r", r, "m"); }
  if (r === undefined || v === undefined || om === undefined) throw new NeedsMore("I need the radius and one of speed, period, frequency or angular speed. Please crop the numbers and retake the photo.");
  w.step("Angular speed", "ω = 2π / T = 2π f = v / r", `ω = ${n(om)} rad/s`);
  w.result("omega", "Angular speed ω", om, "rad/s");
  if (per !== undefined) w.result("T", "Period T", per, "s");
  if (f !== undefined) w.result("f", "Frequency f", f, "Hz");
  const ac = (v * v) / r;
  w.step("Centripetal acceleration", "aₙ = v² / r = ω² r", `aₙ = ${n(v)}² / ${n(r)} = ${n(ac)} m/s²`);
  w.result("ac", "Centripetal acceleration", ac, "m/s²");
  if (m !== undefined) {
    const fc = m * ac;
    w.step("Centripetal force", "F = m v² / r", `F = ${n(m)} × ${n(ac)} = ${n(fc)} N`);
    w.result("Fc", "Centripetal force", fc, "N");
  }
  const ok = rel(om * om * r, ac) < 0.005 && (per === undefined || rel((2 * Math.PI * r) / per, v) < 0.005 || (k.v !== undefined && rel((2 * Math.PI * r) / per, v) < 0.02));
  const period = per ?? (2 * Math.PI) / om;
  const [rr, vv, oo] = [r, v, om];
  return w.finish(ok, (steps, answer) => circleScene(rr, vv, oo, period, steps, answer));
}

// ---------------------------------------------------------------- optics

function optics(spec: ExtractedProblemSpec, k: K, lens: boolean): SolveOutcome {
  const w = new Worked(spec.topic, spec);
  const unit = spec.givens.find((g) => g.name === "u")?.unit?.trim() || "cm";
  let u = k.u, v = k.v, f = k.f;
  if (f === undefined && k.R !== undefined && !lens) { f = k.R / 2; w.step("Focal length", "f = R / 2", `f = ${n(k.R)} / 2 = ${n(f)} ${unit}`); }
  if (u !== undefined) w.given("u", "Object distance u", u, unit);
  if (v !== undefined) w.given("v", "Image distance v", v, unit);
  if (f !== undefined) w.given("f", "Focal length f", f, unit);
  if (k.ho !== undefined) w.given("ho", "Object height", k.ho, unit);
  w.assumptions.push(`Cartesian sign convention: distances measured from the ${lens ? "lens" : "mirror"} pole, light travelling left to right.`);
  const formula = lens ? "1/v − 1/u = 1/f" : "1/v + 1/u = 1/f";
  if (v === undefined && u !== undefined && f !== undefined) {
    if (u === 0 || f === 0) throw new NeedsMore("The object distance or focal length is zero, which has no image. Please check the numbers.");
    const vv = lens ? 1 / (1 / f + 1 / u) : 1 / (1 / f - 1 / u);
    if (!Number.isFinite(vv)) throw new NeedsMore("The object is at the focus, so the image forms at infinity. Please check the numbers.");
    v = vv;
    w.step("Image distance", formula, lens ? `1/v = 1/${n(f)} + 1/${n(u)} → v = ${n(v)} ${unit}` : `1/v = 1/${n(f)} − 1/${n(u)} → v = ${n(v)} ${unit}`);
    w.result("v", "Image distance v", v, unit);
  } else if (u === undefined && v !== undefined && f !== undefined) {
    u = lens ? 1 / (1 / v - 1 / f) : 1 / (1 / f - 1 / v);
    w.step("Object distance", formula, `u = ${n(u)} ${unit}`); w.result("u", "Object distance u", u, unit);
  } else if (f === undefined && u !== undefined && v !== undefined) {
    f = lens ? 1 / (1 / v - 1 / u) : 1 / (1 / v + 1 / u);
    w.step("Focal length", formula, `f = ${n(f)} ${unit}`); w.result("f", "Focal length f", f, unit);
  }
  if (u === undefined || v === undefined || f === undefined) throw new NeedsMore("I need two of the object distance, image distance and focal length. Please crop the numbers and retake the photo.");
  const m = lens ? v / u : -v / u;
  w.step("Magnification", lens ? "m = v / u" : "m = −v / u", `m = ${n(m)}  (${m < 0 ? "inverted" : "erect"}, ${Math.abs(m) > 1 ? "enlarged" : Math.abs(m) < 1 ? "diminished" : "same size"})`);
  w.result("m", "Magnification m", m, "");
  const ho = k.ho;
  if (ho !== undefined) { const hi = m * ho; w.step("Image height", "hᵢ = m hₒ", `hᵢ = ${n(m)} × ${n(ho)} = ${n(hi)} ${unit}`); w.result("hi", "Image height hᵢ", hi, unit); }
  const residual = lens ? 1 / v - 1 / u - 1 / f : 1 / v + 1 / u - 1 / f;
  const ok = Math.abs(residual) <= 0.005 * Math.max(Math.abs(1 / f), 1e-9);
  const [uu, vv, ff] = [u, v, f];
  return w.finish(ok, (steps, answer) => raysScene(lens, uu, vv, ff, ho ?? Math.abs(uu) * 0.15, steps, answer));
}

// ---------------------------------------------------------------- vectors

function vectors(spec: ExtractedProblemSpec, k: K): SolveOutcome {
  need(k as Record<string, number>, "A", "B");
  const w = new Worked(spec.topic, spec);
  const a = k.A!, b = k.B!, ang = k.angle ?? 90;
  if (k.angle === undefined) w.assumptions.push("The two vectors are at right angles (90°).");
  if (a < 0 || b < 0) throw new NeedsMore("Vector magnitudes cannot be negative. Please check the numbers.");
  w.given("A", "Vector A", a, ""); w.given("B", "Vector B", b, ""); w.given("angle", "Angle between them", ang, "°");
  const c = Math.cos(rad(ang)), s = Math.sin(rad(ang));
  const rr = Math.sqrt(a * a + b * b + 2 * a * b * c);
  w.step("Magnitude of the resultant", "R = √(A² + B² + 2AB cosθ)", `R = √(${n(a)}² + ${n(b)}² + 2 × ${n(a)} × ${n(b)} × cos ${n(ang)}°) = ${n(rr)}`);
  const alpha = (Math.atan2(b * s, a + b * c) * 180) / Math.PI;
  w.step("Direction from A", "tan α = B sinθ / (A + B cosθ)", `α = ${n(alpha)}°`);
  w.result("R", "Resultant R", rr, ""); w.result("alpha", "Angle from A", alpha, "°");
  const ok = rel(Math.hypot(a + b * c, b * s), rr) < 0.005;
  return w.finish(ok, (steps, answer) => vectorScene(a, b, ang, steps, answer));
}

// ================================================================ scenes (mirror NcertScenes.kt)

const clamp = (x: number, lo: number, hi: number) => Math.min(Math.max(x, lo), hi);

function lineScene(k: Known, durMs: number, steps: SolutionStepSpec[], answer: string) {
  const { u, a, t, s } = k;
  const b = new SceneBuilder("MOTION_LINE", durMs);
  b.bodies.push({ id: "body", label: "object", trail: true });
  const lo = Math.min(0, s), hi = Math.max(0, s);
  b.shape({ kind: "LINE", x: lo - Math.abs(s) * 0.1 - 1, y: 0, x2: hi + Math.abs(s) * 0.1 + 1, y2: 0, label: "ground" });
  b.shape({ kind: "POINT", x: 0, y: 0, label: "start" });
  b.labels.push({ text: "start", x: 0, y: 0, fromMs: 0, toMs: durMs });
  b.labels.push({ text: `s = ${withUnit(s, "m")}`, x: s, y: 0, fromMs: Math.trunc(durMs * 0.9), toMs: durMs });
  return b.build(steps, answer, (f) => {
    const tau = f * t;
    const x = u * tau + 0.5 * a * tau * tau;
    const v = u + a * tau;
    return [[bs("body", x, 0)], [vs("v", "VELOCITY", "v", x, 0, v, 0), vs("a", "ACCELERATION", "a", x, 0, a, 0)]];
  });
}

function fallScene(k: Known, g: number, durMs: number, steps: SolutionStepSpec[], answer: string) {
  const { u, t, s: h } = k;
  const b = new SceneBuilder("FREE_FALL", durMs);
  b.bodies.push({ id: "ball", label: "object", trail: true });
  b.shape({ kind: "LINE", x: -h * 0.5 - 1, y: 0, x2: h * 0.5 + 1, y2: 0, label: "ground" });
  b.labels.push({ text: `h = ${withUnit(h, "m")}`, x: 0, y: h, fromMs: 0, toMs: durMs });
  return b.build(steps, answer, (f) => {
    const tau = f * t;
    const y = h - (u * tau + 0.5 * g * tau * tau);
    const v = u + g * tau;
    return [[bs("ball", 0, y)], [vs("v", "VELOCITY", "v", 0, y, 0, -v), vs("g", "ACCELERATION", "g", h * 0.08, y, 0, -g)]];
  });
}

function projectileScene(u: number, thDeg: number, h0: number, g: number, tf: number, steps: SolutionStepSpec[], answer: string) {
  const r = rad(thDeg), ux = u * Math.cos(r), uy = u * Math.sin(r);
  const range = ux * tf;
  const tApex = uy > 0 ? uy / g : 0;
  const hMax = h0 + (uy > 0 ? (uy * uy) / (2 * g) : 0);
  const dur = Math.trunc(clamp(tf * 1000, 3500, 7000));
  const b = new SceneBuilder("PROJECTILE_ARC", dur);
  b.bodies.push({ id: "ball", label: "projectile", trail: true });
  b.shape({ kind: "LINE", x: -range * 0.08, y: 0, x2: range * 1.08, y2: 0, label: "ground" });
  b.labels.push({ text: `H = ${withUnit(hMax, "m")}`, x: ux * tApex, y: hMax, fromMs: Math.trunc((dur * tApex) / tf), toMs: dur });
  b.labels.push({ text: `R = ${withUnit(range, "m")}`, x: range, y: 0, fromMs: Math.trunc(dur * 0.92), toMs: dur });
  return b.build(steps, answer, (f) => {
    const tau = f * tf;
    const x = ux * tau, y = Math.max(0, h0 + uy * tau - 0.5 * g * tau * tau);
    return [[bs("ball", x, y)], [vs("v", "VELOCITY", "v", x, y, ux, uy - g * tau), vs("g", "ACCELERATION", "g", x, y, 0, -g)]];
  });
}

function pendulumScene(length: number, th0Deg: number, period: number, steps: SolutionStepSpec[], answer: string) {
  const th0 = rad(th0Deg), om = (2 * Math.PI) / period;
  const b = new SceneBuilder("PENDULUM", 6000);
  b.bodies.push({ id: "pivot", label: "pivot" }, { id: "bob", label: "bob", trail: true });
  b.links.push(["pivot", "bob"]);
  b.shape({ kind: "LINE", x: -length * 0.5, y: 0, x2: length * 0.5, y2: 0, label: "support" });
  b.shape({ kind: "LINE", x: 0, y: 0, x2: 0, y2: -length, label: "rest" });
  b.labels.push({ text: `T = ${withUnit(period, "s")}`, x: length * 0.15, y: -length * 0.5, fromMs: 0, toMs: 6000 });
  return b.build(steps, answer, (f) => {
    const tau = f * 2 * period;
    const th = th0 * Math.cos(om * tau), thDot = -th0 * om * Math.sin(om * tau);
    const x = length * Math.sin(th), y = -length * Math.cos(th);
    const sp = length * thDot;
    return [[bs("pivot", 0, 0), bs("bob", x, y)], [vs("v", "VELOCITY", "v", x, y, sp * Math.cos(th), sp * Math.sin(th)), vs("w", "FORCE", "mg", x, y, 0, -1)]];
  });
}

function energyScene(mode: number, k: K, speed: number | undefined, work: number | undefined, steps: SolutionStepSpec[], answer: string) {
  const b = new SceneBuilder("ENERGY_SLIDE", 5000);
  if (mode === 0) {
    const h = k.h!;
    b.bodies.push({ id: "ball", label: "object", trail: true });
    b.shape({ kind: "LINE", x: -h * 0.5 - 1, y: 0, x2: h * 0.5 + 1, y2: 0, label: "ground" });
    b.labels.push({ text: "PE", x: h * 0.1, y: h, fromMs: 0, toMs: 1800 }, { text: "KE", x: h * 0.1, y: 0, fromMs: 3200, toMs: 5000 });
    b.labels.push({ text: `h = ${withUnit(h, "m")}`, x: -h * 0.1, y: h * 0.5, fromMs: 0, toMs: 5000 });
    return b.build(steps, answer, (f) => {
      const y = h * (1 - f * f);
      return [[bs("ball", 0, y)], [vs("v", "VELOCITY", "v", 0, y, 0, -(speed ?? 1) * f)]];
    });
  }
  if (mode === 1) {
    const d = k.d!, fo = k.F!, th = rad(k.theta ?? 0);
    b.bodies.push({ id: "block", label: "block", trail: true });
    b.shape({ kind: "LINE", x: -d * 0.1, y: 0, x2: d * 1.1, y2: 0, label: "floor" });
    if (work !== undefined) b.labels.push({ text: `W = ${withUnit(work, "J")}`, x: d, y: 0, fromMs: 3800, toMs: 5000 });
    return b.build(steps, answer, (f) => {
      const x = d * f;
      return [[bs("block", x, 0)], [vs("F", "FORCE", "F", x, 0, fo * Math.cos(th), fo * Math.sin(th)), vs("d", "DISPLACEMENT", "d", 0, -d * 0.08, x, 0)]];
    });
  }
  const v = speed ?? k.v ?? 1;
  const dist = Math.max(v * 3, 1);
  b.bodies.push({ id: "block", label: "block", trail: true });
  b.shape({ kind: "LINE", x: -dist * 0.1, y: 0, x2: dist * 1.1, y2: 0, label: "floor" });
  if (k.KE !== undefined) b.labels.push({ text: `KE = ${withUnit(k.KE, "J")}`, x: dist * 0.5, y: 0, fromMs: 0, toMs: 5000 });
  return b.build(steps, answer, (f) => [[bs("block", dist * f, 0)], [vs("v", "VELOCITY", "v", dist * f, 0, v, 0)]]);
}

function circleScene(r: number, v: number, om: number, period: number, steps: SolutionStepSpec[], answer: string) {
  const b = new SceneBuilder("CIRCLE", 6000);
  b.bodies.push({ id: "body", label: "object", trail: true });
  b.shape({ kind: "CIRCLE", x: 0, y: 0, r, label: "path" });
  b.shape({ kind: "POINT", x: 0, y: 0, label: "centre" });
  b.labels.push({ text: `r = ${withUnit(r, "m")}`, x: 0, y: 0, fromMs: 0, toMs: 6000 });
  const ac = (v * v) / r;
  return b.build(steps, answer, (f) => {
    const ang = om * f * 2 * period;
    const x = r * Math.cos(ang), y = r * Math.sin(ang);
    return [[bs("body", x, y)], [vs("v", "VELOCITY", "v", x, y, -v * Math.sin(ang), v * Math.cos(ang)), vs("ac", "ACCELERATION", "aₙ", x, y, -ac * Math.cos(ang), -ac * Math.sin(ang))]];
  });
}

function raysScene(lens: boolean, u: number, v: number, f: number, ho: number, steps: SolutionStepSpec[], answer: string) {
  const m = lens ? v / u : -v / u;
  const hi = m * ho;
  const dur = 6000;
  const imgAt = Math.trunc(dur * 0.78);
  const b = new SceneBuilder("RAY_DIAGRAM", dur);
  b.bodies.push({ id: "ray1", label: "ray ∥ axis", trail: true }, { id: "ray2", label: "ray via pole", trail: true }, { id: "image", label: "image", appearAtMs: imgAt });
  const xs = [u, v, f, 2 * f, 0];
  const lo = Math.min(...xs) - Math.abs(u) * 0.1, hiX = Math.max(...xs) + Math.abs(u) * 0.1;
  const hh = Math.max(Math.abs(ho), Math.abs(hi)) * 1.4;
  b.shape({ kind: "LINE", x: lo, y: 0, x2: hiX, y2: 0, label: "axis" });
  b.shape({ kind: "LINE", x: 0, y: -hh, x2: 0, y2: hh, label: lens ? "lens" : "mirror" });
  b.shape({ kind: "LINE", x: u, y: 0, x2: u, y2: ho, label: "object" });
  b.shape({ kind: "LINE", x: v, y: 0, x2: v, y2: hi, label: "image", appearAtMs: imgAt });
  b.shape({ kind: "POINT", x: f, y: 0, label: "F" });
  b.shape({ kind: "POINT", x: 2 * f, y: 0, label: lens ? "2F" : "C" });
  if (lens) b.shape({ kind: "POINT", x: -f, y: 0, label: "F'" });
  b.labels.push({ text: `m = ${num(m)}`, x: v, y: hi, fromMs: Math.trunc(dur * 0.8), toMs: dur });
  type P = [number, number];
  const along = (path: P[], p: number): P => {
    const last = at(path, path.length - 1);
    const segs = path.slice(1).map((c, i) => { const o = at(path, i); return Math.hypot(c[0] - o[0], c[1] - o[1]); });
    const total = segs.reduce((acc, c) => acc + c, 0);
    if (!(total > 0)) return last;
    let target = clamp(p, 0, 1) * total;
    for (let i = 0; i < segs.length; i++) {
      const seg = at(segs, i);
      if (target <= seg || i === segs.length - 1) {
        const q = seg > 0 ? clamp(target / seg, 0, 1) : 1;
        const o = at(path, i), e = at(path, i + 1);
        return [o[0] + (e[0] - o[0]) * q, o[1] + (e[1] - o[1]) * q];
      }
      target -= seg;
    }
    return last;
  };
  const p1: P[] = [[u, ho], [0, ho], [v, hi]];
  const p2: P[] = [[u, ho], [0, 0], [v, hi]];
  return b.build(steps, answer, (fr) => {
    const p = clamp(fr / 0.75, 0, 1);
    const a1 = along(p1, p), a2 = along(p2, p);
    return [[bs("ray1", a1[0], a1[1]), bs("ray2", a2[0], a2[1]), bs("image", v, hi)], []];
  });
}

function vectorScene(a: number, bMag: number, angDeg: number, steps: SolutionStepSpec[], answer: string) {
  const ang = rad(angDeg);
  const ax = a, ay = 0, bx = bMag * Math.cos(ang), by = bMag * Math.sin(ang);
  const b = new SceneBuilder("VECTOR_TRIANGLE", 6000);
  b.scaledKinds = new Set();
  b.bodies.push({ id: "tip", label: "tip", trail: true });
  b.shape({ kind: "POINT", x: 0, y: 0, label: "O" });
  b.labels.push({ text: "A", x: ax / 2, y: -bMag * 0.08, fromMs: 0, toMs: 6000 });
  b.labels.push({ text: "B", x: ax + bx / 2, y: by / 2 + bMag * 0.05, fromMs: 1800, toMs: 6000 });
  b.labels.push({ text: "R", x: (ax + bx) / 2, y: (ay + by) / 2 - bMag * 0.08, fromMs: 3600, toMs: 6000 });
  const grow = (f: number, from: number, to: number) => clamp((f - from) / (to - from), 0, 1);
  return b.build(steps, answer, (f) => {
    const ga = grow(f, 0, 0.3), gb = grow(f, 0.3, 0.6), gr = grow(f, 0.6, 0.9);
    const tipX = f < 0.3 ? ax * ga : ax + bx * gb;
    const tipY = f < 0.3 ? 0 : by * gb;
    return [[bs("tip", tipX, tipY)], [
      vs("A", "COMPONENT", "A", 0, 0, ax * ga, ay * ga),
      vs("B", "COMPONENT", "B", ax, ay, bx * gb, by * gb),
      vs("R", "DISPLACEMENT", "R", 0, 0, (ax + bx) * gr, (ay + by) * gr),
    ]];
  });
}

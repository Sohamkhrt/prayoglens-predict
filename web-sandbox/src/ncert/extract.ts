import type { ExtractedProblemSpec, Given, NcertTopic } from "./types";
import { defaultDiagram } from "./solver";

/**
 * Rule-based reader for typed or OCR'd NCERT-style questions (mirror of NcertTextExtractor.kt).
 * It never solves anything: it only finds the topic, the numbers (converted to SI) and what is asked.
 */
type Kind = "SPEED" | "ACCEL" | "LENGTH" | "TIME" | "MASS" | "FORCE" | "ENERGY" | "POWER" | "ANGLE" | "RPM" | "FREQ" | "ANGVEL";
interface Tok { value: number; kind: Kind; start: number; end: number }

const NUM = /(?<![\w.])(-?\d+(?:\.\d+)?)\s*(km\/h|km\/hr|kmph|m\/s²|m\/s\^2|m\/s2|m\/s|rad\/s|rpm|r\.p\.m|hz|km|cm|mm|kg|°|degrees?|deg|kw|w|n|j|min(?:utes?)?|s(?:ec(?:onds?)?)?|g|m)(?![A-Za-z²/])/gi;

function tokens(text: string): Tok[] {
  const out: Tok[] = [];
  for (const m of text.matchAll(NUM)) {
    const v = Number(m[1]);
    if (!Number.isFinite(v)) continue;
    const u = (m[2] ?? "").toLowerCase();
    let si = v;
    let kind: Kind = "TIME";
    switch (u) {
      case "km/h": case "km/hr": case "kmph": si = v / 3.6; kind = "SPEED"; break;
      case "m/s": kind = "SPEED"; break;
      case "m/s²": case "m/s^2": case "m/s2": kind = "ACCEL"; break;
      case "rad/s": kind = "ANGVEL"; break;
      case "rpm": case "r.p.m": kind = "RPM"; break;
      case "hz": kind = "FREQ"; break;
      case "km": si = v * 1000; kind = "LENGTH"; break;
      case "cm": si = v / 100; kind = "LENGTH"; break;
      case "mm": si = v / 1000; kind = "LENGTH"; break;
      case "m": kind = "LENGTH"; break;
      case "kg": kind = "MASS"; break;
      case "g": si = v / 1000; kind = "MASS"; break;
      case "°": case "degree": case "degrees": case "deg": kind = "ANGLE"; break;
      case "n": kind = "FORCE"; break;
      case "j": kind = "ENERGY"; break;
      case "w": kind = "POWER"; break;
      case "kw": si = v * 1000; kind = "POWER"; break;
      case "min": case "minute": case "minutes": si = v * 60; kind = "TIME"; break;
      default: kind = "TIME";
    }
    out.push({ value: si, kind, start: m.index ?? 0, end: (m.index ?? 0) + m[0].length });
  }
  return out;
}

const has = (t: string, ...words: string[]) => words.some((w) => t.includes(w));

function detectTopic(l: string): NcertTopic | null {
  if (has(l, "bounce", "restitution", "rebound")) return null; // lab flow, never free fall
  if (has(l, "concave mirror", "convex mirror", "spherical mirror", "concave lens") && has(l, "mirror")) return "OPTICS_MIRROR";
  if (has(l, "convex lens", "concave lens", "thin lens", " lens")) return "OPTICS_LENS";
  if (has(l, "mirror")) return "OPTICS_MIRROR";
  if (has(l, "pendulum", "simple harmonic")) return "SHM_PENDULUM";
  if (has(l, "resultant", "two vectors", "two forces", "vector sum", "vectors a and b")) return "VECTORS";
  if (has(l, "kinetic energy", "potential energy", "work done", "power of", "horsepower", "work is done", "conservation of energy", "energy conservation", "find the power")) return "WORK_ENERGY";
  if (has(l, "projectile", "angle of projection", "projected", "horizontally from", "thrown horizontally", "fired horizontally", "at an angle of", "above the horizontal")) return "PROJECTILE";
  if (has(l, "circle", "circular", "revolution", "rpm", "orbit", "whirled", "radius of the path")) return "CIRCULAR_MOTION";
  if (has(l, "freely", "free fall", "dropped", "falls from", "drops from", "released from a height", "falling from")) return "FREE_FALL";
  if (has(l, "accelerat", "retard", "decelerat", "uniform velocity", "starts from rest", "brakes", "initial velocity", "initial speed")) return "KINEMATICS_1D";
  return null;
}

export function extract(text: string, ocrConfidence = 1.0): ExtractedProblemSpec | null {
  const t = text.replace(/\n/g, " ").replace(/\s+/g, " ").trim();
  const lower = t.toLowerCase();
  if (lower.length < 12) return null;
  const toks = tokens(t);
  const topic = detectTopic(lower);
  if (!topic) return null;
  const used = new Set<Tok>();
  const givens: Given[] = [];
  const unknowns: string[] = [];
  const ctx = (tok: Tok) => lower.substring(Math.max(0, tok.start - 45), tok.start);
  const after = (tok: Tok) => lower.substring(tok.end, Math.min(lower.length, tok.end + 30));
  const none = (name: string) => !givens.some((g) => g.name === name);
  const take = (name: string, kind: Kind, unit: string, pick: (t: Tok) => boolean = () => true, sign = 1, scale = 1) => {
    if (!none(name)) return;
    const tok = toks.find((x) => x.kind === kind && !used.has(x) && pick(x));
    if (!tok) return;
    used.add(tok);
    givens.push({ name, value: tok.value * sign * scale, unit });
  };

  switch (topic) {
    case "KINEMATICS_1D": {
      take("u", "SPEED", "m/s", (x) => has(ctx(x), "initial", "starts with", "with a velocity", "with a speed", "moving at", "travelling at", "traveling at") || !has(ctx(x), "final", "reaches", "attains", "to a speed", "to a velocity"));
      if (has(lower, "from rest", "starts at rest", "at rest", "starting from rest", "starts from rest") && none("u")) givens.push({ name: "u", value: 0, unit: "m/s" });
      take("v", "SPEED", "m/s", (x) => has(ctx(x), "final", "reaches", "attains", "to a speed", "to a velocity", "to "));
      if (has(lower, "comes to rest", "brought to rest", "stop", "to rest") && none("v")) givens.push({ name: "v", value: 0, unit: "m/s" });
      const retard = has(lower, "retard", "decelerat", "brak", "slow");
      take("a", "ACCEL", "m/s²", () => true, retard ? -1 : 1);
      take("t", "TIME", "s"); take("s", "LENGTH", "m");
      if (has(lower, "distance", "displacement", "how far") && none("s")) unknowns.push("s");
      if (has(lower, "how long", "time taken", "find the time", "what time", "how much time") && none("t")) unknowns.push("t");
      if (has(lower, "find the acceleration", "what is the acceleration", "calculate the acceleration", "acceleration of") && none("a")) unknowns.push("a");
      if (has(lower, "final velocity", "final speed", "how fast", "its speed", "its velocity") && none("v")) unknowns.push("v");
      break;
    }
    case "FREE_FALL": {
      take("h", "LENGTH", "m"); take("t", "TIME", "s"); take("v", "SPEED", "m/s");
      if (has(lower, "thrown downward", "thrown downwards", "hurled down")) {
        const i = givens.findIndex((g) => g.name === "v");
        const sp = givens[i];
        if (sp) { givens.splice(i, 1); givens.push({ name: "u", value: sp.value, unit: "m/s" }); }
      }
      if (has(lower, "how long", "time taken", "find the time", "time to")) unknowns.push("t");
      if (has(lower, "speed", "velocity") && none("v") && has(lower, "reach", "hits", "strike", "just before", "with what")) unknowns.push("v");
      if (has(lower, "height", "how high", "how far") && none("h")) unknowns.push("h");
      break;
    }
    case "PROJECTILE": {
      take("u", "SPEED", "m/s"); take("theta", "ANGLE", "°");
      if (none("theta") && has(lower, "horizontally")) givens.push({ name: "theta", value: 0, unit: "°" });
      take("h0", "LENGTH", "m", (x) => has(ctx(x), "height", "cliff", "tower", "building", "roof", "table", "from a"));
      if (has(lower, "range", "horizontal distance", "how far", "lands")) unknowns.push("R");
      if (has(lower, "time of flight", "how long", "time taken", "in the air")) unknowns.push("T");
      if (has(lower, "maximum height", "greatest height", "highest point", "how high")) unknowns.push("H");
      break;
    }
    case "SHM_PENDULUM": {
      take("L", "LENGTH", "m"); take("T", "TIME", "s"); take("theta0", "ANGLE", "°");
      if (has(lower, "time period", "period of")) unknowns.push("T");
      if (has(lower, "frequency")) unknowns.push("f");
      if (has(lower, "length of") && none("L") && has(lower, "find the length", "what is the length", "calculate the length")) unknowns.push("L");
      if (has(lower, "acceleration due to gravity", "value of g", "find g")) unknowns.push("g");
      if (unknowns.length === 0) unknowns.push("T");
      break;
    }
    case "WORK_ENERGY": {
      take("m", "MASS", "kg"); take("v", "SPEED", "m/s"); take("F", "FORCE", "N"); take("t", "TIME", "s");
      take("theta", "ANGLE", "°");
      take("h", "LENGTH", "m", (x) => has(ctx(x), "height", "from a", "at a height", "above", "drop", "fall") || has(after(x), "high", "above"));
      take("d", "LENGTH", "m");
      if (has(lower, "kinetic energy")) unknowns.push("KE");
      if (has(lower, "potential energy")) unknowns.push("PE");
      if (has(lower, "work done", "work is done", "find the work", "calculate the work")) unknowns.push("W");
      if (has(lower, "power")) unknowns.push("P");
      if (has(lower, "speed with which", "speed just before", "velocity just before", "reaches the ground with")) unknowns.push("v");
      break;
    }
    case "CIRCULAR_MOTION": {
      take("r", "LENGTH", "m"); take("v", "SPEED", "m/s"); take("m", "MASS", "kg");
      take("rpm", "RPM", "rpm"); take("T", "TIME", "s"); take("f", "FREQ", "Hz"); take("omega", "ANGVEL", "rad/s");
      if (has(lower, "centripetal acceleration", "acceleration")) unknowns.push("ac");
      if (has(lower, "centripetal force", "tension", "force")) unknowns.push("Fc");
      if (has(lower, "angular speed", "angular velocity")) unknowns.push("omega");
      if (has(lower, "linear speed", "find the speed", "what is the speed")) unknowns.push("v");
      if (has(lower, "time period", "period of")) unknowns.push("T");
      break;
    }
    case "OPTICS_MIRROR":
    case "OPTICS_LENS": {
      const concave = has(lower, "concave");
      const fSign = (concave && topic === "OPTICS_MIRROR") || (!concave && topic === "OPTICS_LENS") ? -1 : 1;
      const lensSign = topic === "OPTICS_LENS" ? (concave ? -1 : 1) : fSign;
      const mirrorSign = topic === "OPTICS_MIRROR" ? (concave ? -1 : 1) : lensSign;
      take("f", "LENGTH", "cm", (x) => has(ctx(x), "focal"), mirrorSign, 100);
      take("R", "LENGTH", "cm", (x) => has(ctx(x), "radius of curvature", "curvature"), mirrorSign, 100);
      take("ho", "LENGTH", "cm", (x) => has(ctx(x), "height") || has(after(x), "tall", "high"), 1, 100);
      take("u", "LENGTH", "cm", (x) => has(ctx(x), "object", "placed", "in front", "from the") || has(after(x), "in front", "from the"), -1, 100);
      if (has(lower, "image distance", "position of the image", "where is the image", "where does the image", "location of the image", "image formed", "find the image", "nature and position")) unknowns.push("v");
      if (has(lower, "magnification")) unknowns.push("m");
      if (has(lower, "size of the image", "height of the image")) unknowns.push("hi");
      if (has(lower, "find the focal", "what is the focal", "calculate the focal") && none("f")) unknowns.push("f");
      if (has(lower, "object distance") && has(lower, "find the object", "what is the object")) unknowns.push("u");
      if (unknowns.length === 0) unknowns.push("v");
      break;
    }
    case "VECTORS": {
      const forces = toks.filter((x) => x.kind === "FORCE" || x.kind === "SPEED" || x.kind === "LENGTH" || x.kind === "ACCEL").slice(0, 2);
      const a = forces[0], b = forces[1];
      if (a) { used.add(a); givens.push({ name: "A", value: a.value, unit: "" }); }
      if (b) { used.add(b); givens.push({ name: "B", value: b.value, unit: "" }); }
      take("angle", "ANGLE", "°");
      if (has(lower, "perpendicular", "right angle", "at right angles") && none("angle")) givens.push({ name: "angle", value: 90, unit: "°" });
      unknowns.push("R");
      if (has(lower, "direction")) unknowns.push("alpha");
      break;
    }
  }
  if (givens.length === 0) return null;
  const numbersSeen = (t.match(/(?<![\w.])\d+(?:\.\d+)?/g) ?? []).length;
  const understood = Math.min(Math.max(givens.length / Math.max(Math.max(numbersSeen, givens.length), 1), 0), 1);
  const cue = unknowns.length > 0 ? 1.0 : 0.8;
  const confidence = (0.45 + 0.5 * understood) * cue * Math.min(Math.max(ocrConfidence, 0), 1);
  return {
    topic, givens, unknowns: [...new Set(unknowns)], diagramType: defaultDiagram(topic),
    confidence: Math.min(Math.max(confidence, 0), 1), questionText: t, claimedAnswers: {}, source: "rules",
  };
}

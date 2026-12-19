import type { AnimationSceneSpec, BodySpec, BodyState, Bounds, DiagramType, Keyframe, SceneLabel, SolutionStepSpec, StaticShape, StepCaption, VectorKind, VectorState } from "./types";
import { NCERT_SCHEMA_VERSION } from "./types";

/** Three significant figures like the Kotlin Fmt2 (no scientific notation for textbook-sized values). */
export function num(v: number): string {
  if (!Number.isFinite(v)) return "—";
  if (v === 0) return "0";
  const a = Math.abs(v);
  const decimals = a >= 100 ? 0 : Math.min(6, Math.max(0, 2 - Math.floor(Math.log10(a))));
  return v.toFixed(decimals);
}

export function withUnit(v: number, unit: string): string {
  if (unit === "") return num(v);
  if (unit === "°" || unit === "%") return num(v) + unit;
  return `${num(v)} ${unit}`;
}

export const FRAMES = 120;
type Sample = [BodyState[], VectorState[]];
export interface SceneBody { id: string; label: string; trail?: boolean; appearAtMs?: number }

/** Mirrors SceneBuilder in NcertScenes.kt: analytic keyframes, auto camera, equal caption windows. */
export class SceneBuilder {
  bodies: SceneBody[] = [];
  shapes: StaticShape[] = [];
  links: [string, string][] = [];
  labels: SceneLabel[] = [];
  scaledKinds: Set<VectorKind> = new Set<VectorKind>(["VELOCITY", "ACCELERATION", "FORCE"]);
  constructor(private diagram: DiagramType, private durMs: number) {}

  shape(s: Partial<StaticShape> & Pick<StaticShape, "kind" | "x" | "y">) {
    this.shapes.push({ x2: s.x, y2: s.y, r: 0, label: "", appearAtMs: 0, ...s });
  }

  build(steps: SolutionStepSpec[], answer: string, sample: (f: number) => Sample): AnimationSceneSpec {
    const raw: Sample[] = [];
    for (let i = 0; i <= FRAMES; i++) raw.push(sample(i / FRAMES));
    const pts: [number, number][] = [];
    raw.forEach(([b]) => b.forEach((s) => pts.push([s.x, s.y])));
    this.shapes.forEach((s) => {
      pts.push([s.x, s.y]); pts.push([s.x2, s.y2]);
      if (s.kind === "CIRCLE") { pts.push([s.x - s.r, s.y - s.r]); pts.push([s.x + s.r, s.y + s.r]); }
    });
    const e0 = extent(pts);
    const ext0 = Math.max(e0.maxX - e0.minX, e0.maxY - e0.minY);
    const scale = new Map<VectorKind, number>();
    this.scaledKinds.forEach((kind) => {
      let maxMag = 0;
      raw.forEach(([, v]) => v.filter((x) => x.kind === kind).forEach((x) => { maxMag = Math.max(maxMag, Math.hypot(x.dx, x.dy)); }));
      scale.set(kind, maxMag > 1e-12 ? (0.16 * ext0) / maxMag : 1.0);
    });
    const frames: Keyframe[] = raw.map(([b, v], i) => ({
      tMs: Math.round((i / FRAMES) * this.durMs),
      bodies: b,
      vectors: v.map((vs) => {
        const k = scale.get(vs.kind) ?? 1.0;
        return { ...vs, dx: vs.dx * k, dy: vs.dy * k };
      }),
    }));
    frames.forEach((f) => f.vectors.forEach((x) => { pts.push([x.ox, x.oy]); pts.push([x.ox + x.dx, x.oy + x.dy]); }));
    const e = extent(pts);
    const w = e.maxX - e.minX, h = e.maxY - e.minY;
    const padX = Math.max(w * 0.12, h * 0.06), padY = Math.max(h * 0.18, w * 0.06);
    const bounds: Bounds = { minX: e.minX - padX, minY: e.minY - padY, maxX: e.maxX + padX, maxY: e.maxY + padY };
    const radius = 0.022 * Math.max(bounds.maxX - bounds.minX, bounds.maxY - bounds.minY);
    const caps = [...steps.map((s) => `${s.title}: ${s.working}`), `Answer: ${answer}`];
    const per = Math.trunc(this.durMs / caps.length);
    const captions: StepCaption[] = caps.map((text, i) => ({
      fromMs: i * per, toMs: i === caps.length - 1 ? this.durMs : (i + 1) * per, text, stepIndex: i,
    }));
    const bodies: BodySpec[] = this.bodies.map((b) => ({ id: b.id, label: b.label, radius, trail: b.trail ?? false, appearAtMs: b.appearAtMs ?? 0 }));
    return {
      schemaVersion: NCERT_SCHEMA_VERSION, diagram: this.diagram, timingMs: this.durMs, cameraBounds: bounds,
      bodies, shapes: this.shapes, links: this.links, keyframes: frames, labels: this.labels, captions,
    };
  }
}

function extent(p: [number, number][]): Bounds {
  let minX = Infinity, maxX = -Infinity, minY = Infinity, maxY = -Infinity;
  for (const [x, y] of p) { minX = Math.min(minX, x); maxX = Math.max(maxX, x); minY = Math.min(minY, y); maxY = Math.max(maxY, y); }
  const w = Math.max(maxX - minX, 1e-6), h = Math.max(maxY - minY, 1e-6);
  const fix = Math.max(w, h) * 0.25;
  return { minX, minY, maxX: maxX + Math.max(0, fix - w), maxY: maxY + Math.max(0, fix - h) };
}

export const bs = (id: string, x: number, y: number): BodyState => ({ id, x, y });
export const vs = (id: string, kind: VectorKind, label: string, ox: number, oy: number, dx: number, dy: number): VectorState => ({ id, kind, label, ox, oy, dx, dy });

// ---- playback helpers (pure, shared by the canvas component and the tests)

export function frameAt(scene: AnimationSceneSpec, tMs: number): Keyframe {
  const t = Math.min(Math.max(tMs, 0), scene.timingMs);
  const ks = scene.keyframes;
  if (ks.length === 0) return { tMs: t, bodies: [], vectors: [] };
  const first = ks[0] as Keyframe, last = ks[ks.length - 1] as Keyframe;
  if (t <= first.tMs) return { ...first, tMs: t };
  if (t >= last.tMs) return { ...last, tMs: t };
  let hi = ks.findIndex((k) => k.tMs >= t);
  if (hi <= 0) hi = 1;
  const a = ks[hi - 1] as Keyframe, b = ks[hi] as Keyframe;
  const span = Math.max(b.tMs - a.tMs, 1);
  const f = (t - a.tMs) / span;
  const lerp = (p: number, q: number) => p + (q - p) * f;
  return {
    tMs: t,
    bodies: a.bodies.map((ba) => { const bb = b.bodies.find((x) => x.id === ba.id) ?? ba; return bs(ba.id, lerp(ba.x, bb.x), lerp(ba.y, bb.y)); }),
    vectors: a.vectors.map((va) => { const vb = b.vectors.find((x) => x.id === va.id) ?? va; return { ...va, ox: lerp(va.ox, vb.ox), oy: lerp(va.oy, vb.oy), dx: lerp(va.dx, vb.dx), dy: lerp(va.dy, vb.dy) }; }),
  };
}

export function captionIndexAt(scene: AnimationSceneSpec, tMs: number): number {
  let idx = 0;
  scene.captions.forEach((c, i) => { if (tMs >= c.fromMs) idx = i; });
  return idx;
}

export function validateScene(scene: AnimationSceneSpec): string[] {
  const problems: string[] = [];
  if (scene.timingMs <= 0) problems.push("timingMs must be positive");
  if (scene.keyframes.length < 2) problems.push("need at least 2 keyframes");
  for (let i = 1; i < scene.keyframes.length; i++) if ((scene.keyframes[i] as Keyframe).tMs < (scene.keyframes[i - 1] as Keyframe).tMs) { problems.push("keyframes must be in time order"); break; }
  if (scene.keyframes[scene.keyframes.length - 1]?.tMs !== scene.timingMs) problems.push("last keyframe must sit at timingMs");
  const b = scene.cameraBounds;
  if (b.maxX - b.minX <= 0 || b.maxY - b.minY <= 0) problems.push("cameraBounds must have area");
  const ids = new Set(scene.bodies.map((x) => x.id));
  if (scene.keyframes.some((k) => k.bodies.some((x) => !ids.has(x.id)) || k.bodies.length !== ids.size)) problems.push("every keyframe must place every body");
  const finite = scene.keyframes.every((k) => k.bodies.every((x) => Number.isFinite(x.x) && Number.isFinite(x.y)) && k.vectors.every((v) => Number.isFinite(v.dx) && Number.isFinite(v.dy)));
  if (!finite) problems.push("non-finite coordinate");
  return problems;
}

/** Clock and transport mirroring AnimationPlayerState.kt (hitch clamp, scrub, 0.5×/1×, narration hold). */
export class PlayerClock {
  positionMs = 0;
  playing: boolean;
  speed = 1;
  private lastFrameMs = -1;
  private fraction = 0;
  constructor(readonly scene: AnimationSceneSpec, autoplay = true) { this.playing = autoplay; }
  static readonly MAX_STEP_MS = 64;
  get finished() { return this.positionMs >= this.scene.timingMs; }
  get captionIndex() { return captionIndexAt(this.scene, this.positionMs); }
  play() { if (this.finished) this.seekTo(0); this.playing = true; this.lastFrameMs = -1; }
  pause() { this.playing = false; this.lastFrameMs = -1; }
  toggle() { if (this.playing) this.pause(); else this.play(); }
  toggleSpeed() { this.speed = this.speed < 1 ? 1 : 0.5; }
  seekTo(ms: number) { this.positionMs = Math.min(Math.max(Math.trunc(ms), 0), this.scene.timingMs); this.fraction = 0; this.lastFrameMs = -1; }
  /** [frameMs] is the rAF timestamp. Returns true when the caption changed. */
  advance(frameMs: number, narrationBusy = false): boolean {
    if (!this.playing) { this.lastFrameMs = -1; return false; }
    const prev = this.lastFrameMs;
    this.lastFrameMs = frameMs;
    if (prev < 0) return false;
    const dt = Math.min(Math.max(frameMs - prev, 0), PlayerClock.MAX_STEP_MS);
    const before = this.captionIndex;
    let target = this.positionMs + this.fraction + dt * this.speed;
    const cap = this.scene.captions[before];
    if (narrationBusy && cap && target >= cap.toMs && cap.stepIndex < this.scene.captions.length - 1) target = Math.max(cap.toMs - 1, this.positionMs);
    if (target >= this.scene.timingMs) { this.positionMs = this.scene.timingMs; this.fraction = 0; this.playing = false; this.lastFrameMs = -1; }
    else { this.positionMs = Math.trunc(target); this.fraction = target - this.positionMs; }
    return this.captionIndex !== before;
  }
}

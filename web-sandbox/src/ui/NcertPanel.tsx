import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { NCERT_TOPICS, type AnimationSceneSpec, type VerifiedSolution } from "../ncert/types";
import { PlayerClock, captionIndexAt, frameAt } from "../ncert/scene";
import { prepareCanvas } from "./draw";
import { FLOOR, GRID, IDEAL, INK, INK_MUTED, NATURE, PREDICTION } from "./theme";

const reducedMotion = () => typeof window !== "undefined" && typeof window.matchMedia === "function" && window.matchMedia("(prefers-reduced-motion: reduce)").matches;

const VECTOR_COLOR: Record<string, string> = {
  VELOCITY: PREDICTION, FORCE: NATURE, ACCELERATION: "#0b6b3a", DISPLACEMENT: INK_MUTED, RAY: IDEAL, COMPONENT: IDEAL,
};

/** Draws one instant of the scene. Pure with respect to its inputs, so tests and the rAF loop share it. */
export function drawScene(canvas: HTMLCanvasElement, scene: AnimationSceneSpec, tMs: number) {
  const c = prepareCanvas(canvas);
  if (c === null) return;
  const { ctx, width, height } = c;
  const b = scene.cameraBounds;
  const pad = 14;
  const scale = Math.min((width - 2 * pad) / (b.maxX - b.minX), (height - 2 * pad) / (b.maxY - b.minY));
  const ox = (width - scale * (b.maxX - b.minX)) / 2;
  const oy = (height - scale * (b.maxY - b.minY)) / 2;
  const px = (x: number) => ox + (x - b.minX) * scale;
  const py = (y: number) => height - oy - (y - b.minY) * scale;

  ctx.lineCap = "round";
  ctx.font = "13px system-ui, sans-serif";
  for (const s of scene.shapes) {
    if (s.appearAtMs > tMs) continue;
    ctx.strokeStyle = FLOOR; ctx.fillStyle = INK; ctx.lineWidth = 2;
    if (s.kind === "LINE") { ctx.beginPath(); ctx.moveTo(px(s.x), py(s.y)); ctx.lineTo(px(s.x2), py(s.y2)); ctx.stroke(); }
    else if (s.kind === "CIRCLE") { ctx.strokeStyle = GRID; ctx.beginPath(); ctx.arc(px(s.x), py(s.y), s.r * scale, 0, Math.PI * 2); ctx.stroke(); }
    else { ctx.beginPath(); ctx.arc(px(s.x), py(s.y), 3, 0, Math.PI * 2); ctx.fill(); }
    if (s.label) { ctx.fillStyle = INK_MUTED; ctx.fillText(s.label, px(s.x2) + 6, py(s.y2) - 6); }
  }
  const frame = frameAt(scene, tMs);
  // Trails: keyframes up to now, plus the interpolated current point.
  for (const spec of scene.bodies) {
    if (!spec.trail || spec.appearAtMs > tMs) continue;
    ctx.strokeStyle = NATURE; ctx.globalAlpha = 0.55; ctx.lineWidth = 2; ctx.setLineDash([5, 4]);
    ctx.beginPath();
    let started = false;
    for (const k of scene.keyframes) {
      if (k.tMs > tMs) break;
      const p = k.bodies.find((x) => x.id === spec.id);
      if (!p) continue;
      if (!started) { ctx.moveTo(px(p.x), py(p.y)); started = true; } else ctx.lineTo(px(p.x), py(p.y));
    }
    const cur = frame.bodies.find((x) => x.id === spec.id);
    if (cur && started) ctx.lineTo(px(cur.x), py(cur.y));
    ctx.stroke(); ctx.setLineDash([]); ctx.globalAlpha = 1;
  }
  for (const [a, z] of scene.links) {
    const p = frame.bodies.find((x) => x.id === a), q = frame.bodies.find((x) => x.id === z);
    if (p && q) { ctx.strokeStyle = INK_MUTED; ctx.lineWidth = 1.5; ctx.beginPath(); ctx.moveTo(px(p.x), py(p.y)); ctx.lineTo(px(q.x), py(q.y)); ctx.stroke(); }
  }
  for (const v of frame.vectors) {
    const x0 = px(v.ox), y0 = py(v.oy), x1 = px(v.ox + v.dx), y1 = py(v.oy + v.dy);
    const len = Math.hypot(x1 - x0, y1 - y0);
    if (len < 2) continue;
    const col = VECTOR_COLOR[v.kind] ?? INK;
    ctx.strokeStyle = col; ctx.fillStyle = col; ctx.lineWidth = 2.5;
    ctx.beginPath(); ctx.moveTo(x0, y0); ctx.lineTo(x1, y1); ctx.stroke();
    const ang = Math.atan2(y1 - y0, x1 - x0), head = Math.min(10, len * 0.5);
    ctx.beginPath(); ctx.moveTo(x1, y1);
    ctx.lineTo(x1 - head * Math.cos(ang - 0.45), y1 - head * Math.sin(ang - 0.45));
    ctx.lineTo(x1 - head * Math.cos(ang + 0.45), y1 - head * Math.sin(ang + 0.45));
    ctx.closePath(); ctx.fill();
    ctx.fillText(v.label, x1 + 5, y1 - 5);
  }
  for (const spec of scene.bodies) {
    if (spec.appearAtMs > tMs) continue;
    const p = frame.bodies.find((x) => x.id === spec.id);
    if (!p) continue;
    ctx.fillStyle = INK;
    ctx.beginPath(); ctx.arc(px(p.x), py(p.y), Math.max(5, spec.radius * scale), 0, Math.PI * 2); ctx.fill();
  }
  ctx.fillStyle = INK;
  for (const l of scene.labels) if (tMs >= l.fromMs && tMs <= l.toMs) ctx.fillText(l.text, px(l.x) + 8, py(l.y) - 8);
}

function speakable(): SpeechSynthesis | null {
  return typeof window !== "undefined" && "speechSynthesis" in window ? window.speechSynthesis : null;
}

export function NcertPanel({ solution, scene }: { solution: VerifiedSolution; scene: AnimationSceneSpec }) {
  const canvas = useRef<HTMLCanvasElement>(null);
  const clock = useRef<PlayerClock | null>(null);
  const [, bump] = useState(0);
  const [voice, setVoice] = useState(false);
  const voiceRef = useRef(voice);
  voiceRef.current = voice;
  const rerender = useCallback(() => bump((n) => n + 1), []);

  const speak = useCallback((text: string) => {
    const s = speakable();
    if (!s || !voiceRef.current) return;
    s.cancel();
    s.speak(new SpeechSynthesisUtterance(text));
  }, []);

  useEffect(() => {
    const still = reducedMotion();
    const c = new PlayerClock(scene, !still);
    clock.current = c;
    if (still) c.seekTo(scene.timingMs);
    let raf = 0;
    const paint = () => { if (canvas.current) drawScene(canvas.current, scene, c.positionMs); };
    const loop = (now: number) => {
      const changed = c.advance(now, voiceRef.current && (speakable()?.speaking ?? false));
      paint();
      if (changed) { speak(scene.captions[c.captionIndex]?.text ?? ""); rerender(); }
      if (c.playing) raf = requestAnimationFrame(loop); else rerender();
    };
    paint();
    rerender();
    if (c.playing) raf = requestAnimationFrame(loop);
    const onResize = () => paint();
    window.addEventListener("resize", onResize);
    return () => { cancelAnimationFrame(raf); window.removeEventListener("resize", onResize); speakable()?.cancel(); };
  }, [scene, speak, rerender]);

  const restart = (fn: (c: PlayerClock) => void) => {
    const c = clock.current;
    if (!c) return;
    fn(c);
    if (canvas.current) drawScene(canvas.current, scene, c.positionMs);
    rerender();
    if (c.playing) {
      const loop = (now: number) => {
        const changed = c.advance(now, voiceRef.current && (speakable()?.speaking ?? false));
        if (canvas.current) drawScene(canvas.current, scene, c.positionMs);
        if (changed) { speak(scene.captions[c.captionIndex]?.text ?? ""); rerender(); }
        if (c.playing) requestAnimationFrame(loop); else rerender();
      };
      requestAnimationFrame(loop);
    }
  };

  const c = clock.current;
  const idx = c ? c.captionIndex : 0;
  const caption = scene.captions[idx];
  const description = useMemo(
    () => `Animated explanation of ${NCERT_TOPICS[solution.topic]}. ${solution.finalAnswer}.`,
    [solution],
  );

  return (
    <div className="solution ncert">
      <h3>{NCERT_TOPICS[solution.topic]}</h3>
      <ul className="answers" aria-label="Answers">
        {solution.answers.map((a) => (
          <li key={a.key}><span>{a.label}</span> <strong>{a.display}</strong></li>
        ))}
      </ul>
      <p className="small">Checked a second way by the solver before showing: {solution.solverCheckPassed ? "yes" : "no"}.</p>
      {solution.assumptions.length > 0 && <ul className="notes">{solution.assumptions.map((s) => <li key={s}>{s}</li>)}</ul>}
      <figure>
        <canvas ref={canvas} className="diagram" role="img" aria-label={description} />
        <figcaption className="small">Drawn from the solver's numbers; nothing here is estimated by a model.</figcaption>
      </figure>
      <p className="status" aria-live="polite" data-testid="ncert-caption">{caption ? `Step ${idx + 1} of ${scene.captions.length}: ${caption.text}` : ""}</p>
      <div className="row" role="group" aria-label="Animation controls">
        <button type="button" className="btn secondary" onClick={() => restart((k) => k.toggle())}>{c?.playing ? "Pause" : c?.finished ? "Replay" : "Play"}</button>
        <button type="button" className="btn secondary" aria-pressed={c ? c.speed < 1 : false} onClick={() => restart((k) => k.toggleSpeed())}>
          {c && c.speed < 1 ? "0.5× speed" : "1× speed"}
        </button>
        {speakable() !== null && (
          <button type="button" className="btn secondary" aria-pressed={voice} onClick={() => { setVoice((v) => !v); speakable()?.cancel(); }}>
            {voice ? "Voice on" : "Voice off"}
          </button>
        )}
      </div>
      <label className="field-label" htmlFor="ncert-scrub">Scrub the animation</label>
      <input
        id="ncert-scrub" type="range" min={0} max={scene.timingMs} step={10} value={c?.positionMs ?? 0}
        aria-valuetext={`${((c?.positionMs ?? 0) / 1000).toFixed(1)} of ${(scene.timingMs / 1000).toFixed(1)} seconds, step ${captionIndexAt(scene, c?.positionMs ?? 0) + 1}`}
        onChange={(e) => restart((k) => k.seekTo(Number(e.target.value)))}
        style={{ width: "100%", minHeight: 48 }}
      />
      <h3>Worked solution</h3>
      <ol className="steps">
        {solution.steps.map((st) => (
          <li key={st.title}><strong>{st.title}</strong><div className="formula">{st.formula}</div><div>{st.working}</div></li>
        ))}
      </ol>
    </div>
  );
}

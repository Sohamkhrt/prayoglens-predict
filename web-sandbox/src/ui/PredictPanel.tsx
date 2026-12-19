import { useEffect, useRef, useState } from "react";
import type { ExperimentType, MassProbeAnswer, Point2D, SketchPrediction } from "../contracts";
import { displayCurve, fromKeepFraction, fromStroke } from "../sketch/sketchMath";
import { drawAxes, drawCurve, frameFor, prepareCanvas } from "./draw";

export interface PredictionState {
  sketch: SketchPrediction | null;
  source: "slider" | "drawing" | "none";
  keepPct: number;
}

interface Props {
  type: ExperimentType;
  prediction: PredictionState;
  onPrediction: (p: PredictionState) => void;
  massProbe: MassProbeAnswer | null;
  onMassProbe: (m: MassProbeAnswer | null) => void;
  onRun: () => void;
  running: boolean;
}

const PROBE_LABELS: Record<MassProbeAnswer, string> = {
  HEAVIER_FASTER: "Faster",
  SAME: "Same",
  HEAVIER_SLOWER: "Slower",
};

export function PredictPanel({ type, prediction, onPrediction, massProbe, onMassProbe, onRun, running }: Props) {
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const stroke = useRef<Point2D[] | null>(null);
  const [, setTick] = useState(0);
  const bounce = type === "BALL_BOUNCE";
  const noun = bounce ? "bounce" : "swing";

  const redraw = () => {
    const c = canvasRef.current;
    if (c === null) return;
    const prepared = prepareCanvas(c);
    if (prepared === null) return;
    const { ctx, width, height } = prepared;
    const frame = frameFor(width, height, type);
    drawAxes(ctx, frame, type);
    const live = stroke.current;
    if (live !== null && live.length > 1) drawCurve(ctx, frame, live, "prediction");
    else drawCurve(ctx, frame, displayCurve(prediction.sketch), "prediction");
  };

  useEffect(redraw);
  useEffect(() => {
    const c = canvasRef.current;
    if (c === null || typeof ResizeObserver === "undefined") return;
    const ro = new ResizeObserver(() => setTick((t) => t + 1));
    ro.observe(c);
    return () => ro.disconnect();
  }, []);

  const toNorm = (e: React.PointerEvent<HTMLCanvasElement>): Point2D => {
    const c = e.currentTarget;
    const rect = c.getBoundingClientRect();
    const frame = frameFor(rect.width, rect.height, type);
    return frame.toNormalized(e.clientX - rect.left, e.clientY - rect.top);
  };

  const onDown = (e: React.PointerEvent<HTMLCanvasElement>) => {
    e.currentTarget.setPointerCapture(e.pointerId);
    stroke.current = [toNorm(e)];
    redraw();
  };
  const onMove = (e: React.PointerEvent<HTMLCanvasElement>) => {
    if (stroke.current === null) return;
    stroke.current.push(toNorm(e));
    redraw();
  };
  const onUp = () => {
    const raw = stroke.current;
    stroke.current = null;
    if (raw === null) return;
    const sketch = fromStroke(raw, type);
    if (sketch !== null) onPrediction({ ...prediction, sketch, source: "drawing" });
    else redraw();
  };

  const setKeep = (pct: number) => onPrediction({ keepPct: pct, sketch: fromKeepFraction(pct / 100, type), source: "slider" });

  const status =
    prediction.source === "drawing"
      ? "Using your drawn curve."
      : prediction.source === "slider"
        ? `Using the slider: each ${noun} keeps ${prediction.keepPct}% of the one before.`
        : "No prediction yet.";

  return (
    <section className="card" aria-labelledby="predict-h">
      <h2 id="predict-h">
        <span className="step" aria-hidden="true">1</span> Predict
      </h2>
      <p className="hint">
        {bounce
          ? "Draw the ball's height over time, from the drop to the last bounce."
          : "Draw the badge's swing angle over time, starting at the release."}
      </p>
      <canvas
        ref={canvasRef}
        className="pad"
        role="img"
        aria-label={`Prediction drawing area. ${status} Use the slider below if you prefer not to draw.`}
        onPointerDown={onDown}
        onPointerMove={onMove}
        onPointerUp={onUp}
        onPointerCancel={onUp}
      />
      <p className="status" aria-live="polite">
        {status}
      </p>
      <div className="row">
        <button
          type="button"
          className="btn secondary"
          onClick={() => onPrediction({ ...prediction, sketch: null, source: "none" })}
        >
          Clear prediction
        </button>
      </div>
      <label className="slider" htmlFor="keep">
        <span>
          Or use the slider: each {noun} keeps <strong>{prediction.keepPct}%</strong> of the one before
        </span>
        <input
          id="keep"
          type="range"
          min={0}
          max={100}
          step={1}
          value={prediction.keepPct}
          onChange={(e) => setKeep(Number(e.currentTarget.value))}
        />
      </label>
      <fieldset className="probe">
        <legend>
          If the {bounce ? "ball" : "badge"} were twice as heavy, it would {bounce ? "fall" : "swing"}…
        </legend>
        <div className="row">
          {(Object.keys(PROBE_LABELS) as MassProbeAnswer[]).map((m) => (
            <label key={m} className="chip">
              <input type="radio" name="probe" checked={massProbe === m} onChange={() => onMassProbe(m)} />
              {PROBE_LABELS[m]}
            </label>
          ))}
        </div>
      </fieldset>
      <button type="button" className="btn primary wide" onClick={onRun} disabled={running}>
        {running ? "Running…" : "Run the experiment"}
      </button>
    </section>
  );
}

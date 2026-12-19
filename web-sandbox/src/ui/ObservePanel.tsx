import { useEffect, useRef, useState } from "react";
import type { ExperimentType, Point2D } from "../contracts";
import { DATASETS, type DatasetId } from "../data/datasets";
import type { Analysis } from "../lab/analysis";
import { displayCurve } from "../sketch/sketchMath";
import { curveAt, drawAxes, drawCurve, drawPlayhead, frameFor, prepareCanvas } from "./draw";
import { Sonifier } from "./sonifier";
import { FLOOR, IDEAL, INK, NATURE, PREDICTION } from "./theme";

interface Props {
  type: ExperimentType;
  datasetId: DatasetId;
  datasetChoices: DatasetId[];
  onDataset: (id: DatasetId) => void;
  analysis: Analysis | null;
  /** Increments each time a run starts; restarts playback. */
  runId: number;
  playbackSec: number;
  speedLabel: string;
  onFinished: () => void;
  sound: boolean;
  onSound: (on: boolean) => void;
}

const LANES: { key: "prediction" | "nature" | "ideal"; label: string; color: string }[] = [
  { key: "prediction", label: "You", color: PREDICTION },
  { key: "nature", label: "Nature", color: NATURE },
  { key: "ideal", label: "Ideal", color: IDEAL },
];

function drawScene(canvas: HTMLCanvasElement, type: ExperimentType, values: (number | null)[]) {
  const prepared = prepareCanvas(canvas);
  if (prepared === null) return;
  const { ctx, width, height } = prepared;
  const lane = width / LANES.length;
  ctx.font = "700 12px system-ui, sans-serif";
  ctx.textAlign = "center";
  LANES.forEach((l, i) => {
    const cx = lane * i + lane / 2;
    const v = values[i];
    ctx.fillStyle = INK;
    ctx.fillText(l.label, cx, height - 6);
    if (type === "BALL_BOUNCE") {
      const floorY = height - 24;
      ctx.strokeStyle = FLOOR;
      ctx.lineWidth = 2;
      ctx.beginPath();
      ctx.moveTo(cx - lane * 0.35, floorY);
      ctx.lineTo(cx + lane * 0.35, floorY);
      ctx.stroke();
      if (v === null || v === undefined) return;
      const r = 8;
      const y = floorY - r - v * (floorY - 2 * r - 6);
      ctx.fillStyle = l.color;
      ctx.beginPath();
      ctx.arc(cx, y, r, 0, Math.PI * 2);
      ctx.fill();
    } else {
      const pivotY = 10;
      const len = height - 54;
      ctx.fillStyle = INK;
      ctx.fillRect(cx - 10, pivotY - 3, 20, 3);
      if (v === null || v === undefined) return;
      const maxAngle = (35 * Math.PI) / 180;
      const a = v * maxAngle;
      const bx = cx + len * Math.sin(a);
      const by = pivotY + len * Math.cos(a);
      ctx.strokeStyle = l.color;
      ctx.lineWidth = 2;
      ctx.beginPath();
      ctx.moveTo(cx, pivotY);
      ctx.lineTo(bx, by);
      ctx.stroke();
      ctx.fillStyle = l.color;
      ctx.fillRect(bx - 9, by - 6, 18, 12);
    }
  });
}

export function ObservePanel({
  type,
  datasetId,
  datasetChoices,
  onDataset,
  analysis,
  runId,
  playbackSec,
  speedLabel,
  onFinished,
  sound,
  onSound,
}: Props) {
  const chartRef = useRef<HTMLCanvasElement>(null);
  const sceneRef = useRef<HTMLCanvasElement>(null);
  const progressRef = useRef(analysis === null ? 0 : 1);
  const rafRef = useRef<number | null>(null);
  const sonifier = useRef(new Sonifier());
  const [playing, setPlaying] = useState(false);
  const [, setTick] = useState(0);
  const finishedRef = useRef(onFinished);
  finishedRef.current = onFinished;

  const curves = (): { prediction: Point2D[]; nature: Point2D[]; ideal: Point2D[] } => ({
    prediction: analysis === null ? [] : displayCurve(analysis.sketch),
    nature: analysis?.result.measuredCurvePoints ?? [],
    ideal: analysis?.result.idealCurvePoints ?? [],
  });

  const render = (x: number) => {
    const c = curves();
    const chart = chartRef.current;
    if (chart !== null) {
      const prepared = prepareCanvas(chart);
      if (prepared !== null) {
        const { ctx, width, height } = prepared;
        const frame = frameFor(width, height, type);
        drawAxes(ctx, frame, type);
        drawCurve(ctx, frame, c.ideal, "ideal");
        drawCurve(ctx, frame, c.prediction, "prediction");
        drawCurve(ctx, frame, c.nature, "nature", x);
        if (x > 0 && x < 1) drawPlayhead(ctx, frame, x);
      }
    }
    const scene = sceneRef.current;
    if (scene !== null) drawScene(scene, type, [curveAt(c.prediction, x), analysis === null ? null : curveAt(c.nature, x), curveAt(c.ideal, x)]);
    return c;
  };

  const stop = () => {
    if (rafRef.current !== null) cancelAnimationFrame(rafRef.current);
    rafRef.current = null;
    sonifier.current.stop();
    setPlaying(false);
  };

  const finish = () => {
    stop();
    progressRef.current = 1;
    render(1);
    finishedRef.current();
  };

  // Start playback for each new run.
  useEffect(() => {
    if (analysis === null || runId === 0) {
      render(progressRef.current);
      return;
    }
    const reduce = window.matchMedia?.("(prefers-reduced-motion: reduce)").matches ?? false;
    if (reduce || playbackSec <= 0) {
      finish();
      return;
    }
    if (sound) sonifier.current.start();
    setPlaying(true);
    const t0 = performance.now();
    const step = (now: number) => {
      const x = Math.min(1, (now - t0) / 1000 / playbackSec);
      progressRef.current = x;
      const c = render(x);
      if (sound) sonifier.current.update(curveAt(c.prediction, x), curveAt(c.nature, x), type);
      if (x >= 1) finish();
      else rafRef.current = requestAnimationFrame(step);
    };
    rafRef.current = requestAnimationFrame(step);
    return stop;
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [runId]);

  useEffect(() => {
    if (rafRef.current === null) render(progressRef.current);
  });

  useEffect(() => {
    const ro = typeof ResizeObserver === "undefined" ? null : new ResizeObserver(() => setTick((t) => t + 1));
    if (chartRef.current !== null) ro?.observe(chartRef.current);
    return () => {
      ro?.disconnect();
      stop();
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const ds = DATASETS[datasetId];
  return (
    <section className="card" aria-labelledby="observe-h">
      <h2 id="observe-h">
        <span className="step" aria-hidden="true">2</span> Observe
      </h2>
      <fieldset className="datasets">
        <legend>Recorded run</legend>
        <div className="row">
          {datasetChoices.map((id) => (
            <label key={id} className="chip">
              <input type="radio" name="dataset" checked={id === datasetId} onChange={() => onDataset(id)} disabled={playing} />
              {DATASETS[id].label}
            </label>
          ))}
        </div>
      </fieldset>
      <p className="hint">{ds.description}</p>
      {analysis === null ? (
        <p className="observe-empty" role="status">
          Nothing to watch yet. Press <strong>Run the experiment</strong> and your curve and nature's will play out here.
        </p>
      ) : null}
      <canvas
        ref={sceneRef}
        className="scene"
        role="img"
        aria-label={type === "BALL_BOUNCE" ? "Three balls side by side: your prediction, nature and the ideal elastic bounce." : "Three pendulums side by side: your prediction, nature and the ideal undamped swing."}
      />
      <canvas
        ref={chartRef}
        className="chart"
        role="img"
        aria-label="Chart of normalized height or angle against time: nature as a solid red line, your prediction in violet and the textbook ideal as a dashed grey line."
      />
      <ul className="legend" aria-label="Chart legend">
        <li>
          <i className="key nature" aria-hidden="true" />
          Nature (measured)
        </li>
        <li>
          <i className="key prediction" aria-hidden="true" />
          Your prediction
        </li>
        <li>
          <i className="key ideal" aria-hidden="true" />
          Textbook ideal
        </li>
      </ul>
      <div className="row">
        {playing ? (
          <button type="button" className="btn secondary" onClick={finish}>
            Skip to result
          </button>
        ) : null}
        <button
          type="button"
          className="btn secondary"
          aria-pressed={sound}
          onClick={() => {
            if (sound) sonifier.current.stop();
            onSound(!sound);
          }}
        >
          Sound {sound ? "on" : "off"}
        </button>
      </div>
      <p className="hint small">
        Playback {speedLabel} at 60 FPS. With sound on, the left ear plays your prediction and the right ear plays nature: the pitch
        follows each curve.
      </p>
      <p className="visually-hidden" aria-live="polite">
        {playing ? "Playing the recorded run." : analysis !== null ? "Playback finished." : ""}
      </p>
    </section>
  );
}

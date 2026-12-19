import { useEffect, useMemo, useRef, useState } from "react";
import { EXPERIMENT_TYPES, type ExperimentType } from "../contracts";
import { isRecord, readStored, writeStored, type Validator } from "../lib/storage";
import { useToast } from "./Toast";
import {
  GOAL_TITLE,
  QUANTITY_LABEL,
  QUANTITY_UNIT,
  canSolve,
  editQuestion,
  goalExperiment,
  isLowConfidence,
  num,
  parseQuestion,
  quantityBelongs,
  solveQuestion,
  withUnit,
  type Goal,
  type ParsedQuestion,
  type Quantity,
  type TextbookSolution,
} from "../textbook/textbook";
import { extract } from "../ncert/extract";
import { solveThroughBridge } from "../ncert/bridge";
import type { BridgeResult } from "../ncert/types";
import { NcertPanel } from "./NcertPanel";
import { curveAt, drawAxes, drawCurve, drawPlayhead, frameFor, prepareCanvas } from "./draw";
import { FLOOR, IDEAL, INK, INK_MUTED, NATURE, PREDICTION } from "./theme";

export const SAMPLE_QUESTIONS: { label: string; text: string }[] = [
  {
    label: "Bounce: height after 3 bounces",
    text: "A ball is dropped from a height of 2 m. If the coefficient of restitution is 0.8, find the height to which it rises after the third bounce.",
  },
  {
    label: "Pendulum: period and speed",
    text: "A simple pendulum of length 1.5 m is pulled aside to 25° and released. Find its time period and the speed of the bob at the lowest point.",
  },
  {
    label: "Bounce: total distance",
    text: "A ball falls from 5 m and loses 36% of its energy at each bounce. Find the total distance travelled by the ball before it comes to rest. (Take g = 10 m/s2)",
  },
  { label: "NCERT: braking car", text: "A car moving at 20 m/s is brought to rest by applying brakes with a retardation of 4 m/s². Find the distance covered before it stops." },
  { label: "NCERT: projectile range", text: "A ball is thrown with a speed of 20 m/s at an angle of 30° above the horizontal. Find the time of flight and the range. (Take g = 9.8 m/s²)" },
  { label: "NCERT: concave mirror", text: "An object is placed 30 cm in front of a concave mirror of focal length 10 cm. Find the image distance and the magnification." },
];

const ALL_QUANTITIES = Object.keys(QUANTITY_LABEL) as Quantity[];
const ALL_GOALS = Object.keys(GOAL_TITLE) as Goal[];
const EXPERIMENT_LABEL: Record<ExperimentType, string> = { BALL_BOUNCE: "Ball bounce", DAMPED_PENDULUM: "Pendulum" };

const reducedMotion = () =>
  typeof window !== "undefined" && typeof window.matchMedia === "function" && window.matchMedia("(prefers-reduced-motion: reduce)").matches;

function valuesOf(q: ParsedQuestion): Partial<Record<Quantity, string>> {
  const out: Partial<Record<Quantity, string>> = {};
  for (const k of q.knowns) out[k.quantity] = String(Number(k.value.toPrecision(6)));
  return out;
}

function statusMessage(q: ParsedQuestion): string {
  switch (q.status) {
    case "UNREADABLE":
      return "I could not find a physics question in that text. Try typing it again, or pick a sample below.";
    case "UNSUPPORTED":
      return `This looks like ${q.unsupportedTopic ?? "a topic"} question. PrayogLens only solves ball-bounce and pendulum problems, so I will not guess at it.`;
    case "NEEDS_VALUES":
      return "I matched the problem but some values are missing. Fill them in below, then solve.";
    default:
      return isLowConfidence(q)
        ? "I matched the problem, but I am not sure I read every number right. Check the values below, then solve."
        : "Matched a known problem type. Here is the worked solution.";
  }
}

function diagramDescription(s: TextbookSolution): string {
  const d = s.diagram;
  if (d.kind === "bounce") {
    const hs = s.apexHeights.slice(0, 4).map((h, i) => `h${i} = ${withUnit(h, "m")}`).join(", ");
    return `Bounce diagram: a ball dropped from ${withUnit(d.h0, "m")}, hitting the floor at ${withUnit(d.impactSpeed, "m/s")}. ${d.e === null ? "Without e the bounces are unknown." : `Apex heights ${hs}.`}`;
  }
  return `Pendulum diagram: string length ${withUnit(d.lengthM, "m")}, released from ${withUnit(d.thetaDeg, "°")}, period ${withUnit(d.periodSec, "s")}${d.massKg === null ? "" : `, bob mass ${withUnit(d.massKg, "kg")}`}.`;
}

function drawDiagram(canvas: HTMLCanvasElement, s: TextbookSolution, x: number) {
  const prepared = prepareCanvas(canvas);
  if (prepared === null) return;
  const { ctx, width, height } = prepared;
  const d = s.diagram;
  ctx.font = "700 12px system-ui, sans-serif";
  ctx.textBaseline = "middle";
  if (d.kind === "bounce") {
    const floorY = height - 22;
    const top = 22;
    const r = 9;
    const scale = (floorY - top - r) / 1;
    ctx.strokeStyle = FLOOR;
    ctx.lineWidth = 3;
    ctx.beginPath();
    ctx.moveTo(12, floorY);
    ctx.lineTo(width - 12, floorY);
    ctx.stroke();
    ctx.fillStyle = INK_MUTED;
    ctx.fillText("floor", 14, floorY + 12);
    // No-loss line: a perfect bounce would come back to h₀ every time.
    ctx.setLineDash([6, 5]);
    ctx.strokeStyle = IDEAL;
    ctx.lineWidth = 1.5;
    ctx.beginPath();
    ctx.moveTo(48, floorY - scale);
    ctx.lineTo(width - 12, floorY - scale);
    ctx.stroke();
    ctx.setLineDash([]);
    ctx.fillStyle = IDEAL;
    ctx.textAlign = "right";
    ctx.fillText("no loss", width - 14, floorY - scale - 9);
    // Path traced so far.
    const left = 56;
    const span = width - left - 20;
    ctx.strokeStyle = NATURE;
    ctx.lineWidth = 2.5;
    ctx.beginPath();
    s.curve.forEach((p, i) => {
      if (p.x > x) return;
      const px = left + p.x * span;
      const py = floorY - r - p.y * (scale - r);
      if (i === 0) ctx.moveTo(px, py);
      else ctx.lineTo(px, py);
    });
    ctx.stroke();
    // Apex labels and dimension marks.
    ctx.textAlign = "center";
    ctx.fillStyle = INK;
    const apexXs: number[] = [0];
    for (let i = 1; i < s.curve.length - 1; i++) {
      const a = s.curve[i - 1]!;
      const b = s.curve[i]!;
      const c = s.curve[i + 1]!;
      if (b.y >= a.y && b.y > c.y && b.y > 0.01) apexXs.push(b.x);
    }
    s.apexHeights.slice(0, 5).forEach((h, i) => {
      const ax = apexXs[i];
      if (ax === undefined || ax > x + 1e-6) return;
      const px = left + ax * span;
      const py = floorY - r - (h / d.h0) * (scale - r);
      ctx.fillText(`h${i} = ${withUnit(h, "m")}`, px, Math.max(10, py - 16));
    });
    // h₀ dimension on the left.
    ctx.strokeStyle = INK;
    ctx.lineWidth = 1.5;
    ctx.beginPath();
    ctx.moveTo(30, floorY);
    ctx.lineTo(30, floorY - scale);
    ctx.moveTo(25, floorY - scale);
    ctx.lineTo(35, floorY - scale);
    ctx.moveTo(25, floorY);
    ctx.lineTo(35, floorY);
    ctx.stroke();
    ctx.save();
    ctx.translate(18, floorY - scale / 2);
    ctx.rotate(-Math.PI / 2);
    ctx.fillText(`h₀ = ${withUnit(d.h0, "m")}`, 0, 0);
    ctx.restore();
    // Ball.
    const y = curveAt(s.curve, x) ?? 1;
    const bx = left + x * span;
    const by = floorY - r - y * (scale - r);
    ctx.fillStyle = NATURE;
    ctx.beginPath();
    ctx.arc(bx, by, r, 0, Math.PI * 2);
    ctx.fill();
    if (x < 0.02) {
      ctx.fillStyle = PREDICTION;
      ctx.textAlign = "left";
      ctx.fillText(`v = ${withUnit(d.impactSpeed, "m/s")} at the floor`, left + 16, floorY - 14);
    }
    return;
  }
  // Pendulum.
  const pivotX = width / 2;
  const pivotY = 18;
  const len = Math.min(height - 60, width * 0.55);
  const th0 = (d.thetaDeg * Math.PI) / 180;
  const theta = (curveAt(s.curve, x) ?? 1) * th0;
  ctx.fillStyle = INK;
  ctx.fillRect(pivotX - 40, pivotY - 6, 80, 6);
  // Rest line and release line.
  ctx.setLineDash([5, 5]);
  ctx.strokeStyle = IDEAL;
  ctx.lineWidth = 1.5;
  ctx.beginPath();
  ctx.moveTo(pivotX, pivotY);
  ctx.lineTo(pivotX, pivotY + len + 14);
  ctx.moveTo(pivotX, pivotY);
  ctx.lineTo(pivotX + Math.sin(th0) * len, pivotY + Math.cos(th0) * len);
  ctx.stroke();
  ctx.setLineDash([]);
  // Angle arc.
  ctx.strokeStyle = PREDICTION;
  ctx.lineWidth = 2;
  ctx.beginPath();
  ctx.arc(pivotX, pivotY, 34, Math.PI / 2 - th0, Math.PI / 2);
  ctx.stroke();
  ctx.fillStyle = PREDICTION;
  ctx.textAlign = "left";
  ctx.fillText(`θ₀ = ${withUnit(d.thetaDeg, "°")}${d.angleGiven ? "" : " (assumed)"}`, pivotX + 8 + Math.sin(th0 / 2) * 40, pivotY + 10 + Math.cos(th0 / 2) * 40);
  // String and bob.
  const bx = pivotX + Math.sin(theta) * len;
  const by = pivotY + Math.cos(theta) * len;
  ctx.strokeStyle = INK;
  ctx.lineWidth = 2;
  ctx.beginPath();
  ctx.moveTo(pivotX, pivotY);
  ctx.lineTo(bx, by);
  ctx.stroke();
  ctx.fillStyle = NATURE;
  ctx.beginPath();
  ctx.arc(bx, by, 11, 0, Math.PI * 2);
  ctx.fill();
  ctx.fillStyle = INK;
  ctx.textAlign = "right";
  ctx.fillText(`L = ${withUnit(d.lengthM, "m")}`, pivotX - 8, pivotY + len / 2);
  ctx.textAlign = "center";
  const mass = d.massKg === null ? "" : `m = ${withUnit(d.massKg, "kg")} · `;
  ctx.fillText(`${mass}T = ${withUnit(d.periodSec, "s")}`, pivotX, height - 10);
}

function drawGraph(canvas: HTMLCanvasElement, s: TextbookSolution, x: number) {
  const prepared = prepareCanvas(canvas);
  if (prepared === null) return;
  const { ctx, width, height } = prepared;
  const frame = frameFor(width, height, s.experiment);
  drawAxes(ctx, frame, s.experiment);
  if (s.idealCurve.length > 1) drawCurve(ctx, frame, s.idealCurve, "ideal");
  drawCurve(ctx, frame, s.curve, "nature", x);
  drawPlayhead(ctx, frame, x);
}

function SolutionView({ solution }: { solution: TextbookSolution }) {
  const diagram = useRef<HTMLCanvasElement>(null);
  const graph = useRef<HTMLCanvasElement>(null);
  const [playId, setPlayId] = useState(0);
  const [playing, setPlaying] = useState(false);

  useEffect(() => {
    const paint = (x: number) => {
      if (diagram.current) drawDiagram(diagram.current, solution, x);
      if (graph.current) drawGraph(graph.current, solution, x);
    };
    if (reducedMotion()) {
      paint(1);
      setPlaying(false);
      return;
    }
    const seconds = Math.min(8, Math.max(3, solution.windowSec));
    let raf = 0;
    const t0 = performance.now();
    setPlaying(true);
    const frame = (now: number) => {
      const x = Math.min(1, (now - t0) / 1000 / seconds);
      paint(x);
      if (x < 1) raf = requestAnimationFrame(frame);
      else setPlaying(false);
    };
    raf = requestAnimationFrame(frame);
    const onResize = () => paint(1);
    window.addEventListener("resize", onResize);
    return () => {
      cancelAnimationFrame(raf);
      window.removeEventListener("resize", onResize);
    };
  }, [solution, playId]);

  const s = solution;
  return (
    <div className="solution">
      <h3>{s.answers.length > 0 ? "Answer" : "What these values give so far"}</h3>
      {s.answers.length > 0 ? (
        <ul className="answers" aria-label="Answers">
          {s.answers.map((a) => (
            <li key={a.key}>
              <span>{a.label}</span> <strong>{a.display}</strong>
            </li>
          ))}
        </ul>
      ) : (
        <p className="hint">Nothing asked for could be worked out yet, so nothing is guessed. The numbers below are what is known.</p>
      )}
      <div className="sim-grid">
        <figure>
          <canvas ref={diagram} className="diagram" role="img" aria-label={diagramDescription(s)} />
          <figcaption className="small">Labelled diagram, animated with the solver's numbers.</figcaption>
        </figure>
        <figure>
          <canvas
            ref={graph}
            className="chart"
            role="img"
            aria-label={s.experiment === "BALL_BOUNCE" ? "Height against time. Each bounce is lower than the last; the dashed line is a ball that never loses energy." : "Angle against time. The solid line is this pendulum; the dashed line is a small, undamped swing."}
          />
          <figcaption>
            <ul className="legend">
              <li>
                <span className="key nature" aria-hidden="true" />
                This problem
              </li>
              {s.idealCurve.length > 1 && (
                <li>
                  <span className="key ideal" aria-hidden="true" />
                  {s.experiment === "BALL_BOUNCE" ? "No energy lost" : "Small, undamped swing"}
                </li>
              )}
            </ul>
          </figcaption>
        </figure>
      </div>
      <button type="button" className="btn secondary" onClick={() => setPlayId((n) => n + 1)} disabled={playing}>
        {playing ? "Playing…" : "Replay simulation"}
      </button>

      {s.steps.length > 0 && (
        <>
          <h3>Worked solution</h3>
          <ol className="steps">
            {s.steps.map((st) => (
              <li key={st.title}>
                <strong>{st.title}</strong>
                <div className="formula">{st.formula}</div>
                <div>{st.working}</div>
              </li>
            ))}
          </ol>
        </>
      )}

      <section className="intuition" aria-label="Intuition">
        <h3>Intuition vs. Nature</h3>
        <p className="observation">{s.payload.observation}</p>
        <ul className="questions">
          {s.payload.socraticQuestions.map((qq) => (
            <li key={qq}>{qq}</li>
          ))}
        </ul>
        <p>
          <strong>Next step:</strong> {s.payload.nextStep}
        </p>
        <p className="small">
          Grounded template coach: every number above comes from the solver. In the Android app an on-device model may reword it, and
          any number it says is checked against these values within 2% first.
        </p>
      </section>

      <h3>Cross-check with the lab solvers</h3>
      <p className="status">{s.check.passed ? "✓ The lab solvers agree with this answer." : "The lab solvers disagree with this answer; treat it with care."}</p>
      <ul className="notes">
        {s.check.lines.map((l) => (
          <li key={l}>{l}</li>
        ))}
      </ul>

      {s.extras.length > 0 && (
        <table className="facts">
          <caption>Also worked out</caption>
          <tbody>
            {s.extras.map((x) => (
              <tr key={x.key}>
                <th scope="row">{x.label}</th>
                <td>{x.display}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {s.assumptions.length > 0 && (
        <>
          <h3>Assumptions</h3>
          <ul className="notes">
            {s.assumptions.map((a) => (
              <li key={a}>{a}</li>
            ))}
          </ul>
        </>
      )}
    </div>
  );
}

interface SavedQuestion {
  text: string;
  read: boolean;
  experiment: ExperimentType;
  fields: Partial<Record<Quantity, string>>;
  goals: Goal[];
  solved: boolean;
}

const EMPTY_QUESTION: SavedQuestion = { text: "", read: false, experiment: "BALL_BOUNCE", fields: {}, goals: [], solved: false };

const validateSaved: Validator<SavedQuestion> = (v) => {
  if (!isRecord(v) || typeof v.text !== "string" || v.text.length > 4000) return null;
  const experiment = EXPERIMENT_TYPES.includes(v.experiment as ExperimentType) ? (v.experiment as ExperimentType) : "BALL_BOUNCE";
  const fields: Partial<Record<Quantity, string>> = {};
  if (isRecord(v.fields)) {
    for (const k of ALL_QUANTITIES) {
      const f = v.fields[k];
      if (typeof f === "string" && f.length <= 24) fields[k] = f;
    }
  }
  const goals = Array.isArray(v.goals) ? v.goals.filter((g): g is Goal => ALL_GOALS.includes(g as Goal)) : [];
  return { text: v.text, read: v.read === true, experiment, fields, goals, solved: v.solved === true };
};

function editedFrom(parsed: ParsedQuestion | null, experiment: ExperimentType, fields: Partial<Record<Quantity, string>>, goals: Goal[]) {
  if (parsed === null || parsed.status === "UNREADABLE") return null;
  const values: Partial<Record<Quantity, number>> = {};
  for (const [k, v] of Object.entries(fields) as [Quantity, string][]) {
    const n = Number(v.trim().replace(",", "."));
    if (v.trim() !== "" && Number.isFinite(n) && quantityBelongs(k, experiment)) values[k] = n;
  }
  return editQuestion(parsed, experiment, values, goals.filter((g) => goalExperiment(g) === experiment));
}

const isBadNumber = (v: string): boolean => {
  const t = v.trim();
  return t !== "" && !Number.isFinite(Number(t.replace(",", ".")));
};

/** The saved question is re-read from its text on load, then the user's edits are laid back on top. */
function restoreQuestion() {
  const saved = readStored("question", validateSaved) ?? EMPTY_QUESTION;
  const parsed = saved.read && saved.text.trim() !== "" ? parseQuestion(saved.text) : null;
  const edited = parsed === null ? null : editedFrom(parsed, saved.experiment, saved.fields, saved.goals);
  const solution = saved.solved && edited !== null && canSolve(edited) ? solveQuestion(edited) : null;
  return { saved, parsed, solution };
}

export function QuestionPanel() {
  const [initial] = useState(restoreQuestion);
  const { toast } = useToast();
  const [text, setText] = useState(initial.saved.text);
  const [parsed, setParsed] = useState<ParsedQuestion | null>(initial.parsed);
  const [experiment, setExperiment] = useState<ExperimentType>(initial.parsed === null ? "BALL_BOUNCE" : initial.saved.experiment);
  const [fields, setFields] = useState<Partial<Record<Quantity, string>>>(initial.parsed === null ? {} : initial.saved.fields);
  const [goals, setGoals] = useState<Goal[]>(initial.parsed === null ? [] : initial.saved.goals);
  const [solution, setSolution] = useState<TextbookSolution | null>(initial.solution);
  // Class 9-12 questions go through the NCERT reader, deterministic solver and animation player.
  const [ncert, setNcert] = useState<BridgeResult | null>(null);

  useEffect(() => {
    writeStored("question", { text, read: parsed !== null, experiment, fields, goals, solved: solution !== null } satisfies SavedQuestion);
  }, [text, parsed, experiment, fields, goals, solution]);

  const read = (raw: string) => {
    const q = parseQuestion(raw);
    // Lab questions (bounce / damped pendulum) keep the original path; anything else is tried as NCERT.
    if (!(q.experiment !== null && q.status === "READY")) {
      const spec = extract(raw);
      if (spec !== null) {
        const out = solveThroughBridge(spec);
        setNcert(out);
        if (out.kind === "solved") {
          setParsed(null); setSolution(null); setFields({}); setGoals([]);
          return;
        }
        toast(out.message, "info");
        return;
      }
    }
    setNcert(null);
    setParsed(q);
    setExperiment(q.experiment ?? "BALL_BOUNCE");
    setFields(valuesOf(q));
    setGoals(q.goals);
    const solved = q.status === "READY" && !isLowConfidence(q);
    setSolution(solved ? solveQuestion(q) : null);
    if (q.status === "UNREADABLE" || q.status === "UNSUPPORTED") toast("I could not solve that one. See the note below the question.", "info");
  };

  const clear = () => {
    setNcert(null);
    setText("");
    setParsed(null);
    setFields({});
    setGoals([]);
    setSolution(null);
    setExperiment("BALL_BOUNCE");
    toast("Question cleared.", "info");
  };

  const edited = useMemo(() => editedFrom(parsed, experiment, fields, goals), [parsed, experiment, fields, goals]);

  const solvable = edited !== null && canSolve(edited);

  return (
    <section className="card question" aria-labelledby="question-title">
      <h2 id="question-title">
        <span className="step" aria-hidden="true">
          ?
        </span>
        Solve a textbook question
      </h2>
      <p className="hint">
        Type or paste a ball-bounce or pendulum problem. You get a labelled diagram, a simulation, the worked answer and the intuition
        behind it. Everything runs in your browser; nothing is sent anywhere.
      </p>
      <label htmlFor="question-text" className="field-label">
        Question
      </label>
      <textarea
        id="question-text"
        className="question-text"
        rows={4}
        value={text}
        onChange={(e) => setText(e.target.value)}
        maxLength={2000}
        placeholder="A ball is dropped from a height of 2 m with e = 0.8. Find the height after the third bounce."
      />
      <div className="row">
        <button type="button" className="btn primary" onClick={() => read(text)} disabled={text.trim() === ""}>
          Read question
        </button>
        {text !== "" || parsed !== null ? (
          <button type="button" className="btn secondary" onClick={clear}>
            Clear
          </button>
        ) : null}
      </div>
      <div className="row" role="group" aria-label="Sample questions">
        {SAMPLE_QUESTIONS.map((q) => (
          <button
            key={q.label}
            type="button"
            className="pill"
            onClick={() => {
              setText(q.text);
              read(q.text);
            }}
          >
            {q.label}
          </button>
        ))}
      </div>

      {ncert !== null && ncert.kind !== "solved" && (
        <p className="status" role="status">{ncert.message}</p>
      )}
      {ncert !== null && ncert.kind === "solved" && <NcertPanel solution={ncert.solution} scene={ncert.scene} />}

      {parsed !== null && (
        <div aria-live="polite">
          <p className="status">{statusMessage(parsed)}</p>
          {parsed.notes.length > 0 && (
            <ul className="notes">
              {parsed.notes.map((n) => (
                <li key={n}>{n}</li>
              ))}
            </ul>
          )}
        </div>
      )}

      {parsed !== null && parsed.status !== "UNREADABLE" && parsed.status !== "UNSUPPORTED" && (
        <details open={solution === null}>
          <summary>Check or edit the values I read</summary>
          <div className="experiments" role="group" aria-label="Problem type">
            {(["BALL_BOUNCE", "DAMPED_PENDULUM"] as const).map((t) => (
              <button key={t} type="button" className="seg" aria-pressed={experiment === t} onClick={() => setExperiment(t)}>
                {EXPERIMENT_LABEL[t]}
              </button>
            ))}
          </div>
          <div className="value-grid">
            {ALL_QUANTITIES.filter((k) => quantityBelongs(k, experiment)).map((k) => {
              const source = parsed.knowns.find((x) => x.quantity === k)?.source;
              return (
                <label key={k} className="value-field">
                  <span>
                    {QUANTITY_LABEL[k]}
                    {QUANTITY_UNIT[k] ? ` (${QUANTITY_UNIT[k]})` : ""}
                  </span>
                  <input
                    inputMode="decimal"
                    value={fields[k] ?? ""}
                    onChange={(e) => setFields((f) => ({ ...f, [k]: e.target.value }))}
                    aria-invalid={isBadNumber(fields[k] ?? "") || undefined}
                    aria-describedby={[source ? `src-${k}` : "", isBadNumber(fields[k] ?? "") ? `err-${k}` : ""].filter(Boolean).join(" ") || undefined}
                  />
                  {isBadNumber(fields[k] ?? "") && (
                    <span id={`err-${k}`} className="small field-error" role="alert">
                      Enter a number, such as 2 or 0.8.
                    </span>
                  )}
                  {source && (
                    <span id={`src-${k}`} className="small source">
                      read from “{source}”
                    </span>
                  )}
                </label>
              );
            })}
          </div>
          <fieldset>
            <legend>What to find</legend>
            <div className="row">
              {ALL_GOALS.filter((g) => goalExperiment(g) === experiment).map((g) => (
                <label key={g} className="chip">
                  <input
                    type="checkbox"
                    checked={goals.includes(g)}
                    onChange={(e) => setGoals((gs) => (e.target.checked ? [...gs, g] : gs.filter((x) => x !== g)))}
                  />
                  {GOAL_TITLE[g]}
                </label>
              ))}
            </div>
          </fieldset>
          {edited !== null && edited.status === "NEEDS_VALUES" && <p className="hint">Some of the goals still need a value. Fill them in to get those answers.</p>}
          <button
            type="button"
            className="btn primary wide"
            disabled={!solvable}
            onClick={() => edited !== null && setSolution(solveQuestion(edited))}
          >
            {edited?.status === "READY" ? "Solve with these values" : "Show what these values give so far"}
          </button>
          {!solvable && (
            <p className="hint small">
              {experiment === "BALL_BOUNCE" ? "Add the drop height to start." : "Add the string length (or the period) to start."}
            </p>
          )}
        </details>
      )}

      {solution !== null && <SolutionView solution={solution} />}
      {solution !== null && (
        <p className="small">
          Mode: {solution.mode === "MATCHED" ? "matched a known problem type" : "tutor path (only part of the question could be solved)"} ·
          read confidence {num((edited ?? parsed)?.confidence ?? 1)}
        </p>
      )}
    </section>
  );
}

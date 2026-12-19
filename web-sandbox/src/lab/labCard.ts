/**
 * Self-contained, offline HTML "Lab Card" for one run: inline CSS and SVG only, no scripts, no
 * external requests. Everything numeric is copied from the PhysicsResult / grounded facts.
 */
import type { Point2D } from "../contracts";
import { DATASETS } from "../data/datasets";
import { displayCurve } from "../sketch/sketchMath";
import { CODE_LABEL, FACT_LABEL, residualJson, type Analysis } from "./analysis";
import { IDEAL, INK, INK_MUTED, NATURE, PAPER, PREDICTION } from "../ui/theme";

const W = 640;
const H = 240;
const M = 28;

function esc(s: string): string {
  return s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");
}

function polyline(points: readonly Point2D[], signed: boolean, color: string, width: number, dash: string): string {
  if (points.length < 2) return "";
  const pw = W - 2 * M;
  const ph = H - 2 * M;
  const step = Math.max(1, Math.floor(points.length / 160));
  const coords: string[] = [];
  points.forEach((p, i) => {
    if (i % step !== 0 && i !== points.length - 1) return;
    const x = M + p.x * pw;
    const y = signed ? M + ph / 2 - (p.y * ph) / 2 : H - M - p.y * ph;
    coords.push(`${x.toFixed(1)},${y.toFixed(1)}`);
  });
  const d = dash === "" ? "" : ` stroke-dasharray="${dash}"`;
  return `<polyline fill="none" stroke="${color}" stroke-width="${width}" stroke-linejoin="round"${d} points="${coords.join(" ")}"/>`;
}

export function labCardHtml(a: Analysis, generatedAt: Date): string {
  const ds = DATASETS[a.datasetId];
  const r = a.result;
  const p = a.payload;
  const signed = r.experimentType === "DAMPED_PENDULUM";
  const title = r.experimentType === "BALL_BOUNCE" ? "Ball bounce and restitution" : "Damped pendulum";
  const chart =
    `<svg viewBox="0 0 ${W} ${H}" width="100%" role="img" aria-label="Measured curve, prediction and textbook ideal">` +
    `<rect x="${M}" y="${M}" width="${W - 2 * M}" height="${H - 2 * M}" fill="none" stroke="#d9d2c3"/>` +
    polyline(r.idealCurvePoints, signed, IDEAL, 2, "7 6") +
    polyline(displayCurve(a.sketch), signed, PREDICTION, 3, "") +
    polyline(r.measuredCurvePoints, signed, NATURE, 3.5, "") +
    `</svg>`;
  const facts = p.facts
    .map((f) => `<tr><th scope="row">${esc(FACT_LABEL[f.key] ?? f.key)}</th><td>${esc(f.display)}</td></tr>`)
    .join("");
  const questions = p.socraticQuestions.map((q) => `<li>${esc(q)}</li>`).join("");
  const warnings = r.measurementWarnings.map((w) => `<li>${esc(w)}</li>`).join("");
  const probe = a.massProbe === null ? "not answered" : a.massProbe.replace(/_/g, " ").toLowerCase();
  const prediction =
    a.sketch === null
      ? "No prediction drawn"
      : a.sketch.normalizedPoints.length >= 2 && a.sketch.predictedPeaks.length === 0
        ? "Drawn curve"
        : `Each ${signed ? "swing" : "bounce"} keeps ${Math.round((a.sketch.predictedPeaks[0] ?? 0) * 100)}% (slider)`;

  return `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>PrayogLens Lab Card: ${esc(title)}</title>
<style>
body{margin:0;background:${PAPER};color:${INK};font:16px/1.5 system-ui,-apple-system,"Segoe UI",Roboto,sans-serif}
main{max-width:720px;margin:0 auto;padding:24px 16px}
h1{font-size:1.6rem;margin:0 0 4px}
h2{font-size:1.1rem;margin:24px 0 8px}
.meta{color:${INK_MUTED};margin:0}
.tag{display:inline-block;border:2px solid ${INK};border-radius:999px;padding:2px 12px;font-weight:700;margin:12px 0 0}
table{border-collapse:collapse;width:100%}
th,td{text-align:left;padding:6px 8px;border-bottom:1px solid #d9d2c3}
pre{background:#fff;border:1px solid #d9d2c3;padding:12px;overflow-x:auto;font-size:13px}
.legend span{margin-right:16px;font-weight:600}
.k{display:inline-block;width:22px;height:0;border-top-width:4px;border-top-style:solid;vertical-align:middle;margin-right:6px}
</style>
</head>
<body>
<main>
<h1>${esc(title)}</h1>
<p class="meta">${esc(ds.label)} · ${esc(ds.description)}</p>
<p class="meta">Generated ${esc(generatedAt.toISOString())} by the PrayogLens Predict web sandbox (offline).</p>
<p class="tag">${esc(p.headline)} · ${esc(CODE_LABEL[p.misconceptionCode])}</p>
<h2>Curves</h2>
${chart}
<p class="legend"><span><i class="k" style="border-top-color:${NATURE}"></i>Nature (measured)</span><span><i class="k" style="border-top-color:${PREDICTION}"></i>Your prediction</span><span><i class="k" style="border-top-color:${IDEAL};border-top-style:dashed"></i>Textbook ideal</span></p>
<h2>Prediction</h2>
<p>${esc(prediction)}. Mass question: ${esc(probe)}.</p>
<h2>What nature did</h2>
<p>${esc(p.observation)}</p>
<ul>${questions}</ul>
<p><strong>Next step:</strong> ${esc(p.nextStep)}</p>
<h2>Grounded facts</h2>
${facts === "" ? "<p>No numbers: the measurement was not clear enough to quote.</p>" : `<table><tbody>${facts}</tbody></table>`}
${warnings === "" ? "" : `<h2>Measurement notes</h2><ul>${warnings}</ul>`}
<h2>Residuals (exact JSON)</h2>
<pre>${esc(residualJson(a))}</pre>
<p class="meta">Numbers come from the deterministic solver (TypeScript port of :core-physics, parity-tested against the Kotlin code). The coach text is a grounded template; no AI model ran.</p>
</main>
</body>
</html>
`;
}

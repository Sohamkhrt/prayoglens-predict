import { useCallback, useEffect, useMemo, useState } from "react";
import type { ExperimentType, MassProbeAnswer, SketchPrediction } from "./contracts";
import { BenchmarksPage } from "./benchmarks/BenchmarksPage";
import { DATASETS, DEFAULT_DATASET, alternateDataset, recordingSeconds, type DatasetId } from "./data/datasets";
import { analyze, type Analysis } from "./lab/analysis";
import { labCardHtml } from "./lab/labCard";
import { fromKeepFraction } from "./sketch/sketchMath";
import { ExplainPanel, type WhatIf } from "./ui/ExplainPanel";
import { ObservePanel } from "./ui/ObservePanel";
import { PredictPanel, type PredictionState } from "./ui/PredictPanel";
import { QuestionPanel } from "./ui/QuestionPanel";

type Route = "lab" | "question" | "benchmarks";

const routeOf = (hash: string): Route => {
  const r = hash.replace(/^#\/?/, "");
  return r === "benchmarks" ? "benchmarks" : r === "question" ? "question" : "lab";
};

const DEFAULT_KEEP: Record<ExperimentType, number> = { BALL_BOUNCE: 85, DAMPED_PENDULUM: 97 };

const initialPrediction = (type: ExperimentType): PredictionState => ({
  keepPct: DEFAULT_KEEP[type],
  sketch: fromKeepFraction(DEFAULT_KEEP[type] / 100, type),
  source: "slider",
});

/** Pendulum recordings are 10 s long; they play at 2× so the whole flow stays short. */
const SPEED: Record<ExperimentType, number> = { BALL_BOUNCE: 1, DAMPED_PENDULUM: 2 };

function whatIfsFor(type: ExperimentType, datasetId: DatasetId): WhatIf[] {
  const alt = DATASETS[alternateDataset(datasetId)];
  if (type === "BALL_BOUNCE") {
    return [
      { id: "swap", label: `What if the floor were ${alt.label.toLowerCase().replace(" floor", "")}?` },
      { id: "noloss", label: "What if no energy were lost?" },
      { id: "linear", label: "What if each bounce lost the same height?" },
    ];
  }
  return [
    { id: "swap", label: `What if I released from ${alt.label.replace(" release", "")}?` },
    { id: "noloss", label: "What if the swing never shrank?" },
    { id: "halving", label: "What if each swing lost half its size?" },
  ];
}

function whatIfInputs(
  w: WhatIf,
  type: ExperimentType,
  datasetId: DatasetId,
  sketch: SketchPrediction | null,
): { datasetId: DatasetId; sketch: SketchPrediction | null } {
  switch (w.id) {
    case "swap":
      return { datasetId: alternateDataset(datasetId), sketch };
    case "noloss":
      return { datasetId, sketch: fromKeepFraction(type === "BALL_BOUNCE" ? 0.98 : 0.995, type) };
    case "linear":
      return { datasetId, sketch: { experimentType: type, normalizedPoints: [], predictedPeaks: [0.8, 0.6, 0.4, 0.2] } };
    default:
      return { datasetId, sketch: fromKeepFraction(0.5, type) };
  }
}

export function App() {
  const [route, setRoute] = useState<Route>(() => routeOf(window.location.hash));
  const [type, setType] = useState<ExperimentType>("BALL_BOUNCE");
  const [datasetId, setDatasetId] = useState<DatasetId>(DEFAULT_DATASET.BALL_BOUNCE);
  const [prediction, setPrediction] = useState<PredictionState>(() => initialPrediction("BALL_BOUNCE"));
  const [massProbe, setMassProbe] = useState<MassProbeAnswer | null>(null);
  const [analysis, setAnalysis] = useState<Analysis | null>(null);
  const [runId, setRunId] = useState(0);
  const [ready, setReady] = useState(false);
  const [whatIf, setWhatIf] = useState<WhatIf | null>(null);

  useEffect(() => {
    const onHash = () => setRoute(routeOf(window.location.hash));
    window.addEventListener("hashchange", onHash);
    return () => window.removeEventListener("hashchange", onHash);
  }, []);

  const start = useCallback((id: DatasetId, sketch: SketchPrediction | null, probe: MassProbeAnswer | null) => {
    setAnalysis(analyze(id, sketch, probe));
    setReady(false);
    setRunId((n) => n + 1);
  }, []);

  const chooseType = (t: ExperimentType) => {
    if (t === type) return;
    setType(t);
    setDatasetId(DEFAULT_DATASET[t]);
    setPrediction(initialPrediction(t));
    setAnalysis(null);
    setWhatIf(null);
    setReady(false);
    setRunId(0);
  };

  const run = () => {
    setWhatIf(null);
    start(datasetId, prediction.sketch, massProbe);
  };

  const onWhatIf = (w: WhatIf) => {
    const inputs = whatIfInputs(w, type, datasetId, prediction.sketch);
    setWhatIf(w);
    start(inputs.datasetId, inputs.sketch, massProbe);
  };

  const back = () => {
    setWhatIf(null);
    start(datasetId, prediction.sketch, massProbe);
  };

  const download = () => {
    if (analysis === null) return;
    const html = labCardHtml(analysis, new Date());
    const url = URL.createObjectURL(new Blob([html], { type: "text/html" }));
    const a = document.createElement("a");
    a.href = url;
    a.download = `prayoglens-lab-card-${analysis.datasetId}.html`;
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  };

  const shownDataset = analysis?.datasetId ?? datasetId;
  const choices = useMemo(
    () => (Object.keys(DATASETS) as DatasetId[]).filter((id) => DATASETS[id].experimentType === type),
    [type],
  );

  return (
    <>
      <a className="skip" href="#main">
        Skip to content
      </a>
      <header className="top">
        <div className="brand">
          <h1>PrayogLens Predict</h1>
          <p className="tagline">Predict it. Watch nature. Explain the gap. Real lab data, running entirely in your browser.</p>
        </div>
        <nav aria-label="Sections">
          <a href="#/" aria-current={route === "lab" ? "page" : undefined} className="navlink">
            Lab
          </a>
          <a href="#/question" aria-current={route === "question" ? "page" : undefined} className="navlink">
            Solve a question
          </a>
          <a href="#/benchmarks" aria-current={route === "benchmarks" ? "page" : undefined} className="navlink">
            Benchmarks
          </a>
        </nav>
      </header>
      <main id="main">
        {route === "benchmarks" ? (
          <BenchmarksPage />
        ) : route === "question" ? (
          <QuestionPanel />
        ) : (
          <>
            <div className="experiments" role="group" aria-label="Experiment">
              {(["BALL_BOUNCE", "DAMPED_PENDULUM"] as const).map((t) => (
                <button key={t} type="button" className="seg" aria-pressed={type === t} onClick={() => chooseType(t)}>
                  {t === "BALL_BOUNCE" ? "Ball bounce" : "Pendulum"}
                </button>
              ))}
            </div>
            <div className="flow">
              <PredictPanel
                type={type}
                prediction={prediction}
                onPrediction={setPrediction}
                massProbe={massProbe}
                onMassProbe={setMassProbe}
                onRun={run}
                running={analysis !== null && !ready}
              />
              <ObservePanel
                type={type}
                datasetId={shownDataset}
                datasetChoices={choices}
                onDataset={(id) => {
                  setDatasetId(id);
                  setWhatIf(null);
                  if (analysis !== null) start(id, prediction.sketch, massProbe);
                }}
                analysis={analysis}
                runId={runId}
                playbackSec={recordingSeconds(shownDataset) / SPEED[type]}
                speedLabel={SPEED[type] === 1 ? "in real time" : `at ${SPEED[type]}× speed`}
                onFinished={() => setReady(true)}
              />
              <ExplainPanel
                analysis={analysis}
                ready={ready}
                whatIfs={whatIfsFor(type, datasetId)}
                activeWhatIf={whatIf}
                onWhatIf={onWhatIf}
                onBack={back}
                onDownload={download}
              />
            </div>
          </>
        )}
      </main>
      <footer className="foot">
        <p>
          Offline-first: no sign-in, no network calls, no tracking. Numbers come from a TypeScript port of the app's Kotlin physics
          solvers, checked against the Kotlin outputs in tests.
        </p>
      </footer>
    </>
  );
}

import { useCallback, useEffect, useRef, useState } from "react";
import { BenchmarksPage } from "./benchmarks/BenchmarksPage";
import { recordingSeconds } from "./data/datasets";
import type { ExperimentType } from "./contracts";
import { labCardHtml } from "./lab/labCard";
import { useLab, whatIfsFor } from "./lab/useLab";
import { ROUTES, hrefFor, titleFor, useRoute } from "./lib/router";
import { Dialog } from "./ui/Dialog";
import { ErrorBoundary } from "./ui/ErrorBoundary";
import { ExplainPanel } from "./ui/ExplainPanel";
import { NotFound } from "./ui/NotFound";
import { ObservePanel } from "./ui/ObservePanel";
import { PredictPanel } from "./ui/PredictPanel";
import { QuestionPanel } from "./ui/QuestionPanel";
import { ToastProvider, useToast } from "./ui/Toast";

/** Pendulum recordings are 10 s long; they play at 2× so the whole flow stays short. */
const SPEED: Record<ExperimentType, number> = { BALL_BOUNCE: 1, DAMPED_PENDULUM: 2 };

const SHORTCUTS: { keys: string; does: string }[] = [
  { keys: "R", does: "Run the experiment (on the Lab page)" },
  { keys: "1 · 2 · 3", does: "Go to Lab · Solve a question · Benchmarks" },
  { keys: "?", does: "Show this list" },
  { keys: "Esc", does: "Close a dialog" },
];

const isTyping = (t: EventTarget | null): boolean =>
  t instanceof HTMLElement && (t.isContentEditable || ["INPUT", "TEXTAREA", "SELECT"].includes(t.tagName) && (t as HTMLInputElement).type !== "range" && (t as HTMLInputElement).type !== "radio" && (t as HTMLInputElement).type !== "checkbox");

function LabView({ lab, onDownload }: { lab: ReturnType<typeof useLab>; onDownload: () => void }) {
  const { session, analysis, ready } = lab;
  const shownDataset = analysis?.datasetId ?? session.datasetId;
  return (
    <>
      <div className="experiments" role="group" aria-label="Experiment">
        {(["BALL_BOUNCE", "DAMPED_PENDULUM"] as const).map((t) => (
          <button key={t} type="button" className="seg" aria-pressed={session.type === t} onClick={() => lab.chooseType(t)}>
            {t === "BALL_BOUNCE" ? "Ball bounce" : "Pendulum"}
          </button>
        ))}
      </div>
      <div className="flow">
        <PredictPanel
          type={session.type}
          prediction={{ keepPct: session.keepPct, sketch: session.sketch, source: session.source }}
          onPrediction={(p) => lab.patch({ keepPct: p.keepPct, sketch: p.sketch, source: p.source })}
          massProbe={session.massProbe}
          onMassProbe={(m) => lab.patch({ massProbe: m })}
          onRun={lab.run}
          running={analysis !== null && !ready}
        />
        <ObservePanel
          type={session.type}
          datasetId={shownDataset}
          datasetChoices={lab.choices}
          onDataset={lab.chooseDataset}
          analysis={analysis}
          runId={lab.runId}
          playbackSec={recordingSeconds(shownDataset) / SPEED[session.type]}
          speedLabel={SPEED[session.type] === 1 ? "in real time" : `at ${SPEED[session.type]}× speed`}
          onFinished={lab.setReady}
          sound={session.sound}
          onSound={(on) => lab.patch({ sound: on })}
        />
        <ExplainPanel
          analysis={analysis}
          ready={ready}
          whatIfs={whatIfsFor(session.type, session.datasetId)}
          activeWhatIf={lab.whatIf}
          onWhatIf={lab.applyWhatIf}
          onBack={lab.back}
          onDownload={onDownload}
          onRun={lab.run}
        />
      </div>
    </>
  );
}

function Shell() {
  const route = useRoute();
  const lab = useLab();
  const { toast } = useToast();
  const [help, setHelp] = useState(false);
  const [confirmReset, setConfirmReset] = useState(false);
  const mainRef = useRef<HTMLElement>(null);
  const firstRoute = useRef(true);

  // Route change: new title, back to the top, and focus moves to the page so screen readers announce it.
  useEffect(() => {
    document.title = titleFor(route);
    if (firstRoute.current) {
      firstRoute.current = false;
      return;
    }
    window.scrollTo({ top: 0 });
    mainRef.current?.focus({ preventScroll: true });
  }, [route]);

  const download = useCallback(() => {
    if (lab.analysis === null) return;
    try {
      const html = labCardHtml(lab.analysis, new Date());
      const url = URL.createObjectURL(new Blob([html], { type: "text/html" }));
      const a = document.createElement("a");
      a.href = url;
      a.download = `prayoglens-lab-card-${lab.analysis.datasetId}.html`;
      document.body.appendChild(a);
      a.click();
      a.remove();
      setTimeout(() => URL.revokeObjectURL(url), 1000);
      toast("Lab Card saved to your downloads.");
    } catch {
      toast("Could not create the Lab Card. Please try again.", "error");
    }
  }, [lab.analysis, toast]);

  const { run } = lab;
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.metaKey || e.ctrlKey || e.altKey || e.defaultPrevented || isTyping(e.target) || document.querySelector("dialog[open]")) return;
      if (e.key === "?") setHelp(true);
      else if (e.key >= "1" && e.key <= String(ROUTES.length)) window.location.hash = hrefFor(ROUTES[Number(e.key) - 1]!.path);
      else if ((e.key === "r" || e.key === "R") && route.id === "lab" && !(e.target instanceof HTMLButtonElement)) run();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [route.id, run]);

  return (
    <>
      <a className="skip" href="#main" onClick={(e) => { e.preventDefault(); mainRef.current?.focus(); }}>
        Skip to content
      </a>
      <header className="top">
        <div className="brand">
          <h1>
            <a href={hrefFor("/")}>
              <img className="brand-mark" src="./icons/icon.svg" alt="" width="36" height="36" />
              PrayogLens Predict
            </a>
          </h1>
          <p className="tagline">Predict it. Watch nature. Explain the gap.</p>
        </div>
        <nav aria-label="Sections">
          {ROUTES.map((r) => (
            <a key={r.id} href={hrefFor(r.path)} aria-current={route.id === r.id ? "page" : undefined} className="navlink">
              {r.label}
            </a>
          ))}
        </nav>
      </header>
      <main id="main" ref={mainRef} tabIndex={-1}>
        <ErrorBoundary resetKey={route.path}>
          <div className="view" key={route.path}>
            {route.id === "benchmarks" ? (
              <BenchmarksPage />
            ) : route.id === "question" ? (
              <QuestionPanel />
            ) : route.id === "notfound" ? (
              <NotFound path={route.path} />
            ) : (
              <LabView lab={lab} onDownload={download} />
            )}
          </div>
        </ErrorBoundary>
      </main>
      <footer className="foot">
        <p>
          Offline-first: no sign-in, no network calls, no tracking. Numbers come from a TypeScript port of the app's Kotlin physics
          solvers, checked against the Kotlin outputs in tests.
        </p>
        <p className="foot-actions">
          <button type="button" className="linklike" onClick={() => setHelp(true)}>
            Keyboard shortcuts
          </button>
          <button type="button" className="linklike" onClick={() => setConfirmReset(true)}>
            Start over
          </button>
        </p>
      </footer>
      <Dialog open={help} title="Keyboard shortcuts" onClose={() => setHelp(false)}>
        <dl className="shortcuts">
          {SHORTCUTS.map((s) => (
            <div key={s.keys}>
              <dt>
                <kbd>{s.keys}</kbd>
              </dt>
              <dd>{s.does}</dd>
            </div>
          ))}
        </dl>
        <form method="dialog" className="row">
          <button className="btn primary" autoFocus>
            Close
          </button>
        </form>
      </Dialog>
      <Dialog open={confirmReset} title="Start over?" onClose={() => setConfirmReset(false)}>
        <p>This clears the saved prediction, the last run and the question you were solving on this device. It cannot be undone.</p>
        <div className="row">
          <button
            type="button"
            className="btn primary"
            onClick={() => {
              lab.reset();
              setConfirmReset(false);
              window.location.hash = hrefFor("/");
              window.location.reload();
            }}
          >
            Clear everything
          </button>
          <form method="dialog">
            <button className="btn secondary" autoFocus>
              Keep my work
            </button>
          </form>
        </div>
      </Dialog>
    </>
  );
}

export function App() {
  return (
    <ToastProvider>
      <Shell />
    </ToastProvider>
  );
}

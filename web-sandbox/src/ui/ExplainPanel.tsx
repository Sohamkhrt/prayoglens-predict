import type { Analysis } from "../lab/analysis";
import { CODE_LABEL, FACT_LABEL, residualJson } from "../lab/analysis";

export interface WhatIf {
  id: string;
  label: string;
}

interface Props {
  analysis: Analysis | null;
  ready: boolean;
  whatIfs: WhatIf[];
  activeWhatIf: WhatIf | null;
  onWhatIf: (w: WhatIf) => void;
  onBack: () => void;
  onDownload: () => void;
  onRun: () => void;
}

export function ExplainPanel({ analysis, ready, whatIfs, activeWhatIf, onWhatIf, onBack, onDownload, onRun }: Props) {
  return (
    <section className="card" aria-labelledby="explain-h">
      <h2 id="explain-h">
        <span className="step" aria-hidden="true">3</span> Explain
      </h2>
      {analysis === null ? (
        <div className="empty">
          <p className="hint">
            New here? Predict what will happen, watch real recorded data play out, then see the gap between your intuition and nature
            explained. Your choices are saved on this device. Make a prediction, or try the starting guess.
          </p>
          <button type="button" className="btn secondary" onClick={onRun}>
            Run with the current prediction
          </button>
        </div>
      ) : !ready ? (
        <div className="empty" aria-busy="true">
          <p className="hint">Watching nature… the explanation appears when the run ends.</p>
          <div className="skeleton" aria-hidden="true" />
          <div className="skeleton short" aria-hidden="true" />
        </div>
      ) : (
        <Explanation
          analysis={analysis}
          whatIfs={whatIfs}
          activeWhatIf={activeWhatIf}
          onWhatIf={onWhatIf}
          onBack={onBack}
          onDownload={onDownload}
        />
      )}
    </section>
  );
}

function Explanation({ analysis, whatIfs, activeWhatIf, onWhatIf, onBack, onDownload }: Omit<Props, "ready" | "analysis" | "onRun"> & { analysis: Analysis }) {
  const p = analysis.payload;
  const r = analysis.result;
  return (
    <div className="explain" aria-live="polite">
      {activeWhatIf !== null ? (
        <div className="whatif-banner">
          <span>What-If: {activeWhatIf.label}</span>
          <button type="button" className="btn secondary" onClick={onBack}>
            Back to my run
          </button>
        </div>
      ) : null}
      <p className="tag">
        <span>{p.headline}</span>
        <span className="tag-code">{CODE_LABEL[p.misconceptionCode]}</span>
      </p>
      <p className="observation">{p.observation}</p>
      <ul className="questions">
        {p.socraticQuestions.map((q) => (
          <li key={q}>{q}</li>
        ))}
      </ul>
      <p>
        <strong>Next step:</strong> {p.nextStep}
      </p>
      {p.facts.length > 0 ? (
        <table className="facts">
          <caption>Grounded facts (the only numbers the coach may say)</caption>
          <tbody>
            {p.facts.map((f) => (
              <tr key={f.key}>
                <th scope="row">{FACT_LABEL[f.key] ?? f.key}</th>
                <td>{f.display}</td>
              </tr>
            ))}
          </tbody>
        </table>
      ) : (
        <p className="hint">No numbers are quoted because the measurement was not clear enough.</p>
      )}
      {r.measurementWarnings.length > 0 ? (
        <div>
          <h3>Measurement notes</h3>
          <ul className="notes">
            {r.measurementWarnings.map((w) => (
              <li key={w}>{w}</li>
            ))}
          </ul>
        </div>
      ) : null}
      <details className="devdata">
        <summary>Residuals (exact JSON)</summary>
        <pre className="json" tabIndex={0} aria-label="Residuals as JSON">
          {residualJson(analysis)}
        </pre>
        <details>
          <summary>Full PhysicsResult JSON</summary>
          <pre className="json" tabIndex={0} aria-label="Full PhysicsResult as JSON">
            {JSON.stringify(r, null, 1)}
          </pre>
        </details>
      </details>
      <h3 id="whatif-h">Ask What-If</h3>
      <div className="row" role="group" aria-labelledby="whatif-h">
        {whatIfs.map((w) => (
          <button
            key={w.id}
            type="button"
            className="pill"
            aria-pressed={activeWhatIf?.id === w.id}
            onClick={() => onWhatIf(w)}
          >
            {w.label}
          </button>
        ))}
      </div>
      <div className="row">
        <button type="button" className="btn primary" onClick={onDownload}>
          Download Lab Card (offline HTML)
        </button>
      </div>
      <p className="hint small">
        Every number above comes from the deterministic solver's JSON. The coach text is a grounded template: no AI model runs in
        the browser.
      </p>
    </div>
  );
}

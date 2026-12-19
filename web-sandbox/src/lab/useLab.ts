import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import type { ExperimentType, MassProbeAnswer, SketchPrediction } from "../contracts";
import { DATASETS, alternateDataset, type DatasetId } from "../data/datasets";
import { clearStored, readStored, writeStored } from "../lib/storage";
import { fromKeepFraction } from "../sketch/sketchMath";
import type { WhatIf } from "../ui/ExplainPanel";
import { analyze, type Analysis } from "./analysis";
import { freshSession, validateSession, type LabSession } from "./session";

const KEY = "lab";

export function whatIfsFor(type: ExperimentType, datasetId: DatasetId): WhatIf[] {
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
  id: string,
  type: ExperimentType,
  datasetId: DatasetId,
  sketch: SketchPrediction | null,
): { datasetId: DatasetId; sketch: SketchPrediction | null } {
  switch (id) {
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

interface Restored {
  session: LabSession;
  analysis: Analysis | null;
  whatIf: WhatIf | null;
}

function restore(): Restored {
  const saved = readStored(KEY, validateSession);
  if (saved === null) return { session: freshSession(), analysis: null, whatIf: null };
  if (!saved.ran) return { session: saved, analysis: null, whatIf: null };
  const whatIf = saved.whatIfId === null ? null : (whatIfsFor(saved.type, saved.datasetId).find((w) => w.id === saved.whatIfId) ?? null);
  const inputs = whatIf === null ? { datasetId: saved.datasetId, sketch: saved.sketch } : whatIfInputs(whatIf.id, saved.type, saved.datasetId, saved.sketch);
  return { session: saved, analysis: analyze(inputs.datasetId, inputs.sketch, saved.massProbe), whatIf };
}

/** All Lab state and actions. The choices persist; the analysis is recomputed deterministically on load. */
export function useLab() {
  const initial = useRef<Restored | null>(null);
  if (initial.current === null) initial.current = restore();
  const [session, setSession] = useState<LabSession>(initial.current.session);
  const [analysis, setAnalysis] = useState<Analysis | null>(initial.current.analysis);
  const [whatIf, setWhatIfState] = useState<WhatIf | null>(initial.current.whatIf);
  const [runId, setRunId] = useState(0);
  // A restored finished run is already "ready": no replay on refresh.
  const [ready, setReady] = useState(initial.current.analysis !== null);

  useEffect(() => {
    writeStored(KEY, { ...session, whatIfId: whatIf?.id ?? null });
  }, [session, whatIf]);

  const patch = useCallback((p: Partial<LabSession>) => setSession((s) => ({ ...s, ...p })), []);

  const start = useCallback((id: DatasetId, sketch: SketchPrediction | null, probe: MassProbeAnswer | null) => {
    setAnalysis(analyze(id, sketch, probe));
    setReady(false);
    setRunId((n) => n + 1);
    setSession((s) => ({ ...s, ran: true }));
  }, []);

  const chooseType = useCallback((t: ExperimentType) => {
    setSession((s) => (s.type === t ? s : { ...freshSession(t), sound: s.sound, massProbe: null }));
    setAnalysis(null);
    setWhatIfState(null);
    setReady(false);
    setRunId(0);
  }, []);

  const run = useCallback(() => {
    setWhatIfState(null);
    start(session.datasetId, session.sketch, session.massProbe);
  }, [session, start]);

  const applyWhatIf = useCallback(
    (w: WhatIf) => {
      const inputs = whatIfInputs(w.id, session.type, session.datasetId, session.sketch);
      setWhatIfState(w);
      start(inputs.datasetId, inputs.sketch, session.massProbe);
    },
    [session, start],
  );

  const back = useCallback(() => run(), [run]);

  const chooseDataset = useCallback(
    (id: DatasetId) => {
      patch({ datasetId: id });
      setWhatIfState(null);
      if (analysis !== null) start(id, session.sketch, session.massProbe);
    },
    [analysis, patch, session.massProbe, session.sketch, start],
  );

  /** Forgets everything saved and returns to a first-run Lab. */
  const reset = useCallback(() => {
    clearStored();
    setSession(freshSession());
    setAnalysis(null);
    setWhatIfState(null);
    setReady(false);
    setRunId(0);
  }, []);

  const choices = useMemo(
    () => (Object.keys(DATASETS) as DatasetId[]).filter((id) => DATASETS[id].experimentType === session.type),
    [session.type],
  );

  return {
    session,
    patch,
    analysis,
    whatIf,
    runId,
    ready,
    setReady: () => setReady(true),
    choices,
    chooseType,
    chooseDataset,
    run,
    applyWhatIf,
    back,
    reset,
  };
}

/**
 * Stereo curve sonification (WebAudio): the prediction plays in the LEFT ear and nature in the
 * RIGHT ear, each as a soft tone whose pitch follows its curve. Hearing the two pitches drift apart
 * is the gap between intuition and nature.
 */
import type { ExperimentType } from "../contracts";

const LOW_HZ = 220;
const OCTAVES = 1.5;

interface Voice {
  osc: OscillatorNode;
  gain: GainNode;
}

export class Sonifier {
  private ctx: AudioContext | null = null;
  private voices: { left: Voice; right: Voice } | null = null;

  /** Must be called from a user gesture (autoplay policy). Returns false when WebAudio is unavailable. */
  start(): boolean {
    const Ctor: typeof AudioContext | undefined =
      typeof window === "undefined" ? undefined : (window.AudioContext ?? (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext);
    if (Ctor === undefined) return false;
    this.stop();
    const ctx = new Ctor();
    this.ctx = ctx;
    const make = (pan: number): Voice => {
      const osc = ctx.createOscillator();
      osc.type = "triangle";
      const gain = ctx.createGain();
      gain.gain.value = 0;
      osc.connect(gain);
      if (typeof ctx.createStereoPanner === "function") {
        const panner = ctx.createStereoPanner();
        panner.pan.value = pan;
        gain.connect(panner).connect(ctx.destination);
      } else {
        gain.connect(ctx.destination);
      }
      osc.start();
      return { osc, gain };
    };
    this.voices = { left: make(-1), right: make(1) };
    return true;
  }

  /** Sets both pitches from normalized curve values; null silences that ear. */
  update(prediction: number | null, nature: number | null, type: ExperimentType): void {
    if (this.ctx === null || this.voices === null) return;
    const now = this.ctx.currentTime;
    const set = (v: Voice, y: number | null) => {
      if (y === null) {
        v.gain.gain.setTargetAtTime(0, now, 0.02);
        return;
      }
      const u = type === "DAMPED_PENDULUM" ? (y + 1) / 2 : y;
      const hz = LOW_HZ * Math.pow(2, Math.max(0, Math.min(1, u)) * OCTAVES);
      v.osc.frequency.setTargetAtTime(hz, now, 0.015);
      v.gain.gain.setTargetAtTime(0.06, now, 0.03);
    };
    set(this.voices.left, prediction);
    set(this.voices.right, nature);
  }

  stop(): void {
    if (this.voices !== null) {
      for (const v of [this.voices.left, this.voices.right]) {
        v.osc.stop();
        v.osc.disconnect();
        v.gain.disconnect();
      }
      this.voices = null;
    }
    if (this.ctx !== null) {
      void this.ctx.close();
      this.ctx = null;
    }
  }
}

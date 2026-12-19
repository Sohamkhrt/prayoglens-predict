#!/usr/bin/env python3
"""Deterministic golden-fixture generator for PrayogLens Predict.

Writes into the directory containing this script:
  bounce_pingpong_tile.wav         48 kHz mono 16-bit PCM, 5 ping-pong impacts (e=0.78, g=9.81)
  bounce_pingpong_trajectory.json  60 FPS ball-center track on the same timeline as the WAV
  pendulum_large_angle.json        60 FPS bob track, 28 deg release, gamma=0.04 1/s
  pendulum_small_angle.json        60 FPS bob track, 10 deg release, gamma=0.04 1/s
  bounce_pingpong_carpet.wav       48 kHz mono, 4 soft carpet thuds (e=0.55, g=9.81), no echo
  bounce_pingpong_carpet_trajectory.json  60 FPS track on the carpet WAV's timeline
  MANIFEST.json                    SHA-256 of every file above

Schema: docs/CONTRACTS.md (TrajectoryFixture). Re-running produces byte-identical files.
Usage: python fixtures/generate_fixtures.py
"""

from __future__ import annotations

import hashlib
import json
import math
import wave
from pathlib import Path

import numpy as np

SEED = 20261218
OUT = Path(__file__).resolve().parent
SCHEMA_VERSION = 1

G = 9.81
FPS = 60.0
PX_PER_M = 900.0
IMG_W, IMG_H = 720, 1280
JITTER_SIGMA_PX = 0.75   # 95% of samples within +-1.5 px
JITTER_CLIP_PX = 1.5

# --- Bounce rig --------------------------------------------------------------------------
SAMPLE_RATE = 48_000
BALL_DIAMETER_M = 0.040
BALL_RADIUS_M = BALL_DIAMETER_M / 2
DROP_HEIGHT_M = 1.00        # height of the ball's bottom above the floor at release
RESTITUTION = 0.78
RELEASE_T = 0.25            # ball is held still until this time
BOUNCE_DURATION = 2.90      # 6th impact would land at ~2.98 s, so exactly 5 impacts fit
N_IMPACTS = 5
FLOOR_Y_PX = 1150.0
BALL_X0_PX = 300.0
BALL_VX_MPS = 0.05          # slight sideways drift from an imperfect release
PINK_NOISE_DBFS = -35.0
HUM_DBFS = -45.0
FIRST_IMPACT_PEAK = 0.5     # -6 dBFS
ECHO_DELAY_S = 0.025        # table/wall reflection; detector refractory window must reject it
ECHO_GAIN = 0.2

# Carpet variant: a soft floor keeps less energy and gives a duller, quieter thud with no echo.
# Its own RNG stream (SEED + 1) keeps the tile/pendulum files byte-identical to earlier runs.
CARPET_RESTITUTION = 0.55
CARPET_N_IMPACTS = 4        # the 5th interval (~83 ms) would fall inside the detector's 90 ms refractory window
CARPET_TAIL_S = 0.35        # recording continues this long after the last impact
CARPET_FIRST_PEAK = 0.25    # -12 dBFS
CARPET_PARTIALS = [(900.0, 1.0, 0.0030), (1500.0, 0.5, 0.0025), (2600.0, 0.25, 0.0015)]

# --- Pendulum rig ------------------------------------------------------------------------
PEND_LENGTH_M = 0.75
PEND_GAMMA = 0.04
PEND_HOLD_S = 1.0           # 1-second static pre-release lock on the ID badge
PEND_DURATION = 10.0
PIVOT_PX = (360.0, 140.0)
BADGE_LONG_EDGE_MM = 85.6


def bounce_kinematics(e: float = RESTITUTION, n_impacts: int = N_IMPACTS) -> tuple[list[float], list[float]]:
    """Impact times (s, recording timeline) and apex heights (m) after each impact."""
    v0_over_g = math.sqrt(2 * DROP_HEIGHT_M / G)          # fall time from release to impact 1
    impacts = [RELEASE_T + v0_over_g]
    for k in range(1, n_impacts):
        impacts.append(impacts[-1] + 2 * (e ** k) * v0_over_g)
    apexes = [DROP_HEIGHT_M * e ** (2 * k) for k in range(1, n_impacts + 1)]
    return impacts, apexes


def ball_height(t: float, impacts: list[float], e: float = RESTITUTION) -> float:
    """Height of the ball's bottom above the floor at time t (m)."""
    v0 = math.sqrt(2 * G * DROP_HEIGHT_M)
    if t <= RELEASE_T:
        return DROP_HEIGHT_M
    if t < impacts[0]:
        tau = t - RELEASE_T
        return max(0.0, DROP_HEIGHT_M - 0.5 * G * tau * tau)
    k = max(i for i, ti in enumerate(impacts) if ti <= t) + 1   # impacts so far
    tau = t - impacts[k - 1]
    v = v0 * e ** k
    return max(0.0, v * tau - 0.5 * G * tau * tau)


def jitter(rng: np.random.Generator, n: int) -> np.ndarray:
    return np.clip(rng.normal(0.0, JITTER_SIGMA_PX, size=(n, 2)), -JITTER_CLIP_PX, JITTER_CLIP_PX)


def pink_noise(rng: np.random.Generator, n: int, rms_dbfs: float) -> np.ndarray:
    spectrum = np.fft.rfft(rng.standard_normal(n))
    freqs = np.fft.rfftfreq(n, d=1.0 / SAMPLE_RATE)
    scale = np.ones_like(freqs)
    scale[1:] = 1.0 / np.sqrt(freqs[1:])
    scale[0] = 0.0
    noise = np.fft.irfft(spectrum * scale, n=n)
    noise *= (10 ** (rms_dbfs / 20)) / np.sqrt(np.mean(noise ** 2))
    return noise


TILE_PARTIALS = [(2400.0, 1.0, 0.0040), (4100.0, 0.6, 0.0030), (6300.0, 0.35, 0.0020)]


def impact_click(rng: np.random.Generator, amplitude: float, partials: list = TILE_PARTIALS) -> np.ndarray:
    """~12 ms impact: resonant partials with fast exponential decay (tile 'tock' by default)."""
    n = int(0.012 * SAMPLE_RATE)
    t = np.arange(n) / SAMPLE_RATE
    sig = np.zeros(n)
    for f, a, tau in partials:
        sig += a * np.exp(-t / tau) * np.sin(2 * np.pi * f * t)
    burst_n = int(0.001 * SAMPLE_RATE)
    sig[:burst_n] += 0.5 * rng.standard_normal(burst_n) * np.linspace(1, 0, burst_n)
    sig *= amplitude / np.max(np.abs(sig))
    return sig


def write_wav(path: Path, samples: np.ndarray) -> None:
    pcm = np.round(np.clip(samples, -1.0, 1.0) * 32767).astype("<i2")
    with wave.open(str(path), "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(SAMPLE_RATE)
        wf.writeframes(pcm.tobytes())


def write_json(path: Path, obj: dict) -> None:
    path.write_text(json.dumps(obj, indent=1) + "\n", encoding="utf-8", newline="\n")


def generate_bounce(
    rng: np.random.Generator,
    *,
    e: float = RESTITUTION,
    n_impacts: int = N_IMPACTS,
    duration: float = BOUNCE_DURATION,
    first_peak: float = FIRST_IMPACT_PEAK,
    partials: list = TILE_PARTIALS,
    echo_gain: float = ECHO_GAIN,
    wav_name: str = "bounce_pingpong_tile.wav",
    json_name: str = "bounce_pingpong_trajectory.json",
    label: str = "Ping-pong ball on tile, 1.00 m drop",
) -> None:
    impacts, apexes = bounce_kinematics(e, n_impacts)

    # ---- Audio ----
    n = int(round(duration * SAMPLE_RATE))
    t = np.arange(n) / SAMPLE_RATE
    audio = pink_noise(rng, n, PINK_NOISE_DBFS)
    audio += (10 ** (HUM_DBFS / 20)) * math.sqrt(2) * np.sin(2 * np.pi * 50.0 * t)
    reflections = ((0.0, 1.0), (ECHO_DELAY_S, echo_gain)) if echo_gain > 0 else ((0.0, 1.0),)
    for k, ti in enumerate(impacts):
        amp = first_peak * e ** k                          # loudness tracks impact speed
        click = impact_click(rng, amp, partials)
        for delay, gain in reflections:
            s = int(round((ti + delay) * SAMPLE_RATE))
            end = min(n, s + click.size)
            audio[s:end] += gain * click[: end - s]
    write_wav(OUT / wav_name, audio)

    # ---- Trajectory ----
    n_frames = int(round(duration * FPS))
    j = jitter(rng, n_frames)
    dropped = sorted({int(impacts[1] * FPS), int(impacts[2] * FPS), 40})   # blur at impacts + 1 mid-flight
    samples = []
    for i in range(n_frames):
        ts = i / FPS
        if i in dropped:
            samples.append({"frameIndex": i, "tSec": round(ts, 6), "xPx": None, "yPx": None})
            continue
        drift = BALL_VX_MPS * max(0.0, ts - RELEASE_T)
        x = BALL_X0_PX + drift * PX_PER_M + j[i, 0]
        y = FLOOR_Y_PX - (ball_height(ts, impacts, e) + BALL_RADIUS_M) * PX_PER_M + j[i, 1]
        samples.append({"frameIndex": i, "tSec": round(ts, 6), "xPx": round(x, 3), "yPx": round(y, 3)})

    write_json(OUT / json_name, {
        "schemaVersion": SCHEMA_VERSION,
        "name": label,
        "experimentType": "BALL_BOUNCE",
        "fps": FPS,
        "imageWidthPx": IMG_W,
        "imageHeightPx": IMG_H,
        "pxPerMeter": PX_PER_M,
        "referenceObjectMm": BALL_DIAMETER_M * 1000,
        "referenceObjectPx": round(BALL_DIAMETER_M * PX_PER_M, 3),
        "pivotPx": None,
        "floorYPx": FLOOR_Y_PX,
        "jitterSigmaPx": JITTER_SIGMA_PX,
        "droppedFrameIndices": dropped,
        "samples": samples,
        "groundTruth": {
            "g": G,
            "restitutionE": e,
            "dropHeightM": DROP_HEIGHT_M,
            "impactTimesSec": [round(x, 6) for x in impacts],
            "apexHeightsM": [round(x, 6) for x in apexes],
            "dampingGamma": None,
            "releaseAngleDeg": None,
            "lengthM": None,
            "periodMeasuredSec": None,
            "periodIdealSec": None,
            "releaseTimeSec": RELEASE_T,
        },
    })


def generate_carpet_bounce() -> None:
    impacts, _ = bounce_kinematics(CARPET_RESTITUTION, CARPET_N_IMPACTS)
    duration = round(impacts[-1] + CARPET_TAIL_S, 2)
    generate_bounce(
        np.random.default_rng(SEED + 1),
        e=CARPET_RESTITUTION,
        n_impacts=CARPET_N_IMPACTS,
        duration=duration,
        first_peak=CARPET_FIRST_PEAK,
        partials=CARPET_PARTIALS,
        echo_gain=0.0,
        wav_name="bounce_pingpong_carpet.wav",
        json_name="bounce_pingpong_carpet_trajectory.json",
        label="Ping-pong ball on carpet, 1.00 m drop",
    )


def simulate_pendulum(theta0: float, dt: float, steps: int) -> np.ndarray:
    """RK4 on theta'' = -(g/L) sin(theta) - 2*gamma*theta'. Returns theta at every step (incl. 0)."""
    def f(th: float, om: float) -> tuple[float, float]:
        return om, -(G / PEND_LENGTH_M) * math.sin(th) - 2 * PEND_GAMMA * om

    out = np.empty(steps + 1)
    th, om = theta0, 0.0
    out[0] = th
    for i in range(1, steps + 1):
        k1 = f(th, om)
        k2 = f(th + 0.5 * dt * k1[0], om + 0.5 * dt * k1[1])
        k3 = f(th + 0.5 * dt * k2[0], om + 0.5 * dt * k2[1])
        k4 = f(th + dt * k3[0], om + dt * k3[1])
        th += dt / 6 * (k1[0] + 2 * k2[0] + 2 * k3[0] + k4[0])
        om += dt / 6 * (k1[1] + 2 * k2[1] + 2 * k3[1] + k4[1])
        out[i] = th
    return out


def measured_period(theta: np.ndarray, dt: float) -> float:
    """Mean period from successive downward zero crossings (linear interpolation)."""
    crossings = []
    for i in range(1, theta.size):
        if theta[i - 1] > 0 >= theta[i]:
            frac = theta[i - 1] / (theta[i - 1] - theta[i])
            crossings.append((i - 1 + frac) * dt)
    return float(np.mean(np.diff(crossings)))


def generate_pendulum(rng: np.random.Generator, release_deg: float, filename: str, label: str) -> None:
    substeps = 100
    dt = 1.0 / (FPS * substeps)
    swing_frames = int(round((PEND_DURATION - PEND_HOLD_S) * FPS))
    theta = simulate_pendulum(math.radians(release_deg), dt, swing_frames * substeps)
    period = measured_period(theta, dt)

    n_frames = int(round(PEND_DURATION * FPS))
    hold_frames = int(round(PEND_HOLD_S * FPS))
    j = jitter(rng, n_frames)
    r_px = PEND_LENGTH_M * PX_PER_M
    samples = []
    for i in range(n_frames):
        th = theta[0] if i < hold_frames else theta[(i - hold_frames) * substeps]
        x = PIVOT_PX[0] + r_px * math.sin(th) + j[i, 0]
        y = PIVOT_PX[1] + r_px * math.cos(th) + j[i, 1]
        samples.append({"frameIndex": i, "tSec": round(i / FPS, 6), "xPx": round(x, 3), "yPx": round(y, 3)})

    write_json(OUT / filename, {
        "schemaVersion": SCHEMA_VERSION,
        "name": label,
        "experimentType": "DAMPED_PENDULUM",
        "fps": FPS,
        "imageWidthPx": IMG_W,
        "imageHeightPx": IMG_H,
        "pxPerMeter": PX_PER_M,
        "referenceObjectMm": BADGE_LONG_EDGE_MM,
        "referenceObjectPx": round(BADGE_LONG_EDGE_MM / 1000 * PX_PER_M, 3),
        "pivotPx": {"x": PIVOT_PX[0], "y": PIVOT_PX[1]},
        "floorYPx": None,
        "jitterSigmaPx": JITTER_SIGMA_PX,
        "droppedFrameIndices": [],
        "samples": samples,
        "groundTruth": {
            "g": G,
            "restitutionE": None,
            "dropHeightM": None,
            "impactTimesSec": [],
            "apexHeightsM": [],
            "dampingGamma": PEND_GAMMA,
            "releaseAngleDeg": release_deg,
            "lengthM": PEND_LENGTH_M,
            "periodMeasuredSec": round(period, 6),
            "periodIdealSec": round(2 * math.pi * math.sqrt(PEND_LENGTH_M / G), 6),
            "releaseTimeSec": PEND_HOLD_S,
        },
    })


def main() -> None:
    rng = np.random.default_rng(SEED)
    generate_bounce(rng)
    generate_pendulum(rng, 28.0, "pendulum_large_angle.json", "ID-badge lanyard pendulum, 28 deg release")
    generate_pendulum(rng, 10.0, "pendulum_small_angle.json", "ID-badge lanyard pendulum, 10 deg release")
    generate_carpet_bounce()

    names = [
        "bounce_pingpong_tile.wav",
        "bounce_pingpong_trajectory.json",
        "pendulum_large_angle.json",
        "pendulum_small_angle.json",
        "bounce_pingpong_carpet.wav",
        "bounce_pingpong_carpet_trajectory.json",
    ]
    manifest = {"seed": SEED, "generator": "fixtures/generate_fixtures.py", "files": {}}
    for name in names:
        data = (OUT / name).read_bytes()
        manifest["files"][name] = {"bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}
        print(f"{name:34s} {len(data):>9d} B  sha256={manifest['files'][name]['sha256'][:16]}...")
    write_json(OUT / "MANIFEST.json", manifest)


if __name__ == "__main__":
    main()

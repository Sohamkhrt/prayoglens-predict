package com.prayoglens.audio

import com.prayoglens.contracts.AcousticImpactEvent
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max

/**
 * Tuning for [AcousticBounceDetector]. Defaults target a ping-pong ball on a hard floor in a
 * classroom: impacts are broadband clicks with most energy at 2–7 kHz.
 */
data class DetectorConfig(
    val sampleRate: Int = 48_000,
    /** Two cascaded 2nd-order Butterworth high-passes (24 dB/oct) remove voice fundamentals and mains hum. */
    val highPassHz: Double = 600.0,
    val fftSize: Int = 256,
    val hopSize: Int = 64,
    /** Echo rejection: no second impact may start within this time of the previous one. */
    val refractorySec: Double = 0.090,
    /** Length of the adaptive median noise-floor history. */
    val noiseWindowSec: Double = 0.5,
    /** History needed before the first detection is allowed. */
    val warmupSec: Double = 0.05,
    /** Hop energy must exceed the median floor by this much. */
    val minSnrDb: Double = 12.0,
    /** Absolute gate so that digital silence plus a whisper of noise never triggers. */
    val minLevelDbfs: Double = -70.0,
    /** Spectral flux must exceed median + k · MAD. */
    val fluxK: Double = 8.0,
    /** After a trigger, look this far ahead for the impact's peak before finalizing. */
    val peakWindowSec: Double = 0.010,
    /** The onset is the first sample reaching this fraction of the impact's high-passed peak. */
    val onsetFraction: Double = 0.2,
    /** Impulsiveness check window after the onset (start, end), seconds. Must end before typical echoes. */
    val decayWindowSec: Pair<Double, Double> = 0.008 to 0.018,
    /** A real impact's RMS in the decay window is below this fraction of its peak; steady noise is ~0.3. */
    val maxDecayRatio: Double = 0.2,
)

/**
 * Streaming acoustic impact detector. Pure Kotlin (no Android imports): the same instance logic
 * runs on the live microphone ([LiveAudioCaptureEngine]), on the bundled WAV in Demo Replay Mode,
 * and in JVM unit tests.
 *
 * Pipeline per hop (64 samples ≈ 1.33 ms at 48 kHz):
 * 1. 600 Hz high-pass (4th order).
 * 2. Hop energy (dB) and half-wave-rectified log-spectral flux over a 256-point Hann frame.
 * 3. Adaptive floor: running median of energy and median + k·MAD of flux over the last 0.5 s.
 *    Every hop updates it; the median ignores the few hops an impact occupies, and the floor
 *    follows a rising background (e.g. a stream that starts in digital silence) within 0.25 s.
 * 4. Trigger when flux and energy both clear the floor, outside the 90 ms refractory window.
 * 5. After an 18 ms look-ahead, the onset is back-dated to the first sample reaching 20% of the
 *    impact's peak (sub-millisecond timestamps), and the candidate is kept only if it decays like
 *    an impact: RMS 8–18 ms after onset < 20% of the peak. Steady noise, voice and level jumps fail this.
 *
 * Timestamps count samples since the stream started, so any constant OS buffer latency is
 * identical for every impact and cancels in Δt_i = t_{i+1} − t_i ([intervals]).
 */
class AcousticBounceDetector(val config: DetectorConfig = DetectorConfig()) {

    private val sr = config.sampleRate
    private val hop = config.hopSize
    private val fft = Fft(config.fftSize)
    private val bins = config.fftSize / 2 + 1

    private val refractorySamples = (config.refractorySec * sr).toLong()
    private val peakWindowSamples = (config.peakWindowSec * sr).toLong()
    private val decayStart = (config.decayWindowSec.first * sr).toLong()
    private val decayEnd = (config.decayWindowSec.second * sr).toLong()

    private val historySize = Integer.highestOneBit(
        (config.fftSize + hop + maxOf(peakWindowSamples, decayEnd).toInt() + 1) * 2,
    ) * 2
    private val hpHistory = FloatArray(historySize)
    private val rawHistory = FloatArray(historySize)
    private val mask = historySize - 1

    private val hp1 = Biquad.highPass(config.highPassHz, sr)
    private val hp2 = Biquad.highPass(config.highPassHz, sr)

    private val frame = DoubleArray(config.fftSize)
    private val mags = DoubleArray(bins)
    private var prevLogMags = DoubleArray(bins)
    private var havePrevSpectrum = false

    private val floorHops = max(8, (config.noiseWindowSec * sr / hop).toInt())
    private val warmupHops = max(4, (config.warmupSec * sr / hop).toInt())
    private val energyHistory = ArrayDeque<Double>()
    private val fluxHistory = ArrayDeque<Double>()

    /** Total samples consumed. */
    var samplesConsumed: Long = 0
        private set
    private var lastOnset: Long = Long.MIN_VALUE / 2

    private var floorDbCached = Double.NaN
    private var fluxThresholdCached = Double.NaN
    private var hopsSinceStats = 0

    private class Pending(val triggerSample: Long, val floorDb: Double, val deadline: Long)
    private var pending: Pending? = null

    /** Feeds [length] samples (−1..1) starting at [offset]; returns impacts finalized during this call. */
    fun process(samples: FloatArray, offset: Int = 0, length: Int = samples.size - offset): List<AcousticImpactEvent> {
        require(offset >= 0 && length >= 0 && offset + length <= samples.size)
        var out: MutableList<AcousticImpactEvent>? = null
        for (i in offset until offset + length) {
            val raw = samples[i].let { if (it.isNaN()) 0f else it.coerceIn(-1f, 1f) }
            val filtered = hp2.process(hp1.process(raw.toDouble()))
            val idx = (samplesConsumed and mask.toLong()).toInt()
            rawHistory[idx] = raw
            hpHistory[idx] = filtered.toFloat()
            samplesConsumed++
            if (samplesConsumed % hop == 0L) onHop()
            val p = pending
            if (p != null && samplesConsumed >= p.deadline) {
                val event = finalize(p)
                pending = null
                if (event != null) (out ?: mutableListOf<AcousticImpactEvent>().also { out = it }) += event
            }
        }
        return out ?: emptyList()
    }

    /** Finalizes an impact still inside its look-ahead window (call at end of stream). */
    fun flush(): List<AcousticImpactEvent> {
        val p = pending ?: return emptyList()
        pending = null
        return listOfNotNull(finalize(p))
    }

    fun reset() {
        hp1.reset(); hp2.reset()
        hpHistory.fill(0f); rawHistory.fill(0f)
        energyHistory.clear(); fluxHistory.clear()
        havePrevSpectrum = false
        samplesConsumed = 0
        lastOnset = Long.MIN_VALUE / 2
        pending = null
        floorDbCached = Double.NaN
        fluxThresholdCached = Double.NaN
        hopsSinceStats = 0
    }

    private fun onHop() {
        // Hop energy of the high-passed signal.
        var ms = 0.0
        for (k in 0 until hop) {
            val v = hpHistory[((samplesConsumed - hop + k) and mask.toLong()).toInt()].toDouble()
            ms += v * v
        }
        val energyDb = 10.0 * log10(ms / hop + 1e-14)

        // Log-spectral flux.
        var flux = 0.0
        if (samplesConsumed >= config.fftSize) {
            val start = samplesConsumed - config.fftSize
            for (k in 0 until config.fftSize) frame[k] = hpHistory[((start + k) and mask.toLong()).toInt()].toDouble()
            fft.magnitudes(frame, mags)
            val logMags = DoubleArray(bins) { ln(1.0 + 1000.0 * mags[it]) }
            if (havePrevSpectrum) {
                for (k in 0 until bins) {
                    val d = logMags[k] - prevLogMags[k]
                    if (d > 0) flux += d
                }
                flux /= bins
            }
            prevLogMags = logMags
            havePrevSpectrum = true
        }

        val inRefractory = pending != null || samplesConsumed - lastOnset < refractorySamples
        if (!inRefractory && energyHistory.size >= warmupHops) {
            // Medians over 0.5 s move slowly; refreshing every ~10 ms keeps the cost negligible.
            if (hopsSinceStats >= STATS_REFRESH_HOPS || floorDbCached.isNaN()) refreshFloor()
            val floorDb = floorDbCached
            val fluxThreshold = fluxThresholdCached
            if (flux > fluxThreshold && energyDb - floorDb >= config.minSnrDb && energyDb >= config.minLevelDbfs) {
                // Deadline covers the peak search and the decay check of the latest possible onset.
                pending = Pending(samplesConsumed, floorDb, samplesConsumed + maxOf(peakWindowSamples, decayEnd))
            }
        }
        energyHistory.addLast(energyDb)
        fluxHistory.addLast(flux)
        if (energyHistory.size > floorHops) {
            energyHistory.removeFirst()
            fluxHistory.removeFirst()
        }
        hopsSinceStats++
    }

    private fun refreshFloor() {
        floorDbCached = median(energyHistory)
        val fluxMed = median(fluxHistory)
        val fluxMad = median(fluxHistory.map { abs(it - fluxMed) })
        fluxThresholdCached = fluxMed + config.fluxK * max(fluxMad, 1e-4)
        hopsSinceStats = 0
    }

    private fun hpAt(s: Long): Double = hpHistory[(s and mask.toLong()).toInt()].toDouble()

    private fun finalize(p: Pending): AcousticImpactEvent? {
        val from = max(0L, max(p.triggerSample - config.fftSize - hop, samplesConsumed - historySize + 1))
        val peakTo = minOf(samplesConsumed, p.triggerSample + peakWindowSamples)
        var peakHp = 0.0
        var peakRaw = 0.0
        for (s in from until peakTo) {
            peakHp = max(peakHp, abs(hpAt(s)))
            peakRaw = max(peakRaw, abs(rawHistory[(s and mask.toLong()).toInt()].toDouble()))
        }
        if (peakHp <= 0.0) return null
        val threshold = config.onsetFraction * peakHp
        var onset = p.triggerSample
        for (s in from until peakTo) {
            if (abs(hpAt(s)) >= threshold) {
                onset = s
                break
            }
        }

        // Impulsiveness: an impact rings down quickly; noise, voice and level steps do not.
        val dFrom = onset + decayStart
        val dTo = minOf(samplesConsumed, onset + decayEnd)
        if (dTo - dFrom >= hop) {
            var ms = 0.0
            for (s in dFrom until dTo) ms += hpAt(s) * hpAt(s)
            val decayRms = kotlin.math.sqrt(ms / (dTo - dFrom))
            if (decayRms > config.maxDecayRatio * peakHp) return null
        }

        lastOnset = onset
        return AcousticImpactEvent(
            timestampSec = onset.toDouble() / sr,
            peakAmplitudeDb = (20.0 * log10(peakRaw + 1e-12)).coerceAtMost(0.0).toFloat(),
            snrDb = (20.0 * log10(peakHp + 1e-12) - p.floorDb).toFloat(),
        )
    }

    companion object {
        private const val STATS_REFRESH_HOPS = 8

        /** Runs a whole buffer through a fresh detector in [chunkSize]-sample blocks, as a live stream would. */
        fun detectAll(
            samples: FloatArray,
            config: DetectorConfig = DetectorConfig(),
            chunkSize: Int = 960,
        ): List<AcousticImpactEvent> {
            require(chunkSize > 0)
            val detector = AcousticBounceDetector(config)
            val out = mutableListOf<AcousticImpactEvent>()
            var pos = 0
            while (pos < samples.size) {
                val n = minOf(chunkSize, samples.size - pos)
                out += detector.process(samples, pos, n)
                pos += n
            }
            out += detector.flush()
            return out
        }

        /** Δt_i = t_{i+1} − t_i; constant capture latency cancels here. */
        fun intervals(events: List<AcousticImpactEvent>): List<Double> =
            events.map { it.timestampSec }.zipWithNext { a, b -> b - a }

        private fun median(values: Collection<Double>): Double {
            if (values.isEmpty()) return 0.0
            val s = values.sorted()
            val mid = s.size / 2
            return if (s.size % 2 == 1) s[mid] else 0.5 * (s[mid - 1] + s[mid])
        }
    }
}

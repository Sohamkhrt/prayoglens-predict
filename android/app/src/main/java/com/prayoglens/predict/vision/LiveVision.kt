package com.prayoglens.predict.vision

import com.prayoglens.contracts.CalibrationLock
import com.prayoglens.contracts.Point2D
import com.prayoglens.contracts.TrajectorySample
import com.prayoglens.predict.sensors.HorizonMath
import com.prayoglens.vision.ActiveDelegate
import com.prayoglens.vision.HybridObjectTracker
import com.prayoglens.vision.InPlaneAutoCalibrator
import com.prayoglens.vision.TargetKind
import com.prayoglens.vision.TrackSource
import com.prayoglens.vision.VisionFrameSink
import com.prayoglens.vision.YuvFrame
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Builds the tracker for a run (delegate cascade on device, plain CV in tests). */
fun interface TrackerFactory {
    class Created(val tracker: HybridObjectTracker, val hudLine: String)

    fun create(kind: TargetKind): Created
}

/** Camera track of one live capture, in upright, gravity-levelled image pixels. */
data class VisionRecording(
    val samples: List<TrajectorySample>,
    val fps: Double,
    val imageWidthPx: Int,
    val imageHeightPx: Int,
    val calibration: CalibrationLock?,
    /** Pendulum pivot (levelled), from the pre-release tap. */
    val pivotPx: Point2D?,
    /** Pendulum length from the badge lock. */
    val lengthM: Double?,
)

/** What a live capture source needs from vision. */
interface VisionRecorder {
    val calibration: CalibrationLock?
    fun startRecording()
    /** Samples recorded so far (for live telemetry). */
    fun recordedCount(): Int
    fun stopRecording(): VisionRecording
}

/**
 * Owns the camera-side state of a live run and sits between the CameraX analyzer thread and the
 * session:
 *
 * - CALIBRATING: tracks the reference object and feeds [InPlaneAutoCalibrator] until it locks;
 * - TRACKING: keeps the target tracked (overlay dot) while the student predicts;
 * - RECORDING: appends upright, gravity-levelled samples on the capture timeline.
 *
 * The tracker is created lazily on the first frame (so the delegate cascade runs off the main
 * thread) and freed by [closeAndRelease] during RELEASING_VISION. All entry points share one lock,
 * so release waits for an in-flight frame instead of racing it.
 */
class LiveVision(
    private val factory: TrackerFactory,
    private val clockNs: () -> Long = System::nanoTime,
) : VisionFrameSink, VisionRecorder {

    enum class Mode { OFF, CALIBRATING, TRACKING, RECORDING }

    data class Status(
        val mode: Mode = Mode.OFF,
        val kind: TargetKind? = null,
        /** e.g. "CV_FALLBACK (NPU: model asset missing)"; empty until the first frame. */
        val hudLine: String = "",
        val delegate: ActiveDelegate? = null,
        val progress: InPlaneAutoCalibrator.Progress? = null,
        /** Latest tracked position, upright image pixels. */
        val point: Point2D? = null,
        val pointSource: TrackSource? = null,
        val pivot: Point2D? = null,
        val imageWidthPx: Int = 0,
        val imageHeightPx: Int = 0,
        val frames: Int = 0,
        val recordedFrames: Int = 0,
    ) {
        val lock: CalibrationLock? get() = (progress as? InPlaneAutoCalibrator.Progress.Locked)?.lock
    }

    private val guard = Any()
    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    /** Phone roll from the IMU; sampled when recording starts to level the track. */
    @Volatile var rollDeg: Float = 0f

    private var tracker: HybridObjectTracker? = null
    private var calibrator: InPlaneAutoCalibrator? = null
    private var firstFrameTs = -1L

    private val recorded = ArrayList<TrajectorySample>()
    private var recFirstTs = -1L
    private var recStartClock = 0L
    private var recFirstOffsetSec = 0.0
    private var leveling: FloatArray? = null
    private var levelRoll = 0f

    /** Starts (or restarts) a run for [kind]: fresh calibrator, tracker built on the next frame. */
    fun prepare(kind: TargetKind) = synchronized(guard) {
        tracker?.closeAndRelease()
        tracker = null
        calibrator = InPlaneAutoCalibrator(kind)
        firstFrameTs = -1L
        recorded.clear()
        _status.value = Status(mode = Mode.CALIBRATING, kind = kind)
    }

    /** Pendulum pivot from a tap on the preview, in upright image pixels. */
    fun setPivot(x: Double, y: Double) = synchronized(guard) {
        calibrator?.setPivot(x, y) ?: return@synchronized
        _status.value = _status.value.copy(pivot = Point2D(x.toFloat(), y.toFloat()))
    }

    override val calibration: CalibrationLock? get() = _status.value.lock

    override fun onFrame(frame: YuvFrame, rotationDegrees: Int, timestampNs: Long) = synchronized(guard) {
        val st = _status.value
        val kind = st.kind ?: return@synchronized
        if (st.mode == Mode.OFF) return@synchronized
        var hud = st.hudLine
        val tr = tracker ?: factory.create(kind).also { hud = it.hudLine }.tracker.also { tracker = it }
        if (firstFrameTs < 0) firstFrameTs = timestampNs
        val tSec = (timestampNs - firstFrameTs) / 1e9
        val tracked = tr.process(frame, tSec)

        val (upW, upH) = FrameGeometry.uprightSize(frame.width, frame.height, rotationDegrees)
        val point = if (tracked.xPx != null && tracked.yPx != null) {
            FrameGeometry.toUpright(tracked.xPx!!, tracked.yPx!!, frame.width, frame.height, rotationDegrees)
        } else null
        val detection = tracked.detection?.let { d ->
            val (ux, uy) = FrameGeometry.toUpright(d.centerX, d.centerY, frame.width, frame.height, rotationDegrees)
            d.copy(centerX = ux, centerY = uy, angleDeg = d.angleDeg + rotationDegrees)
        }

        var progress = st.progress
        var mode = st.mode
        when (st.mode) {
            Mode.CALIBRATING -> {
                progress = calibrator?.offer(detection, tSec, clockNs() / 1_000_000)
                if (progress is InPlaneAutoCalibrator.Progress.Locked) mode = Mode.TRACKING
            }
            Mode.RECORDING -> record(timestampNs, point, upW, upH)
            Mode.TRACKING, Mode.OFF -> Unit
        }
        _status.value = st.copy(
            mode = mode,
            hudLine = hud,
            delegate = tr.activeDelegate,
            progress = progress,
            point = point?.let { Point2D(it.first.toFloat(), it.second.toFloat()) },
            pointSource = tracked.source,
            imageWidthPx = upW,
            imageHeightPx = upH,
            frames = st.frames + 1,
            recordedFrames = recorded.size,
        )
    }

    private fun record(ts: Long, point: Pair<Double, Double>?, w: Int, h: Int) {
        if (recFirstTs < 0) {
            recFirstTs = ts
            // Capture timeline starts when recording was requested; the first frame arrives a bit later.
            recFirstOffsetSec = (clockNs() - recStartClock) / 1e9
        }
        val m = leveling ?: HorizonMath.levelingMatrix(levelRoll, w / 2f, h / 2f).also { leveling = it }
        val t = (ts - recFirstTs) / 1e9 + recFirstOffsetSec
        val levelled = point?.let { HorizonMath.apply(m, it.first.toFloat(), it.second.toFloat()) }
        recorded += TrajectorySample(
            frameIndex = recorded.size,
            tSec = t,
            xPx = levelled?.first?.toDouble(),
            yPx = levelled?.second?.toDouble(),
        )
    }

    override fun startRecording() = synchronized(guard) {
        recorded.clear()
        recFirstTs = -1L
        recStartClock = clockNs()
        levelRoll = rollDeg
        leveling = null
        val st = _status.value
        if (st.mode != Mode.OFF) _status.value = st.copy(mode = Mode.RECORDING, recordedFrames = 0)
    }

    override fun recordedCount(): Int = synchronized(guard) { recorded.size }

    override fun stopRecording(): VisionRecording = synchronized(guard) {
        val st = _status.value
        if (st.mode == Mode.RECORDING) _status.value = st.copy(mode = Mode.TRACKING)
        val samples = recorded.toList()
        val span = if (samples.size >= 2) samples.last().tSec - samples.first().tSec else 0.0
        val fps = if (span > 0) (samples.size - 1) / span else 30.0
        val m = leveling ?: HorizonMath.levelingMatrix(levelRoll, st.imageWidthPx / 2f, st.imageHeightPx / 2f)
        val pivot = st.pivot?.let { p -> HorizonMath.apply(m, p.x, p.y).let { Point2D(it.first, it.second) } }
        val pend = (st.progress as? InPlaneAutoCalibrator.Progress.Locked)?.pendulum
        VisionRecording(
            samples = samples,
            fps = fps,
            imageWidthPx = st.imageWidthPx,
            imageHeightPx = st.imageHeightPx,
            calibration = st.lock,
            pivotPx = pivot,
            lengthM = pend?.lengthM,
        )
    }

    /** Bytes held by the tracker (model + scratch buffers); 0 once released. */
    val retainedBytes: Long get() = synchronized(guard) { tracker?.retainedBytes ?: 0L }

    /**
     * RELEASING_VISION: closes the tracker (interpreter, delegate, buffers) and drops the recording.
     * Call after the camera is unbound; frames that still arrive are ignored. Idempotent.
     */
    fun closeAndRelease() = synchronized(guard) {
        tracker?.closeAndRelease()
        tracker = null
        calibrator = null
        recorded.clear()
        recorded.trimToSize()
        leveling = null
        _status.value = Status()
    }
}

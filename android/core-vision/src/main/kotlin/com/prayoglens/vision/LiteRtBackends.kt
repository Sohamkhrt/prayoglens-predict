package com.prayoglens.vision

import android.content.Context
import com.qualcomm.qti.QnnDelegate
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Delegate
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * LiteRT model on one backend. Owns the interpreter, the delegate (if any) and the output buffer.
 * [close] releases all three; the memory-mapped model is dropped with the last reference.
 */
class LiteRtModelRunner private constructor(
    private var interpreter: Interpreter?,
    private var nativeDelegate: Delegate?,
    private var model: ByteBuffer?,
    override val delegate: ActiveDelegate,
) : ModelRunner {
    override val inputShape: IntArray
    override val inputType: TensorType
    override val inputQuantization: Quantization
    override val outputShape: IntArray
    private val outputType: DataType
    private val outputQuantization: Quantization
    private var output: ByteBuffer?

    init {
        val itp = checkNotNull(interpreter)
        val inT = itp.getInputTensor(0)
        inputShape = inT.shape()
        require(inputShape.size == 4 && inputShape[3] == 3) { "Expected NHWC RGB input, got ${inputShape.contentToString()}" }
        inputType = when (inT.dataType()) {
            DataType.UINT8 -> TensorType.UINT8
            DataType.INT8 -> TensorType.INT8
            DataType.FLOAT32 -> TensorType.FLOAT32
            else -> throw IllegalArgumentException("Unsupported input type ${inT.dataType()}")
        }
        inputQuantization = inT.quantizationParams().let { Quantization(it.scale, it.zeroPoint) }
        val outT = itp.getOutputTensor(0)
        outputShape = outT.shape()
        outputType = outT.dataType()
        outputQuantization = outT.quantizationParams().let { Quantization(it.scale, it.zeroPoint) }
        require(outputShape.last() == DetectionDecoder.ROW) { "Expected [..., ${DetectionDecoder.ROW}] output, got ${outputShape.contentToString()}" }
        output = ByteBuffer.allocateDirect(outT.numBytes()).order(ByteOrder.nativeOrder())
    }

    override val retainedBytes: Long
        get() = (model?.capacity()?.toLong() ?: 0L) + (output?.capacity()?.toLong() ?: 0L) +
            (interpreter?.let { YuvTensorConverter.bytesFor(inputShape[2], inputShape[1], inputType).toLong() } ?: 0L)

    override fun run(input: ByteBuffer): FloatArray {
        val itp = checkNotNull(interpreter) { "Runner closed" }
        val out = checkNotNull(output)
        out.rewind()
        input.rewind()
        itp.run(input, out)
        out.rewind()
        val n = outputShape.fold(1) { a, b -> a * b }
        val q = outputQuantization
        return FloatArray(n) {
            when (outputType) {
                DataType.FLOAT32 -> out.getFloat()
                DataType.UINT8 -> q.scale * ((out.get().toInt() and 0xFF) - q.zeroPoint)
                DataType.INT8 -> q.scale * (out.get().toInt() - q.zeroPoint)
                else -> throw IllegalStateException("Unsupported output type $outputType")
            }
        }
    }

    override fun close() {
        interpreter?.close()
        interpreter = null
        (nativeDelegate as? AutoCloseable)?.close()
        nativeDelegate = null
        output = null
        model = null
    }

    companion object {
        /** Builds the runner, then proves the backend works with one zero-filled warm-up inference. */
        internal fun open(model: ByteBuffer, delegate: ActiveDelegate, options: Interpreter.Options, nativeDelegate: Delegate?): LiteRtModelRunner {
            var itp: Interpreter? = null
            try {
                itp = Interpreter(model, options)
                itp.allocateTensors()
                val runner = LiteRtModelRunner(itp, nativeDelegate, model, delegate)
                val warm = ByteBuffer.allocateDirect(YuvTensorConverter.bytesFor(runner.inputShape[2], runner.inputShape[1], runner.inputType))
                    .order(ByteOrder.nativeOrder())
                runner.run(warm)
                return runner
            } catch (e: Throwable) {
                itp?.close()
                (nativeDelegate as? AutoCloseable)?.close()
                throw e
            }
        }
    }
}

/** Real LiteRT backends, in cascade order, for [DelegateSelector]. */
object LiteRtBackends {
    const val MODEL_ASSET = "models/ball_badge_int8.tflite"

    /**
     * Memory-maps the detector from assets, or returns null when the asset is absent
     * (the tracker then runs `CV_FALLBACK`). The asset must be stored uncompressed.
     */
    fun loadModel(context: Context, asset: String = MODEL_ASSET): MappedByteBuffer? = try {
        context.assets.openFd(asset).use { fd ->
            FileInputStream(fd.fileDescriptor).use { stream ->
                stream.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
            }
        }
    } catch (ignored: FileNotFoundException) {
        null
    }

    fun attempts(context: Context, model: ByteBuffer, cpuThreads: Int = 4): List<DelegateSelector.Attempt> = listOf(
        DelegateSelector.Attempt(ActiveDelegate.NPU) {
            if (!QnnDelegate.checkCapability(QnnDelegate.Capability.HTP_RUNTIME_QUANTIZED)) {
                throw UnsupportedOperationException("no HTP runtime")
            }
            val opts = QnnDelegate.Options().apply {
                setBackendType(QnnDelegate.Options.BackendType.HTP_BACKEND)
                setSkelLibraryDir(context.applicationInfo.nativeLibraryDir)
            }
            val qnn = QnnDelegate(opts)
            LiteRtModelRunner.open(model, ActiveDelegate.NPU, Interpreter.Options().addDelegate(qnn), qnn)
        },
        DelegateSelector.Attempt(ActiveDelegate.GPU) {
            val gpu = CompatibilityList().use { list ->
                if (!list.isDelegateSupportedOnThisDevice) throw UnsupportedOperationException("GPU not on allowlist")
                GpuDelegate(list.bestOptionsForThisDevice)
            }
            LiteRtModelRunner.open(model, ActiveDelegate.GPU, Interpreter.Options().addDelegate(gpu), gpu)
        },
        DelegateSelector.Attempt(ActiveDelegate.CPU_XNNPACK) {
            val opts = Interpreter.Options().setNumThreads(cpuThreads).setUseXNNPACK(true)
            LiteRtModelRunner.open(model, ActiveDelegate.CPU_XNNPACK, opts, null)
        },
    )

    /** Full cascade: model asset → NPU → GPU → XNNPACK → CV fallback. */
    fun select(context: Context): DelegateSelector.Selection {
        val model = loadModel(context)
            ?: return DelegateSelector.Selection(null, listOf(DelegateSelector.Failure(ActiveDelegate.NPU, "model asset missing")))
        return DelegateSelector(attempts(context, model)).select()
    }
}

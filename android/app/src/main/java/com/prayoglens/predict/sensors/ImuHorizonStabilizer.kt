package com.prayoglens.predict.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Live phone attitude for the tilt warning and the gravity-leveled overlay.
 *
 * Uses `TYPE_ROTATION_VECTOR` when present; otherwise fuses `ACCELEROMETER` + `GYROSCOPE` with a
 * [ComplementaryGravityFilter]; with only an accelerometer it low-pass filters that. The activity
 * is locked to portrait, so device axes equal screen axes.
 */
class ImuHorizonStabilizer(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationVector: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val accelerometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyroscope: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    enum class Mode { ROTATION_VECTOR, ACCEL_GYRO_FUSION, ACCEL_ONLY, UNAVAILABLE }

    val mode: Mode = when {
        rotationVector != null -> Mode.ROTATION_VECTOR
        accelerometer != null && gyroscope != null -> Mode.ACCEL_GYRO_FUSION
        accelerometer != null -> Mode.ACCEL_ONLY
        else -> Mode.UNAVAILABLE
    }

    private val _horizon = MutableStateFlow(Horizon.LEVEL)
    val horizon: StateFlow<Horizon> = _horizon.asStateFlow()

    private val rotation = FloatArray(9)
    private val filter = ComplementaryGravityFilter()
    private val lastAccel = FloatArray(3)
    private var haveAccel = false
    private var lastGyroNs = 0L
    private var running = false

    fun start() {
        if (running) return
        running = true
        val rate = SensorManager.SENSOR_DELAY_GAME
        when (mode) {
            Mode.ROTATION_VECTOR -> sensorManager.registerListener(this, rotationVector, rate)
            Mode.ACCEL_GYRO_FUSION -> {
                sensorManager.registerListener(this, accelerometer, rate)
                sensorManager.registerListener(this, gyroscope, rate)
            }
            Mode.ACCEL_ONLY -> sensorManager.registerListener(this, accelerometer, rate)
            Mode.UNAVAILABLE -> Unit
        }
    }

    fun stop() {
        if (!running) return
        running = false
        sensorManager.unregisterListener(this)
        filter.reset()
        haveAccel = false
        lastGyroNs = 0L
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotation, event.values)
                // Row 3 = world "up" (+Z) expressed in device coordinates.
                _horizon.value = HorizonMath.fromUpVector(rotation[6], rotation[7], rotation[8])
            }
            Sensor.TYPE_ACCELEROMETER -> {
                if (mode == Mode.ACCEL_ONLY) {
                    val k = if (haveAccel) 0.15f else 1f
                    for (i in 0..2) lastAccel[i] += k * (event.values[i] - lastAccel[i])
                    haveAccel = true
                    _horizon.value = HorizonMath.fromUpVector(lastAccel[0], lastAccel[1], lastAccel[2])
                } else {
                    event.values.copyInto(lastAccel, endIndex = 3)
                    if (!haveAccel) filter.update(lastAccel[0], lastAccel[1], lastAccel[2], 0f, 0f, 0f, 0f)
                    haveAccel = true
                }
            }
            Sensor.TYPE_GYROSCOPE -> {
                if (!haveAccel) return
                val dt = if (lastGyroNs == 0L) 0f else (event.timestamp - lastGyroNs) / 1e9f
                lastGyroNs = event.timestamp
                val up = filter.update(
                    lastAccel[0], lastAccel[1], lastAccel[2],
                    event.values[0], event.values[1], event.values[2], dt,
                )
                _horizon.value = HorizonMath.fromUpVector(up[0], up[1], up[2])
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}

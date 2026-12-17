package com.example.haribot

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.sqrt

// 태블릿의 기울기·흔들림·빠른 회전을 감지하는 센서 관리자
class MotionSensorManager(
    context: Context,
    // 기울기 변화: x는 좌우, y는 앞뒤, 각각 -1..1
    private val onTilt: (x: Float, y: Float) -> Unit,
    // 세게 흔들렸을 때 호출
    private val onShake: () -> Unit,
    // 갑자기 빠르게 돌렸을 때 호출
    private val onFastSpin: () -> Unit
) : SensorEventListener {

    private val sensorManager =
        context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyroscope = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    // 흔들림 판정용 이전 가속도 값
    private var lastAccel = 0f
    private var lastShakeAt = 0L
    private var lastSpinAt = 0L

    // 센서 감지를 시작한다
    fun start() {
        accelerometer?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        gyroscope?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    // 센서 감지를 멈춘다
    fun stop() {
        sensorManager.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> handleAccelerometer(event.values)
            Sensor.TYPE_GYROSCOPE -> handleGyroscope(event.values)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    // 가속도 센서: 중력 방향으로 기울기를, 크기 변화로 흔들림을 판단한다
    private fun handleAccelerometer(values: FloatArray) {
        val (ax, ay, az) = Triple(values[0], values[1], values[2])

        // 가로 화면 기준 좌우·앞뒤 기울기를 -1..1로 바꾼다
        val tiltX = (-ay / 9.8f).coerceIn(-1f, 1f)
        val tiltY = (ax / 9.8f).coerceIn(-1f, 1f)
        onTilt(tiltX, tiltY)

        // 가속도 크기가 갑자기 변하면 흔들림으로 본다
        val magnitude = sqrt(ax * ax + ay * ay + az * az)
        val jerk = abs(magnitude - lastAccel)
        lastAccel = magnitude
        val now = System.currentTimeMillis()
        if (jerk > 12f && now - lastShakeAt > 2500) {
            lastShakeAt = now
            onShake()
        }
    }

    // 자이로 센서: 초당 회전 속도가 크면 빠른 회전으로 본다
    private fun handleGyroscope(values: FloatArray) {
        val speed = sqrt(values[0] * values[0] + values[1] * values[1] + values[2] * values[2])
        val now = System.currentTimeMillis()
        if (speed > 3.5f && now - lastSpinAt > 3000) {
            lastSpinAt = now
            onFastSpin()
        }
    }
}

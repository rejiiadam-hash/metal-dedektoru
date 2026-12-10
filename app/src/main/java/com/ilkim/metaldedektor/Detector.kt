package com.ilkim.metaldedektor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Manyetometreyi okuyup metal sapmasını hesaplar.
 *
 * - Mümkünse kalibre EDİLMEMİŞ sensörü kullanır: Android'in otomatik kalibrasyonu
 *   yavaş değişen alanları "düzeltip" bastırdığı için ham veri metal aramada daha iyidir.
 * - Toplam alan büyüklüğü (|B|) kullanılır; telefonun yönünden bağımsızdır.
 * - Üstel yumuşatma + medyan filtresi ile titreşim/gürültü azaltılır.
 * - İsteğe bağlı "otomatik sıfırlama": metal yokken referans yavaşça kayan
 *   değere uyar (sıcaklık / ortam sapmalarını telafi eder).
 */
class Detector(context: Context, private val listener: Listener) : SensorEventListener {

    interface Listener {
        fun onUpdate(r: Reading)
        fun onAccuracy(accuracy: Int)
    }

    data class Reading(
        val total: Float,      // yumuşatılmış toplam alan (µT)
        val baseline: Float,   // referans (µT)
        val delta: Float,      // |total - baseline| (µT)
        val peak: Float,       // son tepe sapma (µT)
        val raw: Boolean,      // ham (kalibre edilmemiş) sensör mü
    )

    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val uncal: Sensor? = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED)
    private val cal: Sensor? = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

    var useRaw = true
    var autoZero = false
    val available get() = cal != null || uncal != null

    private val window = FloatArray(5)
    private var wIdx = 0
    private var wCount = 0
    private var smooth = Float.NaN
    private var baseline = Float.NaN
    private var peak = 0f
    private var peakTime = 0L
    private var running = false
    private var usingRaw = false

    fun start() {
        if (running) return
        val s = if (useRaw && uncal != null) uncal else cal ?: return
        usingRaw = s === uncal
        sm.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME)
        running = true
    }

    fun stop() {
        if (!running) return
        sm.unregisterListener(this)
        running = false
    }

    fun restart() { stop(); smooth = Float.NaN; baseline = Float.NaN; wCount = 0; start() }

    fun calibrate() {
        if (!smooth.isNaN()) baseline = smooth
        peak = 0f
    }

    override fun onSensorChanged(e: SensorEvent) {
        val x = e.values[0]; val y = e.values[1]; val z = e.values[2]
        val m = sqrt(x * x + y * y + z * z)

        // medyan filtresi (ani sıçramaları atar)
        window[wIdx] = m; wIdx = (wIdx + 1) % window.size
        if (wCount < window.size) wCount++
        val med = window.copyOf(wCount).also { it.sort() }[wCount / 2]

        smooth = if (smooth.isNaN()) med else smooth * 0.75f + med * 0.25f
        if (baseline.isNaN()) baseline = smooth

        var d = abs(smooth - baseline)

        // otomatik sıfırlama: küçük sapmalarda referansı yavaşça takip et
        // (~50 Hz'de 0.002 ≈ 10 sn zaman sabiti; daha hızlısı yavaş yaklaşılan metali "yutar")
        if (autoZero && d < 3f) {
            baseline += (smooth - baseline) * 0.002f
            d = abs(smooth - baseline)
        }

        val now = System.currentTimeMillis()
        if (d > peak || now - peakTime > 2000) { peak = d; peakTime = now }

        listener.onUpdate(Reading(smooth, baseline, d, peak, usingRaw))
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = listener.onAccuracy(accuracy)
}

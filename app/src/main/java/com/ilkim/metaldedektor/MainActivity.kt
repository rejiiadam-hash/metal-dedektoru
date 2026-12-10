package com.ilkim.metaldedektor

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.widget.FrameLayout
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import kotlin.math.min

class MainActivity : Activity(), Detector.Listener {

    private lateinit var detector: Detector
    private lateinit var updater: Updater

    private lateinit var deltaTv: TextView
    private lateinit var infoTv: TextView
    private lateinit var statusTv: TextView
    private lateinit var accTv: TextView
    private lateinit var sensTv: TextView
    private lateinit var meter: MeterView

    private var sensitivity = 10f      // tam ölçek için µT
    private var soundOn = true
    private var vibrateOn = true
    private var ratio = 0f

    private val handler = Handler(Looper.getMainLooper())
    private var tone: ToneGenerator? = null
    private var lastVib = 0L

    private var wizard: CalibrationWizard? = null

    private fun openWizard(frame: FrameLayout) {
        if (wizard != null) return
        val w = CalibrationWizard(this,
            onCalibrate = { detector.calibrate(); meter.clear(); statusTv.text = "Kalibre edildi." },
            onFinish = { wizard?.view?.let { frame.removeView(it) }; wizard = null })
        wizard = w
        frame.addView(w.build(), FrameLayout.LayoutParams(-1, -1))
    }

    @Deprecated("Activity API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SCAN && resultCode == RESULT_OK && data?.data != null) {
            startActivity(Intent(this, ScanActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                setData(data.data)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        }
    }

    private val prefs by lazy { getSharedPreferences("ayarlar", Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = BG

        sensitivity = prefs.getFloat("sens", 10f)
        soundOn = prefs.getBoolean("ses", true)
        vibrateOn = prefs.getBoolean("titresim", true)

        detector = Detector(this, this)
        detector.useRaw = prefs.getBoolean("ham", true)
        detector.autoZero = prefs.getBoolean("otosifir", false)
        updater = Updater(this) { statusTv.text = it }

        val frame = FrameLayout(this)
        frame.addView(buildUi())
        setContentView(frame)
        openWizard(frame)   // her açılışta adım adım kalibrasyon

        if (!detector.available) {
            statusTv.text = "Bu telefonda manyetometre (pusula sensörü) yok."
        }
        try { tone = ToneGenerator(AudioManager.STREAM_MUSIC, 80) } catch (_: Exception) {}

        updater.check()           // açılışta sessizce güncelleme kontrolü
    }

    override fun onResume() {
        super.onResume()
        detector.start()
        handler.post(beepLoop)
        updater.onResume()
    }

    override fun onPause() {
        super.onPause()
        detector.stop()
        handler.removeCallbacks(beepLoop)
    }

    override fun onDestroy() {
        tone?.release(); tone = null
        super.onDestroy()
    }

    // ---- Sensör ----

    override fun onUpdate(r: Detector.Reading) {
        wizard?.onReading(r.total)
        ratio = min(r.delta / sensitivity, 1f)
        deltaTv.text = String.format("%.1f", r.delta)
        deltaTv.setTextColor(levelColor(ratio, FG))
        infoTv.text = String.format(
            "Toplam: %.1f µT   Referans: %.1f µT   Tepe: %.1f µT\nSensör: %s",
            r.total, r.baseline, r.peak, if (r.raw) "ham (önerilen)" else "kalibreli"
        )
        meter.push(ratio)
        if (ratio > 0.66f && vibrateOn) vibrate()
    }

    override fun onAccuracy(accuracy: Int) {
        wizard?.onAccuracy(accuracy)
        accTv.text = when (accuracy) {
            SensorManager.SENSOR_STATUS_ACCURACY_HIGH -> "Sensör doğruluğu: yüksek"
            SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM -> "Sensör doğruluğu: orta"
            else -> "Sensör doğruluğu düşük — telefonu havada 8 çizerek salla"
        }
    }

    // Klasik dedektör sesi: metale yaklaştıkça bip sıklaşır ve tizleşir
    private val beepLoop = object : Runnable {
        override fun run() {
            var next = 300L
            if (soundOn && ratio > 0.08f) {
                val t = if (ratio > 0.66f) ToneGenerator.TONE_PROP_BEEP2 else ToneGenerator.TONE_PROP_BEEP
                tone?.startTone(t, 40)
                next = (700 - ratio * 640).toLong().coerceAtLeast(60)
            }
            handler.postDelayed(this, next)
        }
    }

    @Suppress("DEPRECATION")
    private fun vibrate() {
        val now = System.currentTimeMillis()
        if (now - lastVib < 350) return
        lastVib = now
        val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE))
        else v.vibrate(60)
    }

    // ---- Arayüz ----

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(20))
            setBackgroundColor(BG)
        }

        root.addView(text("🧲 Metal Dedektörü", 22f, FG, bold = true))
        root.addView(text("Sürüm ${BuildConfig.VERSION_NAME}", 12f, MUTED))

        val card1 = card()
        deltaTv = text("—", 64f, FG, bold = true).apply { gravity = Gravity.CENTER }
        card1.addView(deltaTv)
        card1.addView(text("Sapma (µT)", 13f, MUTED).apply { gravity = Gravity.CENTER })
        meter = MeterView(this)
        card1.addView(meter, LinearLayout.LayoutParams(-1, dp(120)).apply { topMargin = dp(12) })
        infoTv = text("", 13f, MUTED).apply { setPadding(0, dp(8), 0, 0) }
        card1.addView(infoTv)
        accTv = text("", 12f, MUTED)
        card1.addView(accTv)
        root.addView(card1)

        val card2 = card()
        card2.addView(button("Kalibre et (metalden uzakta)", ACCENT) {
            detector.calibrate(); meter.clear(); statusTv.text = "Kalibre edildi."
        })
        sensTv = text("", 14f, FG).apply { setPadding(0, dp(14), 0, 0) }
        card2.addView(sensTv)
        card2.addView(SeekBar(this).apply {
            max = 98
            progress = (sensitivity - 2).toInt().coerceIn(0, 98)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                    sensitivity = (p + 2).toFloat(); updateSensLabel()
                    prefs.edit().putFloat("sens", sensitivity).apply()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })
        updateSensLabel()

        card2.addView(switch("Ses", soundOn) { soundOn = it; prefs.edit().putBoolean("ses", it).apply() })
        card2.addView(switch("Titreşim", vibrateOn) { vibrateOn = it; prefs.edit().putBoolean("titresim", it).apply() })
        card2.addView(switch("Ham sensör (daha hassas)", detector.useRaw) {
            detector.useRaw = it; detector.restart(); prefs.edit().putBoolean("ham", it).apply()
        })
        card2.addView(switch("Otomatik sıfırlama (kaymayı telafi et)", detector.autoZero) {
            detector.autoZero = it; prefs.edit().putBoolean("otosifir", it).apply()
        })
        card2.addView(button("🧭 Adım adım kalibrasyon", SECONDARY) {
            (window.decorView.findViewById<View>(android.R.id.content) as? FrameLayout)
                ?.getChildAt(0)?.let { openWizard(it as FrameLayout) }
        })
        card2.addView(button("📡 Thuban tarama dosyası aç", SECONDARY) {
            try {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
                }, REQ_SCAN)
            } catch (e: Exception) { statusTv.text = "Dosya seçici açılamadı: ${e.message}" }
        })
        card2.addView(button("Güncellemeleri kontrol et", SECONDARY) { updater.check(manual = true) })
        statusTv = text("", 13f, MUTED).apply { setPadding(0, dp(10), 0, 0) }
        card2.addView(statusTv)
        root.addView(card2)

        val card3 = card()
        card3.addView(text(
            "Nasıl kullanılır\n" +
            "1. Telefonu metallerden uzak tut, \"Kalibre et\"e bas.\n" +
            "2. Telefonun üst kısmını (sensör genelde orada) yüzeyde yavaşça gezdir.\n" +
            "3. Bip sıklaşıp tizleşiyorsa metale yaklaşıyorsun.\n\n" +
            "Not: Yalnızca demir, çelik gibi manyetik metalleri ve mıknatısları algılar; " +
            "alüminyum, bakır, altın gibi metalleri algılamaz. Menzil birkaç santimdir.",
            13f, MUTED))
        root.addView(card3)

        // targetSdk 35: Android 15'te uygulama kenardan kenara çizilir; durum/gezinme çubuğu altında kalmasın
        return ScrollView(this).apply { setBackgroundColor(BG); fitsSystemWindows = true; addView(root) }
    }

    private fun updateSensLabel() {
        sensTv.text = "Hassasiyet: ${sensitivity.toInt()} µT = tam ölçek (düşük = daha hassas)"
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
        background = GradientDrawable().apply { setColor(CARD); cornerRadius = dp(14).toFloat() }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun button(label: String, color: Int, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; setTextColor(Color.WHITE); textSize = 15f
        background = GradientDrawable().apply { setColor(color); cornerRadius = dp(10).toFloat() }
        layoutParams = LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(8) }
        setOnClickListener { onClick() }
    }

    @Suppress("UseSwitchCompatOrMaterialCode")
    private fun switch(label: String, value: Boolean, onChange: (Boolean) -> Unit) = Switch(this).apply {
        text = label; isChecked = value; setTextColor(FG); textSize = 14f
        setPadding(0, dp(10), 0, 0)
        setOnCheckedChangeListener { _, c -> onChange(c) }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val REQ_SCAN = 42
        val BG = Color.parseColor("#0F1115")
        val CARD = Color.parseColor("#1A1D24")
        val FG = Color.parseColor("#E8EAF0")
        val MUTED = Color.parseColor("#8A90A0")
        val ACCENT = Color.parseColor("#2B6CFF")
        val SECONDARY = Color.parseColor("#2A2E38")
        val OK = Color.parseColor("#3ECF8E")
        val WARN = Color.parseColor("#F5B942")
        val HOT = Color.parseColor("#FF5A5A")

        fun levelColor(r: Float, low: Int) = when {
            r < 0.33f -> low
            r < 0.66f -> WARN
            else -> HOT
        }
    }
}

/** Sapma çubuğu + son birkaç saniyenin grafiği. */
class MeterView(context: Context) : View(context) {
    private val hist = FloatArray(150)
    private var n = 0
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val track = Paint().apply { color = Color.parseColor("#2A2E38") }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2B6CFF"); strokeWidth = 4f; style = Paint.Style.STROKE
    }

    fun push(r: Float) {
        if (n < hist.size) hist[n++] = r
        else { System.arraycopy(hist, 1, hist, 0, hist.size - 1); hist[hist.size - 1] = r }
        invalidate()
    }

    fun clear() { n = 0; invalidate() }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val barH = h * 0.2f
        val cur = if (n > 0) hist[n - 1] else 0f
        c.drawRoundRect(0f, 0f, w, barH, barH / 2, barH / 2, track)
        bar.color = MainActivity.levelColor(cur, MainActivity.OK)
        c.drawRoundRect(0f, 0f, w * cur, barH, barH / 2, barH / 2, bar)

        val top = barH + 12f; val gh = h - top
        if (n < 2) return
        val step = w / (hist.size - 1)
        var px = 0f; var py = top + gh - hist[0] * gh
        for (i in 1 until n) {
            val x = i * step; val y = top + gh - hist[i] * gh
            c.drawLine(px, py, x, y, line); px = x; py = y
        }
    }
}

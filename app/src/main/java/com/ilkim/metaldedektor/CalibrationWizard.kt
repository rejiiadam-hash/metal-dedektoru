package com.ilkim.metaldedektor

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.SensorManager
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import kotlin.math.sqrt

/**
 * Uygulama her açıldığında gösterilen adım adım kalibrasyon sihirbazı.
 * Bazı adımlar sensörden kendini kontrol edip otomatik geçer.
 */
class CalibrationWizard(
    private val ctx: Context,
    private val onCalibrate: () -> Unit,
    private val onFinish: () -> Unit,
) {
    private data class Step(val title: String, val body: String, val auto: Boolean)

    private val steps = listOf(
        Step("1 / 5 · Hazırlık",
            "• Telefonu kılıfından çıkar.\n• Mıknatıslı tutucu, anahtar, saat, yüzük gibi metalleri en az 50 cm uzaklaştır.\n• Hoparlörü aç, bip sesini duyacaksın.\n\nHazır olunca \"Yaptım\"a bas.",
            false),
        Step("2 / 5 · Pusulayı ayarla",
            "Telefonu havada 3–4 kez yavaşça 8 rakamı çizerek salla.\n\nSensör doğruluğu \"yüksek\" olunca bu adım kendiliğinden geçer.",
            true),
        Step("3 / 5 · Temiz nokta",
            "Arayacağın yüzeyin üstünde, metal OLMADIĞINDAN emin olduğun bir noktaya telefonu koy ya da sabit tut.\n\nHazır olunca \"Yaptım\"a bas.",
            false),
        Step("4 / 5 · Sabit tut",
            "Telefonu hiç oynatmadan tut…\n\nDeğer sabitlenince kalibrasyon otomatik yapılır.",
            true),
        Step("5 / 5 · Taramaya hazırsın",
            "• Telefonun ÜST kısmını yüzeye 1–2 cm yakın tut (sensör genelde orada).\n• Hep aynı yükseklikte ve aynı yönde, yavaşça gezdir.\n• Bip sıklaşıp incelirse metale yaklaşıyorsun; en yüksek noktada dur.\n• Değer metal yokken kayarsa \"Kalibre et\"e tekrar bas.\n\nYalnızca demir/çelik gibi manyetik metalleri birkaç santimden algılar.",
            false),
    )

    private var index = 0
    private val samples = ArrayDeque<Float>()
    private var accuracy = SensorManager.SENSOR_STATUS_UNRELIABLE

    private lateinit var titleTv: TextView
    private lateinit var bodyTv: TextView
    private lateinit var liveTv: TextView
    private lateinit var progress: ProgressBar
    private lateinit var nextBtn: Button
    lateinit var view: View; private set

    fun build(): View {
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
            background = GradientDrawable().apply { setColor(MainActivity.CARD); cornerRadius = dp(16).toFloat() }
        }
        titleTv = TextView(ctx).apply { textSize = 20f; setTextColor(MainActivity.FG); typeface = Typeface.DEFAULT_BOLD }
        bodyTv = TextView(ctx).apply { textSize = 16f; setTextColor(MainActivity.FG); setLineSpacing(0f, 1.25f); setPadding(0, dp(12), 0, 0) }
        liveTv = TextView(ctx).apply { textSize = 14f; setTextColor(MainActivity.WARN); setPadding(0, dp(12), 0, 0) }
        progress = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        nextBtn = Button(ctx).apply {
            isAllCaps = false; textSize = 16f; setTextColor(Color.WHITE)
            background = GradientDrawable().apply { setColor(MainActivity.ACCENT); cornerRadius = dp(10).toFloat() }
            setOnClickListener { next() }
        }
        val skip = Button(ctx).apply {
            text = "Sihirbazı atla"; isAllCaps = false; textSize = 14f; setTextColor(MainActivity.MUTED)
            background = null
            setOnClickListener { onFinish() }
        }
        card.addView(titleTv); card.addView(bodyTv); card.addView(liveTv)
        card.addView(progress, LinearLayout.LayoutParams(-1, dp(10)).apply { topMargin = dp(8) })
        card.addView(nextBtn, LinearLayout.LayoutParams(-1, dp(54)).apply { topMargin = dp(16) })
        card.addView(skip, LinearLayout.LayoutParams(-1, -2))

        view = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(18), dp(18), dp(18))
            setBackgroundColor(Color.argb(235, 10, 12, 16))
            isClickable = true
            addView(card, LinearLayout.LayoutParams(-1, -2))
        }
        show()
        return view
    }

    private fun show() {
        val s = steps[index]
        titleTv.text = s.title
        bodyTv.text = s.body
        liveTv.text = ""
        progress.progress = 0
        progress.visibility = if (s.auto) View.VISIBLE else View.GONE
        nextBtn.text = when {
            index == steps.lastIndex -> "Başla"
            s.auto -> "Geç"
            else -> "Yaptım"
        }
        samples.clear()
        if (index == 1) onAccuracy(accuracy)
    }

    private fun next() {
        if (index == 3) onCalibrate()   // "Geç" denirse de o anki değerle kalibre et
        if (index >= steps.lastIndex) { onFinish(); return }
        index++; show()
    }

    fun onAccuracy(a: Int) {
        accuracy = a
        if (index != 1) return
        liveTv.text = "Sensör doğruluğu: " + when (a) {
            SensorManager.SENSOR_STATUS_ACCURACY_HIGH -> "yüksek ✓"
            SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM -> "orta"
            SensorManager.SENSOR_STATUS_ACCURACY_LOW -> "düşük"
            else -> "güvenilmez"
        }
        progress.progress = when (a) {
            SensorManager.SENSOR_STATUS_ACCURACY_HIGH -> 100
            SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM -> 66
            SensorManager.SENSOR_STATUS_ACCURACY_LOW -> 33
            else -> 5
        }
        if (a == SensorManager.SENSOR_STATUS_ACCURACY_HIGH) {
            view.postDelayed({ if (index == 1) next() }, 900)
        }
    }

    /** Toplam alan (µT) her okumada çağrılır. */
    fun onReading(total: Float) {
        if (index != 3) return
        samples.addLast(total)
        if (samples.size > 60) samples.removeFirst()   // ~1–2 sn
        if (samples.size < 30) { liveTv.text = "Ölçülüyor…"; progress.progress = samples.size * 2; return }
        val mean = samples.average().toFloat()
        val sd = sqrt(samples.map { (it - mean) * (it - mean) }.average()).toFloat()
        val stable = sd < 0.6f
        liveTv.text = "Alan: %.1f µT · oynama: %.2f %s".format(mean, sd, if (stable) "✓" else "(daha sabit tut)")
        progress.progress = ((0.6f / sd.coerceAtLeast(0.01f)) * 60).toInt().coerceIn(10, 100)
        if (stable && samples.size >= 60) {
            onCalibrate()
            liveTv.text = "Kalibre edildi: %.1f µT ✓".format(mean)
            progress.progress = 100
            index++
            view.postDelayed({ show() }, 900)
        }
    }
}

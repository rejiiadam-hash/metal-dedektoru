package com.ilkim.metaldedektor

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import kotlin.math.abs
import kotlin.math.max

/** .thuban tarama dosyasını açar, haritasını çizer, raporlar ve Claude'a gönderir. */
class ScanActivity : Activity() {

    private var scan: ThubanScan? = null
    private var localCopy: File? = null
    private var showCorrected = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = MainActivity.BG

        val uri = incomingUri(intent)
        if (uri == null) { finishWithToast("Dosya bulunamadı."); return }

        try {
            val bytes = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            localCopy = File(File(cacheDir, "updates").apply { mkdirs() }, "tarama.thuban").apply { writeBytes(bytes) }
            scan = ThubanScan.parse(String(bytes, Charsets.UTF_8))
        } catch (e: Exception) {
            finishWithToast("Bu dosya okunamadı (Thuban tarama dosyası mı?): ${e.message}")
            return
        }
        setContentView(buildUi(scan!!))
    }

    @Suppress("DEPRECATION")
    private fun incomingUri(i: Intent): Uri? = when (i.action) {
        Intent.ACTION_SEND ->
            if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else i.getParcelableExtra(Intent.EXTRA_STREAM)
        else -> i.data
    }

    private fun finishWithToast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show(); finish()
    }

    private fun buildUi(s: ThubanScan): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(24))
            setBackgroundColor(MainActivity.BG)
        }
        root.addView(text("📡 Tarama Analizi", 22f, MainActivity.FG, true))
        root.addView(text("${s.deviceName} · ${s.width}×${s.height} ölçüm", 12f, MainActivity.MUTED))

        // Harita
        val mapCard = card()
        val title = text("", 15f, MainActivity.FG, true)
        val heat = HeatmapView(this, s)
        mapCard.addView(title)
        mapCard.addView(heat, LinearLayout.LayoutParams(-1, dp(320)).apply { topMargin = dp(8) })
        mapCard.addView(text("Mavi: düşük · Yeşil: normal · Kırmızı: yüksek. Siyah halka: anomali merkezi, çarpı: hatalı ölçüm. Alt kenar hatların başladığı uçtur.", 12f, MainActivity.MUTED))
        fun refreshTitle() { title.text = if (showCorrected) "Düzeltilmiş harita (hatalar ayıklanmış)" else "Ham veri haritası" }
        refreshTitle()
        mapCard.addView(button("Ham / Düzeltilmiş arasında geç", MainActivity.SECONDARY) {
            showCorrected = !showCorrected; heat.corrected = showCorrected; refreshTitle()
        })
        root.addView(mapCard)

        // Cihazın kendi görüntüsü
        s.thumbnail?.let { bmp ->
            val c = card()
            c.addView(text("Cihazın kaydettiği 3B görüntü", 15f, MainActivity.FG, true))
            c.addView(ImageView(this).apply { setImageBitmap(bmp); adjustViewBounds = true },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            root.addView(c)
        }

        // Rapor
        val report = s.report()
        val rc = card()
        rc.addView(text(report, 14f, MainActivity.FG).apply {
            setTextIsSelectable(true); setLineSpacing(0f, 1.2f); typeface = Typeface.MONOSPACE; textSize = 12.5f
        })
        rc.addView(button("🤖 Claude'a sor (rapor + dosya)", MainActivity.ACCENT) { askClaude(report) })
        rc.addView(button("Raporu kopyala", MainActivity.SECONDARY) {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("Thuban raporu", report))
            Toast.makeText(this, "Rapor kopyalandı", Toast.LENGTH_SHORT).show()
        })
        root.addView(rc)

        return ScrollView(this).apply { setBackgroundColor(MainActivity.BG); fitsSystemWindows = true; addView(root) }
    }

    /** Raporu ve dosyayı paylaşım menüsüyle Claude uygulamasına gönderir. */
    private fun askClaude(report: String) {
        val prompt = "Aşağıdaki Thuban Lodestar tarama raporunu ve ekteki ham dosyayı uzman gözüyle değerlendir. " +
            "Gerçek hedef ile ölçüm hatasını ayır, en olası yorumu ve kazmadan önce yapmam gerekenleri net maddelerle yaz.\n\n" + report
        val send = Intent(Intent.ACTION_SEND).apply {
            putExtra(Intent.EXTRA_TEXT, prompt)
            val f = localCopy
            if (f != null) {
                // .txt uzantısıyla paylaş: her uygulama kabul etsin
                val txt = File(f.parentFile, "thuban_tarama.txt").apply { writeBytes(f.readBytes()) }
                val u = FileProvider.getUriForFile(this@ScanActivity, "$packageName.fileprovider", txt)
                putExtra(Intent.EXTRA_STREAM, u)
                type = "text/plain"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } else type = "text/plain"
        }
        // Claude yüklüyse doğrudan ona gönder
        val claude = Intent(send).setPackage("com.anthropic.claude")
        try {
            if (claude.resolveActivity(packageManager) != null) startActivity(claude)
            else startActivity(Intent.createChooser(send, "Claude'a gönder"))
        } catch (e: Exception) {
            Toast.makeText(this, "Paylaşılamadı: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
        background = GradientDrawable().apply { setColor(MainActivity.CARD); cornerRadius = dp(14).toFloat() }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun button(label: String, color: Int, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; setTextColor(Color.WHITE); textSize = 15f
        background = GradientDrawable().apply { setColor(color); cornerRadius = dp(10).toFloat() }
        layoutParams = LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(8) }
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}

/** Izgarayı yumuşak (iki doğrusal) renk haritası olarak çizer. */
class HeatmapView(context: Context, private val s: ThubanScan) : View(context) {
    var corrected = true
        set(v) { field = v; invalidate() }

    private val paint = Paint()
    private val grid = Paint().apply { color = Color.argb(70, 255, 255, 255); strokeWidth = 1f }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 5f; color = Color.BLACK }
    private val ringIn = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f; color = Color.WHITE }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 28f; typeface = Typeface.DEFAULT_BOLD }
    private val cross = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; strokeWidth = 4f }

    override fun onDraw(c: Canvas) {
        val g = if (corrected) s.corrected else s.raw
        val w = s.width; val h = s.height
        val vals = g.flatMap { it.filter { v -> !v.isNaN() } }
        if (vals.isEmpty() || w < 1 || h < 1) return
        val lo = vals.min(); val hi = vals.max()
        val span = max(hi - lo, 1e-3f)
        val sym = if (corrected) max(abs(lo), abs(hi)) else 0f

        val cols = 60; val rows = 60
        val cw = width.toFloat() / cols; val ch = height.toFloat() / rows
        for (i in 0 until cols) for (j in 0 until rows) {
            val fx = if (w == 1) 0f else i / (cols - 1f) * (w - 1)
            val fy = if (h == 1) 0f else (1f - j / (rows - 1f)) * (h - 1)   // y=0 altta
            val v = bilinear(g, fx, fy)
            val t = if (v.isNaN()) Float.NaN
                    else if (corrected && sym > 0) (v / sym + 1f) / 2f
                    else (v - lo) / span
            paint.color = if (t.isNaN()) Color.DKGRAY else ramp(t.coerceIn(0f, 1f))
            c.drawRect(i * cw, j * ch, (i + 1) * cw + 1, (j + 1) * ch + 1, paint)
        }
        // ızgara noktaları
        fun px(x: Int) = if (w == 1) width / 2f else x / (w - 1f) * (width - 1)
        fun py(y: Int) = if (h == 1) height / 2f else (1f - y / (h - 1f)) * (height - 1)
        for (x in 0 until w) c.drawLine(px(x), 0f, px(x), height.toFloat(), grid)
        for (y in 0 until h) c.drawLine(0f, py(y), width.toFloat(), py(y), grid)
        // hatalı ölçümler
        for (a in s.artifacts) {
            for (y in 0 until h) if (s.isArtifact(a.line, y)) {
                val x0 = px(a.line).coerceIn(14f, width - 14f); val y0 = py(y).coerceIn(14f, height - 14f)
                c.drawLine(x0 - 12, y0 - 12, x0 + 12, y0 + 12, cross); c.drawLine(x0 - 12, y0 + 12, x0 + 12, y0 - 12, cross)
            }
        }
        // anomaliler
        s.anomalies.take(5).forEachIndexed { i, a ->
            val x0 = px(a.peakX).coerceIn(30f, width - 30f); val y0 = py(a.peakY).coerceIn(30f, height - 30f)
            c.drawCircle(x0, y0, 26f, ring); c.drawCircle(x0, y0, 26f, ringIn)
            c.drawText("${i + 1}", x0 - 8, y0 + 10, label)
        }
    }

    private fun bilinear(g: Array<FloatArray>, fx: Float, fy: Float): Float {
        val x0 = fx.toInt().coerceIn(0, s.width - 1); val y0 = fy.toInt().coerceIn(0, s.height - 1)
        val x1 = (x0 + 1).coerceAtMost(s.width - 1); val y1 = (y0 + 1).coerceAtMost(s.height - 1)
        val tx = fx - x0; val ty = fy - y0
        val a = g[x0][y0]; val b = g[x1][y0]; val c = g[x0][y1]; val d = g[x1][y1]
        if (a.isNaN() || b.isNaN() || c.isNaN() || d.isNaN()) {
            val nn = listOf(a, b, c, d).filter { !it.isNaN() }
            return if (nn.isEmpty()) Float.NaN else nn.average().toFloat()
        }
        return (a * (1 - tx) + b * tx) * (1 - ty) + (c * (1 - tx) + d * tx) * ty
    }

    /** Thuban tarzı renk skalası: mavi → camgöbeği → yeşil → sarı → kırmızı. */
    private fun ramp(t: Float): Int {
        val stops = intArrayOf(
            Color.rgb(0, 0, 200), Color.rgb(0, 220, 230), Color.rgb(20, 170, 40),
            Color.rgb(240, 230, 0), Color.rgb(230, 0, 0)
        )
        val p = t * (stops.size - 1); val i = p.toInt().coerceAtMost(stops.size - 2); val f = p - i
        val a = stops[i]; val b = stops[i + 1]
        return Color.rgb(
            (Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt(),
        )
    }
}

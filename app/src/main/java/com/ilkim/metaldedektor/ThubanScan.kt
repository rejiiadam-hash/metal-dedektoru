package com.ilkim.metaldedektor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Thuban Lodestar (.thuban) tarama kaydını okur ve analiz eder.
 *
 * Dosya JSON'dur: surfacePoints.datas = hatlar; her hattın ilk noktasındaki point3D
 * hattın başlangıç konumunu (x = hat no, y = başlangıç ucu) verir; değer data_0'dadır.
 */
class ThubanScan private constructor(
    val deviceName: String,
    val mode: String,
    val width: Int,                 // hat sayısı (x)
    val height: Int,                // hat başına nokta (y)
    val raw: Array<FloatArray>,     // [x][y], NaN = ölçüm yok
    val walkUp: BooleanArray,       // hat y=0'dan mı başlamış
    private val startY: IntArray,   // hattın başladığı y
    val lineOrder: List<FloatArray>,// hatların yürünme sırasındaki değerleri
    val thumbnail: Bitmap?,
) {
    /** Zikzak yön etkisi düzeltilmiş ızgara. */
    val corrected: Array<FloatArray>
    val directionBias: Float        // yukarı ve aşağı yürünen hatlar arasındaki medyan farkı
    val directionCorrected: Boolean // yön düzeltmesi uygulandı mı
    val stripeRatio: Float          // hatlar arası seviye farkı / hat içi oynama (büyükse tutarsız tarama)
    val artifacts: List<Artifact>
    val anomalies: List<Anomaly>
    val robustStd: Float
    val rawMin: Float
    val rawMax: Float

    data class Artifact(val line: Int, val atStart: Boolean, val value: Float, val deviation: Float)

    data class Anomaly(
        val positive: Boolean,
        val cells: List<Pair<Int, Int>>,
        val peakX: Int, val peakY: Int,
        val peakValue: Float,       // düzeltilmiş değer
        val peakZ: Float,
        val strength: String,
    )

    init {
        val all = raw.flatMap { it.filter { v -> !v.isNaN() } }
        rawMin = all.minOrNull() ?: 0f
        rawMax = all.maxOrNull() ?: 0f

        // 1) Hat başı / sonu sıçramaları (cihaz dengelenmeden ölçüm, dönüş anı)
        val arts = mutableListOf<Artifact>()
        lineOrder.forEachIndexed { i, v ->
            if (v.size < 4) return@forEachIndexed
            val inner = v.copyOfRange(1, v.size - 1)
            val m = median(inner); val s = max(mad(inner) * 1.4826f, 15f)
            val d0 = v.first() - m; val d1 = v.last() - m
            if (abs(d0) > 3 * s && abs(d0) > 60) arts += Artifact(i, true, v.first(), d0)
            if (abs(d1) > 3 * s && abs(d1) > 60) arts += Artifact(i, false, v.last(), d1)
        }
        artifacts = arts

        // 2) Yön etkisi: yukarı ve aşağı yürünen hatların medyanları farklıysa her gruptan kendi medyanını çıkar
        fun groupMedian(up: Boolean): Float {
            val vals = (0 until width).filter { walkUp[it] == up }
                .flatMap { x -> raw[x].filterIndexed { y, v -> !v.isNaN() && !isArtifact(x, y) } }
            return if (vals.isEmpty()) Float.NaN else median(vals.toFloatArray())
        }
        val mUp = groupMedian(true); val mDown = groupMedian(false)
        val clean = (0 until width).flatMap { x -> raw[x].filterIndexed { y, v -> !v.isNaN() && !isArtifact(x, y) } }
        val mAll = median(clean.toFloatArray())
        directionBias = if (mUp.isNaN() || mDown.isNaN()) 0f else mUp - mDown

        // Hat medyanları: hatlar arası seviye farkı (şeritlenme) ve yön etkisinin tutarlılığı
        val lineMed = FloatArray(width) { x ->
            val v = raw[x].filterIndexed { y, vv -> !vv.isNaN() && !isArtifact(x, y) }.toFloatArray()
            if (v.isEmpty()) Float.NaN else median(v)
        }
        val withinLine = median(FloatArray(width) { x ->
            val v = raw[x].filterIndexed { y, vv -> !vv.isNaN() && !isArtifact(x, y) }.toFloatArray()
            if (v.size < 2) 0f else mad(v) * 1.4826f
        }).coerceAtLeast(5f)
        val lm = lineMed.filter { !it.isNaN() }.toFloatArray()
        stripeRatio = if (lm.size < 2) 0f else (mad(lm) * 1.4826f) / withinLine
        fun groupSpread(up: Boolean): Float {
            val g = (0 until width).filter { walkUp[it] == up && !lineMed[it].isNaN() }.map { lineMed[it] }.toFloatArray()
            return if (g.size < 2) Float.NaN else mad(g) * 1.4826f
        }
        val sUp = groupSpread(true); val sDown = groupSpread(false)
        // Yön düzeltmesi yalnızca: iki yönde de en az 2 hat var ve yön farkı, aynı yöndeki hatların kendi
        // aralarındaki farktan belirgin şekilde büyük (yani etki tutarlı).
        directionCorrected = !sUp.isNaN() && !sDown.isNaN() &&
            abs(directionBias) > 2f * max(max(sUp, sDown), withinLine)

        corrected = Array(width) { x ->
            val base = if (directionCorrected) (if (walkUp[x]) mUp else mDown) else mAll
            FloatArray(height) { y ->
                val v = raw[x][y]
                when {
                    v.isNaN() -> Float.NaN
                    isArtifact(x, y) -> Float.NaN
                    base.isNaN() -> v - mAll
                    else -> v - base
                }
            }
        }
        fillGaps(corrected)

        // 3) Anomaliler: sağlam z-skoru, aynı işaretli komşu hücreleri kümele
        val cv = corrected.flatMap { it.filter { v -> !v.isNaN() } }.toFloatArray()
        val cm = median(cv)
        robustStd = max(mad(cv) * 1.4826f, 1f)
        val z = Array(width) { x -> FloatArray(height) { y -> (corrected[x][y] - cm) / robustStd } }
        val seen = Array(width) { BooleanArray(height) }
        val found = mutableListOf<Anomaly>()
        for (x in 0 until width) for (y in 0 until height) {
            if (seen[x][y] || z[x][y].isNaN() || abs(z[x][y]) < 1.0f) continue
            val pos = z[x][y] > 0
            val cells = mutableListOf<Pair<Int, Int>>()
            val stack = ArrayDeque<Pair<Int, Int>>().apply { add(x to y) }
            seen[x][y] = true
            while (stack.isNotEmpty()) {
                val (cx, cy) = stack.removeLast(); cells += cx to cy
                for ((dx, dy) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) {
                    val nx = cx + dx; val ny = cy + dy
                    if (nx !in 0 until width || ny !in 0 until height || seen[nx][ny]) continue
                    val zz = z[nx][ny]
                    if (zz.isNaN() || abs(zz) < 1.0f || (zz > 0) != pos) continue
                    seen[nx][ny] = true; stack.add(nx to ny)
                }
            }
            val peak = cells.maxBy { abs(z[it.first][it.second]) }
            val pz = z[peak.first][peak.second]
            if (abs(pz) < 1.5f && cells.size < 2) continue
            val strength = when {
                abs(pz) >= 3f -> "güçlü"
                abs(pz) >= 2f -> "belirgin"
                else -> "zayıf"
            }
            found += Anomaly(pos, cells, peak.first, peak.second,
                corrected[peak.first][peak.second], pz, strength)
        }
        anomalies = found.sortedByDescending { abs(it.peakZ) * sqrt(it.cells.size.toFloat()) }
    }

    fun isArtifact(x: Int, y: Int): Boolean = artifacts.any { a ->
        if (a.line != x) return@any false
        val k = if (a.atStart) 0 else lineOrder[x].size - 1
        val yy = if (walkUp[x]) k else startY[x] - k
        yy == y
    }

    /** Kullanıcıya gösterilecek ve Claude'a gönderilecek rapor. */
    fun report(): String = buildString {
        appendLine("THUBAN TARAMA RAPORU")
        appendLine("Cihaz: $deviceName ($mode)")
        appendLine("Izgara: $width hat × $height nokta = ${width * height} ölçüm")
        appendLine("Ham değer aralığı: ${rawMin.roundToInt()} … ${rawMax.roundToInt()}")
        appendLine()

        appendLine("1) VERİ KALİTESİ")
        if (artifacts.isEmpty()) appendLine("• Hat başı/sonu sıçraması yok.")
        artifacts.forEach {
            appendLine("• Hat ${it.line + 1} ${if (it.atStart) "başında" else "sonunda"} sıçrama: " +
                "${it.value.roundToInt()} (hattın geri kalanından ${it.deviation.roundToInt()} fark). " +
                "Büyük olasılıkla cihaz dengelenmeden ölçüm ya da dönüş anı → analizden çıkarıldı.")
        }
        if (directionCorrected) {
            appendLine("• Yön etkisi VAR: yukarı yürünen hatlar aşağı yürünenlerden ortalama " +
                "${directionBias.roundToInt()} farklı ve bu fark tutarlı. Yürüyüş yönü/cihaz açısı kaynaklı; " +
                "düzeltilmiş haritada giderildi.")
        } else if (abs(directionBias) > robustStd) {
            appendLine("• Yön farkı var (${directionBias.roundToInt()}) ama aynı yönde yürünen hatlar da birbirinden " +
                "çok farklı; bu yüzden yön düzeltmesi UYGULANMADI.")
        } else appendLine("• Belirgin yön etkisi yok.")
        val striped = stripeRatio > 2f
        if (striped) appendLine("• Hatlar arası seviye farkı yüksek (oran ${"%.1f".format(stripeRatio)}). " +
            "Komşu hatlar çok farklı ölçmüş: cihaz yüksekliği/açısı değişmiş ya da sensör kaymış olabilir. " +
            "Hat boyu uzanan şeritler hedef değil ölçüm izi olabilir.")
        val quality = when {
            artifacts.size >= 3 || stripeRatio > 4f -> "ZAYIF"
            artifacts.isNotEmpty() || striped || directionCorrected -> "ORTA"
            else -> "İYİ"
        }
        appendLine("• Genel veri kalitesi: $quality")
        appendLine()

        appendLine("2) ANOMALİLER (düzeltilmiş veri)")
        if (anomalies.isEmpty()) appendLine("• Arka plandan belirgin şekilde ayrılan bölge yok.")
        anomalies.take(5).forEachIndexed { i, a ->
            val type = if (a.positive) "POZİTİF (kırmızı tarafı: metal olabilir)" else "NEGATİF (mavi tarafı: boşluk ya da düşük yoğunluk olabilir)"
            appendLine("${i + 1}. $type — ${a.strength}")
            appendLine("   Merkez: hat ${a.peakX + 1}, nokta ${a.peakY + 1}; ${a.cells.size} hücre; " +
                "tepe değer ${a.peakValue.roundToInt()} (z=${"%.1f".format(a.peakZ)})")
            appendLine("   Hücreler: " + a.cells.sortedWith(compareBy({ it.first }, { it.second }))
                .joinToString(" ") { "(${it.first + 1},${it.second + 1})" })
        }
        appendLine()

        appendLine("3) SONUÇ")
        val top = anomalies.firstOrNull()
        val confidence = when {
            top == null -> "DÜŞÜK"
            quality == "ZAYIF" || stripeRatio > 2f -> "DÜŞÜK"
            width * height < 50 -> if (abs(top.peakZ) >= 3 && top.cells.size >= 2) "ORTA" else "DÜŞÜK"
            abs(top.peakZ) >= 3 && top.cells.size >= 3 -> "YÜKSEK"
            else -> "ORTA"
        }
        if (top == null) {
            appendLine("Bu taramada hedef işareti yok.")
        } else {
            appendLine("En güçlü işaret: ${if (top.positive) "pozitif" else "negatif"} bölge, " +
                "hat ${top.peakX + 1} / nokta ${top.peakY + 1} çevresi. Güven: $confidence.")
            val lineShaped = top.cells.size >= 3 && top.cells.map { it.first }.distinct().size == 1
            if (lineShaped || striped) appendLine("Dikkat: işaret tek bir hat boyunca uzanıyor ya da tarama şeritli; " +
                "bu desen genelde gömülü bir nesneden çok ölçüm hatasına işaret eder.")
        }
        appendLine()
        appendLine("4) ÖNERİ")
        if (width * height < 50) appendLine("• Izgara seyrek (${width * height} nokta). Aynı alanı daha sık aralıkla (en az 10×10) tekrar tara.")
        if (artifacts.isNotEmpty()) appendLine("• Her hattın başında 1–2 saniye bekle, cihaz dengelensin; dönüşte ölçüm alma.")
        if (directionCorrected || abs(directionBias) > robustStd) appendLine("• Zikzak yerine tüm hatları AYNI yönde yürü ve cihazı hep aynı açıyla tut.")
        if (top != null) appendLine("• İşaretli bölgeyi 90° döndürülmüş yönde ikinci kez tara; anomali yerinde kalıyorsa gerçektir, kayıyorsa ölçüm hatasıdır.")
        appendLine("• Not: Tek bir tarama kesin sonuç vermez; renkler malzemenin türünü değil, ölçülen alandaki farkı gösterir.")
    }

    companion object {
        fun parse(text: String): ThubanScan {
            val root = JSONObject(text)
            val sp = root.getJSONObject("surfacePoints")
            val datas = sp.getJSONArray("datas")
            val dev = sp.optJSONObject("device")

            data class Line(val x: Int, val startY: Int, val values: FloatArray)
            val lines = mutableListOf<Line>()
            for (i in 0 until datas.length()) {
                val arr = datas.getJSONArray(i)
                if (arr.length() == 0) continue
                val first = arr.getJSONObject(0).optJSONObject("point3D")
                val x = first?.optDouble("x", i.toDouble())?.roundToInt() ?: i
                val sy = first?.optDouble("y", 0.0)?.roundToInt() ?: 0
                val vals = FloatArray(arr.length()) { k ->
                    val cv = arr.getJSONObject(k).optJSONObject("contentValues")
                    cv?.optDouble("data_0", Double.NaN)?.toFloat() ?: Float.NaN
                }
                lines += Line(x, sy, vals)
            }
            require(lines.isNotEmpty()) { "Dosyada ölçüm hattı yok." }

            val minX = lines.minOf { it.x }
            val width = lines.maxOf { it.x } - minX + 1
            val height = max(lines.maxOf { it.values.size }, lines.maxOf { it.startY } + 1)
            val raw = Array(width) { FloatArray(height) { Float.NaN } }
            val walkUp = BooleanArray(width) { true }
            val startYs = IntArray(width)
            for (l in lines) {
                val x = l.x - minX
                val up = l.startY == 0
                walkUp[x] = up
                startYs[x] = l.startY
                l.values.forEachIndexed { k, v ->
                    val y = if (up) k else l.startY - k
                    if (y in 0 until height) raw[x][y] = v
                }
            }
            // hat sırası x ile aynı olmalı (boş hat varsa boş dizi)
            val ordered = (0 until width).map { x -> lines.firstOrNull { it.x - minX == x }?.values ?: FloatArray(0) }

            val thumb = try {
                val b64 = root.optJSONObject("thumbnailImage")?.optString("data")
                if (b64.isNullOrEmpty()) null else {
                    val bytes = Base64.decode(b64, Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
            } catch (_: Exception) { null }

            return ThubanScan(
                dev?.optString("name") ?: "bilinmiyor",
                dev?.optString("selectedFunctionType") ?: "-",
                width, height, raw, walkUp, startYs, ordered, thumb,
            )
        }

        fun median(a: FloatArray): Float {
            if (a.isEmpty()) return Float.NaN
            val s = a.sortedArray(); val n = s.size
            return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2f
        }

        fun mad(a: FloatArray): Float {
            val m = median(a)
            return median(FloatArray(a.size) { abs(a[it] - m) })
        }

        /** Çıkarılan hücreleri komşu ortalamasıyla doldur (harita için). */
        private fun fillGaps(g: Array<FloatArray>) {
            val w = g.size; val h = g[0].size
            repeat(3) {
                for (x in 0 until w) for (y in 0 until h) if (g[x][y].isNaN()) {
                    var s = 0f; var n = 0
                    for ((dx, dy) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) {
                        val v = g.getOrNull(x + dx)?.getOrNull(y + dy) ?: continue
                        if (!v.isNaN()) { s += v; n++ }
                    }
                    if (n > 0) g[x][y] = s / n
                }
            }
        }
    }
}

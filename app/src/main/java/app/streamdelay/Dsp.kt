package app.streamdelay

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

const val ENV_HZ = 100

/**
 * Builds three envelopes at 100 Hz that target stadium sound (crowd rumble, whistles,
 * cheering) rather than the commentator's voice:
 *  - low  : below ~300 Hz (crowd rumble, drums)
 *  - mid  : ~1.5-4.5 kHz (whistles, cheering)
 *  - high : above ~4.5 kHz (crowd hiss, cheering noise)
 * Commentary is different on the TV and on the radio, so the envelopes are smoothed
 * and only sustained surges (crowd roars, whistles, goals) are kept; see [normalize].
 */
class EnvBuilder(private val sampleRate: Int) {
    private val blockSize = sampleRate / ENV_HZ.toDouble()
    private var pos = 0.0
    private var count = 0
    private var lowSum = 0.0
    private var midSum = 0.0
    private var highSum = 0.0
    private var lowLp = 0.0
    private var midLp = 0.0
    private var hiLp = 0.0
    private var totalSq = 0.0
    private var totalN = 0L
    private val alphaLow = 1.0 - kotlin.math.exp(-2.0 * PI * 300.0 / sampleRate)
    private val alphaMid = 1.0 - kotlin.math.exp(-2.0 * PI * 1500.0 / sampleRate)
    private val alphaHi = 1.0 - kotlin.math.exp(-2.0 * PI * 4500.0 / sampleRate)
    private var low = DoubleArray(4096)
    private var mid = DoubleArray(4096)
    private var high = DoubleArray(4096)
    private var n = 0

    var startNs = 0L
        private set

    @Synchronized fun markStart(ns: Long) { if (startNs == 0L) startNs = ns }

    @Synchronized fun feedMono(buf: FloatArray, len: Int) {
        for (i in 0 until len) {
            val x = buf[i].toDouble()
            totalSq += x * x
            totalN++
            lowLp += alphaLow * (x - lowLp)
            midLp += alphaMid * (x - midLp)
            hiLp += alphaHi * (x - hiLp)
            val lo = lowLp
            val mi = hiLp - midLp
            val hi = x - hiLp
            lowSum += lo * lo
            midSum += mi * mi
            highSum += hi * hi
            count++
            pos += 1.0
            if (pos >= blockSize) {
                pos -= blockSize
                push((lowSum / count).pow(0.25), (midSum / count).pow(0.25), (highSum / count).pow(0.25))
                lowSum = 0.0; midSum = 0.0; highSum = 0.0; count = 0
            }
        }
    }

    private fun push(l: Double, m: Double, h: Double) {
        if (n == low.size) { low = low.copyOf(n * 2); mid = mid.copyOf(n * 2); high = high.copyOf(n * 2) }
        low[n] = l; mid[n] = m; high[n] = h; n++
    }

    @Synchronized fun overallRms(): Double = if (totalN == 0L) 0.0 else sqrt(totalSq / totalN)

    /** Frequency fingerprints normalized independently to reduce loudness and EQ differences. */
    @Synchronized fun finishBands(): Array<DoubleArray> = arrayOf(normalize(low.copyOf(n)), normalize(mid.copyOf(n)), normalize(high.copyOf(n)))

    @Synchronized fun finish(): DoubleArray {
        val bands = finishBands()
        val out = DoubleArray(bands[0].size) { i -> (bands[0][i] + bands[1][i] + bands[2][i]) / 3.0 }
        return normalize(out)
    }

    private fun movAvg(e: DoubleArray, w: Int): DoubleArray {
        val prefix = DoubleArray(e.size + 1)
        for (i in e.indices) prefix[i + 1] = prefix[i] + e[i]
        return DoubleArray(e.size) { i ->
            val lo = max(0, i - w); val hi = min(e.size, i + w + 1)
            (prefix[hi] - prefix[lo]) / max(1, hi - lo)
        }
    }

    /**
     * Keeps slow surges only: smooth over ~0.4 s (removes the syllable rhythm of speech),
     * subtract a ~6 s background (removes steady talking), and give positive surges
     * (roars, whistles, goals) full weight while negative dips count only a little.
     */
    private fun normalize(e: DoubleArray): DoubleArray {
        val fast = movAvg(e, ENV_HZ / 5)
        val slow = movAvg(e, ENV_HZ * 3)
        val d = DoubleArray(e.size)
        var sum = 0.0
        for (i in e.indices) {
            val v = fast[i] - slow[i]
            d[i] = if (v > 0) v else 0.2 * v
            sum += d[i]
        }
        val mean = sum / max(1, e.size)
        var sq = 0.0
        for (i in d.indices) { d[i] -= mean; sq += d[i] * d[i] }
        val sd = sqrt(sq / max(1, e.size)).coerceAtLeast(1e-9)
        for (i in d.indices) d[i] /= sd
        return d
    }
}

fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
    val n = re.size
    var j = 0
    for (i in 1 until n) {
        var bit = n shr 1
        while ((j and bit) != 0) { j = j xor bit; bit = bit shr 1 }
        j = j xor bit
        if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
    }
    var len = 2
    while (len <= n) {
        val ang = 2 * PI / len * (if (inverse) 1 else -1)
        val wr = cos(ang); val wi = sin(ang)
        var i = 0
        while (i < n) {
            var cr = 1.0; var ci = 0.0
            for (k in 0 until len / 2) {
                val a = i + k; val b = i + k + len / 2
                val xr = re[b] * cr - im[b] * ci; val xi = re[b] * ci + im[b] * cr
                re[b] = re[a] - xr; im[b] = im[a] - xi; re[a] += xr; im[a] += xi
                val nr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = nr
            }
            i += len
        }
        len = len shl 1
    }
}

class DelayResult(val lag: Double, val rho: Double, val ratio: Double, val bandAgreement: Double = 1.0, val consistency: Double = 1.0)

/** FFT cross-correlation; positive lag means the internet stream occurs before the satellite audio. */
fun estimateDelay(a: DoubleArray, b: DoubleArray, maxLagSec: Double): DelayResult? {
    val n = min(a.size, b.size)
    // Five-second captures must be usable. Keep at least two seconds of overlap
    // so short captures can still estimate a useful delay without accepting
    // extremely weak one-window matches.
    if (n < 3 * ENV_HZ) return null
    var size = 1
    while (size < 2 * n) size = size shl 1
    val ar = DoubleArray(size); val ai = DoubleArray(size)
    val br = DoubleArray(size); val bi = DoubleArray(size)
    for (i in 0 until n) { ar[i] = a[i]; br[i] = b[i] }
    fft(ar, ai, false); fft(br, bi, false)
    val rr = DoubleArray(size); val ri = DoubleArray(size)
    for (k in 0 until size) { rr[k] = br[k] * ar[k] + bi[k] * ai[k]; ri[k] = bi[k] * ar[k] - br[k] * ai[k] }
    fft(rr, ri, true)
    val maxL = (maxLagSec * ENV_HZ).toInt()
    val limit = max(1, min(maxL, n - 2 * ENV_HZ))
    val vals = DoubleArray(2 * limit + 1)
    for (k in -limit..limit) {
        val idx = if (k >= 0) k else size + k
        vals[k + limit] = rr[idx] / size / (n - abs(k))
    }
    var best = 0
    for (i in 1 until vals.size) if (vals[i] > vals[best]) best = i
    var second = Double.NEGATIVE_INFINITY
    val guard = ENV_HZ
    for (i in vals.indices) if (abs(i - best) > guard && vals[i] > second) second = vals[i]
    var delta = 0.0
    if (best > 0 && best < vals.size - 1) {
        val y0 = vals[best - 1]; val y1 = vals[best]; val y2 = vals[best + 1]
        val den = y0 - 2 * y1 + y2
        if (abs(den) > 1e-12) delta = (0.5 * (y0 - y2) / den).coerceIn(-1.0, 1.0)
    }
    val rho = vals[best]
    val ratio = if (second > 1e-9) rho / second else 99.0
    return DelayResult((best - limit + delta) / ENV_HZ, rho, ratio)
}

/**
 * Splits the overlap into three time segments and checks, for each one on its own, that the
 * best match near [lag] gives the same delay. Returns the fraction of segments that agree.
 * A real match shows up in several independent moments; a chance match does not.
 */
fun segmentConsistency(a: Array<DoubleArray>, b: Array<DoubleArray>, lag: Double): Double {
    val n = min(a[0].size, b[0].size)
    val k0 = (lag * ENV_HZ).roundToInt()
    val h = (1.5 * ENV_HZ).toInt()
    val lo = max(0, -(k0 - h))
    val hi = min(n, n - (k0 + h))
    if (hi - lo < 3 * ENV_HZ) return 0.0
    val segs = 3
    val len = (hi - lo) / segs
    var good = 0
    for (s in 0 until segs) {
        val i0 = lo + s * len
        val i1 = i0 + len
        var bestK = k0 - h
        var bestV = Double.NEGATIVE_INFINITY
        for (k in (k0 - h)..(k0 + h)) {
            var v = 0.0
            for (j in 0..2) {
                val x = a[j]; val y = b[j]
                for (i in i0 until i1) v += x[i] * y[i + k]
            }
            v /= (3.0 * len)
            if (v > bestV) { bestV = v; bestK = k }
        }
        if (abs(bestK - k0) <= (0.3 * ENV_HZ).toInt() && bestV > 0.15) good++
    }
    return good.toDouble() / segs
}

/** Multi-band crowd-sound match: bands must agree, and several moments must agree. */
fun estimateDelay(stream: Array<DoubleArray>, satellite: Array<DoubleArray>, maxLagSec: Double): DelayResult? {
    if (stream.size != 3 || satellite.size != 3) return null
    val results = (0..2).mapNotNull { estimateDelay(stream[it], satellite[it], maxLagSec) }
    if (results.size < 2) return null
    val sorted = results.sortedBy { it.lag }
    val lag = sorted[1].lag
    val agreement = results.count { abs(it.lag - lag) <= 0.2 }.toDouble() / 3.0
    val usable = results.filter { abs(it.lag - lag) <= 0.4 }
    if (usable.size < 2) return DelayResult(lag, 0.0, 0.0, agreement, 0.0)
    val rho = usable.map { it.rho }.average()
    val ratio = usable.map { it.ratio.coerceAtMost(20.0) }.average()
    val finalLag = usable.map { it.lag }.average()
    val consistency = if (results.size == 3) segmentConsistency(stream, satellite, finalLag) else 0.0
    return DelayResult(finalLag, rho, ratio, agreement, consistency)
}

package com.tkplay.mobile.engine

import com.tkplay.mobile.data.tx
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Complex FFT (Stockham). The length's factors must be 2, 3 and 5: 2048, 4096… */
class Fft(private val n: Int) {
    private val factors = buildList {
        var rest = n
        for (p in intArrayOf(4, 2, 3, 5)) while (rest % p == 0) { add(p); rest /= p }
        require(rest == 1) { tx("Unsupported FFT length: $n", "FFT uzunluğu desteklenmiyor: $n") }
    }.toIntArray()
    private val cosT = FloatArray(n) { cos(2 * PI * it / n).toFloat() }
    private val sinT = FloatArray(n) { -sin(2 * PI * it / n).toFloat() }
    private var workRe = FloatArray(n)
    private var workIm = FloatArray(n)

    /** Forward transform in place. */
    fun forward(re: FloatArray, im: FloatArray) {
        var xr = re; var xi = im; var yr = workRe; var yi = workIm
        var len = n; var stride = 1
        for (p in factors) {
            val m = len / p
            val step = n / len
            for (q in 0 until m) for (j in 0 until p) {
                // This output's rotation factor: W_len^(j·q)
                val tw = j * q * step % n
                val tr = cosT[tw]; val ti = sinT[tw]
                val out = stride * (p * q + j)
                for (k in 0 until stride) {
                    var ar = 0f; var ai = 0f
                    for (i in 0 until p) {
                        val at = k + stride * (q + m * i)
                        val w = i * j % p * (n / p)
                        val c = cosT[w]; val s = sinT[w]
                        ar += xr[at] * c - xi[at] * s
                        ai += xr[at] * s + xi[at] * c
                    }
                    yr[k + out] = ar * tr - ai * ti
                    yi[k + out] = ar * ti + ai * tr
                }
            }
            val sr = xr; val si = xi; xr = yr; xi = yi; yr = sr; yi = si
            len = m; stride *= p
        }
        if (xr !== re) { xr.copyInto(re); xi.copyInto(im) }
    }
}

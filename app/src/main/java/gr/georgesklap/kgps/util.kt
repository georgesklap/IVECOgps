package gr.georgesklap.kgps

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

object Geo {
    private const val R = 6371008.8
    fun dist(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = p2 - p1
        val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * R * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    /** Απόσταση σημείου από ευθύγραμμο τμήμα (τοπική επίπεδη προσέγγιση), σε μέτρα. */
    fun distToSegment(lat: Double, lon: Double, aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val k = cos(Math.toRadians(lat))
        val ax = (aLon - lon) * k; val ay = aLat - lat
        val bx = (bLon - lon) * k; val by = bLat - lat
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        var t = if (len2 == 0.0) 0.0 else -(ax * dx + ay * dy) / len2
        t = t.coerceIn(0.0, 1.0)
        val px = ax + t * dx; val py = ay + t * dy
        return sqrt(px * px + py * py) * 111195.0
    }
}

fun fmtDuration(sec: Long): String {
    val h = sec / 3600
    val m = (sec % 3600 + 30) / 60
    return if (h > 0) "$h ώ $m λ" else "$m λεπ."
}

fun fmtKm(m: Double): String = if (m < 1000) "${m.toInt()} μ" else String.format(java.util.Locale("el"), "%.1f χλμ", m / 1000)

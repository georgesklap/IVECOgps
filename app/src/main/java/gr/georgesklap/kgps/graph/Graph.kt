package gr.georgesklap.kgps.graph

import android.content.Context
import gr.georgesklap.kgps.Geo
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.security.MessageDigest
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt

/** Γράφος δρόμων Αττικής (μορφή MGR1, βλ. tools/build_graph.py). © OpenStreetMap contributors. */
class Graph(buf: ByteBuffer) {
    val n: Int; val e: Int; val s: Int
    val builtMs: Long
    val nLat: IntArray; val nLon: IntArray; val nFlags: ByteArray
    val first: IntArray
    val eFrom: IntArray; val eTo: IntArray; val eShape: IntArray; val eShapeCnt: IntArray; val eLenCm: IntArray
    val eCls: ByteArray; val eMax: ByteArray; val eLanes: ByteArray; val eFlags: ByteArray; val eName: IntArray
    val shLat: IntArray; val shLon: IntArray
    private val banned = HashSet<Long>()
    val names: Array<String>
    /** build-40: λωρίδες στροφών ανά ακμή (OSM turn:lanes, π.χ. «left|left|through|through»)· κενό σε παλαιότερο χάρτη. */
    private val turnLanesMap = HashMap<Int, String>()

    /** Περιορισμοί οχήματος ανά ακμή (OSM): ύψος/πλάτος/μήκος/πλάτος οδοστρώματος σε εκ., βάρος σε 0,1 τ. 0 = άγνωστο. */
    class Veh(val h: Int, val w: Int, val t: Int, val l: Int, val road: Int, val bits: Int)
    private val veh = HashMap<Int, Veh>()
    fun vehicle(edge: Int): Veh? = veh[edge]
    val vehicleEdges: Map<Int, Veh> get() = veh

    init {
        buf.order(ByteOrder.LITTLE_ENDIAN)
        val magic = ByteArray(4); buf.get(magic)
        require(String(magic) == "MGR1") { "Άγνωστη μορφή γράφου" }
        buf.int // version
        builtMs = buf.long
        n = buf.int; e = buf.int; s = buf.int
        val r = buf.int; val nn = buf.int
        nLat = IntArray(n); nLon = IntArray(n)
        for (i in 0 until n) { nLat[i] = buf.int; nLon[i] = buf.int }
        nFlags = ByteArray(n); buf.get(nFlags)
        first = IntArray(n + 1); for (i in 0..n) first[i] = buf.int
        eFrom = IntArray(e); eTo = IntArray(e); eShape = IntArray(e); eShapeCnt = IntArray(e); eLenCm = IntArray(e)
        eCls = ByteArray(e); eMax = ByteArray(e); eLanes = ByteArray(e); eFlags = ByteArray(e); eName = IntArray(e)
        for (i in 0 until e) {
            eFrom[i] = buf.int; eTo[i] = buf.int; eShape[i] = buf.int; eShapeCnt[i] = buf.int; eLenCm[i] = buf.int
            eCls[i] = buf.get(); eMax[i] = buf.get(); eLanes[i] = buf.get(); eFlags[i] = buf.get(); eName[i] = buf.int
        }
        shLat = IntArray(s); shLon = IntArray(s)
        for (i in 0 until s) { shLat[i] = buf.int; shLon[i] = buf.int }
        for (i in 0 until r) { val a = buf.int; val b = buf.int; banned.add((a.toLong() shl 32) or (b.toLong() and 0xffffffffL)) }
        names = Array(nn) {
            val len = buf.short.toInt() and 0xffff
            val bb = ByteArray(len); buf.get(bb); String(bb, Charsets.UTF_8)
        }
        // Προαιρετικό τέλος LAN1 (build-40)· παλαιότερος χάρτης χωρίς αυτό = καμία πληροφορία λωρίδων
        if (buf.remaining() >= 8) {
            val m2 = ByteArray(4); buf.get(m2)
            if (String(m2) == "LAN1") {
                val cnt = buf.int
                for (k in 0 until cnt) {
                    if (buf.remaining() < 6) break
                    val ei = buf.int; val len = buf.short.toInt() and 0xffff
                    if (buf.remaining() < len) break
                    val bb = ByteArray(len); buf.get(bb)
                    if (ei in 0 until e) turnLanesMap[ei] = String(bb, Charsets.UTF_8)
                }
            }
        }
        if (buf.remaining() >= 8) {
            val m3 = ByteArray(4); buf.get(m3)
            if (String(m3) == "VEH1") {
                val cnt = buf.int
                fun u16() = buf.short.toInt() and 0xffff
                for (k in 0 until cnt) { val ei = buf.int; veh[ei] = Veh(u16(), u16(), u16(), u16(), u16(), buf.get().toInt() and 0xff) }
            }
        }
        buildGrid()
    }

    fun lenM(edge: Int) = eLenCm[edge] / 100.0
    fun cls(edge: Int) = eCls[edge].toInt() and 0xff
    fun maxKmh(edge: Int) = eMax[edge].toInt() and 0xff
    fun lanes(edge: Int) = eLanes[edge].toInt() and 0xff
    fun oneway(edge: Int) = (eFlags[edge].toInt() and 1) != 0
    fun signalAtEnd(edge: Int) = (eFlags[edge].toInt() and 2) != 0
    /** build-40: δρόμος με διόδια (OSM toll=yes)· bit4 των σημαιών ακμής — παλαιότερος χάρτης χωρίς την πληροφορία = κανένας. */
    fun toll(edge: Int) = (eFlags[edge].toInt() and 16) != 0
    fun turnLanes(edge: Int): String? = turnLanesMap[edge]
    val turnLaneEdges get() = turnLanesMap.size
    fun name(edge: Int) = names.getOrElse(eName[edge]) { "" }
    fun isBanned(inEdge: Int, outEdge: Int) =
        banned.contains((inEdge.toLong() shl 32) or (outEdge.toLong() and 0xffffffffL))

    fun lat(i: Int) = shLat[i] / 1e6
    fun lon(i: Int) = shLon[i] / 1e6

    /** Ίδια ακμή, αντίθετη κατεύθυνση (για αποφυγή αναστροφής). */
    fun isReverse(a: Int, b: Int): Boolean = eFrom[a] == eTo[b] && eTo[a] == eFrom[b] && eLenCm[a] == eLenCm[b]

    /** Γωνία (μοίρες) της ακμής στην αρχή ή στο τέλος της. */
    fun bearingStart(edge: Int): Double { val i = eShape[edge]; return bearing(lat(i), lon(i), lat(i + 1), lon(i + 1)) }
    fun bearingEnd(edge: Int): Double {
        val i = eShape[edge] + eShapeCnt[edge] - 1
        return bearing(lat(i - 1), lon(i - 1), lat(i), lon(i))
    }

    /** Γεωμετρικό κλειδί ακμής (θέση μέσου + κατεύθυνση): επιβιώνει από ενημερώσεις του OSM. */
    private val keyCache = arrayOfNulls<String>(e)
    fun geoKey(edge: Int): String = keyCache[edge] ?: computeKey(edge).also { keyCache[edge] = it }
    private fun computeKey(edge: Int): String {
        val m = pointAt(edge, 0.5)
        val b = bearing(lat(eShape[edge]), lon(eShape[edge]),
            lat(eShape[edge] + eShapeCnt[edge] - 1), lon(eShape[edge] + eShapeCnt[edge] - 1))
        return "${(m[0] * 1e4).roundToInt()},${(m[1] * 1e4).roundToInt()},${((b + 15) / 30).toInt() % 12}"
    }

    /** Το ίδιο γεωμετρικό κλειδί ως αριθμός (χωρίς αποθήκευση συμβολοσειρών — για υπολογισμούς σε όλο τον γράφο). */
    fun geoKeyLong(edge: Int): Long {
        val m = pointAt(edge, 0.5)
        val b = bearing(lat(eShape[edge]), lon(eShape[edge]), lat(eShape[edge] + eShapeCnt[edge] - 1), lon(eShape[edge] + eShapeCnt[edge] - 1))
        return packKey((m[0] * 1e4).roundToInt(), (m[1] * 1e4).roundToInt(), ((b + 15) / 30).toInt() % 12)
    }

    /** Κλειδί δρόμου χωρίς κατεύθυνση (ίδιο για τα δύο ρεύματα ενός αμφίδρομου δρόμου) — για τη γεωγραφική κάλυψη. */
    fun undirKey(edge: Int): String { val k = geoKey(edge); val i = k.lastIndexOf(','); return k.substring(0, i + 1) + (k.substring(i + 1).toInt() % 6) }

    fun nodeKey(node: Int) = "${(nLat[node] / 100.0).roundToInt()},${(nLon[node] / 100.0).roundToInt()}"

    /** Σημείο σε κλάσμα f (0..1) του μήκους της ακμής. */
    fun pointAt(edge: Int, f: Double): DoubleArray {
        val st = eShape[edge]; val cnt = eShapeCnt[edge]
        val target = f * lenM(edge)
        var acc = 0.0
        for (k in st until st + cnt - 1) {
            val d = Geo.dist(lat(k), lon(k), lat(k + 1), lon(k + 1))
            if (acc + d >= target && d > 0) {
                val t = (target - acc) / d
                return doubleArrayOf(lat(k) + (lat(k + 1) - lat(k)) * t, lon(k) + (lon(k + 1) - lon(k)) * t)
            }
            acc += d
        }
        val l = st + cnt - 1
        return doubleArrayOf(lat(l), lon(l))
    }

    fun shapeOf(edge: Int): List<DoubleArray> =
        (eShape[edge] until eShape[edge] + eShapeCnt[edge]).map { doubleArrayOf(lat(it), lon(it)) }

    // ---------- Χωρικό ευρετήριο (ταξινομημένοι πίνακες, χωρίς αντικείμενα) ----------
    private lateinit var gKeys: LongArray   // κελί
    private lateinit var gEdges: IntArray   // ακμή
    private fun cellOf(la: Double, lo: Double): Long = floor(la / CELL).toLong() * 100000L + floor(lo / CELL).toLong()

    private fun buildGrid() {
        var tmp = LongArray(s * 2)
        var m = 0
        for (ed in 0 until e) {
            val st = eShape[ed]
            for (k in st until st + eShapeCnt[ed]) {
                if (m + 2 > tmp.size) tmp = tmp.copyOf(tmp.size * 2)
                tmp[m++] = cellOf(lat(k), lon(k)) * (1L shl 20) + ed
                if (k > st) tmp[m++] = cellOf((lat(k) + lat(k - 1)) / 2, (lon(k) + lon(k - 1)) / 2) * (1L shl 20) + ed
            }
        }
        java.util.Arrays.sort(tmp, 0, m)
        var u = 0
        for (i in 0 until m) if (u == 0 || tmp[i] != tmp[u - 1]) tmp[u++] = tmp[i]
        gKeys = LongArray(u); gEdges = IntArray(u)
        for (i in 0 until u) { gKeys[i] = tmp[i] shr 20; gEdges[i] = (tmp[i] and 0xFFFFF).toInt() }
    }

    private inline fun forCell(key: Long, f: (Int) -> Unit) {
        var lo = 0; var hi = gKeys.size
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (gKeys[mid] < key) lo = mid + 1 else hi = mid }
        var i = lo
        while (i < gKeys.size && gKeys[i] == key) { f(gEdges[i]); i++ }
    }

    data class Snap(val edge: Int, val dist: Double, val frac: Double, val lat: Double, val lon: Double)

    /** Ακμές μέσα σε ακτίνα r μέτρων, με προβολή του σημείου πάνω τους. */
    fun near(la: Double, lo: Double, r: Double): List<Snap> {
        val out = ArrayList<Snap>()
        val dc = (r / 111000.0 / CELL).toInt() + 1
        val ci = floor(la / CELL).toLong(); val cj = floor(lo / CELL).toLong()
        val seen = HashSet<Int>()
        val kx = cos(Math.toRadians(la))
        for (di in -dc..dc) for (dj in -dc..dc) {
            forCell((ci + di) * 100000L + (cj + dj)) { ed ->
                if (!seen.add(ed)) return@forCell
                val st = eShape[ed]; val cnt = eShapeCnt[ed]
                var best = Double.MAX_VALUE; var bestAlong = 0.0; var acc = 0.0; var bla = 0.0; var blo = 0.0
                for (k in st until st + cnt - 1) {
                    val ax = (lon(k) - lo) * kx; val ay = lat(k) - la
                    val bx = (lon(k + 1) - lo) * kx; val by = lat(k + 1) - la
                    val dx = bx - ax; val dy = by - ay
                    val l2 = dx * dx + dy * dy
                    val t = if (l2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / l2).coerceIn(0.0, 1.0)
                    val px = ax + t * dx; val py = ay + t * dy
                    val d = Math.sqrt(px * px + py * py) * 111195.0
                    val segLen = Geo.dist(lat(k), lon(k), lat(k + 1), lon(k + 1))
                    if (d < best) {
                        best = d; bestAlong = acc + t * segLen
                        bla = lat(k) + (lat(k + 1) - lat(k)) * t; blo = lon(k) + (lon(k + 1) - lon(k)) * t
                    }
                    acc += segLen
                }
                if (best <= r) out.add(Snap(ed, best, if (acc > 0) (bestAlong / acc).coerceIn(0.0, 1.0) else 0.0, bla, blo))
            }
        }
        out.sortBy { it.dist }
        return out
    }

    /** Κατεύθυνση της ακμής στο κλάσμα f. */
    fun bearingAt(edge: Int, f: Double): Double {
        val a = pointAt(edge, (f - 0.02).coerceAtLeast(0.0)); val b = pointAt(edge, (f + 0.02).coerceAtMost(1.0))
        return bearing(a[0], a[1], b[0], b[1])
    }

    companion object {
        fun packKey(lat4: Int, lon4: Int, sector: Int): Long = (lat4.toLong() shl 24) or ((lon4.toLong() and 0xFFFFF) shl 4) or (sector.toLong() and 0xF)
        /** «lat4,lon4,τομέας» → αριθμός (null αν δεν είναι έγκυρο). */
        fun packKey(s: String): Long? { val p = s.split(','); if (p.size != 3) return null
            return packKey(p[0].toIntOrNull() ?: return null, p[1].toIntOrNull() ?: return null, p[2].toIntOrNull() ?: return null) }
        /** Χωρίς κατεύθυνση: ο τομέας mod 6. */
        fun undir(k: Long): Long = (k and 0xF.inv().toLong()) or ((k and 0xF) % 6)
        const val CELL = 0.002
        fun bearing(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
            val y = Math.sin(Math.toRadians(lo2 - lo1)) * Math.cos(Math.toRadians(la2))
            val x = Math.cos(Math.toRadians(la1)) * Math.sin(Math.toRadians(la2)) -
                Math.sin(Math.toRadians(la1)) * Math.cos(Math.toRadians(la2)) * Math.cos(Math.toRadians(lo2 - lo1))
            return (Math.toDegrees(atan2(y, x)) + 360) % 360
        }

        fun angleDiff(a: Double, b: Double): Double { val d = ((b - a + 540) % 360) - 180; return d }
    }
}

/**
 * Φόρτωση γράφου: το αρχείο έρχεται μέσα στο APK (ανανεώνεται κάθε μήνα με νέο build).
 * Ο νέος γράφος επαληθεύεται με sha256 πριν αντικαταστήσει τον παλιό. Ο παλιός κρατιέται ως .prev.
 */
object GraphStore {
    @Volatile private var g: Graph? = null
    @Volatile var error: String = ""

    fun get(ctx: Context): Graph? {
        g?.let { return it }
        synchronized(this) {
            g?.let { return it }
            // Μετά τη φόρτωση: ευρετήριο δρομολόγησης και ορόσημα στο παρασκήνιο (ενότητα 33)
            return try { load(ctx).also { g = it; gr.georgesklap.kgps.route.RouteIndex.warm(it) } } catch (e: Exception) { error = e.message ?: "σφάλμα"; null }
        }
    }

    private fun sha(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s -> val b = ByteArray(1 shl 16); while (true) { val n = s.read(b); if (n <= 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun load(ctx: Context): Graph {
        val dir = File(ctx.filesDir, "graph").apply { mkdirs() }
        val cur = File(dir, "attica.mgr")
        val want = try { ctx.assets.open("attica.mgr.sha256").bufferedReader().readText().trim() } catch (e: Exception) { "" }
        val curSha = File(dir, "attica.sha256").takeIf { it.exists() }?.readText()?.trim() ?: ""
        if (want.isNotEmpty() && want != curSha) {
            val tmp = File(dir, "attica.new")
            ctx.assets.open("attica.mgr").use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            if (sha(tmp) == want) {
                if (cur.exists()) cur.renameTo(File(dir, "attica.prev"))
                tmp.renameTo(cur)
                File(dir, "attica.sha256").writeText(want)
            } else tmp.delete()
        }
        RandomAccessFile(cur, "r").use { raf ->
            val bb = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
            return Graph(bb)
        }
    }
}

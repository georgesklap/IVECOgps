package gr.georgesklap.kgps.nav

import gr.georgesklap.kgps.Geo
import gr.georgesklap.kgps.graph.Graph
import gr.georgesklap.kgps.route.Route
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Τύποι κίνησης για οδηγίες. */
enum class Turn { LEFT, RIGHT, SLIGHT_LEFT, SLIGHT_RIGHT, SHARP_LEFT, SHARP_RIGHT, KEEP_LEFT, KEEP_RIGHT, UTURN, ROUNDABOUT, ARRIVE }

data class Maneuver(
    val turn: Turn,
    /** Δείκτης ακμής στη διαδρομή: η κίνηση γίνεται στο τέλος της edges[edgeIdx]. */
    val edgeIdx: Int,
    /** Απόσταση κατά μήκος της διαδρομής ως τον κόμβο της κίνησης. */
    val at: Double,
    val street: String,
    /** Ενδιάμεσοι κόμβοι με στενό στην ίδια πλευρά με τη στροφή (μόνο για εσωτερικό χρονισμό, ΔΕΝ εκφωνούνται). */
    val sideJunctions: DoubleArray,
    val exit: Int = 0,
    /** Έξοδος σε ράμπα/σύνδεσμο από κύριο δρόμο («βγείτε δεξιά»). */
    val ramp: Boolean = false,
    /** Η προσέγγιση γίνεται σε μεγάλο/γρήγορο δρόμο (προετοιμασία στο ~1 χλμ.). */
    val major: Boolean = false,
    /** build-35: όταν ο κλάδος δεν έχει όνομα (ράμπα/διχάλα): ο επόμενος ονομασμένος δρόμος της διαδρομής («προς …»). */
    val toward: String = "",
    /** build-40: φανάρι στη διασταύρωση της στροφής (στον κόμβο ή έως 30 μ. πριν, π.χ. διπλό οδόστρωμα). */
    val signal: Boolean = false,
    /** build-40: θέσεις (along) άλλων φαναριών της διαδρομής πριν από τη στροφή — για να μη μπερδευτεί «στο φανάρι». */
    val signalsBefore: DoubleArray = DoubleArray(0),
    /** build-40: λωρίδες του δρόμου προσέγγισης (0 = άγνωστο). */
    val lanes: Int = 0,
    /** build-40: λωρίδες στροφών του δρόμου προσέγγισης από το OSM (turn:lanes) ή null. */
    val turnLanes: String? = null,
) {
    val isLeft get() = turn == Turn.LEFT || turn == Turn.SLIGHT_LEFT || turn == Turn.SHARP_LEFT || turn == Turn.KEEP_LEFT
    val isRight get() = turn == Turn.RIGHT || turn == Turn.SLIGHT_RIGHT || turn == Turn.SHARP_RIGHT || turn == Turn.KEEP_RIGHT
}

/** Πηγή ελιγμών για την εκφώνηση (η Guidance, ή δοκιμαστικά δεδομένα). */
interface ManeuverSource {
    val maneuvers: List<Maneuver>
    fun nextIndex(along: Double): Int
    fun streetAt(along: Double): String
}

/** Απλή πηγή ελιγμών (δοκιμές). */
class FixedManeuvers(override val maneuvers: List<Maneuver>, private val streets: (Double) -> String = { "" }) : ManeuverSource {
    override fun nextIndex(along: Double): Int = maneuvers.indexOfFirst { it.at > along + 3 }.let { if (it < 0) maneuvers.size - 1 else it }
    override fun streetAt(along: Double) = streets(along)
}

/** Θέση πάνω στη διαδρομή. */
data class Located(val along: Double, val edgeIdx: Int, val lat: Double, val lon: Double, val bearing: Double, val dist: Double)

/**
 * Ελιγμοί από τον γράφο OSM, με κανόνες προτεραιότητας δρόμου (κατά τη λογική του BRouter VoiceHintProcessor, MIT):
 *  - Σιωπή όταν συνεχίζεις στον κύριο δρόμο: παράδρομοι, ράμπες, λωρίδες στροφής, δρόμοι εξυπηρέτησης και
 *    μικρότεροι δρόμοι σε μικρή γωνία ΔΕΝ γεννούν οδηγία. Οι φυσικές καμπύλες του ίδιου δρόμου επίσης.
 *  - «Κρατήστε» μόνο σε πραγματική διχάλα (κλάδος ίδιας ή μεγαλύτερης σημασίας που απομακρύνεται πραγματικά).
 *  - «Βγείτε» όταν η διαδρομή φεύγει από κύριο δρόμο σε ράμπα.
 *  - Γωνίες σε ~25 μ. δρόμου (όχι στο πρώτο κομματάκι), και ελιγμοί σε πολύ κοντινούς κόμβους (νησίδες) ενώνονται.
 */
class Guidance(val g: Graph, val route: Route) : ManeuverSource {
    /** cum[i] = απόσταση από την αρχή ως την αρχή της edges[i]. cum[n] = συνολικό μήκος. */
    val cum: DoubleArray
    override val maneuvers: List<Maneuver>
    val total: Double

    companion object {
        const val BEAR_M = 25.0        // μήκος μέτρησης γωνίας
        const val STRAIGHT = 22.0      // ως εδώ: ευθεία
        const val TURN = 45.0          // από εδώ: στροφή
        const val MERGE_M = 35.0       // ελιγμοί πιο κοντά από αυτό ενώνονται (νησίδα, διπλό ρεύμα)
        const val DIVERGE_AT = 120.0   // πόσο μετά ελέγχεται ότι η διχάλα απομακρύνεται
        const val DIVERGE_M = 20.0
        /** build-40: φανάρι ως εδώ πριν από τον κόμβο της στροφής = φανάρι της ίδιας διασταύρωσης. */
        const val SIGNAL_AT_TURN_M = 30.0
    }

    init {
        val e = route.edges
        cum = DoubleArray(e.size + 1)
        for (i in e.indices) {
            val l = g.lenM(e[i])
            val part = when {
                e.size == 1 -> l * (route.endFrac - route.startFrac)
                i == 0 -> l * (1 - route.startFrac)
                i == e.size - 1 -> l * route.endFrac
                else -> l
            }
            cum[i + 1] = cum[i] + part
        }
        total = cum[e.size]
        maneuvers = build()
    }

    /** Όνομα του δρόμου σε μια θέση της διαδρομής. */
    override fun streetAt(along: Double): String {
        var i = cum.indexOfFirst { it > along } - 1
        if (i < 0) i = route.edges.size - 1
        i = i.coerceIn(0, route.edges.size - 1)
        var d = 0.0
        for (k in i until route.edges.size) {
            g.name(route.edges[k]).let { if (it.isNotBlank()) return it }
            d += g.lenM(route.edges[k]); if (d > 1500) break
        }
        return ""
    }

    private fun isLink(e: Int) = (g.eFlags[e].toInt() and 8) != 0
    private fun isRb(e: Int) = (g.eFlags[e].toInt() and 4) != 0

    private fun outs(node: Int, inEdge: Int): List<Int> = (g.first[node] until g.first[node + 1])
        .filter { !g.isReverse(inEdge, it) && !g.isBanned(inEdge, it) }

    private fun bear(p: DoubleArray, q: DoubleArray) = Graph.bearing(p[0], p[1], q[0], q[1])

    /** Κατεύθυνση εξόδου μιας ακμής, στα πρώτα ~25 μ. */
    private fun bOut(e: Int): Double { val l = g.lenM(e); return bear(g.pointAt(e, 0.0), g.pointAt(e, if (l <= BEAR_M) 1.0 else BEAR_M / l)) }

    /** Κατεύθυνση άφιξης στο τέλος της route.edges[j], στα τελευταία ~25 μ. της διαδρομής. */
    private fun routeIn(j: Int): Double {
        val e = route.edges
        var need = BEAR_M; var k = j
        val end = g.pointAt(e[j], 1.0)
        var start = end
        while (k >= 0 && need > 0) {
            val l = g.lenM(e[k])
            if (l >= need) { start = g.pointAt(e[k], 1 - need / l); need = 0.0 } else { start = g.pointAt(e[k], 0.0); need -= l; k-- }
        }
        return bear(start, end)
    }

    /** Κατεύθυνση αναχώρησης από τον κόμβο στην αρχή της route.edges[j], στα πρώτα ~25 μ. της διαδρομής. */
    private fun routeOut(j: Int): Double {
        val e = route.edges
        var need = BEAR_M; var k = j
        val st = g.pointAt(e[j], 0.0)
        var endP = st
        while (k < e.size && need > 0) {
            val l = g.lenM(e[k])
            if (l >= need) { endP = g.pointAt(e[k], need / l); need = 0.0 } else { endP = g.pointAt(e[k], 1.0); need -= l; k++ }
        }
        return bear(st, endP)
    }

    /** Σημείο σε απόσταση dist ακολουθώντας την πιο ευθεία συνέχεια (για τον έλεγχο απομάκρυνσης κλάδων). */
    private fun ahead(e0: Int, dist: Double, preferRoute: Int = -1): DoubleArray {
        var e = e0; var need = dist
        var guard = 0
        while (guard++ < 30) {
            val l = g.lenM(e)
            if (l >= need) return g.pointAt(e, need / l)
            need -= l
            val node = g.eTo[e]
            val o = outs(node, e)
            if (o.isEmpty()) return g.pointAt(e, 1.0)
            val be = bear(g.pointAt(e, max(0.0, 1 - BEAR_M / max(l, 1.0))), g.pointAt(e, 1.0))
            e = if (preferRoute >= 0 && preferRoute + guard < route.edges.size && route.edges[preferRoute + guard] in o) route.edges[preferRoute + guard]
                else o.minBy { abs(Graph.angleDiff(be, bOut(it))) }
        }
        return g.pointAt(e, 1.0)
    }

    /** Σημείο της διαδρομής σε απόσταση a από την αρχή της. */
    private fun pointAlong(a0: Double): DoubleArray {
        val a = a0.coerceIn(0.0, total)
        var i = java.util.Arrays.binarySearch(cum, a); if (i < 0) i = -i - 2
        i = i.coerceIn(0, route.edges.size - 1)
        val e = route.edges[i]; val len = g.lenM(e)
        val off = if (i == 0) route.startFrac * len else 0.0
        val f = if (len > 0) ((a - cum[i] + off) / len).coerceIn(0.0, 1.0) else 0.0
        return g.pointAt(e, f)
    }

    /**
     * build-35 (ενότητα 8): στροφή «σπασμένη» σε δύο κοντινούς κόμβους. Π.χ. Εφέσου → Ελ. Βενιζέλου (Ν. Σμύρνη): η Εφέσου
     * στρίβει 45° σε ένα κομμάτι 22 μ. και η Βενιζέλου άλλες 45° — κάθε κόμβος μόνος του φαίνεται «συνέχεια», οπότε η
     * αριστερή στροφή χανόταν. Εδώ, όπου αλλάζει όνομα δρόμου, η γωνία μετριέται ΣΥΝΟΛΙΚΑ (60 μ. πριν → 60 μ. μετά)·
     * δίνεται οδηγία μόνο αν υπάρχει πραγματική επιλογή (άλλος δρόμος) σε αυτόν ή σε κόμβο έως 40 μ. πριν.
     */
    private fun macroTurn(j: Int): Turn? {
        val e = route.edges
        val a = e[j]; val b = e[j + 1]
        val na = g.name(a).trim(); val nb = g.name(b).trim()
        if (na.isEmpty() || nb.isEmpty() || na == nb || isLink(a) || isLink(b) || isRb(a) || isRb(b)) return null
        val at = cum[j + 1]
        // ο νέος δρόμος πρέπει να συνεχίζει (όχι μικρό ενδιάμεσο κομμάτι)
        var k = j + 1; var run = 0.0
        while (k < e.size && g.name(e[k]).trim() == nb && run < 40) { run += g.lenM(e[k]); k++ }
        if (run < 40 && k < e.size) return null
        val back = minOf(60.0, at); val fwd = minOf(60.0, total - at)
        if (back < 30 || fwd < 30) return null
        val bin = bear(pointAlong(at - back), pointAlong(at - 12))
        val bout = bear(pointAlong(at + 12), pointAlong(at + fwd))
        val d = Graph.angleDiff(bin, bout)
        if (abs(d) < 50) return null
        // πραγματική επιλογή: εναλλακτικός δρόμος σε αυτόν τον κόμβο ή σε κόμβο της διαδρομής έως 40 μ. πριν
        var q = j; var choice = false
        while (q >= 0 && cum[q + 1] >= at - 40) {
            val node = g.eTo[e[q]]
            if (outs(node, e[q]).any { it != e[q + 1] && g.cls(it) <= 8 }) { choice = true; break }
            q--
        }
        return if (choice) turnFor(d) else null
    }

    private fun sameRoad(a: Int, b: Int): Boolean {
        val na = g.name(a).trim(); val nb = g.name(b).trim()
        return na.isNotEmpty() && na == nb && !isLink(b)
    }

    /** Ο ελιγμός (ή null για σιωπηλή συνέχεια) στον κόμβο στο τέλος της route.edges[j]. */
    private fun decide(j: Int): Pair<Turn, Boolean>? {
        val e = route.edges
        val a = e[j]; val b = e[j + 1]
        val node = g.eTo[a]
        val bin = routeIn(j)
        val d = Graph.angleDiff(bin, routeOut(j + 1))
        val ad = abs(d)
        val minor = g.cls(b) >= 9
        val alts = outs(node, a).filter { it != b && (g.cls(it) <= 8 || minor) }
            .map { it to Graph.angleDiff(bin, bOut(it)) }
            .filter { abs(it.second) < 165 }                       // όχι η επιστροφή από όπου ήρθες
        if (alts.isEmpty()) return null                            // καμία επιλογή: απλή καμπύλη
        val same = sameRoad(a, b)
        val exiting = isLink(b) && !isLink(a)
        val slack = if (g.cls(b) <= 4) 0 else 1
        fun comparable(o: Int) = (!isLink(o) || isLink(b)) && g.cls(o) <= g.cls(b) + slack
        fun side(dd: Double) = dd < 0

        if (ad >= 150) return Turn.UTURN to false
        if (ad >= TURN) {
            // Ο δρόμος σου στρίβει, αλλά καμία σημαντική επιλογή δεν είναι πιο ευθεία: φυσική συνέχεια.
            if (same && alts.none { comparable(it.first) && abs(it.second) < ad - 20 }) return null
            val t = when {
                ad >= 110 -> if (side(d)) Turn.SHARP_LEFT else Turn.SHARP_RIGHT
                else -> if (side(d)) Turn.LEFT else Turn.RIGHT
            }
            return t to exiting
        }
        if (exiting) {
            // Από κύριο δρόμο σε ράμπα: «βγείτε» προς την πλευρά της ράμπας σε σχέση με τον κύριο δρόμο.
            val main = alts.filter { !isLink(it.first) }.minByOrNull { abs(it.second) } ?: return null
            return (if (d < main.second) Turn.KEEP_LEFT else Turn.KEEP_RIGHT) to true
        }
        val pb = ahead(b, DIVERGE_AT, j + 1)
        val forks = alts.filter { (o, ao) ->
            comparable(o) && abs(ao - d) < 35 && Geo.dist(pb[0], pb[1], ahead(o, DIVERGE_AT).let { it[0] }, ahead(o, DIVERGE_AT).let { it[1] }) > DIVERGE_M
        }
        if (ad >= STRAIGHT) {
            if (forks.isNotEmpty() && !(same && forks.all { abs(it.second) >= ad + 10 })) {
                val left = forks.all { it.second > d }; val right = forks.all { it.second < d }
                return (if (left) Turn.KEEP_LEFT else if (right) Turn.KEEP_RIGHT else if (side(d)) Turn.SLIGHT_LEFT else Turn.SLIGHT_RIGHT) to false
            }
            // Ελαφρά στροφή μόνο αν υπάρχει σημαντικότερη ή πιο ευθεία επιλογή· αλλιώς φυσική συνέχεια.
            val straighter = alts.any { comparable(it.first) && abs(it.second) < ad - 10 }
            // Στον ίδιο δρόμο: η καμπύλη θέλει οδηγία μόνο αν ευθεία συνεχίζει ΣΗΜΑΝΤΙΚΟΤΕΡΟΣ δρόμος.
            if (same && alts.none { abs(it.second) < ad - 10 && g.cls(it.first) < g.cls(b) && !isLink(it.first) }) return null
            if (!same && !straighter && alts.none { comparable(it.first) }) return null
            return (if (side(d)) Turn.SLIGHT_LEFT else Turn.SLIGHT_RIGHT) to false
        }
        // Ευθεία: «κρατήστε» μόνο σε πραγματική διχάλα.
        if (forks.isEmpty()) return null
        if (same && forks.all { g.cls(it.first) > g.cls(b) }) return null
        // Μένεις στον ίδιο δρόμο και είναι (σχεδόν) η πιο ευθεία επιλογή: φυσική συνέχεια, χωρίς «κρατήστε».
        if (same && forks.all { abs(it.second) >= ad - 5 }) return null
        val left = forks.all { it.second > d }; val right = forks.all { it.second < d }
        return when { left -> Turn.KEEP_LEFT to false; right -> Turn.KEEP_RIGHT to false; else -> null }
    }

    private fun turnFor(d: Double): Turn? {
        val ad = abs(d)
        return when {
            ad >= 150 -> Turn.UTURN
            ad >= 110 -> if (d < 0) Turn.SHARP_LEFT else Turn.SHARP_RIGHT
            ad >= TURN -> if (d < 0) Turn.LEFT else Turn.RIGHT
            ad >= STRAIGHT -> if (d < 0) Turn.SLIGHT_LEFT else Turn.SLIGHT_RIGHT
            else -> null
        }
    }

    /** Ενδιάμεσα στενά της ίδιας πλευράς (εσωτερικά, για να μη δοθεί η τελική εντολή πριν από λάθος στενό). */
    private fun sideJunctions(fromIdx: Int, toIdx: Int, left: Boolean): DoubleArray {
        val e = route.edges
        val out = ArrayList<Double>()
        for (k in max(fromIdx, 0) until toIdx) {
            val node = g.eTo[e[k]]
            val bk = routeIn(k)
            var hit = false
            for (o in g.first[node] until g.first[node + 1]) {
                if (o == e[k + 1] || g.isReverse(e[k], o) || g.cls(o) >= 9) continue
                val x = Graph.angleDiff(bk, bOut(o)); if (if (left) x < -20 && x > -160 else x > 20 && x < 160) hit = true
            }
            if (!hit) {
                val n = g.nLat[node]; val m = g.nLon[node]
                for (s in g.near(n / 1e6, m / 1e6, 3.0)) {
                    val ed = s.edge
                    if (g.eTo[ed] != node || ed == e[k] || g.cls(ed) >= 9 || g.isReverse(ed, e[k + 1])) continue
                    if ((g.first[node] until g.first[node + 1]).any { g.isReverse(ed, it) }) continue
                    val x = Graph.angleDiff(bk, (g.bearingEnd(ed) + 180) % 360)
                    if (if (left) x < -20 && x > -160 else x > 20 && x < 160) hit = true
                }
            }
            if (hit) out.add(cum[k + 1])
        }
        return out.toDoubleArray()
    }

    private data class Raw(val turn: Turn, val j: Int, val ramp: Boolean, val exit: Int, val endJ: Int)

    /**
     * build-35 (ενότητα 8): δύο κοντινοί ελιγμοί ΔΕΝ ενώνονται όταν ανάμεσά τους οδηγείς σε ξεχωριστό, ονομασμένο δρόμο
     * (π.χ. αριστερά στη Βενιζέλου και αμέσως δεξιά στην Αιγαίου): είναι δύο πραγματικές στροφές. Η ένωση μένει για
     * νησίδες/διπλά ρεύματα, όπου το ενδιάμεσο κομμάτι είναι χωρίς όνομα ή έχει το όνομα του αρχικού/τελικού δρόμου.
     */
    private fun distinctMiddle(r: Raw, nx: Raw): Boolean {
        val e = route.edges
        val before = g.name(e[r.j]).trim()
        val mid = g.name(e[min(r.endJ + 1, e.size - 1)]).trim()
        val after = g.name(e[min(nx.endJ + 1, e.size - 1)]).trim()
        if (mid.isEmpty() || mid == before || mid == after) return false
        val full = { t: Turn -> t != Turn.SLIGHT_LEFT && t != Turn.SLIGHT_RIGHT && t != Turn.KEEP_LEFT && t != Turn.KEEP_RIGHT }
        return full(r.turn) && full(nx.turn)
    }

    private fun build(): List<Maneuver> {
        val e = route.edges
        val raw = ArrayList<Raw>()
        var j = 0
        while (j < e.size - 1) {
            val a = e[j]; val b = e[j + 1]
            if (isRb(b) && !isRb(a)) {
                var k = j + 1; var exit = 0
                while (k < e.size - 1 && isRb(e[k])) {
                    if (outs(g.eTo[e[k]], e[k]).any { !isRb(it) }) exit++
                    if (!isRb(e[k + 1])) break
                    k++
                }
                raw.add(Raw(Turn.ROUNDABOUT, j, false, max(exit, 1), k)); j = k + 1; continue
            }
            if (isRb(a)) { j++; continue }
            val dd = decide(j)
            if (dd != null && dd.first != Turn.SLIGHT_LEFT && dd.first != Turn.SLIGHT_RIGHT) raw.add(Raw(dd.first, j, dd.second, 0, j))
            else {
                // build-35: συνολική γωνία σε αλλαγή δρόμου (αν δεν υπάρχει ήδη οδηγία στα 40 μ. πριν)
                val mt = macroTurn(j)
                val recent = raw.lastOrNull()?.let { cum[j + 1] - cum[it.endJ + 1] < 40 } ?: false
                if (mt != null && !recent) raw.add(Raw(mt, j, false, 0, j))
                else if (dd != null) raw.add(Raw(dd.first, j, dd.second, 0, j))
            }
            j++
        }
        // Ελιγμοί σε πολύ κοντινούς κόμβους (π.χ. διάσχιση νησίδας): ένας ελιγμός με τη συνολική γωνία.
        val merged = ArrayList<Raw>()
        var i = 0
        while (i < raw.size) {
            var r = raw[i]
            while (i + 1 < raw.size && r.turn != Turn.ROUNDABOUT && raw[i + 1].turn != Turn.ROUNDABOUT &&
                cum[raw[i + 1].j + 1] - cum[r.endJ + 1] < MERGE_M && !distinctMiddle(r, raw[i + 1])) {
                val nx = raw[i + 1]
                val d = Graph.angleDiff(routeIn(r.j), routeOut(nx.j + 1))
                val t = turnFor(d)
                r = if (t == null) Raw(Turn.ARRIVE, r.j, false, 0, nx.endJ) else Raw(t, r.j, r.ramp || nx.ramp, 0, nx.endJ)
                i++
            }
            if (r.turn != Turn.ARRIVE) merged.add(r)
            i++
        }
        val list = ArrayList<Maneuver>()
        var last = -1
        for (r in merged) {
            val left = r.turn == Turn.LEFT || r.turn == Turn.SLIGHT_LEFT || r.turn == Turn.SHARP_LEFT || r.turn == Turn.KEEP_LEFT
            val right = r.turn == Turn.RIGHT || r.turn == Turn.SLIGHT_RIGHT || r.turn == Turn.SHARP_RIGHT || r.turn == Turn.KEEP_RIGHT
            val sides = if (left || right) sideJunctions(last + 1, r.j, left) else DoubleArray(0)
            val outIdx = min(r.endJ + 1, e.size - 1)
            var street = ""
            for (k in outIdx until min(e.size, outIdx + 4)) { street = g.name(e[k]); if (street.isNotBlank()) break }
            val major = g.cls(e[r.j]) <= 2 || g.maxKmh(e[r.j]) >= 70
            // build-35 (ενότητα 7): κλάδος χωρίς όνομα (ράμπα, διχάλα αυτοκινητόδρομου) → «προς» τον επόμενο ονομασμένο
            // δρόμο της ίδιας της διαδρομής (όχι επινοημένη πινακίδα). Μέχρι 3 χλμ. μπροστά.
            var toward = ""
            if (street.isBlank()) {
                var dd = 0.0
                for (k in outIdx until e.size) { val n = g.name(e[k]); if (n.isNotBlank() && n != g.name(e[r.j])) { toward = n; break }; dd += g.lenM(e[k]); if (dd > 3000) break }
            }
            // Ελαφρά στροφή σε ράμπα/διχάλα μεγάλου δρόμου = «κρατηθείτε» (σαφές για λωρίδα), όχι «στρίψτε ελαφρά»
            val forkCtx = isLink(e[r.j]) || isLink(e[outIdx]) || g.cls(e[r.j]) <= 2
            val turn = when {
                forkCtx && r.turn == Turn.SLIGHT_LEFT -> Turn.KEEP_LEFT
                forkCtx && r.turn == Turn.SLIGHT_RIGHT -> Turn.KEEP_RIGHT
                else -> r.turn
            }
            // build-40: φανάρι στη στροφή (κόμβος της στροφής ή έως 30 μ. πριν) και τα φανάρια πριν από αυτήν
            val atTurn = cum[r.j + 1]
            var sig = false
            val sigBefore = ArrayList<Double>()
            for (k in max(last + 1, 0)..r.j) {
                val node = g.eTo[e[k]]
                val lit = (g.nFlags[node].toInt() and 1) != 0 || g.signalAtEnd(e[k])
                if (!lit) continue
                if (atTurn - cum[k + 1] <= SIGNAL_AT_TURN_M) sig = true else sigBefore.add(cum[k + 1])
            }
            list.add(Maneuver(turn, r.j, atTurn, street, sides, r.exit, r.ramp, major, toward,
                signal = sig, signalsBefore = sigBefore.toDoubleArray(), lanes = g.lanes(e[r.j]), turnLanes = g.turnLanes(e[r.j])))
            last = r.endJ
        }
        list.add(Maneuver(Turn.ARRIVE, e.size - 1, total, "", DoubleArray(0), major = g.cls(e.last()) <= 3))
        return list
    }

    /**
     * Εντοπισμός για την πλοήγηση (κοινός με τις δοκιμές). Πρώτα γύρω από την τρέχουσα θέση· αν απέχει > 20 μ., αμέσως και
     * σε όλη τη διαδρομή μέσα στο εύλογο εύρος προόδου [along − 60, maxAlong], ώστε μια καμπή/πολλές μικρές ακμές να μη
     * δίνουν ψευδή απόκλιση. Πέρα από 40 μ. ισχύει ο προηγούμενος κανόνας (ευρύς εντοπισμός μετά από 2 στίγματα εκτός).
     */
    fun locateForNav(lat: Double, lon: Double, idx: Int, along: Double, off: Int, maxAlong: Double): Located? {
        val l1 = locate(lat, lon, idx, maxAlong = maxAlong)
        if (l1 != null && l1.dist <= 20) return l1
        val w = locate(lat, lon, idx, wide = true, maxAlong = maxAlong, minAlong = along - 60)
        val best = if (l1 == null) w else if (w == null) l1 else if (w.dist < l1.dist) w else l1
        if (best != null && best.dist <= 40) return best
        return locate(lat, lon, idx, wide = off >= 2, maxAlong = maxAlong) ?: best
    }

    /** Φορά της διαδρομής στο σημείο που απέχει along μέτρα από την αρχή της (για τον έλεγχο απόκλισης). */
    fun bearingAt(along: Double): Double {
        val a = along.coerceIn(0.0, cum.last())
        var i = java.util.Arrays.binarySearch(cum, a); if (i < 0) i = -i - 2
        i = i.coerceIn(0, route.edges.size - 1)
        val e = route.edges[i]; val len = g.lenM(e)
        val off = if (i == 0) route.startFrac * len else 0.0
        val f = if (len > 0) ((a - cum[i] + off) / len).coerceIn(0.0, 1.0) else 0.0
        return g.bearingAt(e, f)
    }

    /** Εντοπισμός πάνω στη διαδρομή, γύρω από την προηγούμενη θέση (για να μην «πηδά» σε παράλληλο κομμάτι). */
    fun locate(lat: Double, lon: Double, hint: Int, wide: Boolean = false, maxAlong: Double = Double.POSITIVE_INFINITY,
               minAlong: Double = Double.NEGATIVE_INFINITY): Located? {
        var best: Located? = null
        val kx = Math.cos(Math.toRadians(lat))
        val from = if (wide) 0 else max(0, hint - 2)
        val to = if (wide) route.edges.size - 1 else min(route.edges.size - 1, hint + 12)
        for (i in from..to) {
            val sh = route.edges[i].let { g.shapeOf(it) }
            var acc = 0.0
            val full = g.lenM(route.edges[i])
            val startOff = if (i == 0) route.startFrac * full else 0.0
            for (k in 0 until sh.size - 1) {
                val a = sh[k]; val b = sh[k + 1]
                val ax = (a[1] - lon) * kx; val ay = a[0] - lat; val bx = (b[1] - lon) * kx; val by = b[0] - lat
                val dx = bx - ax; val dy = by - ay; val l2 = dx * dx + dy * dy
                val t = if (l2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / l2).coerceIn(0.0, 1.0)
                val px = ax + t * dx; val py = ay + t * dy
                val d = Math.sqrt(px * px + py * py) * 111195.0
                val segLen = gr.georgesklap.kgps.Geo.dist(a[0], a[1], b[0], b[1])
                if (best == null || d < best.dist) {
                    val along = (cum[i] + (acc + t * segLen - startOff)).coerceIn(cum[i], cum[i + 1])
                    // Αδύνατη πρόοδος (π.χ. η διαδρομή περνά ξανά δίπλα σε βρόχο/ράμπα, αντίθετη φορά): όχι «άλμα» μπροστά
                    if (along > maxAlong || along < minAlong) { acc += segLen; continue }
                    best = Located(along, i, a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, Graph.bearing(a[0], a[1], b[0], b[1]), d)
                }
                acc += segLen
            }
        }
        return best
    }

    override fun nextIndex(along: Double): Int = maneuvers.indexOfFirst { it.at > along + 3 }.let { if (it < 0) maneuvers.size - 1 else it }
}

/** Ελληνικές φράσεις οδηγιών (ευγενικός πληθυντικός). Βάση: Streetwolf (MIT, © 2026 Mind-osc). */
object Phrases {
    private val ordinals = listOf("", "πρώτο", "δεύτερο", "τρίτο", "τέταρτο", "πέμπτο", "έκτο")
    private val ordF = listOf("", "πρώτη", "δεύτερη", "τρίτη", "τέταρτη", "πέμπτη", "έκτη", "έβδομη", "όγδοη")

    fun action(t: Turn, exit: Int = 0, ramp: Boolean = false): String = if (ramp && t == Turn.KEEP_LEFT) "βγείτε αριστερά"
        else if (ramp && t == Turn.KEEP_RIGHT) "βγείτε δεξιά" else when (t) {
        Turn.LEFT -> "στρίψτε αριστερά"
        Turn.RIGHT -> "στρίψτε δεξιά"
        Turn.SLIGHT_LEFT -> "στρίψτε ελαφρά αριστερά"
        Turn.SLIGHT_RIGHT -> "στρίψτε ελαφρά δεξιά"
        Turn.SHARP_LEFT -> "στρίψτε απότομα αριστερά"
        Turn.SHARP_RIGHT -> "στρίψτε απότομα δεξιά"
        Turn.KEEP_LEFT -> "κρατηθείτε αριστερά"
        Turn.KEEP_RIGHT -> "κρατηθείτε δεξιά"
        Turn.UTURN -> "κάντε αναστροφή"
        Turn.ROUNDABOUT -> if (exit > 0) "στον κυκλικό κόμβο, πάρτε την ${ordF.getOrElse(exit) { "${exit}η" }} έξοδο" else "μπείτε στον κυκλικό κόμβο"
        Turn.ARRIVE -> "φτάνετε στον προορισμό"
    }

    fun short(t: Turn): String = when (t) {
        Turn.LEFT, Turn.SHARP_LEFT -> "Αριστερά"; Turn.RIGHT, Turn.SHARP_RIGHT -> "Δεξιά"
        Turn.SLIGHT_LEFT -> "Ελαφρά αριστερά"; Turn.SLIGHT_RIGHT -> "Ελαφρά δεξιά"
        Turn.KEEP_LEFT -> "Κρατηθείτε αριστερά"; Turn.KEEP_RIGHT -> "Κρατηθείτε δεξιά"
        Turn.UTURN -> "Αναστροφή"; Turn.ROUNDABOUT -> "Κυκλικός κόμβος"; Turn.ARRIVE -> "Προορισμός"
    }

    fun ordinal(n: Int) = ordinals.getOrElse(n) { "${n}ο" }

    /** build-35: «στην Αιγαίου» ή, για κλάδο χωρίς όνομα, «προς Ποσειδώνος». */
    fun target(m: Maneuver): String = when {
        m.street.isNotBlank() -> into(m.street)
        m.toward.isNotBlank() -> "προς " + into(m.toward).removePrefix("στην ").removePrefix("στη ").removePrefix("στον ").let { if (it == "αυτοκινητόδρομο") "τον αυτοκινητόδρομο" else it }
        else -> ""
    }

    private val abbr = listOf("Λεωφ." to "Λεωφόρος", "Λ." to "Λεωφόρος", "Αγ." to "Αγίου", "Γρ." to "Γρηγορίου", "Στρ." to "Στρατηγού",
        "Ελ." to "Ελευθερίου", "Βασ." to "Βασιλέως", "Αρχ." to "Αρχιεπισκόπου", "Πλ." to "Πλατεία", "Εθν." to "Εθνικής", "Αλ." to "Αλεξάνδρου")

    /** Όνομα δρόμου για εκφώνηση: «στην Ταϋγέτου», «στη Λεωφόρο Σαλαμίνος». */
    fun into(name: String): String {
        if (name.isBlank()) return ""
        var n = name.trim()
        for ((a, b) in abbr) n = n.replace(Regex("(^|\\s)" + Regex.escape(a)), "$1$b ").replace("  ", " ")
        if (n.startsWith("Λεωφόρος ")) n = "Λεωφόρο " + n.removePrefix("Λεωφόρος ")
        if (n.endsWith(" Οδός")) n = n.removeSuffix(" Οδός") + " Οδό"
        if (n.contains(" - ")) return "στον αυτοκινητόδρομο"      // ονομασίες τύπου «Αθήνα - Θεσσαλονίκη - Εύζωνοι»
        if (n.startsWith("Πλατεία ")) return "στην $n"
        val first = n.first().lowercaseChar()
        val nu = first in "αάεέηήιίοόυύωώκπτξψ" || n.lowercase().let { it.startsWith("γκ") || it.startsWith("μπ") || it.startsWith("ντ") || it.startsWith("τσ") || it.startsWith("τζ") }
        return (if (nu) "στην " else "στη ") + n
    }

    /** Στρογγυλές αποστάσεις για εκφώνηση: 50/100 μέτρα, μισά χιλιόμετρα, ακέραια από τα 10 χλμ. */
    fun distance(m: Double): String = when {
        m < 300 -> "${max(50, ((m / 50.0).roundToInt() * 50))} μέτρα"
        m < 950 -> "${(m / 100.0).roundToInt() * 100} μέτρα"
        m < 10_000 -> {
            val km = (m / 500.0).roundToInt() / 2.0
            val half = listOf("μισό", "ενάμισι", "δυόμισι", "τρεισήμισι", "τεσσερισήμισι", "πεντέμισι", "εξίμισι", "εφτάμισι", "οχτώμισι", "εννιάμισι")
            when {
                km == 1.0 -> "1 χιλιόμετρο"
                km % 1.0 == 0.0 -> "${km.toInt()} χιλιόμετρα"
                km < 1.0 -> "μισό χιλιόμετρο"
                km < 2.0 -> "ενάμισι χιλιόμετρο"
                else -> "${half[km.toInt()]} χιλιόμετρα"
            }
        }
        else -> "${(m / 1000.0).roundToInt()} χιλιόμετρα"
    }
}

/**
 * Εκφώνηση οδηγιών με προεπιλογή τη ΣΙΩΠΗ.
 *  - Μεγάλο κομμάτι χωρίς ελιγμό (≥ 2 χλμ.): μία φράση «Συνεχίστε στη Λεωφόρο Χ για N χιλιόμετρα» και μετά τίποτα.
 *  - Μεγάλος/γρήγορος δρόμος: προετοιμασία στο ~1 χλμ. και τελική εντολή λίγα δευτερόλεπτα πριν.
 *  - Αστικός δρόμος: «Σε 200 μέτρα, στρίψτε …» και «Στρίψτε …» στα ~50 μ. (ανάλογα με ταχύτητα και ακρίβεια GPS).
 *  - Κάθε ελιγμός λέγεται το πολύ δύο φορές· τα στάδια μόνο προχωρούν, οπότε το «τρέμουλο» του GPS δεν φέρνει επαναλήψεις.
 *  - Τα ενδιάμεσα στενά ελέγχονται εσωτερικά (η τελική εντολή μετά το τελευταίο στενό της ίδιας πλευράς), χωρίς αρίθμηση.
 */
class Announcer(private val gd: ManeuverSource, intro: Boolean = true) {
    private val stage = IntArray(gd.maneuvers.size)   // 0 τίποτα · 1 προετοιμασία · 2 τελική
    private val contDone = BooleanArray(gd.maneuvers.size)
    private val midDone = BooleanArray(gd.maneuvers.size)
    private var started = !intro

    companion object {
        /** build-40: στενό τόσο κοντά στον κόμβο της στροφής ανήκει στην ίδια διασταύρωση (παράδρομος, διπλό οδόστρωμα). */
        const val SAME_JUNCTION_M = 15.0
        /** build-40: πόσα μέτρα πίσω «θυμάται» την ταχύτητα προσέγγισης (φρενάρισμα στο φανάρι δεν μικραίνει τον χρόνο αντίδρασης). */
        const val APPROACH_WINDOW_M = 250.0
    }

    data class View(val idx: Int, val m: Maneuver, val dist: Double, val remainingSide: Int, val then: Maneuver?)

    /** Τα στενά της ίδιας πλευράς που μετρούν για τον κανόνα του «μισού στενού» (χωρίς όσα ανήκουν στη διασταύρωση της στροφής). */
    private fun sides(m: Maneuver) = m.sideJunctions.filter { m.at - it > SAME_JUNCTION_M }

    fun view(along: Double, accM: Float): View {
        val i = gd.nextIndex(along)
        val m = gd.maneuvers[i]
        val margin = passMargin(accM)
        val remaining = sides(m).count { it > along - margin }
        val nxt = gd.maneuvers.getOrNull(i + 1)
        val then = if (nxt != null && nxt.at - m.at <= 400) nxt else null
        return View(i, m, m.at - along, remaining, then)
    }

    private fun passMargin(acc: Float) = (acc * 0.5).coerceIn(4.0, 12.0)

    /** Φάση αποστάσεων για τον ελιγμό ανάλογα με τον δρόμο και την ταχύτητα. */
    private fun fast(m: Maneuver, sp: Double) = m.major || sp > 17.0
    fun prepDist(m: Maneuver, sp: Double) = if (fast(m, sp)) max(1000.0, sp * 35).coerceAtMost(1500.0) else (sp * 15).coerceIn(180.0, 260.0)
    fun finalDist(m: Maneuver, sp: Double, acc: Float) =
        (if (fast(m, sp)) (sp * 7).coerceIn(150.0, 350.0) else (sp * 4.5).coerceIn(35.0, 90.0)) + min(acc.toDouble(), 20.0) * 0.5
    /** build-40: απόσταση που χρειάζεσαι για να αντιδράσεις στην τελική οδηγία (≥ 3,5 δευτ., ≥ 35 μ.). */
    fun reactDist(sp: Double) = max(35.0, sp * 3.5)
    /** build-40: δεύτερη προειδοποίηση σε λεωφόρο/πολλές λωρίδες, για να πας έγκαιρα στη σωστή λωρίδα. */
    fun laneDist(sp: Double) = (sp * 20).coerceIn(250.0, 450.0)
    private fun realTurn(t: Turn) = t != Turn.ARRIVE && t != Turn.ROUNDABOUT
    private fun lanePrepNeeded(m: Maneuver, sp: Double) = realTurn(m.turn) && (m.major || m.lanes >= 2 || sp > 17.0)

    // Ταχύτητα προσέγγισης: η μέγιστη των τελευταίων ~250 μ. (όχι η στιγμιαία στο φρενάρισμα ή στο κόκκινο)
    private val recent = ArrayDeque<DoubleArray>()
    private fun approachSpeed(along: Double, speed: Double): Double {
        recent.addLast(doubleArrayOf(along, speed))
        while (recent.size > 2 && recent.first()[0] < along - APPROACH_WINDOW_M) recent.removeFirst()
        while (recent.size > 400) recent.removeFirst()
        return recent.maxOf { it[1] }
    }

    private fun target(m: Maneuver) = Phrases.target(m).let { if (it.isNotEmpty()) " $it" else "" }

    /** Επιστρέφει φράση για εκφώνηση ή null (σιωπή). headingOk: η κατεύθυνσή σου ταιριάζει με τη διαδρομή. */
    fun update(along: Double, speedMps: Double, accM: Float, headingOk: Boolean): String? {
        val v = view(along, accM)
        val m = v.m; val i = v.idx
        val spNow = max(speedMps, 3.0)
        val sp = max(spNow, approachSpeed(along, speedMps) * 0.85)
        val stopped = speedMps < 1.5
        val firstCall = !started
        started = true
        if (!headingOk && !firstCall) return null

        if (m.turn == Turn.ARRIVE) {
            // build-35 (Codex 5): το «Φτάσατε» το λέει ΜΟΝΟ η κοινή επιβεβαίωση άφιξης (ArrivalGate) — εδώ σιωπή
            if (v.dist <= max(45.0, sp * 4) && stage[i] < 2) { stage[i] = 2; return null }
        }
        // Τελική εντολή
        val fin = finalDist(m, sp, accM)
        if (m.turn != Turn.ARRIVE && stage[i] < 2 && v.dist > -15) {
            val txt = finalPhrase(m, i, v, along, sp, fin, stopped, accM)
            if (txt != null) {
                stage[i] = 2; contDone[i] = true; midDone[i] = true
                return txt + chain(m, i, sp)
            }
            if (v.dist <= fin) return null
        }
        // Προετοιμασία (μία φορά)
        val prep = prepDist(m, sp)
        if (m.turn != Turn.ARRIVE && stage[i] < 1 && v.dist <= prep && v.dist > fin + (if (fast(m, sp)) 200 else 40)) {
            stage[i] = 1; contDone[i] = true; prepDone.add(i)
            if (v.dist > laneDist(sp) + 150) prepFar.add(i) else midDone[i] = true
            val nx = gd.maneuvers.getOrNull(i + 1)
            val combo = if (nx != null && nx.turn != Turn.ARRIVE && nx.at - m.at <= 60)
                " και αμέσως " + Phrases.action(nx.turn, nx.exit, nx.ramp) + target(nx) else ""
            return "Σε ${Phrases.distance(v.dist)}, ${Phrases.action(m.turn, m.exit, m.ramp)}" + target(m) + combo
        }
        // build-40: δεύτερη προειδοποίηση για λωρίδα (λεωφόρος / πολλές λωρίδες), μόνο αν η πρώτη ήταν μακριά
        if (stage[i] == 1 && !midDone[i] && i in prepFar && lanePrepNeeded(m, sp) && v.dist <= laneDist(sp) && v.dist > fin + 60) {
            midDone[i] = true
            return "Σε ${Phrases.distance(v.dist)}, ${Phrases.action(m.turn, m.exit, m.ramp)}" + target(m)
        }
        // Μεγάλο κομμάτι χωρίς ελιγμό: μία φράση συνέχειας, μετά σιωπή.
        val prevAt = gd.maneuvers.getOrNull(i - 1)?.at ?: 0.0
        if (!contDone[i] && v.dist >= 2000 && along >= prevAt + 20) {
            contDone[i] = true
            val road = gd.streetAt(along)
            return "Συνεχίστε" + (if (road.isNotBlank()) " " + Phrases.into(road) else "") + " για ${Phrases.distance(v.dist)}"
        }
        if (firstCall && v.dist < 2000 && m.turn == Turn.ARRIVE) return "Ο προορισμός είναι σε ${Phrases.distance(v.dist)}"
        return null
    }

    /**
     * build-40: η τελική οδηγία, ή null αν δεν είναι ακόμη η ώρα. Ο κανόνας του «μισού στενού» ισχύει ΠΑΝΤΟΥ: η σκέτη
     * «Στρίψτε …» δεν λέγεται ποτέ όσο μένει στενό της ίδιας πλευράς πριν από τη στροφή. Αντί να αργήσει πάνω στη στροφή:
     *  - φανάρι στη στροφή, χωρίς άλλο φανάρι πριν → «Στο φανάρι, στρίψτε …» (η διασταύρωση είναι σαφής, λέγεται έγκαιρα·
     *    και όταν στέκεσαι στο κόκκινο)·
     *  - το τελευταίο στενό είναι πολύ κοντά στη στροφή για να προλάβεις → «Στρίψτε στη δεύτερη/τρίτη αριστερά …» πριν
     *    από το πρώτο στενό.
     */
    private fun finalPhrase(m: Maneuver, i: Int, v: View, along: Double, sp: Double, fin: Double, stopped: Boolean, accM: Float): String? {
        val action = Phrases.action(m.turn, m.exit, m.ramp).replaceFirstChar { it.uppercase() }
        val margin = passMargin(accM)
        val rem = sides(m).filter { it > along - margin }
        // Φανάρι
        val lightAhead = m.signalsBefore.any { it > along + 10 }
        if (m.signal && !lightAhead && realTurn(m.turn) && m.turn != Turn.KEEP_LEFT && m.turn != Turn.KEEP_RIGHT && !m.ramp) {
            val sigD = max(fin, (sp * 6).coerceIn(60.0, 150.0))
            if (v.dist <= sigD || (stopped && v.dist <= 150)) return "Στο φανάρι, " + action.replaceFirstChar { it.lowercase() } + target(m)
        }
        if (v.dist > fin && rem.isEmpty()) return null
        if (rem.isEmpty()) return action + target(m)
        // Μένουν στενά της ίδιας πλευράς
        val gap = m.at - rem.max()
        val ordinalOk = rem.size <= 2 && (m.turn == Turn.LEFT || m.turn == Turn.RIGHT || m.turn == Turn.SHARP_LEFT || m.turn == Turn.SHARP_RIGHT ||
            m.turn == Turn.SLIGHT_LEFT || m.turn == Turn.SLIGHT_RIGHT)
        if (ordinalOk && gap < reactDist(sp)) {
            val first = rem.min()
            // δύο στενά: αρίθμηση μόνο όταν είναι κοντά στη στροφή· αλλιώς πρώτα περνάς το πρώτο (μετά «στη δεύτερη»)
            if (rem.size > 1 && m.at - first > 120) return null
            if (v.dist <= max(fin, (m.at - first) + reactDist(sp)) && first - along > margin) {
                val side = if (m.isLeft) "αριστερά" else "δεξιά"
                return "Στρίψτε στη ${if (rem.size == 1) "δεύτερη" else "τρίτη"} $side" + target(m)
            }
            return null
        }
        // Αλλιώς: αφού περάσεις το τελευταίο στενό (ο χώρος ως τη στροφή αρκεί για αντίδραση)
        return if (v.dist <= max(sp * 2.0, 15.0)) action + target(m) else null
    }

    /** Πολύ κοντινή επόμενη στροφή: «…, και μετά …» / «… και αμέσως …». */
    private fun chain(m: Maneuver, i: Int, sp: Double): String {
        val nx = gd.maneuvers.getOrNull(i + 1) ?: return ""
        if (nx.turn == Turn.ARRIVE || nx.at - m.at > max(sp * 6, 80.0)) return ""
        stage[i + 1] = max(stage[i + 1], 1); contDone[i + 1] = true; midDone[i + 1] = true
        return (if (nx.at - m.at <= 60) " και αμέσως " else ", και μετά ") + Phrases.action(nx.turn, nx.exit, nx.ramp) + target(nx)
    }

    private val prepDone = HashSet<Int>()
    private val prepFar = HashSet<Int>()
    private fun prepSaid(i: Int) = i in prepDone
}

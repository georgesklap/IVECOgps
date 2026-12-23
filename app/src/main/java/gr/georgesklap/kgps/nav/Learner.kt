package gr.georgesklap.kgps.nav

import gr.georgesklap.kgps.Geo
import gr.georgesklap.kgps.graph.Graph
import kotlin.math.abs

/**
 * Παρακολουθεί από ποιους δρόμους πέρασε η κλούβα ολόκληρη, από διασταύρωση σε διασταύρωση.
 * Καθαρό πέρασμα → onPass. Όπισθεν μέσα στον δρόμο ή πολύωρη στάση με ελιγμούς → onStuck (ρωτά ο οδηγός «Χώραγε;»).
 */
class Learner(private val g: Graph, private val onPass: (Int) -> Unit, private val onStuck: (Int) -> Unit) {
    private var cur = -1; private var entry = 0.0; private var maxF = 0.0; private var sum = 0.0; private var cnt = 0; private var bad = false; private var stuckTold = false
    private var last: DoubleArray? = null; private var lastT = 0L
    private val done = HashMap<Int, Long>()

    fun reset() { cur = -1; last = null }

    fun onFix(lat: Double, lon: Double, acc: Float, tMs: Long) {
        if (acc > 20) return
        val l = last
        if (l == null || tMs - lastT > 15_000) { cur = -1; last = doubleArrayOf(lat, lon); lastT = tMs; return }
        val d = Geo.dist(l[0], l[1], lat, lon)
        if (d < 5) { lastT = tMs; return }
        if (d > 90 && d / ((tMs - lastT).coerceAtLeast(1) / 1000.0) > 45) { cur = -1; last = doubleArrayOf(lat, lon); lastT = tMs; return }   // άλμα GPS
        val brg = Graph.bearing(l[0], l[1], lat, lon)
        last = doubleArrayOf(lat, lon); lastT = tMs
        val near = g.near(lat, lon, 22.0)
        val ok = near.filter { abs(Graph.angleDiff(brg, g.bearingAt(it.edge, it.frac))) < 40 }
        if (cur >= 0) {
            val same = ok.firstOrNull { it.edge == cur }
            if (same != null && same.dist <= (ok[0].dist + 6)) { maxF = maxOf(maxF, same.frac); sum += same.dist; cnt++; return }
            // αντίθετη κίνηση πάνω στον ίδιο δρόμο, αφού είχε προχωρήσει: όπισθεν
            val rev = near.firstOrNull { it.edge == cur }
            if (rev != null && ok.none { it.dist < rev.dist - 6 } && abs(Graph.angleDiff(brg, g.bearingAt(cur, rev.frac))) > 140 && rev.frac < maxF - 6 / g.lenM(cur).coerceAtLeast(6.0)) {
                if (g.cls(cur) >= 5 && !stuckTold) { stuckTold = true; bad = true; onStuck(cur) }
                return
            }
        }
        val n = ok.firstOrNull() ?: return
        if (cur >= 0) {
            val path = link(cur, ok.filter { it.dist <= ok[0].dist + 3 }.take(3).map { it.edge })
            if (path != null) {
                if (entry < 0.45 && !bad && sure()) pass(cur, tMs)
                // Δρόμοι ανάμεσα σε δύο στίγματα: μόνο πολύ μικροί (τα μεγαλύτερα θα είχαν δικό τους στίγμα)
                for (e in path.dropLast(1)) if (g.lenM(e) < 15) pass(e, tMs)
                val n = ok.first { it.edge == path.last() }
                start(n.edge, 0.0); maxF = n.frac; sum = n.dist; cnt = 1
                return
            }
        }
        start(n.edge, n.frac); sum = n.dist; cnt = 1
    }

    /** Σίγουρα από εδώ: κοντά στον άξονα του δρόμου και τον ακολούθησε ως (σχεδόν) το τέλος, με δύο στίγματα αν δεν είναι μικρός. */
    private fun sure(): Boolean { val l = g.lenM(cur); return cnt > 0 && sum / cnt < 7 && l * (1 - maxF) < 28 && (cnt >= 2 || l < 25) }

    private fun start(e: Int, f: Double) { cur = e; entry = f; maxF = f; sum = 0.0; cnt = 0; bad = false; stuckTold = false }
    private fun pass(e: Int, t: Long) {
        if (g.cls(e) < 5) return
        if (t - (done[e] ?: -3_600_000L) < 1_800_000L) return     // το πολύ ένα πέρασμα ανά μισή ώρα
        done[e] = t; onPass(e)
    }

    /** Συνεχόμενη διαδρομή (έως 4 ακμές, έως 120 μ. ενδιάμεσα) από την a σε κάποια από τις to· null αν δεν συνδέονται. */
    private fun link(a: Int, to: List<Int>): List<Int>? {
        var front = listOf(listOf(a) to 0.0)
        repeat(4) {
            val nx = ArrayList<Pair<List<Int>, Double>>()
            for ((p, len) in front) for (o in g.first[g.eTo[p.last()]] until g.first[g.eTo[p.last()] + 1]) {
                if (g.isReverse(p.last(), o)) continue
                val q = p + o
                if (o in to) return q.drop(1)
                val l2 = len + g.lenM(o); if (l2 <= 120) nx.add(q to l2)
            }
            front = nx
        }
        return null
    }
}

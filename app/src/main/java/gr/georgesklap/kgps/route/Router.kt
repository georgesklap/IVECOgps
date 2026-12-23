package gr.georgesklap.kgps.route

import gr.georgesklap.kgps.Geo
import gr.georgesklap.kgps.graph.Graph
import java.util.PriorityQueue

data class Route(
    val edges: IntArray,
    val startFrac: Double,
    val endFrac: Double,
    val choiceS: Double,
    val etaS: Double,
    val lenM: Double,
) {
    fun points(g: Graph): List<DoubleArray> {
        // Πραγματική γεωμετρία και της πρώτης/τελευταίας ακμής (από/ως το σημείο αφετηρίας/προορισμού).
        val out = ArrayList<DoubleArray>()
        for ((i, e) in edges.withIndex()) {
            val a = if (i == 0) startFrac else 0.0
            val b = if (i == edges.size - 1) endFrac else 1.0
            out.addAll(partial(g, e, a, b))
        }
        return out
    }

    companion object {
        /** Τμήμα ακμής από κλάσμα a ως b, με όλα τα ενδιάμεσα σημεία σχήματος. */
        fun partial(g: Graph, e: Int, a: Double, b: Double): List<DoubleArray> {
            val sh = g.shapeOf(e)
            if (a <= 0.0 && b >= 1.0) return sh
            val len = g.lenM(e)
            val out = ArrayList<DoubleArray>()
            out.add(g.pointAt(e, a))
            var acc = 0.0
            for (k in 0 until sh.size - 1) {
                acc += Geo.dist(sh[k][0], sh[k][1], sh[k + 1][0], sh[k + 1][1])
                val f = if (len > 0) acc / len else 1.0
                if (f > a && f < b) out.add(sh[k + 1])
            }
            out.add(g.pointAt(e, b))
            return out
        }
    }
}

/** A-star σε επίπεδο ακμών (για απαγορευμένες στροφές και καθυστερήσεις κόμβων). */
class Router(private val g: Graph) {
    /** Μετρήσεις του τελευταίου route() (για διαγνωστικά/δοκιμές): ακμές που εξετάστηκαν. */
    var lastExpanded = 0; private set

    private class QE(val cost: Double, val f: Double, val edge: Int) : Comparable<QE> {
        override fun compareTo(other: QE) = f.compareTo(other.f)
    }

    private val ix = RouteIndex.of(g)

    fun snap(lat: Double, lon: Double, ok: (Int) -> Boolean = { ix.inMain(it) }): List<Graph.Snap> {
        for (r in listOf(40.0, 120.0, 400.0, 1000.0)) {
            // Μόνο δρόμοι συνδεδεμένοι με το κύριο δίκτυο (ενότητα 33): όχι αποκομμένα κομμάτια. Ο προορισμός δέχεται κάθε
            // δρόμο στον οποίο φτάνεις νόμιμα (και μικρά αδιέξοδα/μονοδρόμους χωρίς έξοδο)· η αφετηρία κάθε δρόμο από τον
            // οποίο βγαίνεις νόμιμα.
            val s = g.near(lat, lon, r).filter { ok(it.edge) }
            if (s.isNotEmpty()) { val d0 = s[0].dist; return s.filter { it.dist <= d0 + 8 }.take(4) }
        }
        return emptyList()
    }

    /**
     * Προορισμός: σημείο του χάρτη ή μέρος. Σε διαχωρισμένη οδό κάθε ρεύμα είναι χωριστή μονόδρομη ακμή·
     * κρατάμε μόνο το ρεύμα που είναι πραγματικά πλησιέστερο (±3 μ.), ώστε η άφιξη να γίνεται στη σωστή πλευρά
     * και όχι στο απέναντι ρεύμα. Οι αμφίδρομοι δρόμοι (ίδια γεωμετρία και στις δύο φορές) μένουν όπως πριν.
     */
    fun snapDest(lat: Double, lon: Double): List<Graph.Snap> {
        val s = snap(lat, lon) { ix.destOk(it) }
        if (s.size <= 1) return s
        val d0 = s[0].dist
        // Ρεύμα αναφοράς: το πλησιέστερο μονόδρομο τμήμα. Το αντίθετο ρεύμα κρατιέται μόνο αν είναι πρακτικά στην ίδια
        // απόσταση (≤ 1 μ. διαφορά: πραγματικά αμφίσημο πάτημα πάνω στη νησίδα).
        val ref = s.firstOrNull { g.oneway(it.edge) } ?: return s
        val rb = g.bearingAt(ref.edge, ref.frac)
        return s.filter {
            if (!g.oneway(it.edge)) true
            else if (kotlin.math.abs(Graph.angleDiff(rb, g.bearingAt(it.edge, it.frac))) > 150) it.dist <= ref.dist + 1.0
            else it.dist <= d0 + 3
        }
    }

    /**
     * Αφετηρία με γνωστή κατεύθυνση κίνησης (heading, όταν κινείσαι): προτιμώνται ακμές προς την ίδια κατεύθυνση,
     * ώστε να μη βγαίνει άσκοπη «αναστροφή» στην αρχή (π.χ. λάθος ρεύμα λεωφόρου).
     */
    fun snapStart(lat: Double, lon: Double, heading: Double?): List<Graph.Snap> {
        val s = snap(lat, lon) { ix.startOk(it) }
        if (heading == null || heading < 0) return s
        val ok = s.filter { kotlin.math.abs(Graph.angleDiff(g.bearingAt(it.edge, it.frac), heading)) <= 75 }
        if (ok.isNotEmpty()) {
            // Πάνω σε διασταύρωση πολλές ακμές ξεκινούν/τελειώνουν στο ίδιο σημείο: κρατάμε όσες ταιριάζουν σχεδόν όσο
            // η καλύτερη με την πορεία σου (≤ +20°), όχι κάθε ακμή έως 75° (π.χ. κάθετος δρόμος που απλώς ακουμπά εκεί).
            val best = ok.minOf { kotlin.math.abs(Graph.angleDiff(g.bearingAt(it.edge, it.frac), heading)) }
            return ok.filter { kotlin.math.abs(Graph.angleDiff(g.bearingAt(it.edge, it.frac), heading)) <= best + 20 }
        }
        // Ίσως είσαι σε άλλο ρεύμα που δεν πιάστηκε: ευρύτερη αναζήτηση για ακμή με τη σωστή κατεύθυνση
        val wide = g.near(lat, lon, 30.0).filter { ix.startOk(it.edge) }.filter { kotlin.math.abs(Graph.angleDiff(g.bearingAt(it.edge, it.frac), heading)) <= 60 }
        return if (wide.isNotEmpty()) wide.take(4) else s
    }

    fun route(
        fromLat: Double, fromLon: Double, toLat: Double, toLon: Double, costs: Costs,
        extraPenalty: Map<Int, Double> = emptyMap(), heading: Double? = null,
        /**
         * Επανυπολογισμός εν κινήσει (V23): αν η αφετηρία απέχει λιγότερο από τόσα μέτρα από την επόμενη διασταύρωση,
         * εκεί ΔΕΝ ζητείται στροφή (> 45°) — δεν προλαβαίνεις να στρίψεις με ασφάλεια (ή την έχεις ήδη περάσει μέχρι να
         * ακουστεί η οδηγία). Η διαδρομή συνεχίζει ευθεία και στρίβει στην επόμενη. Αν δεν υπάρχει ευθεία, επιτρέπονται όλα.
         */
        noTurnM: Double = 0.0,
        /** Ακύρωση (ενότητα 33): ελέγχεται σε κάθε βήμα· επιστρέφει null χωρίς αποτέλεσμα. */
        cancel: (() -> Boolean)? = null,
    ): Route? {
        val src = snapStart(fromLat, fromLon, heading); val dst = snapDest(toLat, toLon)
        if (src.isEmpty() || dst.isEmpty()) return null
        val dstMap = dst.associateBy { it.edge }
        // Αναζήτηση A* σε επίπεδο ακμών με πρωτογενείς πίνακες. Ευρετική: το μεγαλύτερο από (ευθεία γραμμή στα 130 km/h,
        // κάτω όριο ορόσημων με νόμιμα όρια). Και τα δύο είναι κάτω όρια του πραγματικού κόστους → ίδια βέλτιστη διαδρομή.
        val best = DoubleArray(g.e); java.util.Arrays.fill(best, Double.MAX_VALUE)
        val prev = IntArray(g.e); java.util.Arrays.fill(prev, -1)
        val pq = MinHeap(1 shl 14)
        val tLat = toLat; val tLon = toLon
        val tNodes = dst.map { g.eFrom[it.edge] }.distinct().toIntArray()
        val useLm = ix.fromL != null
        fun h(edge: Int): Double {
            val n = g.eTo[edge]
            val e = Geo.dist(g.nLat[n] / 1e6, g.nLon[n] / 1e6, tLat, tLon) / (130 / 3.6)
            if (!useLm) return e
            var lm = Double.MAX_VALUE
            for (t in tNodes) { val v = ix.lower(n, t); if (v < lm) lm = v }
            return maxOf(e, lm)
        }
        fun pen(e: Int) = extraPenalty[e] ?: 1.0
        // Ίδια ακμή αρχής και τέλους: υποψήφια λύση, όχι πρόωρη επιστροφή (μπορεί να υπάρχει καλύτερη από άλλη αφετηρία)
        var same: Route? = null
        for (s in src) {
            val d = dstMap[s.edge] ?: continue
            if (d.frac < s.frac) continue
            val c = costs.choiceEdge(s.edge) * (d.frac - s.frac)
            if (same == null || c < same.choiceS)
                same = Route(intArrayOf(s.edge), s.frac, d.frac, c, costs.etaEdge(s.edge) * (d.frac - s.frac), g.lenM(s.edge) * (d.frac - s.frac))
        }
        val nearJunction = HashSet<Int>()
        if (noTurnM > 0) for (s in src) if (g.lenM(s.edge) * (1 - s.frac) < noTurnM) nearJunction.add(s.edge)
        val isSrc = HashSet<Int>()
        for (s in src) {
            val c = costs.choiceEdge(s.edge) * (1 - s.frac) * pen(s.edge)
            if (c < best[s.edge]) { best[s.edge] = c; isSrc.add(s.edge); pq.push(s.edge, c + h(s.edge)) }
        }
        var found = -1; var foundPrev = -1; var foundCost = same?.choiceS ?: Double.MAX_VALUE
        var expanded = 0
        val closedSet = BooleanArray(g.e)
        while (!pq.isEmpty()) {
            if (cancel?.invoke() == true) { lastExpanded = expanded; return null }
            val f = pq.peekKey(); val qe = pq.popItem()
            if (closedSet[qe]) continue
            closedSet[qe] = true
            if (f >= foundCost) break
            if (++expanded > 1_500_000) break
            val qc = best[qe]
            val node = g.eTo[qe]
            val outs = (g.first[node] until g.first[node + 1])
            var nonRev = 0
            for (o in outs) if (!g.isReverse(qe, o)) nonRev++
            // Πρώτη διασταύρωση πολύ κοντά στην αφετηρία: μόνο συνέχεια (≤ 45°), αν υπάρχει
            val onlyStraight = qe in nearJunction && qe in isSrc && prev[qe] < 0 &&
                outs.any { !g.isBanned(qe, it) && !g.isReverse(qe, it) && kotlin.math.abs(Graph.angleDiff(g.bearingEnd(qe), g.bearingStart(it))) <= 45 }
            for (o in outs) {
                if (g.isBanned(qe, o)) continue
                if (onlyStraight && kotlin.math.abs(Graph.angleDiff(g.bearingEnd(qe), g.bearingStart(o))) > 45) continue
                if (costs.closed(o) && o !in dstMap) continue      // κλειστός δρόμος (HERE): πραγματικός αποκλεισμός
                if (g.isReverse(qe, o) && nonRev > 0) continue // όχι αναστροφή, εκτός από αδιέξοδο
                val turn = costs.nodeDelay(qe, o) + costs.dangerPenalty(qe, o)
                val dd = dstMap[o]
                if (dd != null) {
                    val tot = qc + turn + costs.choiceEdge(o) * dd.frac * pen(o)
                    if (tot < foundCost) { foundCost = tot; found = o; foundPrev = qe }
                }
                if (closedSet[o]) continue
                val nc = qc + turn + costs.choiceEdge(o) * pen(o)
                if (nc < best[o]) {
                    best[o] = nc; prev[o] = qe
                    pq.push(o, nc + h(o))
                }
            }
        }
        lastExpanded = expanded
        if (found < 0) return same
        val path = ArrayList<Int>()
        path.add(found)
        var cur = foundPrev
        val seen = HashSet<Int>()
        while (cur >= 0 && seen.add(cur)) { path.add(cur); cur = prev[cur] }
        path.reverse()
        val sf = src.firstOrNull { it.edge == path[0] }?.frac ?: 0.0
        val ef = dstMap[found]!!.frac
        val arr = path.toIntArray()
        return Route(arr, sf, ef, foundCost, eta(arr, sf, ef, costs), length(arr, sf, ef))
    }

    fun length(p: IntArray, sf: Double, ef: Double): Double {
        if (p.size == 1) return g.lenM(p[0]) * (ef - sf)
        var l = g.lenM(p[0]) * (1 - sf) + g.lenM(p.last()) * ef
        for (i in 1 until p.size - 1) l += g.lenM(p[i])
        return l
    }

    /** Χρόνος άφιξης κατά το μαθημένο μοντέλο (όπως οδηγείς), με σταθερό κανόνα HERE μόνο σε συμφόρηση. */
    fun eta(p: IntArray, sf: Double, ef: Double, costs: Costs): Double {
        if (p.size == 1) return costs.etaEdge(p[0]) * (ef - sf)
        var t = costs.etaEdge(p[0]) * (1 - sf) + costs.etaEdge(p.last()) * ef
        for (i in 1 until p.size - 1) t += costs.etaEdge(p[i])
        for (i in 0 until p.size - 1) t += costs.nodeDelay(p[i], p[i + 1])
        return t
    }

    /** ΠΑΛΙΑ μέθοδος (έως V23 πριν την ενότητα 34): ποινή ×1,5 στις ακμές των ήδη βρεθεισών διαδρομών. Κρατιέται μόνο για
     *  σύγκριση στις δοκιμές· η εφαρμογή χρησιμοποιεί την alternatives(). */
    fun alternativesPenalty(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double, costs: Costs, heading: Double? = null): List<Route> {
        val main = route(fromLat, fromLon, toLat, toLon, costs, heading = heading) ?: return emptyList()
        val out = arrayListOf(main)
        val pen = HashMap<Int, Double>()
        repeat(4) {
            if (out.size >= 3) return@repeat
            for (r in out) for (e in r.edges) pen[e] = (pen[e] ?: 1.0) * 1.5
            val alt = route(fromLat, fromLon, toLat, toLon, costs, pen, heading) ?: return@repeat
            val altSet = alt.edges.toHashSet()
            val distinct = out.all { r ->
                val shared = r.edges.filter { it in altSet }.sumOf { g.lenM(it) }
                shared / maxOf(alt.lenM, 1.0) < 0.7
            }
            // Το πραγματικό κόστος επιλογής (χωρίς τις ποινές αναζήτησης)
            val realChoice = recost(alt, costs)
            if (distinct && realChoice <= main.choiceS * 1.4) out.add(alt.copy(choiceS = realChoice))
        }
        return out
    }

    /**
     * Εναλλακτικές διαδρομές (V23, ενότητα 34) με τη μέθοδο «ενδιάμεσου σημείου» (via-node), ΧΩΡΙΣ τεχνητές ποινές:
     * για κάθε υποψήφιο δρόμο v, η εναλλακτική είναι η βέλτιστη διαδρομή αφετηρία→v συν η βέλτιστη v→προορισμός, με τα
     * ΙΔΙΑ πραγματικά κόστη (εκμάθηση, κίνηση, καιρός) που χρησιμοποιεί και η πρώτη διαδρομή. Συνέπεια: όταν δύο διαδρομές
     * φτάσουν στον ίδιο δρόμο με την ίδια κατεύθυνση, η συνέχειά τους προς τον προορισμό είναι η ίδια (κοινό δέντρο
     * βέλτιστων διαδρομών προς τον προορισμό) — καμία δεν εγκαταλείπει έναν δρόμο επειδή τον χρησιμοποιεί η άλλη.
     * Μια εναλλακτική κρατιέται μόνο αν:
     *  - δεν είναι πάνω από 30% πιο αργή (κόστος επιλογής) από την καλύτερη,
     *  - διαφέρει ουσιαστικά (μη κοινό τμήμα ≥ max(700 μ., 15% του μήκους)) από κάθε άλλη που εμφανίζεται,
     *  - δεν έχει βρόχο ούτε τοπική παράκαμψη: γύρω από το ενδιάμεσο σημείο, το τμήμα της πρέπει να είναι η βέλτιστη
     *    διαδρομή ανάμεσα στα άκρα του (έλεγχος τοπικής βελτιστότητας) — π.χ. έξοδος από την παραλιακή για να
     *    ξαναμπείς σε αυτήν πιο κάτω απορρίπτεται, εκτός αν είναι πραγματικά ταχύτερη,
     *  - κάθε τμήμα της που δεν είναι κοινό με την καλύτερη δεν είναι πάνω από 40% πιο αργό από το αντίστοιχο τμήμα εκείνης.
     * Αν δεν υπάρχει τέτοια, εμφανίζονται λιγότερες (ή μόνο μία). Η πρώτη διαδρομή δεν περιμένει αυτόν τον υπολογισμό.
     */
    fun alternatives(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double, costs: Costs, heading: Double? = null,
                     main0: Route? = null, cancel: (() -> Boolean)? = null, stats: AltStats? = null): List<Route> {
        val t0 = System.nanoTime()
        val main = main0 ?: route(fromLat, fromLon, toLat, toLon, costs, heading = heading, cancel = cancel) ?: return emptyList()
        stats?.firstMs = (System.nanoTime() - t0) / 1e6
        val out = arrayListOf(main)
        val src = snapStart(fromLat, fromLon, heading); val dst = snapDest(toLat, toLon)
        if (src.isEmpty() || dst.isEmpty()) return out
        val limit = main.choiceS * MAX_STRETCH + 1.0
        // Δέντρο βέλτιστων διαδρομών από την αφετηρία: fw[e] = κόστος ως το ΤΕΛΟΣ της ακμής e
        val fw = DoubleArray(g.e); java.util.Arrays.fill(fw, Double.MAX_VALUE)
        val fp = IntArray(g.e); java.util.Arrays.fill(fp, -1)
        val srcFrac = HashMap<Int, Double>()
        run {
            val pq = MinHeap(1 shl 15)
            for (s in src) { val c = costs.choiceEdge(s.edge) * (1 - s.frac); if (c < fw[s.edge]) { fw[s.edge] = c; srcFrac[s.edge] = s.frac; pq.push(s.edge, c) } }
            while (!pq.isEmpty()) {
                if (cancel?.invoke() == true) return out
                val k = pq.peekKey(); val a = pq.popItem()
                if (k > fw[a] || k > limit) { if (k > limit) break else continue }
                stats?.let { it.fwExpanded++ }
                val v = g.eTo[a]
                for (b in g.first[v] until g.first[v + 1]) {
                    if (!ix.allowed(a, b) || costs.closed(b)) continue
                    val nc = k + costs.nodeDelay(a, b) + costs.dangerPenalty(a, b) + costs.choiceEdge(b)
                    if (nc < fw[b]) { fw[b] = nc; fp[b] = a; pq.push(b, nc) }
                }
            }
        }
        // Δέντρο βέλτιστων διαδρομών προς τον προορισμό: bw[e] = κόστος από την ΑΡΧΗ της ακμής e ως τον προορισμό
        val bw = DoubleArray(g.e); java.util.Arrays.fill(bw, Double.MAX_VALUE)
        val bn = IntArray(g.e); java.util.Arrays.fill(bn, -1)
        val dstFrac = HashMap<Int, Double>()
        run {
            val pq = MinHeap(1 shl 15)
            for (d in dst) { val c = costs.choiceEdge(d.edge) * d.frac; if (c < bw[d.edge]) { bw[d.edge] = c; dstFrac[d.edge] = d.frac; pq.push(d.edge, c) } }
            while (!pq.isEmpty()) {
                if (cancel?.invoke() == true) return out
                val k = pq.peekKey(); val b = pq.popItem()
                if (k > bw[b] || k > limit) { if (k > limit) break else continue }
                stats?.let { it.bwExpanded++ }
                val v = g.eFrom[b]
                for (j in ix.inFirst[v] until ix.inFirst[v + 1]) {
                    val a = ix.inEdges[j]
                    if (!ix.allowed(a, b) || costs.closed(a)) continue
                    val nc = k + costs.nodeDelay(a, b) + costs.dangerPenalty(a, b) + costs.choiceEdge(a)
                    if (nc < bw[a]) { bw[a] = nc; bn[a] = b; pq.push(a, nc) }
                }
            }
        }
        // Υποψήφια ενδιάμεσα σημεία: «οροπέδια» — αλυσίδες δρόμων που ανήκουν ΚΑΙ στις δύο βέλτιστες διαδρομές (από την
        // αφετηρία και προς τον προορισμό). Μακρύ οροπέδιο = φυσική εναλλακτική (π.χ. ολόκληρος άλλος άξονας)· ταξινόμηση
        // κατά μήκος οροπεδίου. Τα οροπέδια της πρώτης διαδρομής εξαιρούνται.
        stats?.trees = arrayOf(fw, bw); stats?.links = arrayOf(fp, bn)
        val onMain = main.edges.toHashSet()
        fun plat(e: Int) = bn[e] >= 0 && fp[bn[e]] == e
        data class Plateau(val via: Int, val lenM: Double, val total: Double)
        val plats = ArrayList<Plateau>()
        for (e in 0 until g.e) {
            if (fw[e] == Double.MAX_VALUE || bw[e] == Double.MAX_VALUE || !plat(e)) continue
            val p0 = fp[e]
            if (p0 >= 0 && bn[p0] == e) continue                  // όχι αρχή αλυσίδας (ο προηγούμενος συνδέεται εδώ)
            val total = fw[e] + bw[e] - costs.choiceEdge(e)
            if (total > limit) continue
            // Μήκος του οροπεδίου ΕΚΤΟΣ πρώτης διαδρομής (κοντά στα άκρα οι εναλλακτικές φυσικά ενώνονται με την πρώτη)
            var len = 0.0; var x = e; var steps = 0
            while (x >= 0 && steps++ < 100000) { if (x !in onMain) len += g.lenM(x); if (!plat(x)) break; x = bn[x] }
            if (len < 300) continue
            plats.add(Plateau(e, len, total))
        }
        plats.sortByDescending { it.lenM }
        stats?.candidates = plats.size
        val cand = plats.map { it.via }
        val covered = HashSet<Int>()
        var evals = 0
        for (v in cand) {
            if (out.size >= 3 || evals >= 40) break
            if (cancel?.invoke() == true) break
            evals++
            // Διαδρομή: αφετηρία → v (δέντρο εμπρός) + μετά το v → προορισμός (δέντρο πίσω)
            val pre = ArrayList<Int>(); var c = v; val seenP = HashSet<Int>()
            while (c >= 0 && seenP.add(c)) { pre.add(c); c = fp[c] }
            pre.reverse()
            val path = ArrayList<Int>(pre); c = bn[v]
            while (c >= 0 && seenP.add(c)) { path.add(c); c = bn[c] }
            val sig = path.hashCode()
            if (!covered.add(sig)) { evals--; continue }            // ίδια διαδρομή με ήδη εξετασμένη
            val p0 = path.first(); val pl = path.last()
            val sf = srcFrac[p0]; val ef = dstFrac[pl]
            if (sf == null || ef == null) { stats?.log?.add("via ${g.name(v)}: χωρίς άκρο"); continue }
            if (c >= 0) { stats?.let { it.rejectLoop++; it.log.add("via "+g.name(v)+": επανάληψη") }; continue }                       // επανάληψη ακμής
            val nodes = HashSet<Int>(); var loop = false
            for (e in path) if (!nodes.add(g.eFrom[e])) { loop = true; break }
            if (loop || !nodes.add(g.eTo[pl])) { stats?.let { it.rejectLoop++; it.log.add("via "+g.name(v)+": βρόχος") }; continue } // βρόχος (περνά δύο φορές από τον ίδιο κόμβο)
            val arr = path.toIntArray()
            val r = Route(arr, sf, ef, 0.0, eta(arr, sf, ef, costs), length(arr, sf, ef))
            val real = recost(r, costs)
            if (real > limit) { stats?.let { it.rejectSlow++; it.log.add("via "+g.name(v)+": αργή") }; continue }
            // Πολύ μεγαλύτερη σε απόσταση (> 1,5×): εμφανίζεται μόνο όταν είναι σχεδόν εξίσου γρήγορη (≤ +10%), π.χ. όταν
            // ο κύριος άξονας έχει κίνηση. Αλλιώς είναι παράκαμψη (περισσότερα χιλιόμετρα, καύσιμα, πιθανά διόδια).
            if (r.lenM > main.lenM * LONG_LEN_RATIO && real > main.choiceS * LONG_MAX_STRETCH) {
                stats?.let { it.rejectSlow++; it.log.add("via "+g.name(v)+": πολύ μεγαλύτερη χωρίς όφελος") }; continue
            }
            // Ουσιαστική διαφορά από κάθε διαδρομή που ήδη εμφανίζεται
            val distinct = out.all { o ->
                val os = o.edges.toHashSet()
                val unique = arr.filter { it !in os }.sumOf { g.lenM(it) }
                unique >= maxOf(MIN_UNIQUE_M, MIN_UNIQUE_FRAC * r.lenM)
            }
            if (!distinct) { stats?.let { it.rejectSimilar++; it.log.add("via "+g.name(v)+": παρόμοια") }; continue }
            // Κάθε τμήμα που δεν είναι κοινό με την πρώτη: όχι πολύ πιο αργό από το αντίστοιχο τμήμα της
            if (!sectionsReasonable(main, arr, costs)) { stats?.let { it.rejectSection++; it.log.add("via "+g.name(v)+": αργό τμήμα") }; continue }
            // Τοπική βελτιστότητα γύρω από το ενδιάμεσο σημείο
            if (!locallyOptimal(arr, pre.size - 1, costs, r.lenM)) { stats?.let { it.rejectLocal++; it.log.add("via "+g.name(v)+": τοπική παράκαμψη") }; continue }
            stats?.log?.add("via ${g.name(v)}: ΔΕΚΤΗ")
            out.add(r.copy(choiceS = real))
        }
        stats?.evaluated = evals
        stats?.allMs = (System.nanoTime() - t0) / 1e6
        return listOf(out[0]) + out.drop(1).sortedBy { it.choiceS }
    }

    /** Μετρήσεις παραγωγής εναλλακτικών (για την αναφορά/διαγνωστικά). */
    class AltStats {
        var firstMs = 0.0; var allMs = 0.0; var fwExpanded = 0; var bwExpanded = 0; var candidates = 0; var evaluated = 0
        val log = ArrayList<String>()
        var trees: Array<DoubleArray>? = null; var links: Array<IntArray>? = null
        var rejectLoop = 0; var rejectSlow = 0; var rejectSimilar = 0; var rejectSection = 0; var rejectLocal = 0
        override fun toString() = "πρώτη %.0f ms, όλες %.0f ms, δέντρα %d/%d ακμές, υποψήφια %d, εξετάστηκαν %d, απορρίφθηκαν: βρόχος %d, αργή %d, παρόμοια %d, αργό τμήμα %d, τοπική παράκαμψη %d"
            .format(firstMs, allMs, fwExpanded, bwExpanded, candidates, evaluated, rejectLoop, rejectSlow, rejectSimilar, rejectSection, rejectLocal)
    }

    internal fun pathCost(p: IntArray, from: Int, to: Int, costs: Costs): Double {
        var t = 0.0
        for (i in from + 1..to) t += costs.nodeDelay(p[i - 1], p[i]) + costs.dangerPenalty(p[i - 1], p[i]) + costs.choiceEdge(p[i])
        return t
    }

    /** Τμήματα της εναλλακτικής εκτός πρώτης διαδρομής, ανάμεσα σε κοινούς κόμβους: κόστος ≤ 1,4 × αντίστοιχο της πρώτης + 30 δευτ. */
    private fun sectionsReasonable(main: Route, alt: IntArray, costs: Costs): Boolean {
        val mainNodeIdx = HashMap<Int, Int>()   // κόμβος (αρχή ακμής) → θέση στην πρώτη
        for ((i, e) in main.edges.withIndex()) mainNodeIdx.putIfAbsent(g.eFrom[e], i)
        val mainSet = main.edges.toHashSet()
        var i = 0
        while (i < alt.size) {
            if (alt[i] in mainSet) { i++; continue }
            val a = i                                   // πρώτη ακμή εκτός
            var b = i; while (b < alt.size && alt[b] !in mainSet) b++  // b: πρώτη κοινή ξανά (ή τέλος)
            val divNode = g.eFrom[alt[a]]
            val mergeNode = if (b < alt.size) g.eFrom[alt[b]] else -1
            val mi = mainNodeIdx[divNode]; val mj = if (mergeNode >= 0) mainNodeIdx[mergeNode] else null
            if (mi != null && mj != null && mj > mi) {
                var altC = 0.0
                for (k in a until b) { altC += costs.choiceEdge(alt[k]); if (k > 0) altC += costs.nodeDelay(alt[k - 1], alt[k]) + costs.dangerPenalty(alt[k - 1], alt[k]) }
                var mainC = 0.0
                for (k in mi until mj) { mainC += costs.choiceEdge(main.edges[k]); if (k > 0) mainC += costs.nodeDelay(main.edges[k - 1], main.edges[k]) + costs.dangerPenalty(main.edges[k - 1], main.edges[k]) }
                if (altC > mainC * 1.4 + 30.0) return false
            }
            i = b
        }
        return true
    }

    /**
     * Έλεγχος τοπικής βελτιστότητας γύρω από τη θέση vi (το μόνο σημείο όπου μπορεί να υπάρχει παράκαμψη: πριν και μετά
     * από αυτό η διαδρομή είναι βέλτιστη εξ ορισμού). Κυλιόμενα παράθυρα 1, 2 και 3 km που περνούν από το σημείο, και ±T: σε κάθε ένα
     * το τμήμα πρέπει να είναι η βέλτιστη διαδρομή ανάμεσα στα άκρα του (≤ 2% απόκλιση).
     */
    private fun locallyOptimal(p: IntArray, vi: Int, costs: Costs, lenM: Double): Boolean {
        val T = (lenM * 0.25).coerceIn(1500.0, 8000.0) / 2
        val wins = ArrayList<Pair<Double, Double>>()
        for (len in listOf(1000.0, 2000.0, 3000.0)) { var b = 0.0; while (b <= len) { wins.add(b to len - b); b += len / 8 } }
        wins.add(T to T)
        for ((back, fwd) in wins) {
            var i = vi; var d = 0.0
            while (i > 0 && d < back) { d += g.lenM(p[i]); i-- }
            var j = vi; d = 0.0
            while (j < p.size - 1 && d < fwd) { j++; d += g.lenM(p[j]) }
            if (j - i < 2) continue
            val own = pathCost(p, i, j, costs)
            val best = edgeToEdge(p[i], p[j], costs, own + 1.0)
            if (best < own * 0.98 - 1.0) return false
        }
        return true
    }

    /** Ελάχιστο κόστος από το τέλος της ακμής u ως το τέλος της ακμής w (Dijkstra, μέχρι το όριο). */
    internal fun edgeToEdge(u: Int, w: Int, costs: Costs, bound: Double): Double {
        val dist = HashMap<Int, Double>(); val pq = MinHeap(256)
        dist[u] = 0.0; pq.push(u, 0.0)
        while (!pq.isEmpty()) {
            val k = pq.peekKey(); val a = pq.popItem()
            if (k > (dist[a] ?: Double.MAX_VALUE)) continue
            if (a == w) return k
            if (k > bound) return Double.MAX_VALUE
            val v = g.eTo[a]
            for (b in g.first[v] until g.first[v + 1]) {
                if (!ix.allowed(a, b) || costs.closed(b)) continue
                val nc = k + costs.nodeDelay(a, b) + costs.dangerPenalty(a, b) + costs.choiceEdge(b)
                if (nc < (dist[b] ?: Double.MAX_VALUE)) { dist[b] = nc; pq.push(b, nc) }
            }
        }
        return Double.MAX_VALUE
    }

    companion object {
        const val MAX_STRETCH = 1.3
        /** Ελάχιστο δικό της τμήμα: 400 μ. και 5% του μήκους — δεκτές και εναλλακτικές με κοινό τμήμα έως 95%,
         *  αρκεί να περνούν τους ελέγχους χρησιμότητας (τοπική βελτιστότητα, εύλογα τμήματα, όριο χρόνου). */
        const val MIN_UNIQUE_M = 400.0
        const val MIN_UNIQUE_FRAC = 0.05
        const val LONG_LEN_RATIO = 1.5
        const val LONG_MAX_STRETCH = 1.10
    }

    /**
     * Ενότητα 27 — ενδιάμεσες στάσεις: χρόνος των διαδοχικών σκελών pts[0]→pts[1]→… με τη σειρά που δόθηκαν (τοπικά).
     * Σκέλος χωρίς διαδρομή: εκτίμηση από την απόσταση (×1,4, 30 km/h) ώστε να μη χάνεται ο συνολικός χρόνος.
     */
    fun legsEta(pts: List<DoubleArray>, costs: Costs): Double {
        var t = 0.0
        for (i in 0 until pts.size - 1) {
            val a = pts[i]; val b = pts[i + 1]
            t += route(a[0], a[1], b[0], b[1], costs)?.etaS ?: (Geo.dist(a[0], a[1], b[0], b[1]) * 1.4 / (30 / 3.6))
        }
        return t
    }

    /**
     * build-35 (σχέδιο Codex 11.2): ισχύει ακόμη η διαδρομή με τους ΙΔΙΟΥΣ περιορισμούς του Router; έγκυρα τμήματα,
     * συνεχόμενα, καμία απαγορευμένη στροφή, κανένας κλειστός δρόμος μπροστά, ίδια αφετηρία/προορισμός (≤ 60 μ.).
     */
    fun stillAllowed(r: Route, costs: Costs, fromLat: Double, fromLon: Double, toLat: Double, toLon: Double): Boolean {
        if (!traversable(r, costs)) return false
        val p = r.edges
        val a = g.pointAt(p[0], r.startFrac); val b = g.pointAt(p.last(), r.endFrac)
        return Geo.dist(a[0], a[1], fromLat, fromLon) <= 60.0 && Geo.dist(b[0], b[1], toLat, toLon) <= 60.0
    }

    /**
     * build-35 (έλεγχος Codex 11.2): διαβατή διαδρομή — έγκυρα, συνεχόμενα τμήματα, καμία απαγορευμένη στροφή, κανένας
     * επιβεβαιωμένα κλειστός δρόμος. Εξαίρεση ΜΟΝΟ για το πρώτο τμήμα όταν απλώς βγαίνεις από αυτό (υπάρχει επόμενο
     * τμήμα και απομένουν ≤ 150 μ. πάνω του)· διαδρομή ενός κλειστού τμήματος δεν είναι ποτέ διαβατή.
     */
    fun traversable(r: Route, costs: Costs): Boolean {
        val p = r.edges
        if (p.isEmpty() || p.any { it < 0 || it >= g.e }) return false
        for (i in 0 until p.size - 1) if (g.eTo[p[i]] != g.eFrom[p[i + 1]] || g.isBanned(p[i], p[i + 1])) return false
        for (i in 1 until p.size) if (costs.closed(p[i])) return false
        if (costs.closed(p[0]) && (p.size == 1 || g.lenM(p[0]) * (1 - r.startFrac) > 150.0)) return false
        return true
    }

    /** Χειροκίνητα επιλεγμένη διαδρομή με ΝΕΑ πραγματικά κόστη (ίδια γεωμετρία)· null αν δεν επιτρέπεται πια. */
    fun refresh(r: Route, costs: Costs, fromLat: Double, fromLon: Double, toLat: Double, toLon: Double): Route? {
        if (!stillAllowed(r, costs, fromLat, fromLon, toLat, toLon)) return null
        val eta = eta(r.edges, r.startFrac, r.endFrac, costs); val choice = recost(r, costs)
        if (!eta.isFinite() || !choice.isFinite()) return null
        return r.copy(etaS = eta, choiceS = choice)
    }

    fun recost(r: Route, costs: Costs): Double {
        val p = r.edges
        if (p.size == 1) return costs.choiceEdge(p[0]) * (r.endFrac - r.startFrac)
        var t = costs.choiceEdge(p[0]) * (1 - r.startFrac) + costs.choiceEdge(p.last()) * r.endFrac
        for (i in 1 until p.size - 1) t += costs.choiceEdge(p[i])
        for (i in 0 until p.size - 1) t += costs.nodeDelay(p[i], p[i + 1]) + costs.dangerPenalty(p[i], p[i + 1])
        return t
    }
}

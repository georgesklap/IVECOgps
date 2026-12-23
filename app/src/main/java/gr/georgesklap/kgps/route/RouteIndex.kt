package gr.georgesklap.kgps.route

import gr.georgesklap.kgps.Geo
import gr.georgesklap.kgps.graph.Graph
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Βοηθητικά δεδομένα δρομολόγησης ανά χάρτη (V23, ενότητα 33), υπολογίζονται μία φορά στη μνήμη:
 *  - εισερχόμενες ακμές ανά κόμβο (για αναζήτηση προς τα πίσω: εναλλακτικές, ορόσημα),
 *  - το κύριο ισχυρά συνεκτικό τμήμα του δικτύου: αφετηρία/προορισμός «κουμπώνουν» μόνο σε δρόμους από όπου
 *    μπορείς και να φύγεις και να έρθεις (όχι σε αποκομμένο κομμάτι, όπου η αναζήτηση εξέταζε όλη την Αττική και
 *    τελικά δεν έβρισκε διαδρομή),
 *  - ορόσημα (ALT): κάτω όρια χρόνου με τα ΝΟΜΙΜΑ όρια ταχύτητας. Κάθε πραγματικό κόστος επιλογής είναι ≥ από αυτά
 *    (ταχύτητα ≤ όριο, καθυστερήσεις κόμβων ≥ 0, ποινές ≥ 1), άρα η ευρετική μένει αποδεκτή: ΙΔΙΑ βέλτιστη διαδρομή,
 *    πολύ λιγότεροι δρόμοι εξετάζονται. Καμία παράκαμψη μονοδρόμων ή απαγορεύσεων στροφής.
 */
class RouteIndex private constructor(val g: Graph) {
    val inFirst = IntArray(g.n + 1)
    val inEdges = IntArray(g.e)
    val mainComp = BooleanArray(g.n)
    /** Ακμές από όπου φτάνεις στο κύριο δίκτυο ΚΑΙ στις οποίες φτάνεις από αυτό, με τους ίδιους κανόνες με την αναζήτηση
     *  (απαγορευμένες στροφές, όχι αναστροφή εκτός από αδιέξοδο). */
    val mainEdge = BooleanArray(g.e)
    /** Ακμές στις οποίες φτάνεις από το κύριο δίκτυο (κατάλληλες ως προορισμός, π.χ. μικρό αδιέξοδο ή ιδιωτική έξοδος). */
    val reachFromMain = BooleanArray(g.e)
    /** Ακμές από τις οποίες φτάνεις στο κύριο δίκτυο (κατάλληλες ως αφετηρία). */
    val reachToMain = BooleanArray(g.e)
    /** Ορόσημα: fromL[l][x] = ελάχιστος χρόνος ορόσημο→x, toL[l][x] = x→ορόσημο (δευτ., νόμιμα όρια). */
    @Volatile var fromL: Array<FloatArray>? = null; private set
    @Volatile var toL: Array<FloatArray>? = null; private set
    var buildMs = 0L; private set

    init {
        for (e in 0 until g.e) inFirst[g.eTo[e] + 1]++
        for (i in 0 until g.n) inFirst[i + 1] += inFirst[i]
        val pos = inFirst.copyOf()
        for (e in 0 until g.e) inEdges[pos[g.eTo[e]]++] = e
        largestScc()
        edgeReach()
    }

    /** Επιτρεπτή μετάβαση a→b με τους κανόνες της αναζήτησης: όχι απαγορευμένη στροφή, όχι αναστροφή εκτός από αδιέξοδο. */
    fun allowed(a: Int, b: Int): Boolean {
        if (g.isBanned(a, b)) return false
        if (!g.isReverse(a, b)) return true
        val v = g.eTo[a]
        for (o in g.first[v] until g.first[v + 1]) if (!g.isReverse(a, o)) return false
        return true
    }

    /** Προσβασιμότητα σε επίπεδο ακμών από/προς μια κεντρική ακμή του κύριου δικτύου (BFS εμπρός και πίσω). */
    private fun edgeReach() {
        var hub = -1; var best = Double.MAX_VALUE
        var cLat = 0.0; var cLon = 0.0; var cnt = 0
        for (v in 0 until g.n) if (mainComp[v]) { cLat += g.nLat[v]; cLon += g.nLon[v]; cnt++ }
        if (cnt == 0) return
        cLat /= cnt * 1e6; cLon /= cnt * 1e6
        for (e in 0 until g.e) {
            if (!mainComp[g.eFrom[e]] || !mainComp[g.eTo[e]] || g.cls(e) > 4) continue
            val v = g.eTo[e]; val d = Geo.dist(cLat, cLon, g.nLat[v] / 1e6, g.nLon[v] / 1e6)
            if (d < best) { best = d; hub = e }
        }
        if (hub < 0) return
        val fw = BooleanArray(g.e); val bw = BooleanArray(g.e)
        val q = IntArray(g.e)
        var h = 0; var t = 0; q[t++] = hub; fw[hub] = true
        while (h < t) {
            val a = q[h++]; val v = g.eTo[a]
            for (b in g.first[v] until g.first[v + 1]) if (!fw[b] && allowed(a, b)) { fw[b] = true; q[t++] = b }
        }
        h = 0; t = 0; q[t++] = hub; bw[hub] = true
        while (h < t) {
            val b = q[h++]; val v = g.eFrom[b]
            for (j in inFirst[v] until inFirst[v + 1]) { val a = inEdges[j]; if (!bw[a] && allowed(a, b)) { bw[a] = true; q[t++] = a } }
        }
        for (e in 0 until g.e) { mainEdge[e] = fw[e] && bw[e]; reachFromMain[e] = fw[e]; reachToMain[e] = bw[e] }
    }

    /** Ελάχιστος χρόνος διέλευσης ακμής με το νόμιμο όριο (κάτω όριο κάθε κόστους επιλογής). */
    fun legalTime(e: Int): Float = (g.lenM(e) / (g.maxKmh(e).coerceAtLeast(10) / 3.6)).toFloat()

    /** Kosaraju επαναληπτικά (χωρίς αναδρομή): το μεγαλύτερο ισχυρά συνεκτικό τμήμα κόμβων. */
    private fun largestScc() {
        val n = g.n
        val order = IntArray(n); var oc = 0
        val seen = BooleanArray(n)
        val stack = IntArray(n); val it = IntArray(n)
        for (s in 0 until n) {
            if (seen[s]) continue
            var sp = 0; stack[sp++] = s; seen[s] = true; it[s] = g.first[s]
            while (sp > 0) {
                val v = stack[sp - 1]
                if (it[v] < g.first[v + 1]) {
                    val w = g.eTo[it[v]++]
                    if (!seen[w]) { seen[w] = true; it[w] = g.first[w]; stack[sp++] = w }
                } else { order[oc++] = v; sp-- }
            }
        }
        val comp = IntArray(n) { -1 }
        val size = ArrayList<Int>()
        for (k in n - 1 downTo 0) {
            val s = order[k]
            if (comp[s] >= 0) continue
            val c = size.size; var cnt = 0
            var sp = 0; stack[sp++] = s; comp[s] = c
            while (sp > 0) {
                val v = stack[--sp]; cnt++
                for (j in inFirst[v] until inFirst[v + 1]) {
                    val u = g.eFrom[inEdges[j]]
                    if (comp[u] < 0) { comp[u] = c; stack[sp++] = u }
                }
            }
            size.add(cnt)
        }
        val big = size.indices.maxByOrNull { size[it] } ?: return
        for (v in 0 until n) mainComp[v] = comp[v] == big
    }

    /** Ακμή μέσα στο κύριο δίκτυο (μπορείς να φτάσεις σε αυτήν και να φύγεις από αυτήν). */
    fun inMain(e: Int) = mainEdge[e]
    /** Κατάλληλη ακμή προορισμού: προσβάσιμη από το κύριο δίκτυο (δεν χρειάζεται να έχει έξοδο). */
    fun destOk(e: Int) = reachFromMain[e]
    /** Κατάλληλη ακμή αφετηρίας: από εδώ φτάνεις στο κύριο δίκτυο. */
    fun startOk(e: Int) = reachToMain[e]

    /** Υπολογισμός ορόσημων (≈ 16 αναζητήσεις στο δίκτυο). Καλείται στο παρασκήνιο· ως τότε η ευρετική είναι η απλή. */
    fun buildLandmarks(count: Int = 8) {
        if (fromL != null) return
        val t0 = System.currentTimeMillis()
        val lms = ArrayList<Int>()
        // Πρώτο ορόσημο: ο κόμβος του κύριου δικτύου πιο μακριά από το κέντρο· τα επόμενα: όσο πιο μακριά από τα ήδη επιλεγμένα
        var cLat = 0.0; var cLon = 0.0; var cnt = 0
        for (v in 0 until g.n) if (mainComp[v]) { cLat += g.nLat[v]; cLon += g.nLon[v]; cnt++ }
        cLat /= cnt * 1e6; cLon /= cnt * 1e6
        var far = -1; var fd = -1.0
        for (v in 0 until g.n) if (mainComp[v]) { val d = Geo.dist(cLat, cLon, g.nLat[v] / 1e6, g.nLon[v] / 1e6); if (d > fd) { fd = d; far = v } }
        lms.add(far)
        val minD = DoubleArray(g.n) { Double.MAX_VALUE }
        while (lms.size < count) {
            val l = lms.last()
            var best = -1; var bd = -1.0
            for (v in 0 until g.n) {
                if (!mainComp[v]) continue
                val d = Geo.dist(g.nLat[l] / 1e6, g.nLon[l] / 1e6, g.nLat[v] / 1e6, g.nLon[v] / 1e6)
                if (d < minD[v]) minD[v] = d
                if (minD[v] > bd) { bd = minD[v]; best = v }
            }
            lms.add(best)
        }
        val f = Array(count) { dijkstraNodes(lms[it], forward = true) }
        val t = Array(count) { dijkstraNodes(lms[it], forward = false) }
        fromL = f; toL = t
        buildMs = System.currentTimeMillis() - t0
    }

    private fun dijkstraNodes(src: Int, forward: Boolean): FloatArray {
        val d = FloatArray(g.n) { Float.POSITIVE_INFINITY }
        val heap = MinHeap(g.n)
        d[src] = 0f; heap.push(src, 0.0)
        while (!heap.isEmpty()) {
            val k = heap.peekKey(); val v = heap.popItem(); val dv = d[v]
            if (k > dv + 1e-3) continue
            if (forward) {
                for (e in g.first[v] until g.first[v + 1]) {
                    val w = g.eTo[e]; val nd = dv + legalTime(e)
                    if (nd < d[w]) { d[w] = nd; heap.push(w, nd.toDouble()) }
                }
            } else {
                for (j in inFirst[v] until inFirst[v + 1]) {
                    val e = inEdges[j]; val u = g.eFrom[e]; val nd = dv + legalTime(e)
                    if (nd < d[u]) { d[u] = nd; heap.push(u, nd.toDouble()) }
                }
            }
        }
        return d
    }

    /** Κάτω όριο χρόνου από τον κόμβο v ως τον κόμβο t (0 αν δεν υπάρχουν ορόσημα ή άγνωστο). */
    fun lower(v: Int, t: Int): Double {
        val f = fromL ?: return 0.0; val to = toL ?: return 0.0
        var b = 0f
        for (l in f.indices) {
            val a1 = f[l][t] - f[l][v]; if (a1.isFinite() && a1 > b) b = a1
            val a2 = to[l][v] - to[l][t]; if (a2.isFinite() && a2 > b) b = a2
        }
        return b.toDouble()
    }

    companion object {
        private val cache: MutableMap<Graph, RouteIndex> = Collections.synchronizedMap(IdentityHashMap())
        fun of(g: Graph): RouteIndex = cache[g] ?: synchronized(cache) { cache.getOrPut(g) { RouteIndex(g) } }
        /** Ξεκινά (μία φορά) τον υπολογισμό ορόσημων στο παρασκήνιο. */
        @Volatile private var warming = false
        fun warm(g: Graph) {
            val done = cache[g]?.fromL != null
            if (done || warming) return
            warming = true
            Thread({ try { of(g).buildLandmarks() } catch (_: Throwable) {} finally { warming = false } }, "kgps-landmarks")
                .apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }.start()
        }
    }
}

/** Δυαδικός σωρός με πρωτογενείς πίνακες (χωρίς αντικείμενα ανά στοιχείο). Επιτρέπει διπλότυπα (lazy deletion). */
class MinHeap(cap: Int) {
    private var keys = DoubleArray(maxOf(16, cap)); private var items = IntArray(maxOf(16, cap)); private var size = 0
    fun isEmpty() = size == 0
    fun peekKey() = keys[0]
    fun push(item: Int, key: Double) {
        if (size == keys.size) { keys = keys.copyOf(size * 2); items = items.copyOf(size * 2) }
        var i = size++
        while (i > 0) { val p = (i - 1) ushr 1; if (keys[p] <= key) break; keys[i] = keys[p]; items[i] = items[p]; i = p }
        keys[i] = key; items[i] = item
    }
    /** Αφαιρεί το ελάχιστο· επιστρέφει το στοιχείο (το κλειδί του είναι το peekKey() πριν την κλήση). */
    fun popItem(): Int {
        val top = items[0]
        val k = keys[--size]; val it = items[size]
        var i = 0
        while (true) {
            var c = 2 * i + 1; if (c >= size) break
            if (c + 1 < size && keys[c + 1] < keys[c]) c++
            if (keys[c] >= k) break
            keys[i] = keys[c]; items[i] = items[c]; i = c
        }
        keys[i] = k; items[i] = it
        return top
    }
}

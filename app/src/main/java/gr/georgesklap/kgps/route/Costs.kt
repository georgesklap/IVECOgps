package gr.georgesklap.kgps.route

import gr.georgesklap.kgps.graph.Graph
import kotlin.math.abs

/** Η κλούβα (IVECO Daily). Ύψος υπολογισμού = 3,20 + 0,20 περιθώριο, επειδή δεν έχει μετρηθεί. */
object Van {
    const val HEIGHT_CM = 340
    const val BODY_CM = 210
    const val MIRRORS_CM = 250
    const val LENGTH_CM = 730
    const val WEIGHT_DT = 72          // 7,2 τόνοι
    /** Πιασμένο πλάτος ανά πλευρά με παρκαρισμένα. */
    const val PARKED_CM = 200
}

/** Τι ξέρει η εφαρμογή από την πράξη: ακμές όπου δεν χωράει, και πόσες φορές έχει περάσει κλούβα. */
class Learned(val blocked: Set<Int> = emptySet(), val passes: Map<Int, Int> = emptyMap())

/**
 * Κόστος διαδρομής για την κλούβα. closed() = δεν περνάει ποτέ (ύψος, βάρος, πλάτος, κολωνάκια, «Δεν χωράει»).
 * Η επιλογή δεν πέφτει ποτέ κάτω από τον χρόνο με το νόμιμο όριο (το χρειάζεται η ευρετική του RouteIndex).
 * relaxed: επανυπολογισμός ενώ βρίσκεται ήδη σε στενό — τα στενά δεν τιμωρούνται σχεδόν καθόλου, ώστε να μη τον
 * γυρνά με το ζόρι σε μεγάλο δρόμο.
 */
class Costs(
    private val g: Graph,
    private val learned: Learned = Learned(),
    private val avoidTolls: Boolean = false,
    private val relaxed: Boolean = false,
) {
    private val choice = DoubleArray(g.e).also { it.fill(Double.NaN) }

    fun closed(e: Int): Boolean = e in learned.blocked || !fits(g, e)

    private fun speed(e: Int): Double {
        val base = when (g.cls(e)) { 1 -> 78.0; 2 -> 55.0; 3 -> 38.0; 4 -> 31.0; 5 -> 27.0; 6 -> 22.0; 7 -> 17.0; else -> 10.0 }
        return minOf(base, g.maxKmh(e).coerceAtLeast(10).toDouble()) / 3.6
    }
    fun etaEdge(e: Int): Double = g.lenM(e) / speed(e)

    fun choiceEdge(e: Int): Double {
        val c = choice[e]; if (!c.isNaN()) return c
        var t = etaEdge(e) * narrow(e)
        if ((g.vehicle(e)?.bits ?: 0) and 1 != 0) t *= 3.0                  // απαγόρευση φορτηγών: μόνο αν δεν υπάρχει άλλος
        if (avoidTolls && g.toll(e)) t = t * 50 + 600
        choice[e] = t
        return t
    }

    /** Συντελεστής «στριμώγματος» ≥ 1. */
    fun narrow(e: Int): Double {
        val cls = g.cls(e)
        if (cls <= 4) return 1.0
        val passes = learned.passes[e] ?: 0
        if (passes >= TESTED) return 1.0
        val free = freeWidth(g, e)
        var f = when {
            free != null -> when { free < Van.MIRRORS_CM + 30 -> 5.0; free < 350 -> 2.2; free < 450 -> 1.3; else -> 1.0 }
            cls == 5 -> 1.1
            cls == 6 -> 1.3
            cls == 7 -> if (g.lanes(e) >= 2) 1.4 else 2.0
            else -> 3.0
        }
        if (passes == 1) f = 1 + (f - 1) * 0.35
        if (relaxed && f <= 2.2) f = 1 + (f - 1) * 0.15
        return f
    }

    fun nodeDelay(a: Int, b: Int): Double {
        val d = Graph.angleDiff(g.bearingEnd(a), g.bearingStart(b)); val sig = g.signalAtEnd(a)
        val left = d < -45; val right = d > 45
        return when { g.isReverse(a, b) -> 60.0; sig && left -> 30.0; sig -> 18.0; left -> 9.0; right -> 5.0; else -> 1.0 }
    }

    /** Δύσκολες στροφές για όχημα 7,3 μ.: απότομη ή από στενό σε στενό. */
    fun dangerPenalty(a: Int, b: Int): Double {
        val d = abs(Graph.angleDiff(g.bearingEnd(a), g.bearingStart(b)))
        val small = g.cls(b) >= 6
        val known = (learned.passes[b] ?: 0) >= TESTED
        var p = 0.0
        if (d > 115 && small) p += if (known) 10.0 else 60.0 else if (d > 55 && small && g.cls(a) >= 6 && !known) p += 12.0
        if (d < 165 && Graph.angleDiff(g.bearingEnd(a), g.bearingStart(b)) < -45 && !g.signalAtEnd(a) && g.cls(b) <= 4 && g.cls(a) > g.cls(b)) p += 20.0
        return p
    }

    companion object {
        const val TESTED = 2

        /** Ελεύθερο πλάτος σε εκ. με παρκαρισμένα αμάξια· null αν το OSM δεν έχει το πλάτος του δρόμου. */
        fun freeWidth(g: Graph, e: Int): Int? {
            val v = g.vehicle(e) ?: return null
            if (v.road == 0) return null
            val parkedSides = when {
                v.bits and 2 != 0 -> 0
                v.road >= 750 -> 2                    // χωράνε δύο σειρές και μία λωρίδα
                v.road >= 450 -> 1
                v.bits and 4 != 0 -> 1
                else -> 0                              // τόσο στενό που δεν παρκάρει κανείς
            }
            return v.road - parkedSides * Van.PARKED_CM
        }

        fun fits(g: Graph, e: Int): Boolean = why(g, e) == null

        /** Γιατί δεν περνάει, ή null. */
        fun why(g: Graph, e: Int): String? {
            val v = g.vehicle(e) ?: return null
            fun m(cm: Int) = String.format(java.util.Locale("el"), "%.2f μ.", cm / 100.0)
            return when {
                v.bits and 16 != 0 -> "φραγμένος δρόμος"
                v.h in 1 until Van.HEIGHT_CM -> "ύψος ${m(v.h)}"
                v.bits and 8 != 0 -> "στοά άγνωστου ύψους"
                v.w in 1 until Van.BODY_CM + 10 -> "πλάτος ${m(v.w)}"
                v.t in 1 until Van.WEIGHT_DT -> "όριο ${v.t / 10.0} τόνων"
                v.l in 1 until Van.LENGTH_CM -> "όριο μήκους ${m(v.l)}"
                v.road in 1 until Van.MIRRORS_CM + 10 -> "πλάτος δρόμου ${m(v.road)}"
                else -> null
            }
        }
    }
}

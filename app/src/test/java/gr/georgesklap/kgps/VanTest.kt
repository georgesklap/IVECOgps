package gr.georgesklap.kgps

import gr.georgesklap.kgps.data.Knowledge
import gr.georgesklap.kgps.graph.Graph
import gr.georgesklap.kgps.nav.*
import gr.georgesklap.kgps.route.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel

/** Έλεγχοι πάνω στον πραγματικό χάρτη Αττικής. */
class VanTest {
    companion object {
        val file = File("src/main/assets/attica.mgr")
        val g: Graph by lazy { RandomAccessFile(file, "r").use { Graph(it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length())) } }
        val r: Router by lazy { Router(g) }
        val KOR = doubleArrayOf(37.9790, 23.6445)
        val DEST = linkedMapOf("Αττικόν" to doubleArrayOf(38.0150, 23.6680), "Νίκαιας" to doubleArrayOf(37.9720, 23.6480), "Τζάνειο" to doubleArrayOf(37.9420, 23.6480),
            "Θριάσιο" to doubleArrayOf(38.0750, 23.5350), "Ευαγγελισμός" to doubleArrayOf(37.9765, 23.7475), "ΚΑΤ" to doubleArrayOf(38.0660, 23.8060),
            "Ασκληπιείο Βούλας" to doubleArrayOf(37.8460, 23.7640), "Σωτηρία" to doubleArrayOf(37.9940, 23.7850), "Παίδων Πεντέλης" to doubleArrayOf(38.0500, 23.8650))
        /** Χάρτης 1 δρόμου/συνθετικός για κανόνες οχήματος. */
        fun route(d: DoubleArray, l: Learned = Learned(), relaxed: Boolean = false, tolls: Boolean = false) = r.route(KOR[0], KOR[1], d[0], d[1], Costs(g, l, tolls, relaxed))
    }

    @Test fun routesToHospitals() {
        for ((n, d) in DEST) {
            val t0 = System.nanoTime(); val rt = route(d); val ms = (System.nanoTime() - t0) / 1e6
            assertNotNull(n, rt); rt!!
            for (e in rt.edges.drop(1).dropLast(1)) assertTrue(n, Costs.fits(g, e))
            for (i in 0 until rt.edges.size - 1) { assertEquals(g.eTo[rt.edges[i]], g.eFrom[rt.edges[i + 1]]); assertFalse(g.isBanned(rt.edges[i], rt.edges[i + 1])) }
            val p = Planner.plan(g, rt, Learned())
            println("%-18s %5.1f χλμ %3.0f λ, μικροί %4.0f μ, στροφές %d, %s (%.0f ms) %s".format(n, rt.lenM / 1000, rt.etaS / 60, p.narrowM, Guidance(g, rt).maneuvers.size, p.via, ms, p.warn ?: ""))
        }
    }

    @Test fun alternativesAreOffered() { val d = DEST["ΚΑΤ"]!!; val a = r.alternatives(KOR[0], KOR[1], d[0], d[1], Costs(g)); println("εναλλακτικές ΚΑΤ: " + a.map { Planner.plan(g, it, Learned()).via }); assertTrue(a.size >= 2) }

    @Test fun blockedRoadIsNeverUsed() {
        val d = DEST["Νίκαιας"]!!; val a = route(d)!!
        val e = a.edges[a.edges.size / 2]; val m = g.pointAt(e, 0.5)
        val k = Knowledge(null, "a"); k.block(m[0], m[1], g.bearingAt(e, 0.5), g.name(e))
        val l = k.onGraph(g); assertTrue(e in l.blocked)
        val b = route(d, l)!!; assertFalse(e in b.edges.toList()); assertTrue(b.edges.none { it in l.blocked })
        k.block(m[0], m[1], g.bearingAt(e, 0.5), "", on = false); assertFalse(e in k.onGraph(g).blocked)
    }

    @Test fun blockCoversBothDirections() {
        val e = (0 until g.e).first { !g.oneway(it) && g.cls(it) == 7 && g.lenM(it) > 60 && g.nLat[g.eFrom[it]] in 37_950_000..38_000_000 }
        val m = g.pointAt(e, 0.5); val k = Knowledge(null, "a"); k.block(m[0], m[1], g.bearingAt(e, 0.5), "")
        val l = k.onGraph(g); val rev = (g.first[g.eTo[e]] until g.first[g.eTo[e] + 1]).first { g.isReverse(e, it) }
        assertTrue(e in l.blocked && rev in l.blocked)
    }

    /** Οδήγηση πάνω σε διαδρομή: κάθε μικρός δρόμος που περνιέται ολόκληρος μαθαίνεται, κανένας άλλος, καμία ψευδής «όπισθεν». */
    private fun drive(rt: Route, noise: Double, seed: Long, stepM: Double = 9.0): Triple<Set<Int>, List<Int>, Learner> {
        val rnd = java.util.Random(seed); val pass = HashSet<Int>(); val stuck = ArrayList<Int>()
        val lr = Learner(g, { pass.add(it) }, { stuck.add(it) }); val pts = rt.points(g); var t = 0L; var need = 0.0
        for (i in 0 until pts.size - 1) { val a = pts[i]; val b = pts[i + 1]; val L = Geo.dist(a[0], a[1], b[0], b[1]); if (L == 0.0) continue
            while (need < L) { val f = need / L; t += 1000
                lr.onFix(a[0] + (b[0] - a[0]) * f + rnd.nextGaussian() * noise / 111195, a[1] + (b[1] - a[1]) * f + rnd.nextGaussian() * noise / 87000, 6f, t); need += stepM }
            need -= L }
        return Triple(pass, stuck, lr)
    }
    @Test fun learnsDrivenStreets() {
        var want = 0; var got = 0; var wrong = 0; var st = 0
        for ((_, d) in DEST) for (seed in 1L..3L) { val rt = route(d)!!; val (p, s, _) = drive(rt, 2.0, seed); st += s.size
            val small = rt.edges.drop(1).dropLast(1).filter { g.cls(it) >= 5 && g.lenM(it) > 25 }.toSet(); want += small.size; got += small.count { it in p }; val bad = p.filter { it !in rt.edges.toSet() }; wrong += bad.size; if (seed == 1L) bad.take(3).forEach { println("  λάθος: ${g.name(it)} ${g.lenM(it).toInt()} μ. cls ${g.cls(it)}") } }
        println("εκμάθηση: $got/$want δρόμοι, λάθος $wrong, ψευδείς όπισθεν $st"); assertTrue(got > want * 0.8); assertTrue(wrong <= got * 0.03); assertTrue(st <= 1)
    }
    @Test fun reversingAsksInsteadOfLearning() {
        val e = (0 until g.e).first { g.cls(it) == 7 && g.lenM(it) in 90.0..130.0 && g.eShapeCnt[it] == 2 && g.nLat[g.eFrom[it]] in 37_950_000..38_000_000 }
        val pass = ArrayList<Int>(); val stuck = ArrayList<Int>(); val l = Learner(g, { pass.add(it) }, { stuck.add(it) }); var t = 0L
        for (f in listOf(.05, .12, .2, .28, .36, .44, .52, .6, .5, .4, .3, .2, .1)) { val p = g.pointAt(e, f); t += 2500; l.onFix(p[0], p[1], 5f, t) }
        assertTrue(stuck.size == 1); assertTrue(pass.isEmpty())
    }

    @Test fun testedStreetBecomesPreferred() {
        // Ένας στενός δρόμος δίπλα στη διαδρομή κοστίζει λιγότερο όταν έχει δοκιμαστεί
        val c = Costs(g); val e = (0 until g.e).first { g.cls(it) == 7 && Costs.freeWidth(g, it) == null && Costs.fits(g, it) && c.narrow(it) > 1.5 && g.lenM(it) > 80 }
        val c0 = Costs(g).choiceEdge(e); val c1 = Costs(g, Learned(passes = mapOf(e to 1))).choiceEdge(e); val c2 = Costs(g, Learned(passes = mapOf(e to 2))).choiceEdge(e); val rel = Costs(g, relaxed = true).choiceEdge(e)
        println("στενό: άγνωστο %.0f, ένα πέρασμα %.0f, δοκιμασμένο %.0f, ήδη μέσα στα στενά %.0f δευτ.".format(c0, c1, c2, rel)); assertTrue(c0 > c1 && c1 > c2 && rel < c0 * 0.65)
        assertTrue(Costs(g, Learned(blocked = setOf(e), passes = mapOf(e to 9))).closed(e))   // «Δεν χωράει» υπερισχύει
    }
    /** Ήδη σε στενό: η χαλαρή διαδρομή χρησιμοποιεί περισσότερα στενά και δεν είναι πιο αργή. */
    @Test fun staysInSideStreets() {
        var more = 0; var n = 0; val rnd = java.util.Random(7); val d = DEST["Νίκαιας"]!!
        repeat(40) { val e = generateSequence { rnd.nextInt(g.e) }.first { g.cls(it) == 7 && g.lenM(it) > 50 && g.nLat[g.eFrom[it]] in 37_960_000..38_000_000 && g.nLon[g.eFrom[it]] in 23_640_000..23_690_000 }
            val m = g.pointAt(e, 0.4); val a = r.route(m[0], m[1], d[0], d[1], Costs(g)); val b = r.route(m[0], m[1], d[0], d[1], Costs(g, relaxed = true)); if (a != null && b != null) { n++; if (b.lenM < a.lenM - 5) more++; assertTrue(b.etaS <= a.etaS * 1.12 + 20) } }
        println("ήδη σε στενό: συντομότερη διαδρομή σε $more/$n"); assertTrue(more > 0)
    }

    @Test fun mergeIsIdempotentAndCommutative() {
        fun mk(dev: String, f: (Knowledge) -> Unit) = Knowledge(null, dev).also(f)
        val a = mk("a") { it.pass(38.0, 23.7, 10.0, "Α"); it.pass(38.0, 23.7, 10.0, "Α"); it.block(38.01, 23.7, 90.0, "Β", ts = 5); it.gate("Χ", 38.02, 23.7, "π", true, 5) }
        val b = mk("b") { it.pass(38.0, 23.7, 10.0, "Α"); it.block(38.01, 23.7, 270.0, "Β", on = false, ts = 9); it.gate("Χ", 38.02, 23.7, "", false, 9) }
        val m = Knowledge(null, "c"); m.merge(JSONObject(a.json().toString())); m.merge(b.json()); m.merge(a.json()); m.merge(m.json())
        assertEquals(1, m.roads.size); assertEquals(3, m.roads[0].total); assertEquals(1, m.blocks.size); assertFalse(m.blocks[0].on); assertEquals(1, m.gates.size); assertEquals(false, m.gates[0].fits)
        val s = m.json().toString(); try { m.merge(JSONObject("{\"x\":1}")); fail() } catch (_: IllegalArgumentException) {}; assertEquals(s, m.json().toString())
    }

    /** Προσομοίωση πλοήγησης: κάθε στροφή λέγεται, και υπολογίζεται άφιξη. */
    @Test fun guidanceSpeaksEveryTurn() {
        for ((n, d) in DEST) { val rt = route(d)!!; val gd = Guidance(g, rt); val an = Announcer(gd); val said = ArrayList<String>(); var a = 0.0
            while (a < gd.total) { an.update(a, 11.0, 6f, true)?.let { said.add(it) }; a += 11 }
            val turns = gd.maneuvers.count { it.turn != Turn.ARRIVE }; assertTrue("$n: ${said.size} φράσεις για $turns στροφές", said.size >= turns * 0.7)
            if (n == "Αττικόν") said.forEach { println("   $it") } }
    }
    @Test fun aheadListsRoads() { val rt = route(DEST["Τζάνειο"]!!)!!; val gd = Guidance(g, rt); assertTrue(Planner.ahead(g, rt, gd.cum, 300.0).isNotEmpty()) }

    @Test fun vehicleLimitsAreRead() {
        assumeTrue("ο χάρτης δοκιμών δεν έχει περιορισμούς", g.vehicleEdges.isNotEmpty())
        val low = g.vehicleEdges.filter { it.value.h in 1 until Van.HEIGHT_CM }.keys; println("ακμές με ύψος < 3,40: ${low.size}"); assertTrue(low.isNotEmpty()); assertTrue(low.all { Costs(g).closed(it) })
    }

    @Test fun entrancesHideExitsAndUnconfirmed() {
        fun gi(la: Double, st: String, addr: Boolean = false) = gr.georgesklap.kgps.data.GateInfo(la, 23.7, st, addr)
        val h = gr.georgesklap.kgps.data.Place("Χ", "", 38.0, 23.7, "hospital", gates = listOf(gi(38.0, "Α"), gi(38.002, "Β")))
        val k = Knowledge(null, "a"); assertEquals(listOf("Α", "Β"), k.entrances(h).map { it.street })
        k.gate("Χ", 38.0, 23.7, "Α", null, 5, exit = true); assertEquals(listOf("Β"), k.entrances(h).map { it.street })
        val m = Knowledge(null, "b"); m.merge(JSONObject(k.json().toString())); assertEquals(listOf("Β"), m.entrances(h).map { it.street })
        m.gate("Χ", 38.0, 23.7, "Α", true, 9); k.merge(m.json()); assertEquals(listOf("Α", "Β"), k.entrances(h).map { it.street })
        val d = h.copy(name = "Υ", gates = listOf(gi(38.0, "Δ", true))); assertTrue(k.entrances(d).single().addr)
        k.gate("Υ", 38.003, 23.7, "Πραγματική", null, 5); assertEquals(listOf("Πραγματική"), k.entrances(d).map { it.street })
    }
}

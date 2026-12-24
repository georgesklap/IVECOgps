package gr.georgesklap.kgps.data

import gr.georgesklap.kgps.graph.Graph
import gr.georgesklap.kgps.route.Learned
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

/**
 * Ό,τι μαθαίνει η εφαρμογή για δρόμους και πύλες. Περιέχει ΜΟΝΟ δρόμους: ούτε ώρες διαδρομών ούτε ποιος πήγε πού
 * (το dev είναι τυχαίος αριθμός της εγκατάστασης, για να μη μετρά δύο φορές η ένωση του ίδιου αρχείου).
 * Η ένωση δίνει το ίδιο αποτέλεσμα όσες φορές κι αν γίνει, με όποια σειρά.
 */
class Knowledge(private val file: File?, val dev: String) {
    /** Δρόμος: θέση μέσου + κατεύθυνση. passes ανά συσκευή. */
    class Road(val lat: Double, val lon: Double, val brg: Double, var name: String) {
        val passes = HashMap<String, Int>()
        val total get() = passes.values.sum()
    }
    /** «Δεν χωράει» (και για τις δύο κατευθύνσεις). on=false: αναιρέθηκε. Ισχύει το πιο πρόσφατο ts. */
    class Block(val lat: Double, val lon: Double, val brg: Double, var name: String, var on: Boolean, var ts: Long)
    /** Πύλη νοσοκομείου: fits null = άγνωστο. */
    class Gate(val place: String, val lat: Double, val lon: Double, var label: String, var fits: Boolean?, var ts: Long, var exit: Boolean = false)

    val roads = ArrayList<Road>(); val blocks = ArrayList<Block>(); val gates = ArrayList<Gate>()

    init { try { file?.takeIf { it.exists() }?.let { merge(JSONObject(it.readText())) } } catch (_: Exception) {} }

    private fun near(aLa: Double, aLo: Double, bLa: Double, bLo: Double, m: Double) = gr.georgesklap.kgps.Geo.dist(aLa, aLo, bLa, bLo) <= m
    private fun same(a: Double, b: Double, undir: Boolean): Boolean { val d = abs(Graph.angleDiff(a, b)); return d < 25 || undir && d > 155 }

    @Synchronized fun pass(lat: Double, lon: Double, brg: Double, name: String) {
        val r = roads.firstOrNull { near(it.lat, it.lon, lat, lon, 8.0) && same(it.brg, brg, false) } ?: Road(lat, lon, brg, name).also { roads.add(it) }
        r.passes[dev] = (r.passes[dev] ?: 0) + 1
        save()
    }
    @Synchronized fun block(lat: Double, lon: Double, brg: Double, name: String, on: Boolean = true, ts: Long = System.currentTimeMillis()) { putBlock(lat, lon, brg, name, on, ts); save() }
    private fun putBlock(lat: Double, lon: Double, brg: Double, name: String, on: Boolean, ts: Long) {
        val b = blocks.firstOrNull { near(it.lat, it.lon, lat, lon, 8.0) && same(it.brg, brg, true) }
        if (b == null) blocks.add(Block(lat, lon, brg, name, on, ts)) else if (ts >= b.ts) { b.on = on; b.ts = ts; if (name.isNotBlank()) b.name = name }
    }
    @Synchronized fun gate(place: String, lat: Double, lon: Double, label: String, fits: Boolean?, ts: Long = System.currentTimeMillis(), exit: Boolean = false) { putGate(place, lat, lon, label, fits, ts, exit); save() }
    private fun putGate(place: String, lat: Double, lon: Double, label: String, fits: Boolean?, ts: Long, exit: Boolean) {
        val x = gates.firstOrNull { it.place == place && near(it.lat, it.lon, lat, lon, 25.0) }
        if (x == null) gates.add(Gate(place, lat, lon, label, fits, ts, exit)) else if (ts >= x.ts) { x.fits = fits; x.exit = exit; x.ts = ts; if (label.isNotBlank()) x.label = label }
    }

    @Synchronized fun json(): JSONObject = JSONObject().put("kgps", 1)
        .put("roads", JSONArray().also { a -> roads.forEach { r -> a.put(JSONObject().put("la", r.lat).put("lo", r.lon).put("b", r.brg).put("n", r.name)
            .put("p", JSONObject().also { p -> r.passes.forEach { (k, v) -> p.put(k, v) } })) } })
        .put("blocks", JSONArray().also { a -> blocks.forEach { a.put(JSONObject().put("la", it.lat).put("lo", it.lon).put("b", it.brg).put("n", it.name).put("on", it.on).put("ts", it.ts)) } })
        .put("gates", JSONArray().also { a -> gates.forEach { a.put(JSONObject().put("pl", it.place).put("la", it.lat).put("lo", it.lon).put("n", it.label).put("x", it.exit).put("f", if (it.fits == null) -1 else if (it.fits == true) 1 else 0).put("ts", it.ts)) } })

    /** Ένωση με αρχείο άλλου οδηγού ή με το εγκεκριμένο. Ρίχνει εξαίρεση αν δεν είναι αρχείο της εφαρμογής (χωρίς να αλλάξει τίποτα). */
    @Synchronized fun merge(o: JSONObject) {
        require(o.optInt("kgps") == 1) { "Δεν είναι αρχείο της IVECOgps" }
        fun items(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } } ?: emptyList()
        // πρώτα διάβασμα όλων, μετά αλλαγές
        val rs = items("roads").map { x -> Road(x.getDouble("la"), x.getDouble("lo"), x.getDouble("b"), x.optString("n")).also { r -> val p = x.getJSONObject("p"); p.keys().forEach { r.passes[it] = p.getInt(it) } } }
        val bs = items("blocks").map { Block(it.getDouble("la"), it.getDouble("lo"), it.getDouble("b"), it.optString("n"), it.getBoolean("on"), it.getLong("ts")) }
        val gs = items("gates").map { Gate(it.getString("pl"), it.getDouble("la"), it.getDouble("lo"), it.optString("n"), when (it.getInt("f")) { 1 -> true; 0 -> false; else -> null }, it.getLong("ts"), it.optBoolean("x")) }
        for (n in rs) {
            val r = roads.firstOrNull { near(it.lat, it.lon, n.lat, n.lon, 8.0) && same(it.brg, n.brg, false) }
            if (r == null) roads.add(n) else n.passes.forEach { (k, v) -> r.passes[k] = maxOf(r.passes[k] ?: 0, v) }
        }
        bs.forEach { putBlock(it.lat, it.lon, it.brg, it.name, it.on, it.ts) }
        gs.forEach { putGate(it.place, it.lat, it.lon, it.label, it.fits, it.ts, it.exit) }
    }

    /** Είσοδος προς επιλογή. addr: από διεύθυνση, ανεπιβεβαίωτη. */
    data class Entrance(val lat: Double, val lon: Double, val street: String, val fits: Boolean?, val addr: Boolean)

    /**
     * Είσοδοι ενός νοσοκομείου: του χάρτη μαζί με όσα σημείωσαν οι οδηγοί. Χωρίς τις εξόδους· οι «από διεύθυνση» φεύγουν μόλις
     * οδηγός σημειώσει την πραγματική. Πρώτα όσες χωράνε, τελευταίες όσες δεν χωράνε.
     */
    @Synchronized fun entrances(h: Place): List<Entrance> {
        val k = gates.filter { it.place == h.name }
        val used = HashSet<Gate>()
        val fromMap = h.gates.mapNotNull { g -> val m = k.filter { near(it.lat, it.lon, g.lat, g.lon, 25.0) }.maxByOrNull { it.ts }; if (m != null) used.add(m)
            if (m?.exit == true) null else Entrance(g.lat, g.lon, g.street, m?.fits, g.addr && m == null) }
        val own = k.filter { it !in used && !it.exit }.map { Entrance(it.lat, it.lon, it.label, it.fits, false) }
        val all = (if (own.isNotEmpty()) fromMap.filter { !it.addr } else fromMap) + own
        return all.sortedBy { when (it.fits) { true -> 0; null -> 1; false -> 2 } }
    }
    @Synchronized fun save() {
        val f = file ?: return
        val t = File(f.path + ".new"); t.writeText(json().toString()); if (!t.renameTo(f)) { f.delete(); t.renameTo(f) }
    }

    /** Αντιστοίχιση στον τρέχοντα χάρτη (αντέχει σε νέο χάρτη OSM). */
    @Synchronized fun onGraph(g: Graph): Learned {
        val bl = HashSet<Int>(); val ps = HashMap<Int, Int>()
        for (b in blocks) if (b.on) {
            val c = g.near(b.lat, b.lon, 12.0).filter { same(g.bearingAt(it.edge, it.frac), b.brg, true) }
            val d0 = c.firstOrNull()?.dist ?: continue
            c.filter { it.dist <= d0 + 1 }.forEach { bl.add(it.edge) }
        }
        for (r in roads) {
            val s = g.near(r.lat, r.lon, 12.0).firstOrNull { same(g.bearingAt(it.edge, it.frac), r.brg, false) } ?: continue
            ps[s.edge] = (ps[s.edge] ?: 0) + r.total
        }
        return Learned(bl, ps)      // το «Δεν χωράει» υπερισχύει: ελέγχεται πρώτο στο Costs.closed
    }
}

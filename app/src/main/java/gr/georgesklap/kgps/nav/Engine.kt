package gr.georgesklap.kgps.nav

import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.google.android.gms.location.*
import gr.georgesklap.kgps.*
import gr.georgesklap.kgps.data.*
import gr.georgesklap.kgps.graph.Graph
import gr.georgesklap.kgps.graph.GraphStore
import gr.georgesklap.kgps.route.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.abs

/** Σύνοψη διαδρομής για την κάρτα. */
data class Plan(val route: Route, val pts: List<DoubleArray>, val narrowM: Double, val testedM: Double, val tolls: Boolean, val warn: String?, val via: String)

data class Ui(
    val ready: Boolean = false, val error: String = "", val loc: Location? = null, val bearing: Float = 0f,
    val dest: Place? = null, val plans: List<Plan> = emptyList(), val sel: Int = 0, val busy: Boolean = false, val msg: String = "",
    val nav: Boolean = false, val turn: Maneuver? = null, val turnDist: Double = 0.0, val then: Maneuver? = null, val street: String = "",
    val along: Double = 0.0, val leftM: Double = 0.0, val leftS: Double = 0.0, val snapped: DoubleArray? = null, val snapBrg: Float = 0f,
    val muted: Boolean = false, val ask: Ask? = null, val rev: Int = 0,
)
/** Ερώτηση προς τον οδηγό, μόνο όταν είναι σταματημένος. */
sealed class Ask { data class Road(val edge: Int, val name: String) : Ask(); data class Gate(val place: Place, val lat: Double, val lon: Double) : Ask() }

/** Καθαρή λογική σύνοψης και επιλογής (χωρίς Android), κοινή με τις δοκιμές. */
object Planner {
    fun plan(g: Graph, r: Route, learned: Learned): Plan {
        var nar = 0.0; var tst = 0.0; var toll = false; var warn: String? = null
        val byName = LinkedHashMap<String, Double>()
        for ((i, e) in r.edges.withIndex()) {
            val l = g.lenM(e) * when { r.edges.size == 1 -> r.endFrac - r.startFrac; i == 0 -> 1 - r.startFrac; i == r.edges.size - 1 -> r.endFrac; else -> 1.0 }
            if (g.cls(e) >= 6) { nar += l; if ((learned.passes[e] ?: 0) >= Costs.TESTED) tst += l }
            if (g.toll(e)) toll = true
            if (g.cls(e) <= 5 && g.name(e).isNotBlank()) byName.merge(g.name(e), l) { a, b -> a + b }
            if (e in learned.blocked) warn = "Περνάει από σημείο «Δεν χωράει»" + g.name(e).let { if (it.isBlank()) "" else ": $it" }
            else Costs.why(g, e)?.let { w -> warn = "Προσοχή: $w" + g.name(e).let { if (it.isBlank()) "" else ", $it" } }
        }
        return Plan(r, r.points(g), nar, tst, toll, warn, byName.entries.sortedByDescending { it.value }.take(2).joinToString(", ") { it.key })
    }

    /** Δρόμοι μπροστά για το κουμπί «Δεν χωράει»: ο τωρινός και οι επόμενοι έως 250 μ. (ο καθένας μία φορά). */
    fun ahead(g: Graph, r: Route, cum: DoubleArray, along: Double): List<Int> {
        val out = ArrayList<Int>()
        for (i in r.edges.indices) {
            if (cum[i + 1] <= along) continue
            if (cum[i] > along + 250 || out.size >= 4) break
            val e = r.edges[i]
            if (g.lenM(e) < 12 && g.name(e).isBlank()) continue
            if (out.isEmpty() || g.name(e) != g.name(out.last()) || g.name(e).isBlank()) out.add(e)
        }
        return out
    }
}

@SuppressLint("StaticFieldLeak")
object Engine {
    val ui = MutableStateFlow(Ui())
    lateinit var app: Context; private set
    lateinit var store: Store; private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    var g: Graph? = null; private set
    private var router: Router? = null
    @Volatile var learned = Learned(); private set
    private var learner: Learner? = null
    private var gd: Guidance? = null; private var ann: Announcer? = null
    private var idx = 0; private var along = 0.0; private var off = 0; private var lastFixT = 0L; private var lastReroute = 0L
    private var started = 0L; private var startLen = 0.0
    private var job: Job? = null
    private var pendingAsk: Ask? = null
    private var warned = HashSet<Int>()
    private val voice get() = Voice.get(app)

    fun init(ctx: Context) {
        if (::app.isInitialized) return
        app = ctx.applicationContext; Mlog.init(app); store = Store(app)
        ui.update { it.copy(muted = store.muted) }
        voice.muted = store.muted
        scope.launch {
            withContext(Dispatchers.IO) { try { Places.load(app) } catch (e: Exception) { Mlog.e("KGPS", "places", e) }; g = GraphStore.get(app); g?.let { router = Router(it); learned = store.know.onGraph(it) } }
            val gr = g
            if (gr == null) ui.update { it.copy(error = "Δεν φορτώθηκε ο χάρτης: " + GraphStore.error) }
            else { learner = Learner(gr, ::passed, ::stuck); ui.update { it.copy(ready = true) } }
        }
    }

    private fun passed(e: Int) { val gr = g ?: return; val m = gr.pointAt(e, 0.5); val b = gr.bearingAt(e, 0.5); val n = gr.name(e)
        scope.launch(Dispatchers.IO) { store.know.pass(m[0], m[1], b, n); relearn() } }
    private fun stuck(e: Int) { val gr = g ?: return; if (e !in learned.blocked) pendingAsk = Ask.Road(e, gr.name(e)) }
    private fun relearn() { g?.let { learned = store.know.onGraph(it) }; ui.update { it.copy(rev = it.rev + 1) } }
    fun knowledgeChanged() { scope.launch(Dispatchers.IO) { relearn() } }

    // ---------- Θέση ----------
    fun onLocation(l: Location) {
        val now = l.elapsedRealtimeNanos / 1_000_000
        val prev = ui.value
        val brg = if (l.hasBearing() && l.speed > 1.5) l.bearing else prev.bearing
        ui.update { it.copy(loc = l, bearing = brg) }
        learner?.onFix(l.latitude, l.longitude, l.accuracy, now)
        if (prev.nav) track(l, brg, now)
        val a = pendingAsk
        if (a != null && l.speed < 0.6 && ui.value.ask == null) { pendingAsk = null; ui.update { it.copy(ask = a) } }
        lastFixT = now
    }

    private fun track(l: Location, brg: Float, now: Long) {
        val gd = gd ?: return; val gr = g ?: return
        val dt = ((now - lastFixT) / 1000.0).coerceIn(0.5, 30.0)
        val p = gd.locateForNav(l.latitude, l.longitude, idx, along, off, along + maxOf(l.speed.toDouble(), 8.0) * dt * 1.8 + 60)
        val head = p == null || l.speed < 2.5 || abs(Graph.angleDiff(p.bearing, brg.toDouble())) < 70
        val lim = 30 + minOf(l.accuracy.toDouble(), 30.0) * 0.5
        if (p == null || p.dist > lim || !head) off++ else { off = 0; idx = p.edgeIdx; along = maxOf(along - 15, p.along) }
        if (off >= 3 && now - lastReroute > 5000 && l.accuracy < 40) { lastReroute = now; reroute(); return }
        if (off > 0) return
        val left = gd.total - along
        val v = ann!!.view(along, l.accuracy)
        ann!!.update(along, l.speed.toDouble(), l.accuracy, head)?.let { voice.say(it) }
        // Χαμηλό ύψος μπροστά (περνάει, αλλά να το ξέρει ο οδηγός)
        var i = idx; while (i < gd.route.edges.size && gd.cum[i] < along + 250) { val e = gd.route.edges[i]; val h = gr.vehicle(e)?.h ?: 0
            if (h in 1..420 && warned.add(i)) voice.sayLow("Προσοχή, ύψος ${String.format(java.util.Locale("el"), "%.1f", h / 100.0)} μέτρα μπροστά"); i++ }
        ui.update { it.copy(turn = v.m, turnDist = v.dist, then = v.then, street = gd.streetAt(along), along = along, leftM = left, leftS = leftTime(gd), snapped = doubleArrayOf(p!!.lat, p.lon), snapBrg = p.bearing.toFloat()) }
        if (left < 15 || left < 40 && l.speed < 1.5) arrive()
    }

    private fun leftTime(gd: Guidance): Double {
        val gr = g ?: return 0.0; val c = Costs(gr, learned); var t = 0.0; val e = gd.route.edges
        for (i in idx until e.size) { val seg = gd.cum[i + 1] - maxOf(gd.cum[i], along); if (seg > 0) t += c.etaEdge(e[i]) * seg / gr.lenM(e[i]).coerceAtLeast(0.1); if (i < e.size - 1) t += c.nodeDelay(e[i], e[i + 1]) }
        return t
    }

    // ---------- Διαδρομή ----------
    fun go(p: Place) {
        if (ui.value.nav) stop()
        ui.update { it.copy(dest = p, plans = emptyList(), sel = 0, msg = "") }
        if (!p.approx) { compute(); return }
        // Μέρος που δεν υπάρχει στον χάρτη: η θέση από τη διεύθυνσή του
        job?.cancel(); ui.update { it.copy(busy = true) }
        job = scope.launch {
            val a = withContext(Dispatchers.IO) { Places.online(app, p.addr).firstOrNull { Geo.dist(it.lat, it.lon, p.lat, p.lon) < 5000 } }
            if (ui.value.dest !== p) return@launch
            ui.update { it.copy(busy = false, dest = if (a != null) p.copy(lat = a.lat, lon = a.lon) else p) }; compute()
        }
    }
    /** Νοσοκομείο χωρίς επιλεγμένη είσοδο: η είσοδος με τη συντομότερη διαδρομή από εδώ, ποτέ μία που δεν χωράει αν υπάρχει άλλη. */
    fun goHospital(h: Place) {
        if (ui.value.nav) stop()
        val all = store.know.entrances(h); val c = all.filter { it.fits != false }.ifEmpty { all }
        fun place(e: Knowledge.Entrance) = Place(h.name, (if (e.addr) "Είσοδος από διεύθυνση: " else "Είσοδος: ") + e.street.ifBlank { "χωρίς όνομα" }, e.lat, e.lon, "hospital")
        if (h.approx && c.all { it.addr } || c.isEmpty()) { go(h); return }
        val l = ui.value.loc; val gr = g; val r = router
        if (c.size == 1 || l == null || gr == null || r == null) { go(place(c[0])); return }
        job?.cancel(); ui.update { it.copy(dest = h, plans = emptyList(), sel = 0, msg = "", busy = true) }
        job = scope.launch {
            val le = learned
            val best = withContext(Dispatchers.Default) { val k = Costs(gr, le, store.avoidTolls)
                c.minByOrNull { r.route(l.latitude, l.longitude, it.lat, it.lon, k, cancel = { !isActive })?.choiceS ?: Double.MAX_VALUE } }
            if (ui.value.dest === h) go(place(best ?: c[0]))
        }
    }
    fun gateHere(h: Place) { val l = ui.value.loc ?: return; saveGate(h, l.latitude, l.longitude, null, false) }
    fun exitOnly(h: Place, e: Knowledge.Entrance) = saveGate(h, e.lat, e.lon, null, true, e.street)
    private fun saveGate(h: Place, la: Double, lo: Double, fits: Boolean?, exit: Boolean, label: String? = null) { scope.launch(Dispatchers.IO) {
        // ίδιο σημείο με γνωστή είσοδο (≤ 60 μ.): η σημείωση πάει σε εκείνη, εκτός αν ήταν μόνο από διεύθυνση
        val n = if (label != null) null else store.know.entrances(h).filter { !it.addr }.minByOrNull { Geo.dist(it.lat, it.lon, la, lo) }?.takeIf { Geo.dist(it.lat, it.lon, la, lo) < 60 }
        val st = label ?: n?.street ?: g?.let { gr -> gr.near(la, lo, 80.0).firstOrNull { gr.name(it.edge).isNotBlank() }?.let { gr.name(it.edge) } } ?: ""
        store.know.gate(h.name, n?.lat ?: la, n?.lon ?: lo, st, fits, exit = exit); relearn() } }
    fun answerExit() { val a = ui.value.ask as? Ask.Gate ?: return; ui.update { it.copy(ask = null) }; saveGate(a.place, a.lat, a.lon, null, true) }

    fun compute() {
        val d = ui.value.dest ?: return; val gr = g ?: return; val r = router ?: return
        val l = ui.value.loc ?: run { ui.update { it.copy(msg = "Περιμένω τη θέση σου (GPS)…") }; return }
        job?.cancel(); ui.update { it.copy(busy = true, msg = "") }
        job = scope.launch {
            val le = learned; val hd = if (l.speed > 2.5) ui.value.bearing.toDouble() else null
            val res = withContext(Dispatchers.Default) {
                val c = Costs(gr, le, store.avoidTolls)
                r.alternatives(l.latitude, l.longitude, d.lat, d.lon, c, heading = hd, cancel = { !isActive }).map { Planner.plan(gr, it, le) }
            }
            ui.update { it.copy(busy = false, plans = res, sel = 0, msg = if (res.isEmpty()) "Δεν βρέθηκε διαδρομή που να χωράει η κλούβα" else "") }
        }
    }
    fun select(i: Int) = ui.update { it.copy(sel = i) }
    fun cancelPlan() { job?.cancel(); ui.update { it.copy(dest = null, plans = emptyList(), busy = false, msg = "") } }

    fun start() {
        val p = ui.value.plans.getOrNull(ui.value.sel) ?: return
        set(p, true); started = System.currentTimeMillis(); startLen = p.route.lenM
        ui.update { it.copy(nav = true) }
        NavService.start(app)
        if (voice.greekMissing) ui.update { it.copy(msg = "Λείπει η ελληνική φωνή από το κινητό") }
        ui.value.loc?.let { track(it, ui.value.bearing, lastFixT + 1000) }
    }
    private fun set(p: Plan, intro: Boolean) {
        val n = Guidance(g!!, p.route); gd = n; ann = Announcer(n, intro); idx = 0; along = 0.0; off = 0; warned = HashSet()
        ui.update { it.copy(plans = listOf(p), sel = 0, along = 0.0, leftM = p.route.lenM, leftS = p.route.etaS, turn = n.maneuvers.first(), turnDist = n.maneuvers.first().at) }
    }

    /** Νέα διαδρομή από εκεί που βρίσκεται. Αν είναι ήδη σε μικρό δρόμο, τα στενά δεν τιμωρούνται (relaxed). */
    fun reroute(say: String = "Νέα διαδρομή") {
        val d = ui.value.dest ?: return; val gr = g ?: return; val r = router ?: return; val l = ui.value.loc ?: return
        job?.cancel(); ui.update { it.copy(busy = true) }
        job = scope.launch {
            val le = learned; val hd = if (l.speed > 1.5) ui.value.bearing.toDouble() else null
            val res = withContext(Dispatchers.Default) {
                val on = gr.near(l.latitude, l.longitude, 30.0).firstOrNull()?.edge
                val c = Costs(gr, le, store.avoidTolls, relaxed = on != null && gr.cls(on) >= 6)
                r.route(l.latitude, l.longitude, d.lat, d.lon, c, heading = hd, noTurnM = l.speed * 4.0, cancel = { !isActive })?.let { Planner.plan(gr, it, le) }
            }
            ui.update { it.copy(busy = false) }
            if (!ui.value.nav) return@launch
            if (res == null) { voice.say("Δεν βρέθηκε άλλη διαδρομή που να χωράει"); ui.update { it.copy(msg = "Δεν βρέθηκε άλλη διαδρομή") }; off = 0; return@launch }
            set(res, false); ui.update { it.copy(msg = "") }; voice.say(say + (if (res.warn != null) ". " + res.warn else ""))
        }
    }

    fun aheadRoads(): List<Pair<Int, String>> {
        val gr = g ?: return emptyList(); val n = gd ?: return emptyList()
        return Planner.ahead(gr, n.route, n.cum, along).map { it to gr.name(it).ifBlank { "Δρόμος χωρίς όνομα" } }
    }
    fun roadHere(): Pair<Int, String>? { val gr = g ?: return null; val l = ui.value.loc ?: return null; val e = gr.near(l.latitude, l.longitude, 40.0).firstOrNull()?.edge ?: return null; return e to gr.name(e).ifBlank { "Δρόμος χωρίς όνομα" } }

    fun block(e: Int) {
        val gr = g ?: return; val m = gr.pointAt(e, 0.5)
        scope.launch {
            withContext(Dispatchers.IO) { store.know.block(m[0], m[1], gr.bearingAt(e, 0.5), gr.name(e)); relearn() }
            if (ui.value.nav) reroute("Εντάξει, βρίσκω άλλον δρόμο") else if (ui.value.dest != null) compute()
        }
    }
    fun answer(yes: Boolean?) {
        val a = ui.value.ask; ui.update { it.copy(ask = null) }
        when (a) {
            is Ask.Road -> if (yes == false) block(a.edge) else if (yes == true) passed(a.edge)
            is Ask.Gate -> if (yes != null) saveGate(a.place, a.lat, a.lon, yes, false)
            null -> {}
        }
    }
    fun mute(v: Boolean) { store.muted = v; voice.muted = v; if (v) voice.silence(); ui.update { it.copy(muted = v) } }

    private fun arrive() {
        val d = ui.value.dest; voice.sayFinal("Φτάσατε" + if (d != null && d.kind.isNotBlank()) ", ${d.name}" else "")
        end(true)
        val l = ui.value.loc
        val h = d?.let { x -> Places.hospitals.firstOrNull { it.name == x.name } }
        if (h != null && l != null) pendingAsk = Ask.Gate(h, l.latitude, l.longitude)
    }
    fun stop() { voice.silence(); end(false) }
    private fun end(ok: Boolean) {
        val d = ui.value.dest; job?.cancel()
        if (d != null && ui.value.nav) store.addTrip(Trip(started, d.name, d.addr, d.lat, d.lon, (startLen / 1000), ((System.currentTimeMillis() - started) / 60000).toInt(), ok))
        gd = null; ann = null
        ui.update { it.copy(nav = false, dest = null, plans = emptyList(), turn = null, then = null, snapped = null, busy = false, msg = "") }
        NavService.stop(app)
    }
    fun clearMsg() = ui.update { it.copy(msg = "") }
}

/** Θέση όσο η εφαρμογή είναι ανοιχτή ή πλοηγεί (και με σβηστή οθόνη). */
class NavService : Service() {
    companion object {
        private const val CH = "nav"
        fun start(c: Context) { try { androidx.core.content.ContextCompat.startForegroundService(c, Intent(c, NavService::class.java)) } catch (e: Exception) { Mlog.e("KGPS", "service", e) } }
        fun stop(c: Context) { c.stopService(Intent(c, NavService::class.java)) }
    }
    private var loc: Loc? = null
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Πλοήγηση", NotificationManager.IMPORTANCE_LOW))
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, CH).setSmallIcon(gr.georgesklap.kgps.R.drawable.ic_nav).setContentTitle("IVECOgps").setContentText("Πλοήγηση σε εξέλιξη").setOngoing(true).setContentIntent(pi).build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        if (!Engine.ui.value.nav) { stopSelf(); return START_NOT_STICKY }
        if (loc == null) loc = Loc(this).also { it.start() }
        return START_NOT_STICKY
    }
    override fun onDestroy() { loc?.stop(); loc = null; super.onDestroy() }
}

class Loc(private val ctx: Context) {
    private val c = LocationServices.getFusedLocationProviderClient(ctx)
    private val cb = object : LocationCallback() { override fun onLocationResult(r: LocationResult) { r.lastLocation?.let { Shared.feed(it) } } }
    @SuppressLint("MissingPermission")
    fun start() { try { c.requestLocationUpdates(LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000).setMinUpdateIntervalMillis(800).build(), cb, Looper.getMainLooper()) } catch (e: SecurityException) { Mlog.w("KGPS", "χωρίς άδεια θέσης") } }
    fun stop() { c.removeLocationUpdates(cb) }
    /** Οθόνη και υπηρεσία ζητούν και οι δύο θέση: κάθε στίγμα μετρά μία φορά. */
    private object Shared { private var t = 0L; fun feed(l: Location) { if (l.elapsedRealtimeNanos - t < 500_000_000L) return; t = l.elapsedRealtimeNanos; Engine.onLocation(l) } }
}

package gr.georgesklap.kgps.data

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Trip(val ts: Long, val name: String, val addr: String, val lat: Double, val lon: Double, val km: Double, val min: Int, val done: Boolean)

/** Ρυθμίσεις, ιστορικό (μένει μόνο στο κινητό) και το αρχείο γνώσης. */
class Store(private val ctx: Context) {
    private val sp = ctx.getSharedPreferences("kgps", Context.MODE_PRIVATE)
    private val dev = sp.getString("dev", null) ?: java.util.UUID.randomUUID().toString().take(8).also { sp.edit().putString("dev", it).apply() }
    val know = Knowledge(File(ctx.filesDir, "knowledge.json"), dev)
    private val hist = File(ctx.filesDir, "history.json")

    var muted: Boolean get() = sp.getBoolean("muted", false); set(v) { sp.edit().putBoolean("muted", v).apply() }
    var avoidTolls: Boolean get() = sp.getBoolean("tolls", false); set(v) { sp.edit().putBoolean("tolls", v).apply() }
    var seenIntro: Boolean get() = sp.getBoolean("intro", false); set(v) { sp.edit().putBoolean("intro", v).apply() }

    /** Βάση διορθωμένη από τον χρήστη. */
    fun base(p: Place): Place { val s = sp.getString("base_${p.name}", null)?.split(',') ?: return p; return p.copy(lat = s[0].toDouble(), lon = s[1].toDouble(), approx = false) }
    fun setBase(p: Place, lat: Double, lon: Double) = sp.edit().putString("base_${p.name}", "$lat,$lon").apply()

    @Synchronized fun trips(): List<Trip> = try { if (!hist.exists()) emptyList() else JSONArray(hist.readText()).let { a -> (0 until a.length()).map { i -> a.getJSONObject(i).let {
        Trip(it.getLong("ts"), it.getString("n"), it.optString("a"), it.getDouble("la"), it.getDouble("lo"), it.getDouble("km"), it.getInt("min"), it.optBoolean("ok")) } } } } catch (_: Exception) { emptyList() }
    @Synchronized private fun write(l: List<Trip>) = hist.writeText(JSONArray().also { a -> l.take(300).forEach { a.put(JSONObject().put("ts", it.ts).put("n", it.name).put("a", it.addr).put("la", it.lat).put("lo", it.lon).put("km", it.km).put("min", it.min).put("ok", it.done)) } }.toString())
    fun addTrip(t: Trip) = write(listOf(t) + trips())
    fun delTrip(ts: Long) = write(trips().filter { it.ts != ts })
    fun clearTrips() = write(emptyList())

    fun exportUri(): Uri {
        val d = File(ctx.cacheDir, "share").apply { mkdirs() }
        val f = File(d, "IVECOgps_dromoi_" + java.text.SimpleDateFormat("yyyy-MM-dd_HHmm", java.util.Locale.US).format(java.util.Date()) + ".json")
        d.listFiles()?.forEach { it.delete() }
        f.writeText(know.json().toString())
        return FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
    }
    fun import(uri: Uri): String = try {
        val t = ctx.contentResolver.openInputStream(uri)!!.use { i -> i.readBytes().also { require(it.size < 20_000_000) { "Πολύ μεγάλο αρχείο" } } }.toString(Charsets.UTF_8)
        val r0 = know.roads.size; val b0 = know.blocks.count { it.on }; val g0 = know.gates.size
        know.merge(JSONObject(t)); know.save()
        "Μπήκαν: ${know.roads.size - r0} δρόμοι, ${know.blocks.count { it.on } - b0} «Δεν χωράει», ${know.gates.size - g0} πύλες"
    } catch (e: Exception) { "Δεν διαβάστηκε: " + (if (e is org.json.JSONException) "δεν είναι αρχείο της εφαρμογής" else e.message) }
}

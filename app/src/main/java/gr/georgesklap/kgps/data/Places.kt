package gr.georgesklap.kgps.data

import android.content.Context
import android.location.Geocoder
import gr.georgesklap.kgps.Geo
import gr.georgesklap.kgps.net.Http
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale

/** addr: από τη διεύθυνση, όχι πραγματική πύλη στον χάρτη. */
data class GateInfo(val lat: Double, val lon: Double, val street: String, val addr: Boolean = false)
data class Place(val name: String, val addr: String, val lat: Double, val lon: Double, val kind: String = "", val approx: Boolean = false, val gates: List<GateInfo> = emptyList())

/** Σταθερά μέρη (νοσοκομεία, βάσεις) και αναζήτηση διευθύνσεων χωρίς κλειδί. Μόνο Αττική. */
object Places {
    const val S = 37.60; const val W = 23.30; const val N = 38.35; const val E = 24.10
    var all: List<Place> = emptyList(); private set
    val hospitals get() = all.filter { it.kind == "hospital" }
    val bases get() = all.filter { it.kind == "base" }

    fun parse(s: String): List<Place> = JSONArray(s).let { a -> (0 until a.length()).map { i ->
        val o = a.getJSONObject(i); val gs = o.getJSONArray("gates")
        Place(o.getString("name"), o.getString("addr"), o.getDouble("lat"), o.getDouble("lon"), o.getString("kind"), o.optBoolean("approx"),
            (0 until gs.length()).map { gs.getJSONObject(it).let { g -> GateInfo(g.getDouble("lat"), g.getDouble("lon"), g.optString("street"), g.optBoolean("addr")) } })
    } }
    fun load(ctx: Context) { if (all.isEmpty()) all = parse(ctx.assets.open("places.json").bufferedReader().readText()) }

    fun norm(s: String): String = Normalizer.normalize(s.lowercase(Locale("el")), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace('ς', 'σ').replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    fun offline(q: String): List<Place> { val w = norm(q).split(' ').filter { it.isNotBlank() }; if (w.isEmpty()) return emptyList()
        return all.filter { p -> val n = norm(p.name + " " + p.addr); w.all { n.contains(it) } } }

    private fun inside(la: Double, lo: Double) = la in S..N && lo in W..E

    /** Πρώτα ο Geocoder του κινητού (δωρεάν, ξέρει αριθμούς), μετά το Photon (OSM). Καλείται εκτός κύριου νήματος. */
    fun online(ctx: Context, q: String): List<Place> {
        val out = ArrayList<Place>()
        try {
            @Suppress("DEPRECATION")
            if (Geocoder.isPresent()) Geocoder(ctx, Locale("el", "GR")).getFromLocationName("$q, Αττική", 6, S, W, N, E)?.forEach { a ->
                val line = a.getAddressLine(0) ?: return@forEach
                if (inside(a.latitude, a.longitude)) out.add(Place(line.removeSuffix(", Ελλάδα").substringBefore(','), line.removeSuffix(", Ελλάδα").substringAfter(", ", ""), a.latitude, a.longitude))
            }
        } catch (e: Exception) { gr.georgesklap.kgps.Mlog.w("KGPS", "geocoder: ${e.javaClass.simpleName}") }
        if (out.size < 3) try {
            val r = Http.get("https://photon.komoot.io/api/?limit=8&bbox=$W,$S,$E,$N&lat=37.98&lon=23.72&q=" + URLEncoder.encode(q, "UTF-8"))
            if (r != null) { val f = JSONObject(r).getJSONArray("features")
                for (i in 0 until f.length()) { val o = f.getJSONObject(i); val p = o.getJSONObject("properties"); val c = o.getJSONObject("geometry").getJSONArray("coordinates")
                    val la = c.getDouble(1); val lo = c.getDouble(0); if (!inside(la, lo)) continue
                    val street = listOf(p.optString("street"), p.optString("housenumber")).filter { it.isNotBlank() }.joinToString(" ")
                    val name = p.optString("name").ifBlank { street }; if (name.isBlank()) continue
                    if (out.none { Geo.dist(it.lat, it.lon, la, lo) < 40 }) out.add(Place(name, listOf(if (street != name) street else "", p.optString("district"), p.optString("city")).filter { it.isNotBlank() }.joinToString(", "), la, lo)) } }
        } catch (_: Exception) {}
        return out
    }
}

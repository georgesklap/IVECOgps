package gr.georgesklap.kgps.ui

import android.graphics.*
import android.os.Bundle
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import gr.georgesklap.kgps.nav.Engine
import gr.georgesklap.kgps.nav.Ui
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.*
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point as GPoint

/** Χάρτης OpenFreeMap (OpenStreetMap, χωρίς κλειδί). Αν δεν φορτώσει, η διαδρομή φαίνεται σε λευκό φόντο. */
private const val STYLE = "https://tiles.openfreemap.org/styles/liberty"
private const val BLANK = """{"version":8,"sources":{},"layers":[{"id":"bg","type":"background","paint":{"background-color":"#EEF0EE"}}]}"""

private fun line(p: List<DoubleArray>): Feature = Feature.fromGeometry(LineString.fromLngLats(p.map { GPoint.fromLngLat(it[1], it[0]) }))
private fun fc(l: List<Feature>) = FeatureCollection.fromFeatures(l)

private fun arrow(): Bitmap { val b = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888); val c = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
    val path = Path().apply { moveTo(60f, 10f); lineTo(100f, 104f); lineTo(60f, 84f); lineTo(20f, 104f); close() }
    p.style = Paint.Style.FILL_AND_STROKE; p.strokeJoin = Paint.Join.ROUND; p.strokeWidth = 14f; p.color = Color.WHITE; c.drawPath(path, p)
    p.strokeWidth = 2f; p.color = Color.parseColor("#1565C0"); c.drawPath(path, p); return b }

@Composable
fun VanMap(ui: Ui, follow: Boolean, onGesture: () -> Unit, onLong: (Double, Double) -> Unit) {
    val ctx = LocalContext.current
    val view = remember { MapLibre.getInstance(ctx); MapView(ctx).apply { onCreate(Bundle()) } }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    val gesture by rememberUpdatedState(onGesture); val long by rememberUpdatedState(onLong)
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> when (e) { Lifecycle.Event.ON_START -> view.onStart(); Lifecycle.Event.ON_RESUME -> view.onResume(); Lifecycle.Event.ON_PAUSE -> view.onPause(); Lifecycle.Event.ON_STOP -> view.onStop(); else -> {} } }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o); view.onStop(); view.onDestroy() }
    }
    fun layers(s: Style) {
        s.addImage("me", arrow())
        for (id in listOf("alt", "route", "block", "dest", "me")) s.addSource(GeoJsonSource(id))
        val round = arrayOf(lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND))
        s.addLayer(LineLayer("alt", "alt").withProperties(lineColor("#8AA4B8"), lineWidth(7f), *round))
        s.addLayer(LineLayer("route-c", "route").withProperties(lineColor("#0D3C78"), lineWidth(13f), *round))
        s.addLayer(LineLayer("route", "route").withProperties(lineColor("#1E78E6"), lineWidth(9f), *round))
        s.addLayer(LineLayer("block", "block").withProperties(lineColor("#D32F2F"), lineWidth(6f), lineOpacity(0.8f), *round))
        s.addLayer(CircleLayer("dest", "dest").withProperties(circleRadius(10f), circleColor("#D32F2F"), circleStrokeColor("#FFFFFF"), circleStrokeWidth(4f)))
        s.addLayer(SymbolLayer("me", "me").withProperties(iconImage("me"), iconSize(0.95f), iconRotate(org.maplibre.android.style.expressions.Expression.get("b")), iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP), iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP), iconAllowOverlap(true), iconIgnorePlacement(true)))
        style = s
    }
    AndroidView({
        view.apply { getMapAsync { m ->
            m.cameraPosition = CameraPosition.Builder().target(LatLng(37.98, 23.68)).zoom(11.0).build()
            m.uiSettings.isCompassEnabled = false; m.uiSettings.isLogoEnabled = false
            m.uiSettings.setAttributionMargins(16, 0, 0, 24)
            m.addOnCameraMoveStartedListener { r -> if (r == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) gesture() }
            m.addOnMapLongClickListener { long(it.latitude, it.longitude); true }
            var tried = false
            view.addOnDidFailLoadingMapListener { if (style == null && !tried) { tried = true; m.setStyle(Style.Builder().fromJson(BLANK)) { layers(it) } } }
            m.setStyle(Style.Builder().fromUri(STYLE)) { layers(it) }
            map = m
        } }
    }, Modifier.fillMaxSize())

    val s = style
    LaunchedEffect(s, ui.plans, ui.sel, ui.nav, if (ui.nav) (ui.along / 5).toInt() else 0) {
        if (s == null) return@LaunchedEffect
        s.getSourceAs<GeoJsonSource>("alt")?.setGeoJson(fc(if (ui.nav) emptyList() else ui.plans.filterIndexed { i, _ -> i != ui.sel }.map { line(it.pts) }))
        val p = ui.plans.getOrNull(ui.sel)
        val pts = p?.pts?.let { if (ui.nav && ui.snapped != null) rest(it, ui.along, ui.snapped) else it }
        s.getSourceAs<GeoJsonSource>("route")?.setGeoJson(fc(if (pts != null && pts.size > 1) listOf(line(pts)) else emptyList()))
    }
    LaunchedEffect(s, ui.dest) { s?.getSourceAs<GeoJsonSource>("dest")?.setGeoJson(fc(ui.dest?.let { listOf(Feature.fromGeometry(GPoint.fromLngLat(it.lon, it.lat))) } ?: emptyList())) }
    LaunchedEffect(s, ui.rev, ui.ready) { val g = Engine.g; if (s != null && g != null) s.getSourceAs<GeoJsonSource>("block")?.setGeoJson(fc(Engine.learned.blocked.map { line(g.shapeOf(it)) })) }
    LaunchedEffect(s, ui.loc, ui.snapped) {
        val l = ui.loc ?: return@LaunchedEffect; if (s == null) return@LaunchedEffect
        val la = ui.snapped?.get(0) ?: l.latitude; val lo = ui.snapped?.get(1) ?: l.longitude; val b = if (ui.snapped != null) ui.snapBrg else ui.bearing
        s.getSourceAs<GeoJsonSource>("me")?.setGeoJson(Feature.fromGeometry(GPoint.fromLngLat(lo, la)).also { it.addNumberProperty("b", b) })
    }
    LaunchedEffect(map, follow, ui.loc, ui.nav) {
        val m = map ?: return@LaunchedEffect; val l = ui.loc ?: return@LaunchedEffect
        if (!follow) return@LaunchedEffect
        val la = ui.snapped?.get(0) ?: l.latitude; val lo = ui.snapped?.get(1) ?: l.longitude
        val h = view.height.toDouble()
        val c = if (ui.nav) CameraPosition.Builder().target(LatLng(la, lo)).zoom(if (l.speed > 18) 15.4 else if (l.speed > 11) 16.2 else 17.0).tilt(48.0).bearing((if (ui.snapped != null) ui.snapBrg else ui.bearing).toDouble()).padding(0.0, h * 0.42, 0.0, 0.0).build()
            else CameraPosition.Builder().target(LatLng(la, lo)).zoom(15.0).tilt(0.0).bearing(0.0).padding(0.0, 0.0, 0.0, 0.0).build()
        m.animateCamera(CameraUpdateFactory.newCameraPosition(c), 950)
    }
    LaunchedEffect(map, ui.plans, ui.nav) {
        val m = map ?: return@LaunchedEffect
        if (ui.nav || ui.plans.isEmpty()) return@LaunchedEffect
        val b = LatLngBounds.Builder(); ui.plans.forEach { p -> p.pts.forEach { b.include(LatLng(it[0], it[1])) } }
        try { m.animateCamera(CameraUpdateFactory.newLatLngBounds(b.build(), 90, 260, 90, (view.height * 0.45).toInt()), 700) } catch (_: Exception) {}
    }
}

/** Το κομμάτι που απομένει μπροστά. */
private fun rest(p: List<DoubleArray>, along: Double, at: DoubleArray): List<DoubleArray> {
    var acc = 0.0
    for (i in 0 until p.size - 1) { acc += gr.georgesklap.kgps.Geo.dist(p[i][0], p[i][1], p[i + 1][0], p[i + 1][1]); if (acc > along) return listOf(at) + p.drop(i + 1) }
    return emptyList()
}

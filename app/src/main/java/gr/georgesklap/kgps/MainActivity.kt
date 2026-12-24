package gr.georgesklap.kgps

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import gr.georgesklap.kgps.data.*
import gr.georgesklap.kgps.nav.*
import gr.georgesklap.kgps.ui.VanMap
import gr.georgesklap.kgps.update.Updater
import kotlinx.coroutines.*

private val Slate = Color(0xFF22343C); private val Amber = Color(0xFFFFB300); private val Red = Color(0xFFC62828); private val Green = Color(0xFF2E7D32); private val Blue = Color(0xFF1565C0)

class MainActivity : ComponentActivity() {
    private var loc: Loc? = null
    override fun onCreate(b: Bundle?) {
        super.onCreate(b); Engine.init(this)
        setContent { MaterialTheme(colorScheme = lightColorScheme(primary = Blue, secondary = Slate, surface = Color.White, background = Color.White, error = Red)) { App(::startLoc) } }
    }
    fun startLoc() { if (loc == null && ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) loc = Loc(this).also { it.start() } }
    override fun onStart() { super.onStart(); startLoc() }
    override fun onStop() { loc?.stop(); loc = null; super.onStop() }
}

private enum class Page { MAP, SEARCH, HOSPITALS, HOSPITAL, HISTORY, SETTINGS, KNOWLEDGE }

@Composable
private fun App(startLoc: () -> Unit) {
    val ui by Engine.ui.collectAsStateWithLifecycle()
    val ctx = androidx.compose.ui.platform.LocalContext.current as ComponentActivity
    var page by remember { mutableStateOf(Page.MAP) }
    var hosp by remember { mutableStateOf<Place?>(null) }
    var follow by remember { mutableStateOf(true) }
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) }
    var intro by remember { mutableStateOf(!Engine.store.seenIntro) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted = it[Manifest.permission.ACCESS_FINE_LOCATION] == true || granted; startLoc() }
    fun request() = ask.launch(listOfNotNull(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null).toTypedArray())
    LaunchedEffect(intro) { if (!intro && !granted) request() }
    LaunchedEffect(Unit) { Updater.check(ctx) }
    LaunchedEffect(ui.nav) { if (ui.nav) { follow = true; ctx.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } else ctx.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    LaunchedEffect(ui.loc == null, ui.dest) { if (ui.loc != null && ui.dest != null && ui.plans.isEmpty() && !ui.busy && !ui.nav) Engine.compute() }
    fun go(p: Place) { follow = false; page = Page.MAP; if (p.kind == "hospital" && p.gates.isNotEmpty()) Engine.goHospital(p) else Engine.go(p) }

    Box(Modifier.fillMaxSize().background(Color.White).safeDrawingPadding()) {
        VanMap(ui, follow, { follow = false }) { la, lo -> if (!ui.nav) go(Place("Σημείο στον χάρτη", "", la, lo)) }
        if (ui.nav) NavOverlay(ui, follow) { follow = true } else HomeOverlay(ui, granted, { page = it }, { follow = true }, ::go, ::request)
        when (page) {
            Page.MAP -> {}
            Page.SEARCH -> SearchPage({ page = Page.MAP }, ::go)
            Page.HOSPITALS -> Sheet("Νοσοκομεία", { page = Page.MAP }) { HospitalList(ui) { hosp = it; page = Page.HOSPITAL } }
            Page.HOSPITAL -> hosp?.let { h -> Sheet(h.name, { page = Page.HOSPITALS }) { HospitalPage(h, ui, ::go) } }
            Page.HISTORY -> Sheet("Ιστορικό", { page = Page.MAP }) { History(::go) }
            Page.SETTINGS -> Sheet("Ρυθμίσεις", { page = Page.MAP }) { Settings(ui) { page = Page.KNOWLEDGE } }
            Page.KNOWLEDGE -> Sheet("Δρόμοι και πύλες", { page = Page.SETTINGS }) { KnowledgePage(ui) }
        }
        ui.ask?.let { AskCard(it) }
    }
    if (intro) AlertDialog({}, { Button({ Engine.store.seenIntro = true; intro = false }) { Text("Κατάλαβα") } }, title = { Text("Πριν ξεκινήσεις") }, text = {
        Text("Η κλούβα υπολογίζεται με ύψος 3,40 μ., γιατί δεν έχει μετρηθεί.\n\nΟ χάρτης δεν ξέρει όλα τα χαμηλά ύψη, ούτε πού έχει παρκαρισμένα. Η πινακίδα στον δρόμο και η κρίση σου μετράνε πάντα περισσότερο από την εφαρμογή.\n\nΌπου δεν χωράς, πάτα «Δεν χωράει».", fontSize = 18.sp) })
}

// ---------- Αρχική ----------
@Composable
private fun BoxScope.HomeOverlay(ui: Ui, granted: Boolean, open: (Page) -> Unit, center: () -> Unit, go: (Place) -> Unit, request: () -> Unit) {
    var bases by remember { mutableStateOf(false) }
    val upd by Updater.available.collectAsStateWithLifecycle(); val st by Updater.status.collectAsStateWithLifecycle(); val scope = rememberCoroutineScope()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(shape = RoundedCornerShape(28.dp), shadowElevation = 6.dp, color = Color.White) {
            Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).fillMaxHeight().clickable { open(Page.SEARCH) }.padding(start = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Search, null, tint = Slate); Spacer(Modifier.width(12.dp)); Text("Πού πάμε;", fontSize = 19.sp, color = Color(0xFF455A64)) }
                IconButton({ open(Page.HISTORY) }) { Icon(Icons.Default.History, "Ιστορικό", tint = Slate) }
                IconButton({ open(Page.SETTINGS) }) { Icon(Icons.Default.Settings, "Ρυθμίσεις", tint = Slate) }
            }
        }
        if (ui.dest == null) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigBtn("Νοσοκομεία", Icons.Default.LocalHospital, Blue, Modifier.weight(1f)) { open(Page.HOSPITALS) }
            BigBtn("Επιστροφή", Icons.Default.Home, Slate, Modifier.weight(1f)) { bases = !bases }
        }
        if (bases && ui.dest == null) Surface(shape = RoundedCornerShape(16.dp), shadowElevation = 6.dp, color = Color.White) { Column { Places.bases.forEach { b -> Item(b.name, b.addr) { bases = false; go(Engine.store.base(b)) } } } }
        if (upd != null) Surface(shape = RoundedCornerShape(16.dp), color = Amber, onClick = { scope.launch { Updater.install(ctx, upd!!) } }) {
            Text("Νέα έκδοση ${upd!!.build}: πάτα για εγκατάσταση" + if (st.isNotBlank() && !st.startsWith("Νέα")) "\n$st" else "", Modifier.fillMaxWidth().padding(14.dp), fontSize = 16.sp, color = Color.Black) }
        if (!granted) Surface(shape = RoundedCornerShape(16.dp), color = Red, onClick = request) { Text("Χρειάζεται άδεια τοποθεσίας: πάτα εδώ", Modifier.fillMaxWidth().padding(14.dp), color = Color.White, fontSize = 17.sp) }
        val m = ui.error.ifBlank { if (!ui.ready) "Φόρτωση χάρτη δρόμων…" else "" }
        if (m.isNotBlank()) Note(m)
    }
    if (ui.dest == null) FloatingActionButton(center, Modifier.align(Alignment.BottomEnd).padding(18.dp), containerColor = Color.White) { Icon(Icons.Default.MyLocation, "Η θέση μου", tint = Blue) }
    else PlanCard(ui)
}
@Composable private fun Note(t: String) = Surface(shape = RoundedCornerShape(14.dp), color = Color.White, shadowElevation = 4.dp) { Text(t, Modifier.fillMaxWidth().padding(14.dp), fontSize = 17.sp) }
@Composable private fun BigBtn(t: String, i: ImageVector, c: Color, m: Modifier = Modifier, on: () -> Unit) = Button(on, m.height(60.dp), shape = RoundedCornerShape(16.dp), colors = ButtonDefaults.buttonColors(containerColor = c), contentPadding = PaddingValues(horizontal = 10.dp)) { Icon(i, null); Spacer(Modifier.width(8.dp)); Text(t, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
@Composable private fun Item(t: String, sub: String = "", end: @Composable (() -> Unit)? = null, on: () -> Unit) = Column { Row(Modifier.fillMaxWidth().clickable(onClick = on).heightIn(min = 60.dp).padding(horizontal = 18.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) { Text(t, fontSize = 18.sp, fontWeight = FontWeight.Medium); if (sub.isNotBlank()) Text(sub, fontSize = 15.sp, color = Color(0xFF546E7A)) }; end?.invoke() }; HorizontalDivider(color = Color(0xFFE6EAEC)) }

@Composable
private fun BoxScope.PlanCard(ui: Ui) {
    val d = ui.dest ?: return
    var tolls by remember { mutableStateOf(Engine.store.avoidTolls) }
    BackHandler { Engine.cancelPlan() }
    Surface(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp), shadowElevation = 12.dp, color = Color.White) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(d.name, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis); if (d.addr.isNotBlank()) Text(d.addr, fontSize = 15.sp, color = Color(0xFF546E7A)) }
                IconButton({ Engine.cancelPlan() }) { Icon(Icons.Default.Close, "Κλείσιμο") } }
            if (d.approx) Text("Η θέση είναι κατά προσέγγιση. Έλεγξέ την στον χάρτη.", color = Red, fontSize = 15.sp)
            if (ui.busy) Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(26.dp)); Spacer(Modifier.width(12.dp)); Text("Βρίσκω δρόμους που χωράει η κλούβα…", fontSize = 17.sp) }
            if (ui.msg.isNotBlank()) Text(ui.msg, fontSize = 17.sp)
            ui.plans.forEachIndexed { i, p ->
                val on = i == ui.sel
                Surface(onClick = { Engine.select(i) }, shape = RoundedCornerShape(14.dp), color = if (on) Color(0xFFE3EEFB) else Color(0xFFF4F6F7), border = if (on) BorderStroke(2.dp, Blue) else null) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Row { Text(fmtDuration(p.route.etaS.toLong()), fontSize = 20.sp, fontWeight = FontWeight.Bold); Spacer(Modifier.width(10.dp)); Text(fmtKm(p.route.lenM), fontSize = 18.sp, modifier = Modifier.weight(1f)); if (p.tolls) Text("διόδια", fontSize = 15.sp) }
                        if (p.via.isNotBlank()) Text(p.via, fontSize = 15.sp, color = Color(0xFF455A64), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (p.narrowM >= 50) Text("Μικροί δρόμοι ${fmtKm(p.narrowM)}" + if (p.testedM >= 50) ", δοκιμασμένοι ${fmtKm(p.testedM)}" else "", fontSize = 15.sp, color = Color(0xFF455A64))
                        p.warn?.let { Text(it, fontSize = 16.sp, color = Red, fontWeight = FontWeight.SemiBold) } } } }
            Row(verticalAlignment = Alignment.CenterVertically) { Text("Χωρίς διόδια", Modifier.weight(1f), fontSize = 16.sp); Switch(tolls, { tolls = it; Engine.store.avoidTolls = it; Engine.compute() }) }
            Button({ Engine.start() }, Modifier.fillMaxWidth().height(60.dp), enabled = ui.plans.isNotEmpty() && !ui.busy, shape = RoundedCornerShape(16.dp)) { Icon(Icons.Default.Navigation, null); Spacer(Modifier.width(8.dp)); Text("Ξεκίνα", fontSize = 21.sp, fontWeight = FontWeight.Bold) }
        } }
}

// ---------- Πλοήγηση ----------
@Composable private fun TurnIcon(t: Turn, m: Modifier) {
    val (i, r) = when (t) {
        Turn.LEFT -> Icons.AutoMirrored.Filled.ArrowBack.let { Icons.Default.TurnLeft to 0f }; Turn.RIGHT -> Icons.Default.TurnRight to 0f
        Turn.SHARP_LEFT -> Icons.Default.TurnSharpLeft to 0f; Turn.SHARP_RIGHT -> Icons.Default.TurnSharpRight to 0f
        Turn.SLIGHT_LEFT, Turn.KEEP_LEFT -> Icons.Default.TurnSlightLeft to 0f; Turn.SLIGHT_RIGHT, Turn.KEEP_RIGHT -> Icons.Default.TurnSlightRight to 0f
        Turn.UTURN -> Icons.Default.UTurnLeft to 0f; Turn.ROUNDABOUT -> Icons.Default.RoundaboutRight to 0f; Turn.ARRIVE -> Icons.Default.Flag to 0f }
    Icon(i, Phrases.short(t), m.rotate(r), tint = Color.White)
}
@Composable
private fun BoxScope.NavOverlay(ui: Ui, follow: Boolean, center: () -> Unit) {
    var blocks by remember { mutableStateOf<List<Pair<Int, String>>?>(null) }
    var stop by remember { mutableStateOf(false) }
    BackHandler { stop = true }
    val t = ui.turn
    if (t != null) Surface(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(10.dp), shape = RoundedCornerShape(20.dp), color = Slate, shadowElevation = 8.dp) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TurnIcon(t.turn, Modifier.size(76.dp)); Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) { Text(fmtTurn(ui.turnDist), fontSize = 38.sp, color = Color.White, fontWeight = FontWeight.Bold)
                    val n = if (t.turn == Turn.ARRIVE) ui.dest?.name ?: "" else t.street.ifBlank { t.toward.ifBlank { Phrases.short(t.turn) } }
                    Text(n, fontSize = 21.sp, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis) } }
            Lanes.forTurn(t.turnLanes, t.turn)?.takeIf { ui.turnDist < 500 }?.let { (ls, pref) -> Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) { ls.forEach { l -> Text(when (l.shown(pref)) { Lanes.Dir.LEFT, Lanes.Dir.SHARP_LEFT -> "←"; Lanes.Dir.SLIGHT_LEFT -> "↖"; Lanes.Dir.RIGHT, Lanes.Dir.SHARP_RIGHT -> "→"; Lanes.Dir.SLIGHT_RIGHT -> "↗"; Lanes.Dir.UTURN -> "↶"; else -> "↑" }, fontSize = 28.sp, fontWeight = FontWeight.Bold, color = if (l.ok) Amber else Color(0xFF78909C)) } } }
            ui.then?.takeIf { it.turn != Turn.ARRIVE }?.let { Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) { Text("Μετά ", color = Color(0xFFCFD8DC), fontSize = 17.sp); TurnIcon(it.turn, Modifier.size(24.dp)); Text(" " + it.street, color = Color(0xFFCFD8DC), fontSize = 17.sp, maxLines = 1) } }
        } }
    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.Bottom) {
            val kmh = ((ui.loc?.speed ?: 0f) * 3.6f).toInt()
            Surface(shape = RoundedCornerShape(16.dp), color = Color.White, shadowElevation = 6.dp) { Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) { Text("$kmh", fontSize = 28.sp, fontWeight = FontWeight.Bold); Text("χλμ/ώ", fontSize = 13.sp) } }
            Spacer(Modifier.weight(1f))
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.End) {
                if (!follow) FloatingActionButton(center, containerColor = Color.White) { Icon(Icons.Default.Navigation, "Κέντρο", tint = Blue) }
                FloatingActionButton({ Engine.mute(!ui.muted) }, containerColor = if (ui.muted) Amber else Color.White) { Icon(if (ui.muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp, if (ui.muted) "Άνοιγμα φωνής" else "Σίγαση", tint = Slate) }
                Button({ blocks = Engine.aheadRoads() }, Modifier.height(66.dp), shape = RoundedCornerShape(18.dp), colors = ButtonDefaults.buttonColors(containerColor = Red)) { Icon(Icons.Default.Block, null); Spacer(Modifier.width(8.dp)); Text("Δεν χωράει", fontSize = 20.sp, fontWeight = FontWeight.Bold) }
            } }
        Surface(Modifier.fillMaxWidth(), color = Color.White, shadowElevation = 10.dp, shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)) {
            Row(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(fmtDuration(ui.leftS.toLong()) + "  ·  " + fmtKm(ui.leftM), fontSize = 23.sp, fontWeight = FontWeight.Bold, color = Green)
                    Text(if (ui.busy) "Νέα διαδρομή…" else ui.msg.ifBlank { "Άφιξη " + java.text.SimpleDateFormat("HH:mm", java.util.Locale("el")).format(java.util.Date(System.currentTimeMillis() + (ui.leftS * 1000).toLong())) }, fontSize = 17.sp) }
                OutlinedButton({ stop = true }, Modifier.height(54.dp)) { Text("Τέλος", fontSize = 18.sp) } } }
    }
    blocks?.let { l -> AlertDialog({ blocks = null }, {}, dismissButton = { TextButton({ blocks = null }) { Text("Άκυρο", fontSize = 18.sp) } }, title = { Text("Πού δεν χωράει;") }, text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (l.isEmpty()) Text("Δεν βρέθηκε δρόμος μπροστά")
        l.forEachIndexed { i, (e, n) -> Button({ blocks = null; Engine.block(e) }, Modifier.fillMaxWidth().heightIn(min = 64.dp), shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = if (i == 0) Slate else Red)) { Text((if (i == 0) "Εδώ που είμαι: " else "Πιο κάτω: ") + n, fontSize = 18.sp) } } } }) }
    if (stop) AlertDialog({ stop = false }, { Button({ stop = false; Engine.stop() }) { Text("Ναι, τέλος", fontSize = 18.sp) } }, dismissButton = { TextButton({ stop = false }) { Text("Συνέχισε", fontSize = 18.sp) } }, title = { Text("Τέλος πλοήγησης;") })
}
private fun fmtTurn(m: Double) = when { m < 15 -> "Τώρα"; m < 1000 -> "${(m / 10).toInt() * 10} μ."; else -> fmtKm(m) }

@Composable
private fun BoxScope.AskCard(a: Ask) = Surface(Modifier.align(Alignment.Center).padding(18.dp), shape = RoundedCornerShape(22.dp), color = Color.White, shadowElevation = 16.dp) { Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
    when (a) { is Ask.Road -> { Text("Χώραγε η κλούβα;", fontSize = 24.sp, fontWeight = FontWeight.Bold); Text(a.name.ifBlank { "Ο δρόμος που μόλις πέρασες" }, fontSize = 19.sp) }
        is Ask.Gate -> { Text("Χωράει η κλούβα σε αυτή την είσοδο;", fontSize = 24.sp, fontWeight = FontWeight.Bold); Text(a.place.name, fontSize = 19.sp) } }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Button({ Engine.answer(true) }, Modifier.weight(1f).height(64.dp), colors = ButtonDefaults.buttonColors(containerColor = Green)) { Text("Χωράει", fontSize = 19.sp) }
        Button({ Engine.answer(false) }, Modifier.weight(1f).height(64.dp), colors = ButtonDefaults.buttonColors(containerColor = Red)) { Text("Δεν χωράει", fontSize = 19.sp) } }
    if (a is Ask.Gate) OutlinedButton({ Engine.answerExit() }, Modifier.fillMaxWidth().height(54.dp)) { Text("Είναι μόνο έξοδος", fontSize = 18.sp) }
    TextButton({ Engine.answer(null) }, Modifier.fillMaxWidth()) { Text("Δεν ξέρω", fontSize = 18.sp) } } }

// ---------- Σελίδες ----------
@Composable
private fun Sheet(title: String, back: () -> Unit, body: @Composable () -> Unit) { BackHandler(onBack = back); Surface(Modifier.fillMaxSize(), color = Color.White) { Column { Row(Modifier.fillMaxWidth().background(Slate).padding(6.dp), verticalAlignment = Alignment.CenterVertically) { IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Πίσω", tint = Color.White) }; Text(title, fontSize = 21.sp, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) }; body() } } }

@Composable
private fun SearchPage(back: () -> Unit, go: (Place) -> Unit) = Sheet("Προορισμός", back) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var q by remember { mutableStateOf("") }; var res by remember { mutableStateOf(emptyList<Place>()) }; var busy by remember { mutableStateOf(false) }
    val fr = remember { FocusRequester() }; LaunchedEffect(Unit) { fr.requestFocus() }
    LaunchedEffect(q) { res = emptyList(); busy = false; if (q.trim().length >= 3) { delay(600); busy = true; res = withContext(Dispatchers.IO) { Places.online(ctx, q.trim()) }; busy = false } }
    Column {
        OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(12.dp).focusRequester(fr), placeholder = { Text("Διεύθυνση ή όνομα, π.χ. Ηρακλείου 11 Νέα Σμύρνη") }, singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), textStyle = LocalTextStyle.current.copy(fontSize = 19.sp),
            trailingIcon = { if (q.isNotEmpty()) IconButton({ q = "" }) { Icon(Icons.Default.Close, "Καθάρισμα") } })
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        val local = remember(q) { if (q.isBlank()) emptyList() else Places.offline(q) }
        val recent = remember { Engine.store.trips().distinctBy { it.name + it.addr }.take(8) }
        LazyColumn { if (q.isBlank()) items(recent) { Item(it.name, it.addr) { go(Place(it.name, it.addr, it.lat, it.lon)) } }
            items(local) { p -> Item(p.name, p.addr) { go(if (p.kind == "base") Engine.store.base(p) else p) } }
            items(res) { p -> Item(p.name, p.addr) { go(p) } }
            if (!busy && q.trim().length >= 3 && local.isEmpty() && res.isEmpty()) item { Text("Δεν βρέθηκε κάτι στην Αττική. Έλεγξε τη γραφή ή το ίντερνετ, ή κράτα πατημένο το σημείο στον χάρτη.", Modifier.padding(18.dp), fontSize = 17.sp) } }
    }
}

@Composable
private fun HospitalList(ui: Ui, open: (Place) -> Unit) { var q by remember { mutableStateOf("") }
    val l = ui.loc; val h = Places.hospitals.filter { Places.norm(it.name + " " + it.addr).contains(Places.norm(q)) }.let { a -> if (l == null) a else a.sortedBy { Geo.dist(it.lat, it.lon, l.latitude, l.longitude) } }
    Column { OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(12.dp), placeholder = { Text("Φίλτρο ονόματος") }, singleLine = true)
        LazyColumn { items(h) { p -> Item(p.name, p.addr + if (l != null) "  ·  " + fmtKm(Geo.dist(p.lat, p.lon, l.latitude, l.longitude)) else "") { open(p) } } } } }

@Composable
private fun HospitalPage(h: Place, ui: Ui, go: (Place) -> Unit) {
    val list = remember(h, ui.rev) { Engine.store.know.entrances(h) }
    var exit by remember { mutableStateOf<Knowledge.Entrance?>(null) }; var here by remember { mutableStateOf(false) }; var saved by remember { mutableStateOf(false) }
    val away = ui.loc?.let { Geo.dist(it.latitude, it.longitude, h.lat, h.lon) }
    LazyColumn {
        item { Text(h.addr, Modifier.padding(18.dp), fontSize = 18.sp) }
        item { Button({ go(h) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(58.dp)) { Text("Πήγαινε στο νοσοκομείο", fontSize = 19.sp) } }
        item { Text(if (list.size > 1) "Ή διάλεξε είσοδο:" else "Είσοδος:", Modifier.padding(18.dp), fontSize = 18.sp, fontWeight = FontWeight.SemiBold) }
        items(list) { e -> Item(e.street.ifBlank { "Είσοδος χωρίς όνομα δρόμου" }, (if (e.addr) "Από διεύθυνση, δεν έχει επιβεβαιωθεί" else when (e.fits) { true -> "Χωράει"; false -> "Δεν χωράει"; null -> "Δεν ξέρουμε αν χωράει" }),
            end = { Row(verticalAlignment = Alignment.CenterVertically) { if (e.fits != null) Icon(if (e.fits) Icons.Default.CheckCircle else Icons.Default.Block, null, tint = if (e.fits) Green else Red); if (!e.addr) TextButton({ exit = e }) { Text("Μόνο έξοδος", fontSize = 15.sp, color = Red) } } }) {
            go(Place(h.name, (if (e.addr) "Είσοδος από διεύθυνση: " else "Είσοδος: ") + e.street, e.lat, e.lon, "hospital", approx = false)) } }
        item { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ here = true }, Modifier.fillMaxWidth().height(58.dp), enabled = away != null && away < 3000) { Icon(Icons.Default.AddLocationAlt, null); Spacer(Modifier.width(8.dp)); Text("Εδώ είναι η είσοδος", fontSize = 18.sp) }
            Text(if (saved) "Αποθηκεύτηκε." else "Πάτα το όταν είσαι μπροστά στην είσοδο.", fontSize = 16.sp, color = Color(0xFF455A64)) } }
    }
    exit?.let { e -> AlertDialog({ exit = null }, { Button({ Engine.exitOnly(h, e); exit = null }, colors = ButtonDefaults.buttonColors(containerColor = Red)) { Text("Ναι, μόνο έξοδος") } }, dismissButton = { TextButton({ exit = null }) { Text("Άκυρο") } },
        title = { Text(e.street.ifBlank { "Είσοδος" }) }, text = { Text("Δεν θα ξαναφανεί στις επιλογές. Την επαναφέρεις από Ρυθμίσεις, Δρόμοι και πύλες.") }) }
    if (here) AlertDialog({ here = false }, { Button({ Engine.gateHere(h); here = false; saved = true }) { Text("Ναι, εδώ") } }, dismissButton = { TextButton({ here = false }) { Text("Άκυρο") } }, title = { Text("Είσαι μπροστά στην είσοδο;") }, text = { Text(h.name) })
}

@Composable
private fun History(go: (Place) -> Unit) { var l by remember { mutableStateOf(Engine.store.trips()) }; var ask by remember { mutableStateOf(false) }
    val f = remember { java.text.SimpleDateFormat("EEE d/M HH:mm", java.util.Locale("el")) }
    LazyColumn { if (l.isEmpty()) item { Text("Καμία διαδρομή ακόμα.", Modifier.padding(18.dp), fontSize = 18.sp) }
        items(l) { t -> Item(t.name, "${f.format(java.util.Date(t.ts))}  ·  ${fmtKm(t.km * 1000)}  ·  ${t.min} λεπ." + if (t.done) "" else "  ·  διακόπηκε", end = { IconButton({ Engine.store.delTrip(t.ts); l = Engine.store.trips() }) { Icon(Icons.Default.Delete, "Διαγραφή", tint = Color.Gray) } }) { go(Place(t.name, t.addr, t.lat, t.lon)) } }
        if (l.isNotEmpty()) item { TextButton({ ask = true }, Modifier.padding(12.dp)) { Text("Διαγραφή όλων", fontSize = 17.sp, color = Red) } } }
    if (ask) AlertDialog({ ask = false }, { Button({ Engine.store.clearTrips(); l = emptyList(); ask = false }) { Text("Διαγραφή") } }, dismissButton = { TextButton({ ask = false }) { Text("Άκυρο") } }, title = { Text("Να σβηστεί όλο το ιστορικό;") }) }

@Composable
private fun Settings(ui: Ui, know: () -> Unit) { val ctx = androidx.compose.ui.platform.LocalContext.current; val scope = rememberCoroutineScope()
    val st by Updater.status.collectAsStateWithLifecycle(); val up by Updater.available.collectAsStateWithLifecycle(); var saved by remember { mutableStateOf("") }; var tolls by remember { mutableStateOf(Engine.store.avoidTolls) }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Item("Δρόμοι και πύλες", "Τι έχει μάθει η εφαρμογή, αποστολή και εισαγωγή αρχείου", on = know)
        Item("Φωνητικές οδηγίες", if (ui.muted) "Κλειστές" else "Ανοιχτές", end = { Switch(!ui.muted, { Engine.mute(!it) }) }) { Engine.mute(!ui.muted) }
        Item("Αποφυγή διοδίων", if (tolls) "Ναι" else "Όχι, η Αττική Οδός χρησιμοποιείται κανονικά", end = { Switch(tolls, { tolls = it; Engine.store.avoidTolls = it }) }) { tolls = !tolls; Engine.store.avoidTolls = tolls }
        Text("Η κλούβα", Modifier.padding(18.dp, 18.dp, 18.dp, 4.dp), fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Text("Μήκος 7,30 μ.  ·  Πλάτος 2,10 μ. (2,50 με καθρέφτες)\nΎψος υπολογισμού 3,40 μ.  ·  Βάρος 7,2 τόνοι", Modifier.padding(horizontal = 18.dp), fontSize = 17.sp)
        Text("Βάσεις", Modifier.padding(18.dp, 18.dp, 18.dp, 4.dp), fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Text("Αν μια βάση δείχνει λάθος σημείο, στάσου στην είσοδό της και πάτα την.", Modifier.padding(horizontal = 18.dp), fontSize = 16.sp)
        Places.bases.forEach { b -> Item(b.name, if (saved == b.name) "Αποθηκεύτηκε εδώ που βρίσκεσαι" else b.addr, end = { Text("Ορισμός εδώ", color = Blue, fontSize = 16.sp) }) { ui.loc?.let { Engine.store.setBase(b, it.latitude, it.longitude); saved = b.name } } }
        Item("Έκδοση ${BuildConfig.VERSION_NAME}", st.ifBlank { "Πάτα για έλεγχο νέας έκδοσης" }) { scope.launch { val a = up ?: Updater.check(ctx, true); if (a != null) Updater.install(ctx, a) } }
        val g = Engine.g; if (g != null) Text("Χάρτης δρόμων ${java.text.SimpleDateFormat("d/M/yyyy", java.util.Locale("el")).format(java.util.Date(g.builtMs))}  ·  © OpenStreetMap contributors, OpenFreeMap", Modifier.padding(18.dp), fontSize = 14.sp, color = Color(0xFF546E7A))
    } }

@Composable
private fun KnowledgePage(ui: Ui) { val ctx = androidx.compose.ui.platform.LocalContext.current; val scope = rememberCoroutineScope(); val k = Engine.store.know; var msg by remember { mutableStateOf("") }; var here by remember { mutableStateOf<Pair<Int, String>?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { us -> if (us.isNotEmpty()) scope.launch { msg = withContext(Dispatchers.IO) { us.joinToString("\n") { Engine.store.import(it) } }; Engine.knowledgeChanged() } }
    val bl = remember(ui.rev) { k.blocks.filter { it.on }.sortedByDescending { it.ts } }; val roads = remember(ui.rev) { k.roads.toList() }; val gates = remember(ui.rev) { k.gates.toList() }
    LazyColumn {
        item { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Δοκιμασμένοι δρόμοι: ${roads.count { it.total >= 2 }}  ·  Με ένα πέρασμα: ${roads.count { it.total == 1 }}\nΠύλες: ${gates.size}  ·  «Δεν χωράει»: ${bl.size}", fontSize = 18.sp)
            Button({ ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM, Engine.store.exportUri()).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Αποστολή αρχείου")) }, Modifier.fillMaxWidth().height(56.dp)) { Text("Αποστολή των δικών μου", fontSize = 18.sp) }
            OutlinedButton({ pick.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth().height(56.dp)) { Text("Εισαγωγή αρχείων", fontSize = 18.sp) }
            Text("Ο υπεύθυνος εισάγει τα αρχεία όλων, σβήνει όσα «Δεν χωράει» είναι λάθος, και στέλνει το δικό του αρχείο σε όλους. Το αρχείο έχει μόνο δρόμους και πύλες, όχι το ιστορικό.", fontSize = 16.sp, color = Color(0xFF455A64))
            if (msg.isNotBlank()) Text(msg, fontSize = 17.sp, color = Blue)
            Button({ here = Engine.roadHere() }, Modifier.fillMaxWidth().height(56.dp), colors = ButtonDefaults.buttonColors(containerColor = Red)) { Text("Δεν χωράει ο δρόμος που είμαι", fontSize = 18.sp) } } }
        items(bl) { b -> Item(b.name.ifBlank { "Δρόμος χωρίς όνομα" }, "Δεν χωράει", end = { TextButton({ scope.launch { withContext(Dispatchers.IO) { k.block(b.lat, b.lon, b.brg, b.name, false) }; Engine.knowledgeChanged() } }) { Text("Σβήσε", fontSize = 17.sp, color = Red) } }) { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:${b.lat},${b.lon}?q=${b.lat},${b.lon}"))) } }
        items(gates.filter { it.exit }) { x -> Item(x.place, "Μόνο έξοδος" + if (x.label.isNotBlank()) ": ${x.label}" else "", end = { TextButton({ scope.launch { withContext(Dispatchers.IO) { k.gate(x.place, x.lat, x.lon, x.label, null) }; Engine.knowledgeChanged() } }) { Text("Επαναφορά", fontSize = 17.sp) } }) {} }
    }
    here?.let { (e, n) -> AlertDialog({ here = null }, { Button({ Engine.block(e); here = null }, colors = ButtonDefaults.buttonColors(containerColor = Red)) { Text("Δεν χωράει") } }, dismissButton = { TextButton({ here = null }) { Text("Άκυρο") } }, title = { Text(n) }, text = { Text("Η εφαρμογή δεν θα ξαναπεράσει από αυτό το κομμάτι, σε καμία κατεύθυνση.") }) }
}

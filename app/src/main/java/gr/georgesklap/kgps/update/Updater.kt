package gr.georgesklap.kgps.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import gr.georgesklap.kgps.BuildConfig
import gr.georgesklap.kgps.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File

/**
 * Αυτόματη ενημέρωση από τα Releases του δημόσιου αποθετηρίου (χωρίς κλειδί).
 * Η νέα έκδοση εγκαθίσταται πάνω στην παλιά με την ίδια υπογραφή: καταγραφές, εκμάθηση, αγαπημένα και ρυθμίσεις μένουν.
 * Βάση: Updater του Streetwolf (MIT, © 2026 Mind-osc).
 */
object Updater {
    private val REPO = BuildConfig.REPO
    data class Available(val build: Int, val assetUrl: String, val size: Long, val sha256: String? = null)

    val available = MutableStateFlow<Available?>(null)
    val status = MutableStateFlow("")

    /** Ακριβώς «IVECOgps-<build>.apk»· αλλιώς μόνο αν υπάρχει ένα και μοναδικό .apk (όχι τυχαίο αρχείο). */
    fun pickAsset(names: List<String>, build: Int): String? =
        names.firstOrNull { it == "IVECOgps-$build.apk" } ?: names.filter { it.endsWith(".apk") }.singleOrNull()

    /** Το πεδίο digest του GitHub: «sha256:<64 hex>». */
    fun sha256Of(digest: String?): String? =
        digest?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.lowercase()?.takeIf { it.length == 64 && it.all { c -> c in "0123456789abcdef" } }

    fun sha256File(f: File): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(64 * 1024); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Έλεγχος του APK πριν την εγκατάσταση: ίδιο πακέτο, ίδια υπογραφή με την εγκατεστημένη εφαρμογή,
     * νεότερη έκδοση (versionCode = build της έκδοσης). Επιστρέφει μήνυμα σφάλματος ή null αν είναι έγκυρο.
     */
    fun verifyApk(ctx: Context, f: File, a: Available): String? {
        if (a.sha256 != null && sha256File(f) != a.sha256) return "Το αρχείο δεν ταιριάζει με το αποτύπωμα SHA-256 της έκδοσης"
        val pm = ctx.packageManager
        val flag = android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
        val info = pm.getPackageArchiveInfo(f.path, flag) ?: return "Μη αναγνώσιμο APK"
        if (info.packageName != ctx.packageName) return "Λάθος πακέτο (${info.packageName})"
        val vc = info.longVersionCode
        if (vc <= BuildConfig.VERSION_CODE) return "Η έκδοση $vc δεν είναι νεότερη από την εγκατεστημένη (${BuildConfig.VERSION_CODE})"
        if (vc != a.build.toLong()) return "Ασυμφωνία έκδοσης (APK $vc, έκδοση ${a.build})"
        val mine = pm.getPackageInfo(ctx.packageName, flag)
        // Αν το Android δεν δίνει υπογραφή αρχείου (σπάνιο), ο έλεγχος υπογραφής γίνεται έτσι κι αλλιώς από το ίδιο το Android στην ενημέρωση.
        fun certs(i: android.content.pm.PackageInfo) = i.signingInfo?.apkContentsSigners?.map { sha256Bytes(it.toByteArray()) }?.toSet() ?: emptySet()
        val c1 = certs(info); val c0 = certs(mine)
        if (c1.isNotEmpty() && c1 != c0) return "Διαφορετική υπογραφή από την εγκατεστημένη εφαρμογή"
        return null
    }
    private fun sha256Bytes(b: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun get(url: String, accept: String = "application/vnd.github+json"): okhttp3.Response =
        Http.client.newCall(
            Request.Builder().url(url)
                .header("Accept", accept)
                .header("X-GitHub-Api-Version", "2022-11-28").build()
        ).execute()

    /** Έλεγχος κατά το άνοιγμα (το πολύ μία φορά την ώρα, ή αμέσως με force). */
    suspend fun check(ctx: Context, force: Boolean = false): Available? = withContext(Dispatchers.IO) {
        val sp = ctx.getSharedPreferences("update", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!force && now - sp.getLong("checked", 0) < 3600_000L) return@withContext available.value
        try {
            val body = get("https://api.github.com/repos/$REPO/releases/latest").use { if (it.isSuccessful) it.body?.string() else null }
                ?: run { status.value = "Αποτυχία ελέγχου"; return@withContext null }
            sp.edit().putLong("checked", now).apply()
            val o = JSONObject(body)
            val build = o.optString("tag_name").substringAfterLast('-').toIntOrNull() ?: return@withContext null
            val assets = o.optJSONArray("assets") ?: return@withContext null
            val list = (0 until assets.length()).map { assets.getJSONObject(it) }
            val x = pickAsset(list.map { it.optString("name") }, build)?.let { n -> list.first { it.optString("name") == n } }
            val a = x?.let { Available(build, it.optString("browser_download_url"), it.optLong("size"), sha256Of(it.optString("digest"))) }
            val res = if (a != null && a.build > BuildConfig.VERSION_CODE) a else null
            available.value = res
            status.value = if (res != null) "Νέα έκδοση ${res.build}" else "Έχετε την τελευταία έκδοση (${BuildConfig.VERSION_CODE})"
            res
        } catch (e: Exception) { status.value = "Αποτυχία ελέγχου"; null }
    }

    /** true όσο γίνεται λήψη/εγκατάσταση (για να φαίνεται η πρόοδος). */
    val busy = MutableStateFlow(false)
    /** Αν λείπει η άδεια, η εγκατάσταση συνεχίζει μόλις επιστρέψεις στην εφαρμογή. */
    @Volatile var pending: Available? = null

    /**
     * Λήψη με ποσοστό και εγκατάσταση με το PackageInstaller του Android (ο τρόπος που προτείνεται από
     * το Android 10 και μετά, και δουλεύει και σε ColorOS/realme). Ελέγχει πρώτα την άδεια
     * «Εγκατάσταση άγνωστων εφαρμογών» για το IVECOgps και, αν λείπει, ανοίγει τη σωστή οθόνη ρυθμίσεων.
     */
    suspend fun install(ctx: Context, a: Available) {
        val app = ctx.applicationContext
        if (!app.packageManager.canRequestPackageInstalls()) {
            pending = a
            status.value = "Χρειάζεται άδεια: «Να επιτρέπεται από αυτή την πηγή» για το IVECOgps. Μετά γύρνα πίσω στην εφαρμογή."
            try {
                ctx.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + app.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) { status.value = "Δεν άνοιξαν οι ρυθμίσεις άδειας: ${e.message}" }
            return
        }
        pending = null
        busy.value = true
        savePending(app, a)
        try {
            val f = withContext(Dispatchers.IO) { download(app, a) } ?: return
            status.value = "Έλεγχος αρχείου…"
            val bad = withContext(Dispatchers.IO) { verifyApk(app, f, a) }
            if (bad != null) {
                f.delete()
                status.value = "Η ενημέρωση απορρίφθηκε: $bad. Η εγκατεστημένη εφαρμογή δεν άλλαξε."
                busy.value = false
                return
            }
            status.value = "Εγκατάσταση… (θα εμφανιστεί παράθυρο επιβεβαίωσης του Android)"
            withContext(Dispatchers.IO) { commit(app, f) }
        } catch (e: Exception) {
            status.value = "Σφάλμα εγκατάστασης: ${e.javaClass.simpleName} ${e.message ?: ""}"
            busy.value = false
        }
    }

    /** Συνέχεια μετά την επιστροφή από τις ρυθμίσεις άδειας. */
    suspend fun resumeIfPending(ctx: Context) {
        // Επιστροφή από το παράθυρο του Android χωρίς αποτέλεσμα (π.χ. «Πίσω»): όχι μόνιμο «Εγκατάσταση…»
        if (busy.value && pending == null) {
            kotlinx.coroutines.delay(2500)
            val live = try { ctx.packageManager.packageInstaller.mySessions.isNotEmpty() } catch (_: Exception) { true }
            if (busy.value && !live && !status.value.startsWith("Λήψη") && !status.value.startsWith("Έλεγχος")) {
                busy.value = false
                status.value = "Η ενημέρωση δεν ολοκληρώθηκε. Μπορείς να ξαναδοκιμάσεις."
            }
        }
        val a = pending ?: return
        if (ctx.packageManager.canRequestPackageInstalls()) install(ctx, a)
        else status.value = "Η άδεια εγκατάστασης δεν δόθηκε. Η ενημέρωση ακυρώθηκε."
    }

    /**
     * Λήψη με συνέχεια μετά από διακοπή (HTTP Range): το μισό αρχείο κρατιέται ως .part και η λήψη συνεχίζει από εκεί.
     * Στο τέλος έλεγχος μεγέθους και SHA-256· αλλιώς διαγραφή και νέα λήψη.
     */
    private fun download(ctx: Context, a: Available): File? {
        val dir = File(ctx.cacheDir, "update").apply { mkdirs() }
        val f = File(dir, "IVECOgps-${a.build}.apk")
        if (f.exists() && a.size > 0 && f.length() == a.size && (a.sha256 == null || sha256File(f) == a.sha256)) return f   // ήδη κατεβασμένο και ακέραιο
        val part = File(dir, "IVECOgps-${a.build}.apk.part")
        dir.listFiles()?.forEach { if (it != part) it.delete() }
        var have = if (part.exists() && (a.size <= 0 || part.length() < a.size)) part.length() else { part.delete(); 0L }
        status.value = if (have > 0) "Συνέχεια λήψης… ${have * 100 / maxOf(1, a.size)}%" else "Λήψη… 0%"
        gr.georgesklap.kgps.Mlog.i("IVECOgps-Update", "λήψη ${a.build}: από byte $have")
        // Το API ανακατευθύνει σε άλλον διακομιστή· το OkHttp δεν στέλνει εκεί το κλειδί.
        val req = Request.Builder().url(a.assetUrl)
            .header("Accept", "application/octet-stream")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        try {
            Http.client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) { status.value = "Αποτυχία λήψης (HTTP ${r.code})"; busy.value = false; return null }
                if (have > 0 && r.code != 206) { have = 0; part.delete() }   // ο διακομιστής δεν δέχτηκε συνέχεια: από την αρχή
                val body = r.body ?: run { status.value = "Αποτυχία λήψης (κενή απάντηση)"; busy.value = false; return null }
                val total = if (a.size > 0) a.size else have + body.contentLength()
                body.byteStream().use { i ->
                    java.io.FileOutputStream(part, have > 0).use { o ->
                        val buf = ByteArray(64 * 1024); var done = have; var last = -1
                        while (true) {
                            val n = i.read(buf); if (n < 0) break
                            o.write(buf, 0, n); done += n
                            if (total > 0) { val pc = (done * 100 / total).toInt(); if (pc != last) { last = pc; status.value = "Λήψη… $pc%" } }
                        }
                    }
                }
            }
        } catch (e: java.io.IOException) {
            // Διακοπή δικτύου: το μισό αρχείο μένει για συνέχεια στην επόμενη προσπάθεια
            status.value = "Η λήψη διακόπηκε (${part.length() * 100 / maxOf(1, a.size)}%). Θα συνεχίσει από εκεί στην επόμενη προσπάθεια."
            gr.georgesklap.kgps.Mlog.i("IVECOgps-Update", "διακοπή στο byte ${part.length()}: ${e.message}")
            busy.value = false; return null
        }
        if (a.size > 0 && part.length() != a.size) { status.value = "Ελλιπής λήψη (${part.length()}/${a.size}). Δοκίμασε ξανά."; busy.value = false; return null }
        if (a.sha256 != null && sha256File(part) != a.sha256) { part.delete(); status.value = "Το αρχείο δεν πέρασε τον έλεγχο SHA-256 — διαγράφηκε. Δοκίμασε ξανά."; busy.value = false; return null }
        part.renameTo(f)
        return f
    }

    // ---- Εκκρεμής ενημέρωση: επιβιώνει από τερματισμό της εφαρμογής ----
    private fun savePending(ctx: Context, a: Available) {
        ctx.getSharedPreferences("update", Context.MODE_PRIVATE).edit().putInt("p_build", a.build).putString("p_url", a.assetUrl)
            .putLong("p_size", a.size).putString("p_sha", a.sha256).apply()
    }
    private fun clearPending(ctx: Context) = ctx.getSharedPreferences("update", Context.MODE_PRIVATE).edit()
        .remove("p_build").remove("p_url").remove("p_size").remove("p_sha").apply()

    /**
     * Στο άνοιγμα της εφαρμογής: αν μια ενημέρωση είχε ξεκινήσει και η εφαρμογή τερματίστηκε (ή κλείστηκε το παράθυρο),
     * προσφέρεται ξανά — χωρίς δίκτυο για τον έλεγχο, με συνέχεια της λήψης. Αν ήδη εγκαταστάθηκε, καθαρίζει.
     */
    fun restorePending(ctx: Context) {
        val sp = ctx.getSharedPreferences("update", Context.MODE_PRIVATE)
        val b = sp.getInt("p_build", 0); if (b == 0) return
        if (b <= BuildConfig.VERSION_CODE) { clearPending(ctx); status.value = "Η ενημέρωση σε ${BuildConfig.VERSION_CODE} ολοκληρώθηκε"; return }
        val url = sp.getString("p_url", null) ?: return
        if (available.value == null) available.value = Available(b, url, sp.getLong("p_size", 0), sp.getString("p_sha", null))
    }

    private fun commit(ctx: Context, f: File) {
        val pi = ctx.packageManager.packageInstaller
        for (old in pi.mySessions) try { pi.abandonSession(old.sessionId) } catch (_: Exception) {}
        val params = android.content.pm.PackageInstaller.SessionParams(android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        if (android.os.Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(android.content.pm.PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            s.openWrite("base.apk", 0, f.length()).use { o -> f.inputStream().use { it.copyTo(o) }; s.fsync(o) }
            val flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT or
                (if (android.os.Build.VERSION.SDK_INT >= 31) android.app.PendingIntent.FLAG_MUTABLE else 0)
            val cb = android.app.PendingIntent.getBroadcast(ctx, id,
                Intent(ctx, InstallReceiver::class.java).setAction(InstallReceiver.ACTION), flags)
            s.commit(cb.intentSender)
        }
    }

    fun openReleases(ctx: Context) {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/$REPO/releases/latest")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

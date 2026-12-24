package gr.georgesklap.kgps.net

import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

object Http {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /** GET με διαφανή συμπίεση gzip (OkHttp). Επιστρέφει κείμενο ή null. */
    fun get(url: String): String? = try {
        client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (r.isSuccessful) r.body?.string() else { fail(url, "HTTP ${r.code}"); null }
        }
    } catch (e: Exception) { fail(url, e.javaClass.simpleName); null }

    /** Καταγραφή αποτυχίας ΧΩΡΙΣ το query (εκεί βρίσκονται τα κλειδιά API). */
    private fun fail(url: String, why: String) {
        try { val u = java.net.URI(url); gr.georgesklap.kgps.Mlog.w("IVECOgps-Http", "${u.host}${u.path}: $why") } catch (_: Throwable) {}
    }
}

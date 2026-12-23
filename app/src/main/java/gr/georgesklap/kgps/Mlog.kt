package gr.georgesklap.kgps

import android.content.Context
import java.io.File

/** V30: δικό μας αρχείο καταγραφής (το logcat του realme κρατά ελάχιστες γραμμές). */
object Mlog {
    @Volatile private var dir: File? = null
    private const val MAX = 400_000L
    private val fmt = java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US)
    fun init(ctx: Context) { dir = File(ctx.applicationContext.filesDir, "logs").apply { mkdirs() } }
    fun file(ctx: Context): File { if (dir == null) init(ctx); return File(dir, "kgps.log") }
    fun old(ctx: Context): File { if (dir == null) init(ctx); return File(dir, "kgps.1.log") }

    @Synchronized private fun write(level: String, tag: String, msg: String, t: Throwable?) {
        val d = dir ?: return
        try {
            val f = File(d, "kgps.log")
            if (f.length() > MAX) { val o = File(d, "kgps.1.log"); o.delete(); f.renameTo(o) }
            f.appendText("${fmt.format(java.util.Date())} $level/$tag: $msg${if (t != null) " · ${t.javaClass.simpleName}: ${t.message}" else ""}\n")
        } catch (_: Exception) {}
    }
    fun i(tag: String, msg: String): Int { write("I", tag, msg, null); return android.util.Log.i(tag, msg) }
    fun d(tag: String, msg: String): Int { write("D", tag, msg, null); return android.util.Log.d(tag, msg) }
    fun w(tag: String, msg: String): Int { write("W", tag, msg, null); return android.util.Log.w(tag, msg) }
    fun w(tag: String, msg: String, t: Throwable?): Int { write("W", tag, msg, t); return android.util.Log.w(tag, msg, t) }
    fun e(tag: String, msg: String): Int { write("E", tag, msg, null); return android.util.Log.e(tag, msg) }
    fun e(tag: String, msg: String, t: Throwable?): Int { write("E", tag, msg, t); return android.util.Log.e(tag, msg, t) }
}

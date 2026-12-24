package gr.georgesklap.kgps.nav

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Ελληνική φωνητική καθοδήγηση με τη φωνή του κινητού (χωρίς κόστος).
 * Παίζει ως «καθοδήγηση πλοήγησης», άρα και στο Bluetooth του κράνους, και χαμηλώνει προσωρινά τη μουσική.
 * Βάση: VoiceGuide του Streetwolf (MIT, © 2026 Mind-osc).
 */
class Voice private constructor(context: Context) : TextToSpeech.OnInitListener {
    companion object {
        @Volatile private var inst: Voice? = null
        /** build-35: συναγερμός ατυχήματος σε εξέλιξη — σωπαίνει κάθε άλλη φωνή (πλοήγηση, κάμερες, ενημερώσεις). */
        @Volatile var exclusive = false
        /** Μία φωνή για όλη την εφαρμογή (πλοήγηση και ενημερώσεις καμερών): ποτέ δύο φωνές μαζί. */
        fun get(ctx: Context): Voice = inst ?: synchronized(this) { inst ?: Voice(ctx).also { inst = it } }
    }
    private val app = context.applicationContext
    var greekMissing = false; private set
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    private val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attrs).build()

    /** build-35 (σχέδιο Codex 5): ΟΛΕΣ οι ανακοινώσεις περνούν από τον ίδιο κανόνα προτεραιότητας (SpeechQueue). */
    private val queue: SpeechQueue = SpeechQueue(object : SpeechQueue.Engine {
        override fun speak(id: String, text: String, flush: Boolean): Boolean {
            audio.requestAudioFocus(focus)
            return tts.speak(speakable(text), if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, id) != TextToSpeech.ERROR
        }
        override fun stop() { tts.stop(); audio.abandonAudioFocusRequest(focus) }
    }, exclusive = { exclusive }, now = { android.os.SystemClock.elapsedRealtime() }, post = { cb -> main.post(cb) })
    private val tts = TextToSpeech(app, this)

    /** Σίγαση της φωνητικής πλοήγησης (ο συναγερμός ατυχήματος ακούγεται πάντα). */
    var muted: Boolean
        get() = queue.muted
        set(v) { queue.muted = v }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) { greekMissing = true; queue.onInit(false); return }
        val r = tts.setLanguage(Locale("el", "GR"))
        greekMissing = r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED
        tts.setAudioAttributes(attrs)
        tts.setSpeechRate(1.05f)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { queue.onDone(id); releaseIfIdle() }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { queue.onError(id); releaseIfIdle() }
            override fun onError(id: String?, errorCode: Int) { queue.onError(id); releaseIfIdle() }
            override fun onStop(id: String?, interrupted: Boolean) { queue.onStop(id); releaseIfIdle() }
        })
        queue.onInit(true)
    }
    private fun releaseIfIdle() { if (queue.idle() && !tts.isSpeaking) audio.abandonAudioFocusRequest(focus) }

    /** Οι φωνές «τρώνε» το ε στο «στρίψτε δεξιά»: ένα κόμμα μόνο για τη φωνή το κρατά. */
    private fun speakable(t: String) = Speakable.forTts(t)
    private fun newId() = "kgps-${System.nanoTime()}"
    private fun log(tag: String, text: String, ok: Boolean) =
        gr.georgesklap.kgps.Mlog.i("IVECOgps-Voice", (if (!ok) "[παραλείπεται] " else "") + tag + text)

    /** Συναγερμός ατυχήματος — προτεραιότητα πάνω από όλα, ακόμα και με σίγαση ή πριν από την αρχικοποίηση. */
    fun sayAlarm(text: String, group: String? = null) { log("[συναγερμός] ", text, queue.submit(SpeechQueue.Request(newId(), text, SpeechQueue.Kind.ALARM, group = group))) }

    /** Οδηγίες πλοήγησης: διακόπτουν ό,τι λέγεται (όχι προστατευμένη φράση). true = έγινε δεκτή. */
    fun say(text: String, interrupt: Boolean = true): Boolean =
        queue.submit(SpeechQueue.Request(newId(), text, SpeechQueue.Kind.NORMAL, interrupt)).also { log("", text, it) }

    /** Δευτερεύουσα ενημέρωση (κάμερα, χρόνος άφιξης): δεν διακόπτει ποτέ — μπαίνει στη σειρά. */
    fun sayLow(text: String) { log("(χαμηλή) ", text, queue.submit(SpeechQueue.Request(newId(), text, SpeechQueue.Kind.LOW, interrupt = false))) }

    /** Τελευταία φράση πλοήγησης (άφιξη) — ολοκληρώνεται ακόμα κι αν η οθόνη πλοήγησης κλείσει αμέσως μετά. */
    fun sayFinal(text: String) { log("(τελική) ", text, queue.submit(SpeechQueue.Request(newId(), text, SpeechQueue.Kind.FINAL))) }

    /**
     * Τελική φράση με αναμονή ολοκλήρωσης (σχέδιο Codex 6.4). Επιστρέφει αμέσως αν παραλείφθηκε (σίγαση, συναγερμός),
     * αν απέτυχε ή αν διακόπηκε από ανακοίνωση ασφαλείας. Ο καλών βάζει και εφεδρικό χρονικό όριο.
     */
    suspend fun sayFinalAndAwait(text: String): SpeechQueue.Outcome = kotlinx.coroutines.suspendCancellableCoroutine { cont ->
        val ok = queue.submit(SpeechQueue.Request(newId(), text, SpeechQueue.Kind.FINAL, onFinished = { o -> if (cont.isActive) cont.resumeWith(Result.success(o)) }))
        log("(τελική, αναμονή) ", text, ok)
    }

    /** Σιωπή από την πλοήγηση: ΔΕΝ κόβει συναγερμό ή τελική φράση που ακούγεται. */
    fun silence() { if (!queue.silence()) gr.georgesklap.kgps.Mlog.i("IVECOgps-Voice", "σιωπή παραλείπεται: φωνή συναγερμού ή τελική φράση") }

    fun shutdown() { silence() }   // κοινή φωνή: μένει διαθέσιμη
}

package gr.georgesklap.kgps.nav

/**
 * build-35 (σχέδιο Codex 5): κεντρικός κανόνας προτεραιότητας φωνητικών ανακοινώσεων — καθαρή λογική, χωρίς Android.
 *
 *  ALARM  (ατύχημα): πάντα, ακόμη και με σίγαση πλοήγησης· διακόπτει αμέσως ό,τι ακούγεται.
 *  FINAL  (άφιξη):   σέβεται τη σίγαση· παραλείπεται όσο τρέχει συναγερμός· δεν κόβεται από σιωπή/κανονική φράση.
 *  NORMAL/LOW:       παραλείπονται όσο ακούγεται προστατευμένη φράση (ALARM/FINAL) ή τρέχει συναγερμός.
 *
 * Κάθε αίτημα τελειώνει ΜΙΑ φορά (finishRequest): ολοκληρώθηκε / διακόπηκε / απέτυχε / παραλείφθηκε· άγνωστα ή παλιά
 * αναγνωριστικά αγνοούνται. Η προστασία λήγει μόνη της (βλάβη TTS δεν μπλοκάρει μόνιμα τη φωνή). Ό,τι ζητήθηκε πριν
 * από την αρχικοποίηση περνά από τον ίδιο κανόνα (οι συναγερμοί πρώτοι).
 */
class SpeechQueue(
    private val engine: Engine,
    private val exclusive: () -> Boolean,
    private val now: () -> Long,
    /** Εκτέλεση των callbacks (στην εφαρμογή: στο κύριο νήμα). */
    private val post: (() -> Unit) -> Unit = { it() },
) {
    enum class Kind { NORMAL, LOW, FINAL, ALARM }
    enum class Outcome { COMPLETED, INTERRUPTED, FAILED, SKIPPED }
    /** group: ανακοινώσεις που αντικαθιστούν η μία την άλλη (π.χ. αντίστροφη μέτρηση) — εκκρεμεί μόνο η τελευταία. */
    class Request(val id: String, val text: String, val kind: Kind, val interrupt: Boolean = true, val group: String? = null, val onFinished: ((Outcome) -> Unit)? = null) {
        @Volatile var finished = false
    }
    interface Engine {
        /** true = έγινε δεκτό από τη σύνθεση φωνής. flush = διακοπή ό,τι λέγεται. */
        fun speak(id: String, text: String, flush: Boolean): Boolean
        fun stop()
    }

    @Volatile var muted = false
    private var ready = false
    private var initFailed = false
    private val pending = ArrayList<Request>()
    private val active = LinkedHashMap<String, Request>()
    private var protectedReq: Request? = null
    private var protectedUntil = 0L

    @Synchronized fun isProtected(): Boolean { expire(); return protectedReq != null }
    @Synchronized fun idle(): Boolean = active.isEmpty() && protectedReq == null

    /** true = έγινε δεκτό (ακούγεται ή περιμένει την αρχικοποίηση)· false = παραλείφθηκε/απέτυχε αμέσως. */
    @Synchronized fun submit(r: Request): Boolean {
        expire()
        if (initFailed) { finish(r, Outcome.FAILED); return false }
        val alarmOn = exclusive() || protectedReq?.kind == Kind.ALARM
        when (r.kind) {
            Kind.ALARM -> {}
            Kind.FINAL -> if (muted || alarmOn) { finish(r, Outcome.SKIPPED); return false }
            else -> if (muted || alarmOn || protectedReq != null) { finish(r, Outcome.SKIPPED); return false }
        }
        if (!ready) {
            // ψυχρή εκκίνηση: παρωχημένη ανακοίνωση της ίδιας ομάδας δεν εκφωνείται ποτέ (έλεγχος Codex 6.2)
            if (r.group != null) pending.filter { it.group == r.group }.forEach { pending.remove(it); finish(it, Outcome.SKIPPED) }
            pending.add(r); return true
        }
        return speakNow(r)
    }

    private fun speakNow(r: Request): Boolean {
        val prot = r.kind == Kind.ALARM || r.kind == Kind.FINAL
        val flush = prot || r.interrupt && r.kind == Kind.NORMAL
        if (flush) for (a in active.values.toList()) finish(a, Outcome.INTERRUPTED)    // θα σταματήσουν από το flush
        if (prot) { protectedReq = r; protectedUntil = now() + 15_000L + 120L * r.text.length }
        active[r.id] = r
        val ok = try { engine.speak(r.id, r.text, flush) } catch (_: Exception) { false }
        if (!ok) { finish(r, Outcome.FAILED); return false }
        return true
    }

    /** Αρχικοποίηση σύνθεσης φωνής: πρώτα οι συναγερμοί, μετά τα υπόλοιπα, όλα μέσα από τον ίδιο κανόνα. */
    @Synchronized fun onInit(ok: Boolean) {
        val list = ArrayList(pending); pending.clear()
        if (!ok) { initFailed = true; list.forEach { finish(it, Outcome.FAILED) }; return }
        ready = true
        for (r in list.filter { it.kind == Kind.ALARM }) speakNow(r)
        for (r in list.filter { it.kind != Kind.ALARM }) submitQueued(r)
    }
    private fun submitQueued(r: Request) {
        val alarmOn = exclusive() || protectedReq?.kind == Kind.ALARM
        val skip = when (r.kind) { Kind.ALARM -> false; Kind.FINAL -> muted || alarmOn; else -> muted || alarmOn || protectedReq != null }
        if (skip) finish(r, Outcome.SKIPPED) else speakNow(r)
    }

    @Synchronized fun onDone(id: String?) { active[id]?.let { finish(it, Outcome.COMPLETED) } }
    @Synchronized fun onError(id: String?) { active[id]?.let { finish(it, Outcome.FAILED) } }
    @Synchronized fun onStop(id: String?) { active[id]?.let { finish(it, Outcome.INTERRUPTED) } }

    /** Σιωπή από την πλοήγηση: ΔΕΝ κόβει προστατευμένη φράση. true = σταμάτησε ό,τι ακουγόταν. */
    @Synchronized fun silence(): Boolean {
        expire()
        if (protectedReq != null) return false
        try { engine.stop() } catch (_: Exception) {}
        for (a in active.values.toList()) finish(a, Outcome.INTERRUPTED)
        return true
    }

    private fun expire() {
        val p = protectedReq ?: return
        if (now() > protectedUntil) finish(p, Outcome.FAILED)
    }

    private fun finish(r: Request, o: Outcome) {
        active.remove(r.id)
        if (protectedReq === r) protectedReq = null
        if (r.finished) return
        r.finished = true
        r.onFinished?.let { cb -> post { cb(o) } }
    }
}

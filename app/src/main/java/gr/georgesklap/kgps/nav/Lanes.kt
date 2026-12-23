package gr.georgesklap.kgps.nav

/**
 * build-40 (διόρθωση 6): λωρίδες στην οθόνη, ΜΟΝΟ από τα δεδομένα του OSM (turn:lanes του δρόμου προσέγγισης).
 * Ποτέ επινοημένες: αν τα δεδομένα λείπουν, είναι άκυρα ή δεν ταιριάζουν με τη στροφή της διαδρομής → τίποτα.
 */
object Lanes {
    enum class Dir { SHARP_LEFT, LEFT, SLIGHT_LEFT, THROUGH, SLIGHT_RIGHT, RIGHT, SHARP_RIGHT, UTURN }
    data class Lane(val dirs: List<Dir>, val ok: Boolean) {
        /** Το βέλος που δείχνεται: η κατεύθυνση της στροφής σου αν η λωρίδα την επιτρέπει, αλλιώς η πρώτη της. */
        fun shown(pref: Set<Dir>): Dir = dirs.firstOrNull { it in pref } ?: dirs.first()
    }

    private fun dir(v: String): Dir? = when (v.trim()) {
        "", "none", "through", "merge_to_left", "merge_to_right" -> Dir.THROUGH
        "left" -> Dir.LEFT; "slight_left" -> Dir.SLIGHT_LEFT; "sharp_left" -> Dir.SHARP_LEFT
        "right" -> Dir.RIGHT; "slight_right" -> Dir.SLIGHT_RIGHT; "sharp_right" -> Dir.SHARP_RIGHT
        "reverse" -> Dir.UTURN
        else -> null
    }

    fun parse(s: String): List<List<Dir>>? {
        val out = s.split('|').map { lane -> lane.split(';').map { dir(it) ?: return null }.distinct() }
        return if (out.isEmpty() || out.size > 12) null else out
    }

    /** Οι κατευθύνσεις που ταιριάζουν με τη στροφή: πρώτα οι ακριβείς, αλλιώς οι γειτονικές (π.χ. ελαφρά ↔ κανονική). */
    private fun wanted(t: Turn): List<Set<Dir>> = when (t) {
        Turn.LEFT, Turn.SHARP_LEFT -> listOf(setOf(Dir.LEFT, Dir.SHARP_LEFT), setOf(Dir.SLIGHT_LEFT))
        Turn.SLIGHT_LEFT, Turn.KEEP_LEFT -> listOf(setOf(Dir.SLIGHT_LEFT), setOf(Dir.LEFT))
        Turn.RIGHT, Turn.SHARP_RIGHT -> listOf(setOf(Dir.RIGHT, Dir.SHARP_RIGHT), setOf(Dir.SLIGHT_RIGHT))
        Turn.SLIGHT_RIGHT, Turn.KEEP_RIGHT -> listOf(setOf(Dir.SLIGHT_RIGHT), setOf(Dir.RIGHT))
        Turn.UTURN -> listOf(setOf(Dir.UTURN))
        else -> emptyList()
    }

    /** Λωρίδες για τη στροφή, ή null όταν δεν πρέπει να δειχτούν (χωρίς δεδομένα, άκυρα, καμία ή όλες κατάλληλες). */
    fun forTurn(s: String?, t: Turn): Pair<List<Lane>, Set<Dir>>? {
        if (s.isNullOrBlank()) return null
        val ls = parse(s) ?: return null
        if (ls.size < 2) return null
        for (w in wanted(t)) {
            val ok = ls.map { l -> l.any { it in w } }
            if (ok.none { it }) continue
            if (ok.all { it }) return null      // όλες οι λωρίδες κάνουν: καμία πληροφορία
            return ls.mapIndexed { i, l -> Lane(l, ok[i]) } to w
        }
        return null
    }
}

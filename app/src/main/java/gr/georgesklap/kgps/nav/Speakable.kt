package gr.georgesklap.kgps.nav

/**
 * Κείμενο για τη μηχανή φωνής (καθαρή συνάρτηση, κοινή για πλοήγηση και φωνητικές εντολές).
 * build-40: το ελληνικό ερωτηματικό («;», ASCII ή U+037E) η μηχανή φωνής το διαβάζει ως άνω τελεία, χωρίς τόνο ερώτησης →
 * γίνεται «?» ώστε ΚΑΘΕ ερώτηση να ακούγεται ως ερώτηση. Το κείμενο στην οθόνη και στο αρχείο καταγραφής μένει ελληνικό.
 */
object Speakable {
    private val turnPause = Regex("([Σσ]τρίψτε) (?!,)")
    private val question = Regex("[;\u037E](?=\\s|$|[»\"'])")

    fun forTts(t: String): String = t.replace(turnPause, "$1, ").replace(question, "?")
}

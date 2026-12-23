package gr.georgesklap.kgps.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller

/** Αποτέλεσμα της εγκατάστασης από το PackageInstaller: ανοίγει το παράθυρο επιβεβαίωσης ή δείχνει το σφάλμα. */
class InstallReceiver : BroadcastReceiver() {
    companion object { const val ACTION = "gr.georgesklap.kgps.INSTALL_RESULT" }

    override fun onReceive(ctx: Context, intent: Intent) {
        when (val st = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = if (android.os.Build.VERSION.SDK_INT >= 33)
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                if (confirm != null) {
                    try {
                        ctx.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        Updater.status.value = "Πάτα «Ενημέρωση» στο παράθυρο του Android"
                    } catch (e: Exception) {
                        Updater.status.value = "Το Android δεν άνοιξε το παράθυρο εγκατάστασης: ${e.message}"
                        Updater.busy.value = false
                    }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> { Updater.status.value = "Η ενημέρωση εγκαταστάθηκε"; Updater.busy.value = false }
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
                Updater.status.value = when (st) {
                    PackageInstaller.STATUS_FAILURE_ABORTED -> "Η εγκατάσταση ακυρώθηκε"
                    PackageInstaller.STATUS_FAILURE_CONFLICT -> "Σύγκρουση με την εγκατεστημένη έκδοση (υπογραφή) $msg"
                    PackageInstaller.STATUS_FAILURE_STORAGE -> "Δεν υπάρχει αρκετός χώρος"
                    PackageInstaller.STATUS_FAILURE_INVALID -> "Μη έγκυρο αρχείο APK $msg"
                    PackageInstaller.STATUS_FAILURE_BLOCKED -> "Η εγκατάσταση μπλοκαρίστηκε από το σύστημα $msg"
                    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "Μη συμβατό με τη συσκευή $msg"
                    else -> "Αποτυχία εγκατάστασης ($st) $msg"
                }
                Updater.busy.value = false
            }
        }
    }
}

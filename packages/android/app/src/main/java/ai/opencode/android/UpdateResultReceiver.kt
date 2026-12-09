package ai.opencode.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller

/**
 * The package installer's session outcome (Android commits updates through a
 * broadcast result, not a return value) handed to the live update manager, so
 * the page's updater state follows reality: a cancelled or failed install
 * reports an error state, and success ends with the process being replaced.
 */
class UpdateResultReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        // The installer asks the app to show its confirmation activity. This
        // must not depend on the activity still being alive, so launch it from
        // the receiver's context.
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirmation = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            if (confirmation != null) {
                confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(confirmation)
                return
            }
        }
        MainActivity.instance?.updateManager?.onInstallResult(intent)
    }
}

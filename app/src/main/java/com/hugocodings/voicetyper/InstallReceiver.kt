package com.hugocodings.voicetyper

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build

/** Result of an install session started by [Updater.install]: opens Android's confirmation, then reports. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                if (confirm != null) {
                    Updater.installStatus.value = "Touchez « Installer » (ou « Mettre à jour ») dans la fenêtre d'Android."
                    runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        .onFailure { Updater.installStatus.value = "✗ Android n'a pas pu afficher l'installation" }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> Updater.installStatus.value = "✓ Installée. Si c'est la version test : activez-la dans Accessibilité."
            PackageInstaller.STATUS_FAILURE_ABORTED -> Updater.installStatus.value = "Installation annulée."
            PackageInstaller.STATUS_FAILURE_BLOCKED -> Updater.installStatus.value =
                "✗ Installation bloquée par le téléphone (Auto Blocker de Samsung ?)"
            PackageInstaller.STATUS_FAILURE_CONFLICT -> Updater.installStatus.value =
                "✗ Conflit avec la version installée (signée avec une autre clé ?)"
            else -> Updater.installStatus.value =
                "✗ Installation refusée : ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "raison inconnue"}"
        }
    }
}

package it.ondaradio.tv

import android.app.AlertDialog
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.io.File

/** Finestra impostazioni e gestione degli aggiornamenti, condivisa da TV e telefono. */
class SettingsUi(private val activity: ComponentActivity) {

    private val settings = AppSettings(activity)
    private var downloaded: File? = null

    fun show() {
        val items = arrayOf(
            activity.getString(
                R.string.settings_normalize,
                activity.getString(if (settings.normalize) R.string.on else R.string.off),
            ),
            activity.getString(R.string.settings_data_saver, saverLabel(settings.dataSaver)),
            activity.getString(R.string.settings_check_updates),
        )
        AlertDialog.Builder(activity, THEME)
            .setTitle(activity.getString(R.string.settings_title, BuildConfig.VERSION_NAME))
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        settings.normalize = !settings.normalize
                        show()
                    }
                    1 -> chooseDataSaver()
                    2 -> checkForUpdates(silentIfNone = false)
                }
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun chooseDataSaver() {
        val options = AppSettings.DataSaver.entries
        val labels = options.map { saverDescription(it) }.toTypedArray()
        AlertDialog.Builder(activity, THEME)
            .setTitle(R.string.data_saver_title)
            .setSingleChoiceItems(labels, options.indexOf(settings.dataSaver)) { dialog, which ->
                settings.dataSaver = options[which]
                dialog.dismiss()
                show()
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun saverLabel(mode: AppSettings.DataSaver): String = activity.getString(
        when (mode) {
            AppSettings.DataSaver.OFF -> R.string.saver_off
            AppSettings.DataSaver.MOBILE -> R.string.saver_mobile
            AppSettings.DataSaver.ALWAYS -> R.string.saver_always
        }
    )

    private fun saverDescription(mode: AppSettings.DataSaver): String = activity.getString(
        when (mode) {
            AppSettings.DataSaver.OFF -> R.string.saver_off_desc
            AppSettings.DataSaver.MOBILE -> R.string.saver_mobile_desc
            AppSettings.DataSaver.ALWAYS -> R.string.saver_always_desc
        }
    )

    // ------------------------------------------------------------------ aggiornamenti

    /** All'avvio: al massimo un controllo al giorno, in silenzio se non c'è nulla di nuovo. */
    fun checkOnStart() {
        val now = System.currentTimeMillis()
        if (now - settings.lastUpdateCheck < DAY_MS) return
        checkForUpdates(silentIfNone = true)
    }

    private fun checkForUpdates(silentIfNone: Boolean) {
        activity.lifecycleScope.launch {
            settings.lastUpdateCheck = System.currentTimeMillis()
            val release = try {
                Updates.latest()
            } catch (e: Exception) {
                if (!silentIfNone) toast(R.string.update_check_failed)
                return@launch
            }
            if (release == null || !Updates.isNewer(release.version, BuildConfig.VERSION_NAME)) {
                if (!silentIfNone) toast(R.string.update_none)
                return@launch
            }
            val message = buildString {
                append(activity.getString(R.string.update_message, BuildConfig.VERSION_NAME))
                if (release.notes.isNotBlank()) append("\n\n").append(release.notes)
            }
            AlertDialog.Builder(activity, THEME)
                .setTitle(activity.getString(R.string.update_title, release.version))
                .setMessage(message)
                .setPositiveButton(R.string.update_now) { _, _ -> downloadAndInstall(release) }
                .setNegativeButton(R.string.later, null)
                .show()
        }
    }

    private fun downloadAndInstall(release: Updates.Release) {
        val progress = AlertDialog.Builder(activity, THEME)
            .setTitle(activity.getString(R.string.update_title, release.version))
            .setMessage(R.string.update_downloading)
            .setCancelable(false)
            .show()
        activity.lifecycleScope.launch {
            val file = try {
                Updates.download(activity, release)
            } catch (e: Exception) {
                progress.dismiss()
                AlertDialog.Builder(activity, THEME)
                    .setTitle(R.string.update_failed)
                    .setMessage(Safety.cleanText(e.message, 200))
                    .setPositiveButton(R.string.close, null)
                    .show()
                return@launch
            }
            progress.dismiss()
            downloaded = file
            installDownloaded()
        }
    }

    private fun installDownloaded() {
        val file = downloaded ?: return
        if (!Updates.install(activity, file)) {
            // Manca il permesso: spiegazione e nuovo tentativo quando l'utente torna
            AlertDialog.Builder(activity, THEME)
                .setTitle(R.string.update_permission_title)
                .setMessage(R.string.update_permission_message)
                .setPositiveButton(R.string.update_retry) { _, _ -> installDownloaded() }
                .setNegativeButton(R.string.later, null)
                .show()
        }
    }

    private fun toast(text: Int) = Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()

    private companion object {
        const val DAY_MS = 24L * 60 * 60 * 1000
        val THEME = android.R.style.Theme_Material_Dialog_Alert
    }
}

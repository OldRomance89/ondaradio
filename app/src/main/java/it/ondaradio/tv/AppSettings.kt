package it.ondaradio.tv

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager

/** Impostazioni dell'app, salvate solo sul dispositivo. */
class AppSettings(context: Context) {

    enum class DataSaver { OFF, MOBILE, ALWAYS }

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences("onda_settings", Context.MODE_PRIVATE)

    /** Volume uniforme tra le stazioni (attivo di default). */
    var normalize: Boolean
        get() = prefs.getBoolean(KEY_NORMALIZE, true)
        set(value) = prefs.edit().putBoolean(KEY_NORMALIZE, value).apply()

    /** Risparmio dati: di default solo sulla rete mobile (sulla TV quindi non scatta mai). */
    var dataSaver: DataSaver
        get() = DataSaver.entries.firstOrNull { it.name == prefs.getString(KEY_DATA_SAVER, null) } ?: DataSaver.MOBILE
        set(value) = prefs.edit().putString(KEY_DATA_SAVER, value.name).apply()

    /** Ultimo paese scelto nella sezione Paesi (codice ISO, es. "IT"). */
    var country: String
        get() = prefs.getString(KEY_COUNTRY, null)?.takeIf { Regex("^[A-Z]{2}$").matches(it) } ?: "IT"
        set(value) = prefs.edit().putString(KEY_COUNTRY, value).apply()

    var lastUpdateCheck: Long
        get() = prefs.getLong(KEY_LAST_CHECK, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_CHECK, value).apply()

    /** Vero se in questo momento conviene usare stream più leggeri. */
    fun dataSaverActive(): Boolean = when (dataSaver) {
        DataSaver.OFF -> false
        DataSaver.ALWAYS -> true
        DataSaver.MOBILE -> appContext.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true
    }

    fun onChange(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.registerOnSharedPreferenceChangeListener(listener)

    fun removeOnChange(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.unregisterOnSharedPreferenceChangeListener(listener)

    companion object {
        const val KEY_NORMALIZE = "normalize"
        const val KEY_DATA_SAVER = "data_saver"
        private const val KEY_LAST_CHECK = "last_update_check"
        private const val KEY_COUNTRY = "country"

        /** Bitrate massimo usato dal risparmio dati. 64 kbps ≈ 29 MB/ora (contro ≈ 58 MB/ora a 128). */
        const val SAVER_MAX_KBPS = 64
    }
}

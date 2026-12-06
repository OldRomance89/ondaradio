package it.ondaradio.tv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Preferiti e ultima stazione ascoltata, salvati solo sul dispositivo (niente cloud, niente backup). */
class FavoritesStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("onda_radio", Context.MODE_PRIVATE)

    fun all(): List<Station> = load().toList()

    fun isFavorite(uuid: String): Boolean = load().any { it.uuid == uuid }

    /** Aggiunge o rimuove la stazione. Restituisce true se ora è tra i preferiti. */
    @Synchronized
    fun toggle(station: Station): Boolean {
        val list = load()
        val index = list.indexOfFirst { it.uuid == station.uuid }
        val nowFavorite = if (index >= 0) {
            list.removeAt(index)
            false
        } else {
            if (list.size >= MAX_FAVORITES) list.removeAt(list.lastIndex)
            list.add(0, station)
            true
        }
        save(list)
        return nowFavorite
    }

    var lastStation: Station?
        get() = prefs.getString(KEY_LAST, null)?.let { raw ->
            try {
                Station.fromJson(JSONObject(raw))
            } catch (e: Exception) {
                null
            }
        }
        set(value) {
            prefs.edit().putString(KEY_LAST, value?.toJson()?.toString()).apply()
        }

    private fun load(): MutableList<Station> {
        cache?.let { return it }
        val list = ArrayList<Station>()
        try {
            val arr = JSONArray(prefs.getString(KEY_FAVORITES, "[]") ?: "[]")
            for (i in 0 until minOf(arr.length(), MAX_FAVORITES)) {
                arr.optJSONObject(i)?.let(Station::fromJson)?.let { list += it }
            }
        } catch (e: Exception) {
            // dati corrotti: si riparte da una lista vuota
        }
        cache = list
        return list
    }

    private fun save(list: List<Station>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs.edit().putString(KEY_FAVORITES, arr.toString()).apply()
    }

    private companion object {
        /** Condivisa tra schermate e servizio di riproduzione, così Android Auto vede subito i cambi. */
        @Volatile
        var cache: MutableList<Station>? = null

        const val KEY_FAVORITES = "favorites"
        const val KEY_LAST = "last_station"
        const val MAX_FAVORITES = 200
    }
}

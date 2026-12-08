package it.ondaradio.tv

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

/**
 * Client per il catalogo gratuito Radio Browser (https://www.radio-browser.info).
 * Solo HTTPS, risposte di dimensione limitata, server ammessi solo *.api.radio-browser.info.
 */
object RadioBrowserApi {
    private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
    private const val MAX_STATIONS = 500
    private const val MIN_SAVER_KBPS = 24
    private const val MIN_COUNTRY_STATIONS = 5
    private const val DAY_MS = 24L * 60 * 60 * 1000
    private val COUNTRY_RE = Regex("^[A-Z]{2}$")
    private val HOST_RE = Regex("^[a-z0-9-]{1,30}\\.api\\.radio-browser\\.info$")
    private val FALLBACK_HOSTS = listOf(
        "de1.api.radio-browser.info",
        "de2.api.radio-browser.info",
        "fi1.api.radio-browser.info",
    )

    @Volatile
    private var hosts: List<String>? = null

    suspend fun italy(): List<Station> = byCountry("IT")

    suspend fun byCountry(code: String): List<Station> {
        val cc = code.uppercase(Locale.ROOT)
        if (!COUNTRY_RE.matches(cc)) return emptyList()
        return search(mapOf("countrycode" to cc), 150)
    }

    @Volatile
    private var countriesCache: Pair<Long, List<Country>>? = null

    /**
     * Paesi con almeno [MIN_COUNTRY_STATIONS] stazioni funzionanti, dal più ricco al più povero.
     * L'elenco cambia poco: si scarica al massimo una volta al giorno.
     */
    suspend fun countries(): List<Country> = withContext(Dispatchers.IO) {
        countriesCache?.let { (time, list) ->
            if (System.currentTimeMillis() - time < DAY_MS) return@withContext list
        }
        val arr = JSONArray(
            requestWithFallback("/json/countries?order=stationcount&reverse=true&hidebroken=true", 512 * 1024)
        )
        val seen = HashSet<String>()
        val out = ArrayList<Country>()
        for (i in 0 until minOf(arr.length(), 400)) {
            val o = arr.optJSONObject(i) ?: continue
            val code = o.optString("iso_3166_1").trim().uppercase(Locale.ROOT)
            val count = o.optInt("stationcount", 0)
            if (!COUNTRY_RE.matches(code) || count < MIN_COUNTRY_STATIONS || !seen.add(code)) continue
            out += Country(code, Country.italianName(code), count)
        }
        out.sortByDescending { it.stations }
        countriesCache = System.currentTimeMillis() to out
        out
    }

    suspend fun top(): List<Station> = search(emptyMap(), 120)

    suspend fun byTag(tag: String): List<Station> = search(mapOf("tag" to tag), 120)

    suspend fun byName(query: String): List<Station> = search(mapOf("name" to query), 120)

    /**
     * Risparmio dati: cerca la stessa radio (stesso nome e paese) trasmessa a qualità più bassa,
     * preferendo la più alta che non supera [maxKbps]. Null se non esiste una versione più leggera.
     */
    suspend fun lighterVariant(station: Station, maxKbps: Int): Station? {
        val params = buildMap {
            put("name", station.name)
            put("nameExact", "true")
            if (station.countryCode.isNotEmpty()) put("countrycode", station.countryCode)
        }
        val candidates = search(params, 40, order = "bitrate", reverse = false, dedupe = false)
        return candidates
            .filter { it.uuid != station.uuid && it.bitrate in MIN_SAVER_KBPS..maxKbps }
            .filter { station.bitrate == 0 || it.bitrate < station.bitrate }
            .maxByOrNull { it.bitrate }
    }

    /** Segnala l'ascolto al catalogo (richiesto dalle regole d'uso dell'API). Gli errori vengono ignorati. */
    suspend fun registerClick(uuid: String) {
        if (!Safety.isValidUuid(uuid)) return
        withContext(Dispatchers.IO) {
            try {
                requestWithFallback("/json/url/$uuid", 64 * 1024)
            } catch (e: Exception) {
                // non essenziale
            }
        }
    }

    private suspend fun search(
        params: Map<String, String>,
        limit: Int,
        order: String = "clickcount",
        reverse: Boolean = true,
        dedupe: Boolean = true,
    ): List<Station> =
        withContext(Dispatchers.IO) {
            val query = buildString {
                for ((key, value) in params) {
                    append(key).append('=').append(URLEncoder.encode(value, "UTF-8")).append('&')
                }
                append("order=").append(order)
                append("&reverse=").append(reverse)
                append("&hidebroken=true&limit=").append(limit)
            }
            parseStations(requestWithFallback("/json/stations/search?$query", MAX_RESPONSE_BYTES), dedupe)
        }

    private fun parseStations(body: String, dedupe: Boolean = true): List<Station> {
        val arr = JSONArray(body)
        val seen = HashSet<String>()
        val out = ArrayList<Station>()
        val count = minOf(arr.length(), MAX_STATIONS)
        for (i in 0 until count) {
            val o = arr.optJSONObject(i) ?: continue
            val station = Station.fromJson(o) ?: continue
            // Il catalogo contiene molti doppioni con lo stesso nome: si tiene il più ascoltato.
            if (!dedupe || seen.add(station.name.lowercase(Locale.ROOT))) out += station
        }
        return out
    }

    private fun requestWithFallback(path: String, maxBytes: Int): String {
        var last: Exception? = null
        for (host in serverList()) {
            try {
                return Http.getText("https://$host$path", maxBytes)
            } catch (e: Exception) {
                last = e
            }
        }
        throw IOException("Catalogo non raggiungibile", last)
    }

    private fun serverList(): List<String> {
        hosts?.let { return it }
        val discovered = try {
            val arr = JSONArray(Http.getText("https://all.api.radio-browser.info/json/servers", 64 * 1024))
            (0 until arr.length())
                .mapNotNull { arr.optJSONObject(it)?.optString("name")?.lowercase(Locale.ROOT) }
                .filter { HOST_RE.matches(it) }
                .distinct()
        } catch (e: Exception) {
            emptyList()
        }
        val list = (discovered.shuffled() + FALLBACK_HOSTS).distinct().take(5)
        if (discovered.isNotEmpty()) hosts = list
        return list
    }
}

/** Richieste HTTPS con timeout e limite di dimensione. */
internal object Http {
    private val userAgent = "OndaRadio/${BuildConfig.VERSION_NAME}"

    fun getText(url: String, maxBytes: Int): String =
        String(getBytes(url, maxBytes, "application/json"), Charsets.UTF_8)

    fun getBytes(url: String, maxBytes: Int, accept: String): ByteArray {
        if (!Safety.isHttpsUrl(url)) throw IOException("Solo connessioni HTTPS")
        val conn = URL(url).openConnection() as HttpsURLConnection
        try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 12_000
            conn.instanceFollowRedirects = true
            conn.useCaches = false
            conn.setRequestProperty("User-Agent", userAgent)
            conn.setRequestProperty("Accept", accept)

            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            // HttpURLConnection non segue redirect da https a http; controllo comunque l'URL finale.
            if (!conn.url.protocol.equals("https", ignoreCase = true)) throw IOException("Redirect non sicuro")
            if (conn.contentLengthLong > maxBytes) throw IOException("Risposta troppo grande")

            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) throw IOException("Risposta troppo grande")
                    out.write(buffer, 0, n)
                }
                return out.toByteArray()
            }
        } finally {
            conn.disconnect()
        }
    }
}

package it.ondaradio.tv

import org.json.JSONObject
import java.net.URI
import java.util.Locale

/** Una stazione radio, già validata e ripulita: niente di ciò che arriva dalla rete viene usato "grezzo". */
data class Station(
    val uuid: String,
    val name: String,
    val streamUrl: String,
    val faviconUrl: String?,
    val countryCode: String,
    val tags: List<String>,
    val codec: String,
    val bitrate: Int,
    val isHls: Boolean,
) {
    /** Riga descrittiva della card, es. "Italia · MP3 128 kbps". */
    val subtitle: String
        get() {
            val parts = ArrayList<String>(3)
            countryName()?.let { parts += it }
            val audio = buildString {
                if (codec.isNotEmpty()) append(codec)
                if (bitrate > 0) {
                    if (isNotEmpty()) append(' ')
                    append(bitrate).append(" kbps")
                }
            }
            if (audio.isNotEmpty()) parts += audio
            if (parts.isEmpty() && tags.isNotEmpty()) parts += tags.first()
            return parts.joinToString(" · ")
        }

    private fun countryName(): String? {
        if (countryCode.isEmpty()) return null
        val name = Locale("", countryCode).getDisplayCountry(Locale.ITALIAN)
        return name.takeIf { it.isNotBlank() && it != countryCode }
            ?.replaceFirstChar { it.titlecase(Locale.ITALIAN) }
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("stationuuid", uuid)
        put("name", name)
        put("url_resolved", streamUrl)
        put("favicon", faviconUrl ?: "")
        put("countrycode", countryCode)
        put("tags", tags.joinToString(","))
        put("codec", codec)
        put("bitrate", bitrate)
        put("hls", if (isHls) 1 else 0)
    }

    companion object {
        private val COUNTRY_RE = Regex("^[A-Z]{2}$")

        /**
         * Costruisce una stazione da un oggetto JSON (API Radio Browser o preferiti salvati).
         * Restituisce null se i dati essenziali mancano o non sono sicuri.
         */
        fun fromJson(o: JSONObject): Station? {
            val uuid = o.str("stationuuid").trim()
            if (!Safety.isValidUuid(uuid)) return null

            val url = o.str("url_resolved").trim().ifEmpty { o.str("url").trim() }
            if (!Safety.isAllowedStreamUrl(url)) return null

            val name = Safety.cleanText(o.str("name"), 80)
            if (name.isEmpty()) return null

            val favicon = o.str("favicon").trim().takeIf { Safety.isHttpsUrl(it) }

            val cc = o.str("countrycode").trim().uppercase(Locale.ROOT)
                .takeIf { COUNTRY_RE.matches(it) } ?: ""

            val tags = o.str("tags").split(',')
                .map { Safety.cleanText(it, 24) }
                .filter { it.isNotEmpty() }
                .take(3)

            val codec = Safety.cleanText(o.str("codec"), 12).uppercase(Locale.ROOT)
                .takeUnless { it == "UNKNOWN" } ?: ""

            val bitrate = o.optInt("bitrate", 0).coerceIn(0, 10_000)
            val hls = o.optInt("hls", 0) == 1

            return Station(uuid, name, url, favicon, cc, tags, codec, bitrate, hls)
        }

        /** optString di org.json restituisce "null" per i valori null: qui diventano stringa vuota. */
        private fun JSONObject.str(key: String): String =
            if (!has(key) || isNull(key)) "" else optString(key, "")
    }
}

/** Controlli di sicurezza su tutto ciò che arriva dall'esterno. */
object Safety {
    private val UUID_RE = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    private const val MAX_URL_LENGTH = 2048

    fun isValidUuid(value: String?): Boolean = value != null && UUID_RE.matches(value)

    /** Stream audio: solo http/https, host presente, niente credenziali nell'URL. */
    fun isAllowedStreamUrl(url: String?): Boolean = checkUrl(url, setOf("http", "https"))

    /** API e immagini: solo https. */
    fun isHttpsUrl(url: String?): Boolean = checkUrl(url, setOf("https"))

    private fun checkUrl(url: String?, schemes: Set<String>): Boolean {
        if (url.isNullOrBlank() || url.length > MAX_URL_LENGTH) return false
        return try {
            val uri = URI(url)
            val scheme = uri.scheme?.lowercase(Locale.ROOT)
            scheme in schemes && !uri.host.isNullOrBlank() && uri.rawUserInfo == null
        } catch (e: Exception) {
            false
        }
    }

    /** Toglie caratteri di controllo, comprime gli spazi e limita la lunghezza del testo mostrato. */
    fun cleanText(raw: String?, max: Int): String {
        if (raw.isNullOrEmpty()) return ""
        val sb = StringBuilder(minOf(raw.length, max + 16))
        var lastSpace = false
        for (ch in raw) {
            val c = if (Character.isISOControl(ch) || Character.isWhitespace(ch)) ' ' else ch
            if (c == ' ') {
                if (lastSpace) continue
                lastSpace = true
            } else {
                lastSpace = false
            }
            sb.append(c)
            if (sb.length > max + 8) break
        }
        val text = sb.toString().trim()
        return if (text.length <= max) text else text.take(max - 1).trimEnd() + "…"
    }
}

package it.ondaradio.tv

import android.content.res.ColorStateList
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import it.ondaradio.tv.databinding.ItemGenreChipBinding
import it.ondaradio.tv.databinding.ItemStationBinding
import kotlinx.coroutines.CoroutineScope
import java.util.Locale

data class Genre(val label: String, val tag: String)

object Genres {
    val ALL = listOf(
        Genre("Pop", "pop"),
        Genre("Rock", "rock"),
        Genre("Jazz", "jazz"),
        Genre("Classica", "classical"),
        Genre("Dance", "dance"),
        Genre("Elettronica", "electronic"),
        Genre("Chillout", "chillout"),
        Genre("Lounge", "lounge"),
        Genre("Bossa Nova", "bossa"),
        Genre("Anni 80", "80s"),
        Genre("Anni 90", "90s"),
        Genre("Hip Hop", "hip hop"),
        Genre("Ambient", "ambient"),
        Genre("Notizie", "news"),
        Genre("Talk", "talk"),
        Genre("Reggae", "reggae"),
        Genre("Country", "country"),
    )
}

/** Leggero ingrandimento dell'elemento selezionato col telecomando. */
object FocusAnim {
    fun apply(view: View, focused: Boolean) {
        val scale = if (focused) 1.06f else 1f
        view.animate()
            .scaleX(scale)
            .scaleY(scale)
            .translationZ(if (focused) 12f else 0f)
            .setDuration(140)
            .start()
    }
}

/** Logo della stazione oppure, se manca, le iniziali su un colore fisso per stazione. */
object LogoBinder {
    private val COLORS = intArrayOf(
        0xFF5B6CFF.toInt(), 0xFF00A389.toInt(), 0xFFE0567A.toInt(),
        0xFFF2A33A.toInt(), 0xFF7B61FF.toInt(), 0xFF2E9CDB.toInt(),
    )

    fun bind(scope: CoroutineScope, logo: ImageView, initials: TextView, station: Station?) {
        if (station == null) {
            initials.text = "♪"
            initials.backgroundTintList = ColorStateList.valueOf(0xFF2A3245.toInt())
            logo.isVisible = false
            logo.setImageDrawable(null)
            logo.setTag(R.id.tag_image_url, null)
            return
        }
        initials.text = initialsOf(station.name)
        val color = COLORS[(station.uuid.hashCode() and 0x7fffffff) % COLORS.size]
        initials.backgroundTintList = ColorStateList.valueOf(color)
        logo.isVisible = false
        ImageLoader.load(scope, logo, station.faviconUrl) { ok -> logo.isVisible = ok }
    }

    private fun initialsOf(name: String): String {
        val letters = name.split(' ', '-', '.', '_', '/')
            .mapNotNull { word -> word.firstOrNull { it.isLetterOrDigit() } }
            .take(2)
            .joinToString("") { it.toString().uppercase(Locale.ROOT) }
        return letters.ifEmpty { "♪" }
    }
}

class StationAdapter(
    private val scope: CoroutineScope,
    private val favorites: FavoritesStore,
    private val onClick: (Station) -> Unit,
    private val onToggleFavorite: (Station) -> Unit,
) : RecyclerView.Adapter<StationAdapter.Holder>() {

    class Holder(val b: ItemStationBinding) : RecyclerView.ViewHolder(b.root)

    private var items: List<Station> = emptyList()

    fun submit(list: List<Station>) {
        items = list
        notifyDataSetChanged()
    }

    fun refreshFavorite(uuid: String) {
        val index = items.indexOfFirst { it.uuid == uuid }
        if (index >= 0) notifyItemChanged(index)
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val b = ItemStationBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        b.root.setOnFocusChangeListener { v, hasFocus -> FocusAnim.apply(v, hasFocus) }
        return Holder(b)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val station = items[position]
        val b = holder.b
        b.name.text = station.name
        b.meta.text = station.subtitle
        b.favBadge.isVisible = favorites.isFavorite(station.uuid)
        b.root.contentDescription = station.name
        LogoBinder.bind(scope, b.logo, b.initials, station)

        b.root.setOnClickListener { onClick(station) }
        // OK tenuto premuto oppure tasto Menu (☰) = aggiungi/togli dai preferiti
        b.root.setOnLongClickListener {
            onToggleFavorite(station)
            true
        }
        b.root.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_MENU) {
                if (event.action == KeyEvent.ACTION_UP) onToggleFavorite(station)
                true
            } else {
                false
            }
        }
    }
}

/** Elemento di una barra orizzontale (genere, paese, "Tutti i paesi…"). */
data class Chip(val key: String, val label: String)

/**
 * Barra orizzontale di generi o paesi. L'elemento scelto resta evidenziato; il cambio di selezione
 * aggiorna solo l'aspetto delle chip visibili (niente nuovo disegno: il focus del telecomando non salta).
 */
class ChipAdapter(
    private val onFocused: (Chip) -> Unit,
    private val onClick: (Chip) -> Unit,
) : RecyclerView.Adapter<ChipAdapter.Holder>() {

    class Holder(val b: ItemGenreChipBinding) : RecyclerView.ViewHolder(b.root)

    private var items: List<Chip> = emptyList()
    private var recycler: RecyclerView? = null

    var selectedKey: String? = null
        set(value) {
            field = value
            val rv = recycler ?: return
            for (i in 0 until rv.childCount) {
                val holder = rv.getChildViewHolder(rv.getChildAt(i)) as? Holder ?: continue
                val pos = holder.bindingAdapterPosition
                if (pos in items.indices) holder.b.root.isSelected = items[pos].key == value
            }
        }

    fun submit(list: List<Chip>) {
        items = list
        notifyDataSetChanged()
    }

    fun positionOf(key: String?): Int = items.indexOfFirst { it.key == key }.coerceAtLeast(0)

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        recycler = recyclerView
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        recycler = null
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemGenreChipBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val chip = items[position]
        val view = holder.b.root
        view.text = chip.label
        view.isSelected = chip.key == selectedKey
        view.setOnClickListener { onClick(chip) }
        view.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) onFocused(chip) }
    }
}

/** Un paese del catalogo, con nome in italiano e bandiera (emoji). */
data class Country(val code: String, val name: String, val stations: Int) {
    val flag: String
        get() = code.uppercase(Locale.ROOT).map { Character.toChars(0x1F1E6 + (it - 'A')).concatToString() }.joinToString("")

    val chipLabel: String get() = "$flag  $name"

    companion object {
        val ITALY = Country("IT", italianName("IT"), 0)

        fun italianName(code: String): String =
            Locale("", code).getDisplayCountry(Locale.ITALIAN)
                .takeIf { it.isNotBlank() && it != code }
                ?.replaceFirstChar { it.titlecase(Locale.ITALIAN) }
                ?: code
    }
}

package it.ondaradio.tv

import android.app.Activity
import android.app.AlertDialog
import android.text.Editable
import android.text.TextWatcher
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

/** Barra dei paesi: Italia, poi i più ricchi di stazioni, poi "Tutti i paesi…". */
object CountryChips {
    const val ALL_KEY = "__all__"
    private const val TOP = 14

    fun build(activity: Activity, countries: List<Country>, selected: Country): List<Chip> {
        val italy = countries.firstOrNull { it.code == "IT" } ?: Country.ITALY
        val top = countries.filter { it.code != "IT" }.take(TOP)
        val list = ArrayList<Country>()
        list += italy
        if (selected.code != "IT" && top.none { it.code == selected.code }) list += selected
        list += top
        return list.map { Chip(it.code, it.chipLabel) } + Chip(ALL_KEY, activity.getString(R.string.all_countries))
    }
}

/**
 * Scelta tra tutti i paesi.
 * TV: prima la lettera, poi il paese (niente liste da 200 voci col telecomando).
 * Telefono: elenco con casella di ricerca.
 */
class CountryPicker(
    private val activity: Activity,
    private val television: Boolean,
    private val onPick: (Country) -> Unit,
) {
    private val collator = Collator.getInstance(Locale.ITALIAN)

    fun show(countries: List<Country>) {
        val sorted = countries.sortedWith { a, b -> collator.compare(a.name, b.name) }
        if (television) showLetters(sorted) else showSearchable(sorted)
    }

    private fun label(c: Country) =
        activity.getString(R.string.country_item, c.flag, c.name, c.stations)

    private fun showLetters(sorted: List<Country>) {
        val groups = sorted.groupBy { firstLetter(it.name) }
        val letters = groups.keys.toList()
        val labels = letters.map { activity.getString(R.string.letter_item, it, groups.getValue(it).size) }.toTypedArray()
        AlertDialog.Builder(activity, THEME)
            .setTitle(R.string.choose_letter)
            .setItems(labels) { _, which -> showList(groups.getValue(letters[which])) }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun showList(list: List<Country>) {
        AlertDialog.Builder(activity, THEME)
            .setTitle(R.string.choose_country)
            .setItems(list.map(::label).toTypedArray()) { _, which -> onPick(list[which]) }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun showSearchable(sorted: List<Country>) {
        val density = activity.resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val input = EditText(activity).apply {
            hint = activity.getString(R.string.search_country_hint)
            isSingleLine = true
        }
        var filtered = sorted
        val adapter = ArrayAdapter(activity, android.R.layout.simple_list_item_1, sorted.map(::label).toMutableList())
        val listView = ListView(activity).apply { this.adapter = adapter }
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(listView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (360 * density).toInt()))
        }
        val dialog = AlertDialog.Builder(activity, THEME)
            .setTitle(R.string.choose_country)
            .setView(container)
            .setNegativeButton(R.string.close, null)
            .create()
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val q = normalize(Safety.cleanText(s?.toString(), 40))
                filtered = if (q.isEmpty()) sorted else sorted.filter { normalize(it.name).contains(q) }
                adapter.clear()
                adapter.addAll(filtered.map(::label))
            }
        })
        listView.setOnItemClickListener { _, _, position, _ ->
            filtered.getOrNull(position)?.let(onPick)
            dialog.dismiss()
        }
        dialog.show()
    }

    private fun normalize(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase(Locale.ITALIAN)

    private fun firstLetter(name: String): String =
        normalize(name).firstOrNull()?.uppercaseChar()?.toString() ?: "#"

    private companion object {
        val THEME = android.R.style.Theme_Material_Dialog_Alert
    }
}

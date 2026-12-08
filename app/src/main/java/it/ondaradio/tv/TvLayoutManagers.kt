package it.ondaradio.tv

import android.content.Context
import android.view.View
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/*
 * Navigazione col telecomando affidabile.
 *
 * Con lo scorrimento veloce Android cercava il prossimo elemento "geometricamente"; se quell'elemento
 * non era ancora disegnato, il focus scappava altrove (es. sulla barra in alto, che riportava indietro).
 * Qui il prossimo elemento si calcola per posizione nella lista, e un po' di lista fuori schermo
 * viene sempre preparata in anticipo, così l'elemento c'è già quando serve.
 */

/** Griglia delle stazioni sulla TV. */
class TvGridLayoutManager(context: Context, spanCount: Int) : GridLayoutManager(context, spanCount) {

    override fun calculateExtraLayoutSpace(state: RecyclerView.State, extraLayoutSpace: IntArray) {
        // Prepara mezza schermata in più sopra e sotto
        val extra = height / 2
        extraLayoutSpace[0] = extra
        extraLayoutSpace[1] = extra
    }

    override fun onInterceptFocusSearch(focused: View, direction: Int): View? {
        val child = findContainingItemView(focused) ?: return null
        val pos = getPosition(child)
        val count = itemCount
        if (pos == RecyclerView.NO_POSITION || count == 0) return null
        val column = pos % spanCount
        val target = when (direction) {
            View.FOCUS_DOWN -> {
                val lastRowStart = ((count - 1) / spanCount) * spanCount
                when {
                    pos >= lastRowStart -> return null            // ultima riga: si può scendere al player
                    pos + spanCount < count -> pos + spanCount
                    else -> count - 1                              // riga successiva incompleta
                }
            }
            View.FOCUS_UP -> if (pos - spanCount >= 0) pos - spanCount else return null // prima riga: si sale
            View.FOCUS_LEFT -> if (column > 0) pos - 1 else return null                  // prima colonna: menu
            View.FOCUS_RIGHT -> if (column < spanCount - 1 && pos + 1 < count) pos + 1 else return focused
            else -> return null
        }
        findViewByPosition(target)?.let { return it }
        // Non ancora disegnato: si scorre e il focus resta dov'è fino alla prossima pressione
        scrollToPosition(target)
        return focused
    }
}

/** Barra orizzontale (generi, paesi) sulla TV. */
class TvRowLayoutManager(context: Context) : LinearLayoutManager(context, HORIZONTAL, false) {

    override fun calculateExtraLayoutSpace(state: RecyclerView.State, extraLayoutSpace: IntArray) {
        val extra = width / 2
        extraLayoutSpace[0] = extra
        extraLayoutSpace[1] = extra
    }

    override fun onInterceptFocusSearch(focused: View, direction: Int): View? {
        val child = findContainingItemView(focused) ?: return null
        val pos = getPosition(child)
        if (pos == RecyclerView.NO_POSITION) return null
        val target = when (direction) {
            View.FOCUS_LEFT -> if (pos > 0) pos - 1 else return null            // primo: si torna al menu
            View.FOCUS_RIGHT -> if (pos + 1 < itemCount) pos + 1 else return focused // ultimo: si resta
            else -> return null                                                  // su/giù: normale
        }
        findViewByPosition(target)?.let { return it }
        scrollToPosition(target)
        return focused
    }
}

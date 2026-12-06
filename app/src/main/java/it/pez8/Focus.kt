package it.pez8

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View
import com.google.android.material.card.MaterialCardView

/** Giallo del bordo di focus, uguale in tema chiaro e scuro. */
fun focusColor(ctx: android.content.Context): Int = androidx.core.content.ContextCompat.getColor(ctx, R.color.pez_focus)

/**
 * Evidenzia con un bordo la card che ha il focus (telecomando / tastiera), senza cambiarne le dimensioni.
 * Con il tocco non cambia nulla.
 */
fun MaterialCardView.enableFocusRing() {
    onFocusChangeListener = View.OnFocusChangeListener { _, focused ->
        if (focused) strokeColor = focusColor(context)
        strokeWidth = if (focused) (4 * resources.displayMetrics.density).toInt() else 0
    }
}

/** Anello di focus per pulsanti rotondi o rettangoli (da usare come foreground). */
fun focusRingDrawable(color: Int, widthPx: Int, oval: Boolean, radiusPx: Float = 0f, fill: Boolean = false): Drawable =
    StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
            shape = if (oval) GradientDrawable.OVAL else GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setStroke(widthPx, color)
            // fill = true: oltre all'anello, sfondo colorato semitrasparente (pulsanti piccoli, più visibili)
            setColor(if (fill) (color and 0x00FFFFFF) or 0x40000000 else Color.TRANSPARENT)
        })
        addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
    }

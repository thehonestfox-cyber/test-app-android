package it.pez8

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView

private val focusAndPressStates = arrayOf(
    intArrayOf(android.R.attr.state_focused),
    intArrayOf(android.R.attr.state_pressed),
    intArrayOf()
)

/** Riempimento neutro semitrasparente, per lasciare leggibili icone e testo sopra qualunque sfondo. */
private fun focusOverlay(context: Context) = ContextCompat.getColor(context, R.color.echo_focus_overlay)

fun MaterialCardView.useGrayCardFocus() {
    defaultFocusHighlightEnabled = false
    val gray = focusOverlay(context)
    setCardForegroundColor(ColorStateList(focusAndPressStates, intArrayOf(gray, gray, Color.TRANSPARENT)))
    rippleColor = ColorStateList.valueOf(Color.TRANSPARENT)
}

/** Le righe delle preferenze di Echo usano un ripple rettangolare dietro al testo. */
fun View.useEchoPreferenceFeedback() {
    grayFocus(16, fillOnPress = false)
    setBackgroundResource(R.drawable.echo_preference_ripple)
}

/** I controlli senza una card usano lo stesso fondo grigio, senza dipendere dal colore d'accento. */
fun <T : View> T.grayFocus(radiusDp: Int, oval: Boolean = false, fillOnPress: Boolean = true): T {
    defaultFocusHighlightEnabled = false
    val gray = focusOverlay(context)
    fun fill(): Drawable = GradientDrawable().apply {
        shape = if (oval) GradientDrawable.OVAL else GradientDrawable.RECTANGLE
        cornerRadius = radiusDp * resources.displayMetrics.density
        setColor(gray)
    }
    val highlight = StateListDrawable().apply {
        addState(focusAndPressStates[0], fill())
        if (fillOnPress) addState(focusAndPressStates[1], fill())
        addState(focusAndPressStates[2], ColorDrawable(Color.TRANSPARENT))
    }
    foreground = if (this is MaterialButton) {
        rippleColor = ColorStateList.valueOf(Color.TRANSPARENT)
        InsetDrawable(highlight, 0, insetTop, 0, insetBottom)
    } else {
        (background as? RippleDrawable)?.setColor(ColorStateList.valueOf(Color.TRANSPARENT))
        highlight
    }
    return this
}

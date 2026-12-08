package it.pez8

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.focus.FocusRingDrawable

private val focusAndPressStates = arrayOf(
    intArrayOf(android.R.attr.state_focused),
    intArrayOf(android.R.attr.state_pressed),
    intArrayOf()
)

/** Riempimento neutro semitrasparente, per lasciare leggibili icone e testo sopra qualunque sfondo. */
private fun focusOverlay(context: Context) = ContextCompat.getColor(context, R.color.echo_focus_overlay)

fun MaterialCardView.useGrayCardFocus(keepNativeRipple: Boolean = false) {
    defaultFocusHighlightEnabled = false
    val gray = focusOverlay(context)
    if (keepNativeRipple) {
        FocusRingDrawable.find(foreground)?.setFocusRingEnabled(false)
        setCardForegroundColor(ColorStateList(
            arrayOf(focusAndPressStates[0], focusAndPressStates[2]),
            intArrayOf(gray, Color.TRANSPARENT)
        ))
    } else {
        setCardForegroundColor(ColorStateList(focusAndPressStates, intArrayOf(gray, gray, Color.TRANSPARENT)))
        rippleColor = ColorStateList.valueOf(Color.TRANSPARENT)
    }
}

/** Colora la sagoma Material del menu, inclusi gli inset e gli angoli del gruppo Connected. */
fun MaterialButton.useMenuFocus() {
    defaultFocusHighlightEnabled = false
    FocusRingDrawable.find(background)?.setFocusRingEnabled(false)

    val enabled = android.R.attr.state_enabled
    val disabled = intArrayOf(-enabled)
    val focused = intArrayOf(enabled, android.R.attr.state_focused)
    val pressed = intArrayOf(enabled, android.R.attr.state_pressed)
    val normal = focusAndPressStates[2]
    val originalFill = backgroundTintList
    val normalFill = originalFill?.defaultColor ?: Color.TRANSPARENT
    backgroundTintList = ColorStateList(
        arrayOf(disabled, focused, pressed, normal),
        intArrayOf(
            originalFill?.getColorForState(disabled, normalFill) ?: normalFill,
            ColorUtils.compositeColors(focusOverlay(context), normalFill),
            originalFill?.getColorForState(pressed, normalFill) ?: normalFill,
            normalFill
        )
    )

    // Il focus è già nel riempimento. Mantieni l'onda Material originale per il tocco.
    rippleColor?.let { touch ->
        val hovered = intArrayOf(enabled, android.R.attr.state_hovered)
        setRippleColor(
            ColorStateList(
                arrayOf(disabled, focused, pressed, hovered, normal),
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.TRANSPARENT,
                    touch.getColorForState(pressed, touch.defaultColor),
                    touch.getColorForState(hovered, touch.defaultColor),
                    touch.defaultColor
                )
            )
        )
    }
}

/** Il ripple del tocco segue la sagoma Material anche mentre cambiano larghezza e angoli. */
fun MaterialButton.useCategoryFeedback() {
    defaultFocusHighlightEnabled = false
    FocusRingDrawable.find(background)?.setFocusRingEnabled(false)
    rippleColor = context.getColorStateList(R.color.echo_touch_ripple)

    val focused = android.R.attr.state_focused
    val checked = android.R.attr.state_checked
    val selected = intArrayOf(checked)
    val normal = intArrayOf()
    val fill = backgroundTintList ?: return
    val selectedColor = fill.getColorForState(selected, fill.defaultColor)
    val gray = focusOverlay(context)
    backgroundTintList = ColorStateList(
        arrayOf(intArrayOf(focused, checked), intArrayOf(focused), selected, normal),
        intArrayOf(
            ColorUtils.compositeColors(gray, selectedColor),
            ColorUtils.compositeColors(gray, fill.defaultColor),
            selectedColor,
            fill.defaultColor
        )
    )
}

fun MaterialCardView.useCategoryFeedback() {
    defaultFocusHighlightEnabled = false
    FocusRingDrawable.find(foreground)?.setFocusRingEnabled(false)
    setCardForegroundColor(ColorStateList(
        arrayOf(focusAndPressStates[0], focusAndPressStates[2]),
        intArrayOf(focusOverlay(context), Color.TRANSPARENT)
    ))
    rippleColor = context.getColorStateList(R.color.echo_touch_ripple)
}

/** Eco delle preferenze Android: sfondo ripple confinato alla riga, focus grigio stabile. */
fun View.usePreferenceFeedback() {
    defaultFocusHighlightEnabled = false
    val fill = StateListDrawable().apply {
        addState(focusAndPressStates[0], ColorDrawable(focusOverlay(context)))
        addState(focusAndPressStates[2], ColorDrawable(Color.TRANSPARENT))
    }
    background = RippleDrawable(
        context.getColorStateList(R.color.echo_touch_ripple),
        fill,
        ColorDrawable(Color.WHITE)
    )
}

/** In Echo il cerchio dei comandi di barra è più piccolo dell'area premibile. */
fun View.useEchoToolbarFeedback() {
    defaultFocusHighlightEnabled = false
    FocusRingDrawable.find(background)?.setFocusRingEnabled(false)
    (background as? RippleDrawable)?.setColor(ColorStateList.valueOf(Color.TRANSPARENT))

    fun circle(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }
    val focus = StateListDrawable().apply {
        addState(focusAndPressStates[0], circle(focusOverlay(context)))
        addState(focusAndPressStates[2], ColorDrawable(Color.TRANSPARENT))
    }
    val size = resources.getDimensionPixelSize(R.dimen.echo_toolbar_feedback_size)
    val ripple = RippleDrawable(
        context.getColorStateList(R.color.echo_touch_ripple), focus, circle(Color.WHITE)
    ).apply { radius = size / 2 }
    foreground = LayerDrawable(arrayOf(ripple)).apply {
        setLayerSize(0, size, size)
        setLayerGravity(0, Gravity.CENTER)
    }
}

/** I controlli senza una card usano lo stesso fondo grigio, senza dipendere dal colore d'accento. */
fun <T : View> T.grayFocus(radiusDp: Int, oval: Boolean = false): T {
    defaultFocusHighlightEnabled = false
    val gray = focusOverlay(context)
    fun fill(): Drawable = GradientDrawable().apply {
        shape = if (oval) GradientDrawable.OVAL else GradientDrawable.RECTANGLE
        cornerRadius = radiusDp * resources.displayMetrics.density
        setColor(gray)
    }
    val highlight = StateListDrawable().apply {
        addState(focusAndPressStates[0], fill())
        addState(focusAndPressStates[1], fill())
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

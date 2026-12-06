package it.pez8

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View
import androidx.core.widget.NestedScrollView

/** Il telecomando può raggiungere righe oltre il bordo visibile con l'app bar ancora aperta. */
class SettingsScrollView(context: Context, attrs: AttributeSet) : NestedScrollView(context, attrs) {
    override fun requestChildFocus(child: View, focused: View) {
        super.requestChildFocus(child, focused)
        if (!isInTouchMode) focused.post {
            if (focused.isFocused) {
                // Propaga la richiesta al comportamento dell'app bar, oltre allo scroll interno.
                focused.requestRectangleOnScreen(Rect(0, 0, focused.width, focused.height), true)
            }
        }
    }
}

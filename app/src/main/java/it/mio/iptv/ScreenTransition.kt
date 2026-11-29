package it.mio.iptv

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.content.Context
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import com.google.android.material.motion.MotionUtils

enum class NavDir { NONE, FORWARD, BACK }

/**
 * Transizione tra schermate copiata fedelmente da Echo Expressive 4.1.2
 * (`AnimationUtils.setupTransition` -> `MaterialSharedAxis(MaterialSharedAxis.Z, forward)`):
 * - Durata: `motionDurationLong1` del tema Material 3 Expressive (450 ms, fallback 300 ms)
 * - Curva: `motionEasingEmphasizedInterpolator`
 * - Scala asse Z (`ScaleProvider`):
 *   - Avanti: uscente 1.0 -> 1.1, entrante 0.8 -> 1.0
 *   - Indietro: uscente 1.0 -> 0.8, entrante 1.1 -> 1.0
 * - Dissolvenza sequenziale (`FadeThroughProvider`, soglia 0.35):
 *   - Uscente: alpha 1 -> 0 su [0.00, 0.35]
 *   - Entrante: alpha 0 -> 1 su [0.35, 1.00]
 */
class ScreenTransition(private val root: FrameLayout) {

    private val match = ViewGroup.LayoutParams.MATCH_PARENT

    private var activeAnim: ValueAnimator? = null
    private var animOutgoing: View? = null
    private var animIncoming: View? = null

    private fun emphasizedInterpolator(context: Context): TimeInterpolator =
        MotionUtils.resolveThemeInterpolator(
            context,
            com.google.android.material.R.attr.motionEasingEmphasizedInterpolator,
            FastOutSlowInInterpolator()
        )

    private fun transitionDuration(context: Context): Long =
        MotionUtils.resolveThemeDuration(
            context,
            com.google.android.material.R.attr.motionDurationLong1,
            300
        ).toLong()

    private fun animationsEnabled(context: Context): Boolean = try {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) > 0f
    } catch (_: Exception) {
        true
    }

    private fun centerPivot(v: View) {
        val w = if (v.width > 0) v.width else root.width
        val h = if (v.height > 0) v.height else root.height
        v.pivotX = w / 2f
        v.pivotY = h / 2f
    }

    private fun resetView(v: View) {
        v.scaleX = 1f
        v.scaleY = 1f
        v.alpha = 1f
        v.visibility = View.VISIBLE
        if (v.layerType != View.LAYER_TYPE_NONE) {
            v.setLayerType(View.LAYER_TYPE_NONE, null)
        }
    }

    private fun setHardwareLayer(v: View) {
        if (v.layerType != View.LAYER_TYPE_HARDWARE) {
            v.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
    }

    fun cancelAll() {
        val anim = activeAnim
        activeAnim = null
        anim?.cancel()

        animOutgoing?.let { out ->
            if (out.parent === root) root.removeView(out)
            resetView(out)
        }
        animIncoming?.let { resetView(it) }
        animOutgoing = null
        animIncoming = null
    }

    fun transition(
        outgoing: View?,
        incoming: View,
        dir: NavDir,
        onBeforeExit: (() -> Unit)? = null,
        onEnd: (() -> Unit)? = null
    ) {
        cancelAll()

        if (dir == NavDir.NONE || outgoing == null || outgoing === incoming || !animationsEnabled(root.context)) {
            onBeforeExit?.invoke()
            if (outgoing != null) resetView(outgoing)
            (incoming.parent as? ViewGroup)?.removeView(incoming)
            root.removeAllViews()
            resetView(incoming)
            root.addView(incoming, FrameLayout.LayoutParams(match, match))
            onEnd?.invoke()
            return
        }

        onBeforeExit?.invoke()

        (outgoing.parent as? ViewGroup)?.removeView(outgoing)
        (incoming.parent as? ViewGroup)?.removeView(incoming)
        root.removeAllViews()

        resetView(outgoing)
        resetView(incoming)

        if (dir == NavDir.FORWARD) {
            root.addView(outgoing, FrameLayout.LayoutParams(match, match))
            root.addView(incoming, FrameLayout.LayoutParams(match, match))
        } else {
            root.addView(incoming, FrameLayout.LayoutParams(match, match))
            root.addView(outgoing, FrameLayout.LayoutParams(match, match))
        }

        centerPivot(outgoing)
        centerPivot(incoming)
        setHardwareLayer(outgoing)
        setHardwareLayer(incoming)

        val forward = dir == NavDir.FORWARD
        val outEndScale = if (forward) 1.1f else 0.8f
        val inStartScale = if (forward) 0.8f else 1.1f

        outgoing.scaleX = 1f
        outgoing.scaleY = 1f
        outgoing.alpha = 1f
        incoming.scaleX = inStartScale
        incoming.scaleY = inStartScale
        incoming.alpha = 0f

        animOutgoing = outgoing
        animIncoming = incoming

        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = transitionDuration(root.context)
            interpolator = emphasizedInterpolator(root.context)
            addUpdateListener { va ->
                val t = va.animatedValue as Float
                val outAlpha = if (t <= 0.35f) 1f - (t / 0.35f) else 0f
                val inAlpha = if (t <= 0.35f) 0f else (t - 0.35f) / 0.65f

                val outScale = 1f + (outEndScale - 1f) * t
                outgoing.scaleX = outScale
                outgoing.scaleY = outScale
                outgoing.alpha = outAlpha
                if (outAlpha <= 0f && outgoing.visibility == View.VISIBLE) {
                    outgoing.visibility = View.INVISIBLE
                }

                val inScale = inStartScale + (1f - inStartScale) * t
                incoming.scaleX = inScale
                incoming.scaleY = inScale
                incoming.alpha = inAlpha
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (activeAnim !== animation) return
                    activeAnim = null
                    animOutgoing = null
                    animIncoming = null
                    if (outgoing.parent === root) root.removeView(outgoing)
                    resetView(outgoing)
                    resetView(incoming)
                    onEnd?.invoke()
                }
            })
        }
        activeAnim = anim
        anim.start()
    }
}

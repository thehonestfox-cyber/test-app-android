package it.mio.iptv

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Outline
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import androidx.activity.BackEventCompat
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import com.google.android.material.motion.MotionUtils

enum class NavDir { NONE, FORWARD, BACK }

/**
 * Transizioni tra schermate fedeli a Echo Expressive 4.1.2:
 * - MaterialSharedAxis lungo l'asse Z (avanti: outgoing 1.0->1.1, incoming 0.8->1.0;
 *   indietro: outgoing 1.0->0.8, incoming 1.1->1.0) con fade-through a soglia 0.35
 *   e curva Material 3 Expressive (motionEasingEmphasizedInterpolator).
 * - Supporto Predictive Back interattivo (Android 14+): la schermata corrente si
 *   rimpicciolisce, arrotonda gli angoli e trasla leggermente seguendo il dito,
 *   rivelando sotto la schermata di destinazione, per poi completare o annullare
 *   l'animazione con continuità perfetta.
 */
class ScreenTransition(private val root: FrameLayout) {

    private val match = ViewGroup.LayoutParams.MATCH_PARENT
    private val predictiveDecel = DecelerateInterpolator(1.6f)

    private var activeAnim: ValueAnimator? = null
    private var animOutgoing: View? = null
    private var animIncoming: View? = null

    private var predictiveOutgoing: View? = null
    private var predictiveIncoming: View? = null
    private var predictiveRadiusPx = 0f

    val isPredictiveActive: Boolean
        get() = predictiveOutgoing != null

    private fun emphasizedInterpolator(context: Context): TimeInterpolator =
        MotionUtils.resolveThemeInterpolator(
            context,
            com.google.android.material.R.attr.motionEasingEmphasizedInterpolator,
            FastOutSlowInInterpolator()
        )

    private fun transitionDuration(context: Context): Long =
        MotionUtils.resolveThemeDuration(
            context,
            com.google.android.material.R.attr.motionDurationMedium3,
            350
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
        v.translationX = 0f
        v.translationY = 0f
        v.alpha = 1f
        v.visibility = View.VISIBLE
        v.clipToOutline = false
        v.outlineProvider = ViewOutlineProvider.BACKGROUND
        if (v.layerType != View.LAYER_TYPE_NONE) {
            v.setLayerType(View.LAYER_TYPE_NONE, null)
        }
    }

    private fun setHardwareLayer(v: View) {
        if (v.layerType != View.LAYER_TYPE_HARDWARE) {
            v.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
    }

    private fun applyRoundedOutline(v: View) {
        v.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, predictiveRadiusPx)
            }
        }
        v.clipToOutline = true
    }

    /** Interrompe subito qualsiasi animazione o anteprima in corso e pulisce lo stato. */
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

        predictiveIncoming?.let { inc ->
            if (inc.parent === root) root.removeView(inc)
            resetView(inc)
        }
        predictiveOutgoing?.let { resetView(it) }
        predictiveOutgoing = null
        predictiveIncoming = null
        predictiveRadiusPx = 0f
    }

    // ---------- Predictive Back interattivo ----------

    fun beginPredictiveBack(outgoing: View, incoming: View) {
        if (outgoing === incoming || !animationsEnabled(root.context)) return
        cancelAll()
        if (outgoing.parent !== root) return

        (incoming.parent as? ViewGroup)?.removeView(incoming)
        resetView(incoming)
        centerPivot(incoming)
        incoming.scaleX = 1.08f
        incoming.scaleY = 1.08f
        incoming.alpha = 0f
        setHardwareLayer(incoming)
        root.addView(incoming, 0, FrameLayout.LayoutParams(match, match))

        resetView(outgoing)
        centerPivot(outgoing)
        predictiveRadiusPx = 0f
        applyRoundedOutline(outgoing)
        setHardwareLayer(outgoing)

        predictiveOutgoing = outgoing
        predictiveIncoming = incoming
    }

    fun updatePredictiveBack(progress: Float, swipeEdge: Int) {
        val out = predictiveOutgoing ?: return
        val inc = predictiveIncoming ?: return
        val p = progress.coerceIn(0f, 1f)
        val eased = predictiveDecel.getInterpolation(p)
        val d = root.resources.displayMetrics.density
        val dir = if (swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f

        centerPivot(out)
        val outScale = 1.0f - 0.14f * eased
        out.scaleX = outScale
        out.scaleY = outScale
        out.translationX = dir * 24f * d * eased
        out.alpha = 1.0f - 0.12f * eased
        predictiveRadiusPx = 28f * d * eased
        out.invalidateOutline()

        centerPivot(inc)
        val incScale = 1.08f - 0.08f * eased
        inc.scaleX = incScale
        inc.scaleY = incScale
        inc.alpha = 0.85f * eased
    }

    fun cancelPredictiveBack() {
        val out = predictiveOutgoing ?: return
        val inc = predictiveIncoming ?: return
        predictiveOutgoing = null
        predictiveIncoming = null

        val startOutScale = out.scaleX
        val startOutTx = out.translationX
        val startOutAlpha = out.alpha
        val startRadius = predictiveRadiusPx
        val startIncScale = inc.scaleX
        val startIncAlpha = inc.alpha

        animOutgoing = inc   // da rimuovere al termine del rientro
        animIncoming = out

        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220L
            interpolator = emphasizedInterpolator(root.context)
            addUpdateListener { va ->
                val t = va.animatedValue as Float
                val s = startOutScale + (1f - startOutScale) * t
                out.scaleX = s
                out.scaleY = s
                out.translationX = startOutTx * (1f - t)
                out.alpha = startOutAlpha + (1f - startOutAlpha) * t
                predictiveRadiusPx = startRadius * (1f - t)
                out.invalidateOutline()

                val isc = startIncScale + (1.08f - startIncScale) * t
                inc.scaleX = isc
                inc.scaleY = isc
                inc.alpha = startIncAlpha * (1f - t)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (activeAnim !== animation) return
                    activeAnim = null
                    animOutgoing = null
                    animIncoming = null
                    if (inc.parent === root) root.removeView(inc)
                    resetView(inc)
                    resetView(out)
                    predictiveRadiusPx = 0f
                }
            })
        }
        activeAnim = anim
        anim.start()
    }

    // ---------- Transizione MaterialSharedAxis.Z ----------

    fun transition(
        outgoing: View?,
        incoming: View,
        dir: NavDir,
        onBeforeExit: (() -> Unit)? = null,
        onEnd: (() -> Unit)? = null
    ) {
        // Caso 1: completamento continuo di un gesto Predictive Back già iniziato
        if (dir == NavDir.BACK && predictiveOutgoing === outgoing && predictiveIncoming === incoming && outgoing != null) {
            val out = outgoing
            val startOutScale = out.scaleX
            val startOutTx = out.translationX
            val startOutAlpha = out.alpha
            val startIncScale = incoming.scaleX
            val startIncAlpha = incoming.alpha
            predictiveOutgoing = null
            predictiveIncoming = null

            onBeforeExit?.invoke()
            animOutgoing = out
            animIncoming = incoming

            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 240L
                interpolator = emphasizedInterpolator(root.context)
                addUpdateListener { va ->
                    val t = va.animatedValue as Float
                    val outScale = startOutScale + (0.80f - startOutScale) * t
                    out.scaleX = outScale
                    out.scaleY = outScale
                    out.translationX = startOutTx * (1f + 0.15f * t)
                    val outAlpha = if (t <= 0.50f) startOutAlpha * (1f - t / 0.50f) else 0f
                    out.alpha = outAlpha
                    if (outAlpha <= 0f && out.visibility == View.VISIBLE) out.visibility = View.INVISIBLE

                    val incScale = startIncScale + (1.0f - startIncScale) * t
                    incoming.scaleX = incScale
                    incoming.scaleY = incScale
                    incoming.alpha = startIncAlpha + (1.0f - startIncAlpha) * t
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (activeAnim !== animation) return
                        activeAnim = null
                        animOutgoing = null
                        animIncoming = null
                        if (out.parent === root) root.removeView(out)
                        resetView(out)
                        resetView(incoming)
                        predictiveRadiusPx = 0f
                        onEnd?.invoke()
                    }
                })
            }
            activeAnim = anim
            anim.start()
            return
        }

        // Pulisce qualsiasi stato/animazione precedente prima della nuova transizione
        cancelAll()

        // Caso 2: cambio immediato senza animazione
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

        // Caso 3: MaterialSharedAxis.Z di Echo Expressive 4.1.2 (FORWARD o BACK)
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

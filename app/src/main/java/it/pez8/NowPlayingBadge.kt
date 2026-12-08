package it.pez8

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.animation.AnimationUtils

/** Tre barre con base fissa, come il badge di Echo sulla copertina in Libreria. */
internal class NowPlayingBadge(context: Context, private val surface: Int, private val ink: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val easing = AnimationUtils.loadInterpolator(context, android.R.interpolator.fast_out_slow_in)

    init {
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val animated = ValueAnimator.areAnimatorsEnabled()
        val time = if (animated) drawingTime else 0L
        canvas.save()
        canvas.scale(width / 24f, height / 24f)
        paint.color = surface
        canvas.drawRoundRect(0f, 0f, 24f, 24f, 7f, 7f, paint)
        paint.color = ink
        for (i in 0..2) {
            val duration = if (i == 2) 300L else 400L
            val phase = (time % (2 * duration)).toFloat() / duration
            val rise = easing.getInterpolation(if (phase <= 1f) phase else 2f - phase)
            val top = 14f - 10f * (if (i == 1) 1f - rise else rise)
            val left = 4f + 6f * i
            canvas.drawRoundRect(left, top, left + 4f, 20f, 2f, 2f, paint)
        }
        canvas.restore()
        if (animated && isShown && windowVisibility == VISIBLE) postInvalidateOnAnimation()
    }
}

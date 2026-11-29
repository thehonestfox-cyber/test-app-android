package it.mio.iptv

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.SoundEffectConstants
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.google.android.material.R as MR
import kotlin.math.hypot
import kotlin.math.max

/**
 * Base Expressive in stile Echo 4.1.2:
 * alla pressione gli angoli si stringono leggermente (shape morphing M3 Expressive), un velo tonale
 * si espande dal punto toccato e al rilascio torna con un leggero rimbalzo elastico (SpringAnimation)
 * + feedback aptico. Mantiene il bordo giallo del focus per telecomando/tastiera.
 */
open class PressTile(
    context: Context,
    tileColor: Int,
    private val restRadii: FloatArray,
    veilColor: Int = EchoMotion.color(context, androidx.appcompat.R.attr.colorPrimary, Color.WHITE),
    private val veilStrength: Float = 0.14f,
    private val hairlineStroke: Boolean = true,
    private val onTap: () -> Unit
) : FrameLayout(context) {

    protected val d = resources.displayMetrics.density

    private val corners = FloatArray(8)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tileColor }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (1f * d).coerceAtLeast(1f)
        color = EchoMotion.hairline(context)
    }
    private val veilPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = veilColor }
    private val focusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 8 * d
        color = focusColor(context)
    }
    private val rect = RectF()
    private val strokeRect = RectF()
    private val shape = Path()
    private val strokeShape = Path()

    private var press = 0f
    private var veilProgress = 0f
    private var veilAlpha = 0f
    private var touchX = 0f
    private var touchY = 0f
    private var downAt = 0L
    private var cancelled = false
    private var clicking = false
    private var pressAnim: ValueAnimator? = null
    private var veilAnim: ValueAnimator? = null
    private var fadeAnim: ValueAnimator? = null
    private var springX: SpringAnimation? = null
    private var springY: SpringAnimation? = null

    init {
        setWillNotDraw(false)
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = false
        if (Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
        rebuildShape(0f)
    }

    protected open fun onExpressivePress() {}

    private fun rebuildShape(morphFactor: Float) {
        val factor = 1f - 0.28f * morphFactor
        for (i in 0..3) {
            val r = restRadii[i] * factor
            corners[i * 2] = r
            corners[i * 2 + 1] = r
        }
        shape.reset()
        shape.addRoundRect(rect, corners, Path.Direction.CW)
        if (hairlineStroke && rect.width() > 0f && rect.height() > 0f) {
            val inset = strokePaint.strokeWidth / 2f
            strokeRect.set(rect.left + inset, rect.top + inset, rect.right - inset, rect.bottom - inset)
            strokeShape.reset()
            strokeShape.addRoundRect(strokeRect, corners, Path.Direction.CW)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rect.set(0f, 0f, w.toFloat(), h.toFloat())
        pivotX = w / 2f
        pivotY = h / 2f
        rebuildShape(press)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawPath(shape, bgPaint)
        if (hairlineStroke) canvas.drawPath(strokeShape, strokePaint)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (veilAlpha > 0f && veilProgress > 0f) {
            val save = canvas.save()
            canvas.clipPath(shape)
            val far = max(
                max(hypot(touchX, touchY), hypot(w - touchX, touchY)),
                max(hypot(touchX, h - touchY), hypot(w - touchX, h - touchY))
            )
            veilPaint.alpha = (255 * veilStrength * veilAlpha).toInt()
            canvas.drawCircle(touchX, touchY, far * veilProgress, veilPaint)
            canvas.restoreToCount(save)
        }
        if (isFocused) {
            val save = canvas.save()
            canvas.clipPath(shape)
            canvas.drawPath(shape, focusPaint)
            canvas.restoreToCount(save)
        }
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        invalidate()
    }

    override fun onDetachedFromWindow() {
        pressAnim?.cancel(); veilAnim?.cancel(); fadeAnim?.cancel()
        springX?.cancel(); springY?.cancel()
        press = 0f; veilAlpha = 0f; veilProgress = 0f
        scaleX = 1f; scaleY = 1f
        rebuildShape(0f)
        setLayerType(LAYER_TYPE_NONE, null)
        super.onDetachedFromWindow()
    }

    private fun layerOn() {
        if (layerType != LAYER_TYPE_HARDWARE) setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    private fun layerOffIfIdle() {
        if (press == 0f && veilAlpha == 0f &&
            pressAnim?.isRunning != true && veilAnim?.isRunning != true && fadeAnim?.isRunning != true &&
            springX?.isRunning != true && springY?.isRunning != true
        ) setLayerType(LAYER_TYPE_NONE, null)
    }

    private val endListener = object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator) {
            post { layerOffIfIdle() }
        }
    }

    private fun animateMorph(to: Float, duration: Long, delay: Long) {
        pressAnim?.cancel()
        pressAnim = ValueAnimator.ofFloat(press, to).apply {
            this.duration = duration
            startDelay = delay
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                press = it.animatedValue as Float
                rebuildShape(press)
                invalidate()
            }
            addListener(endListener)
            start()
        }
    }

    private fun springScaleTo(sx: Float, sy: Float) {
        springX?.cancel()
        springY?.cancel()
        springX = SpringAnimation(this, DynamicAnimation.SCALE_X, sx).apply {
            spring = SpringForce(sx).apply { stiffness = 620f; dampingRatio = 0.72f }
            addEndListener { _, _, _, _ -> layerOffIfIdle() }
            start()
        }
        springY = SpringAnimation(this, DynamicAnimation.SCALE_Y, sy).apply {
            spring = SpringForce(sy).apply { stiffness = 620f; dampingRatio = 0.72f }
            addEndListener { _, _, _, _ -> layerOffIfIdle() }
            start()
        }
    }

    private fun pressIn(x: Float, y: Float) {
        layerOn()
        cancelled = false
        downAt = System.currentTimeMillis()
        touchX = x.coerceIn(0f, width.toFloat())
        touchY = y.coerceIn(0f, height.toFloat())
        fadeAnim?.cancel()
        veilAnim?.cancel()
        veilAlpha = 1f
        veilProgress = 0f
        veilAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 280
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener { veilProgress = it.animatedValue as Float; invalidate() }
            addListener(endListener)
            start()
        }
        animateMorph(1f, 95, 0)
        springScaleTo(0.965f, 0.945f)
        onExpressivePress()
    }

    private fun release() {
        val held = System.currentTimeMillis() - downAt
        animateMorph(0f, 220, max(0L, 90 - held))
        springScaleTo(1f, 1f)
        fadeAnim?.cancel()
        fadeAnim = ValueAnimator.ofFloat(veilAlpha, 0f).apply {
            duration = 200
            startDelay = max(0L, 180 - held)
            addUpdateListener { veilAlpha = it.animatedValue as Float; invalidate() }
            addListener(endListener)
            start()
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> pressIn(e.x, e.y)
            MotionEvent.ACTION_MOVE -> {
                val slop = 24 * d
                val outside = e.x < -slop || e.y < -slop || e.x > width + slop || e.y > height + slop
                if (outside && !cancelled) {
                    cancelled = true
                    release()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!cancelled) performClick()
            }
            MotionEvent.ACTION_CANCEL -> if (!cancelled) {
                cancelled = true
                release()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        if (clicking) return true
        clicking = true
        EchoMotion.hapticTap(this)
        if (press == 0f && veilAlpha == 0f) pressIn(width * 0.25f, height / 2f)
        release()
        playSoundEffect(SoundEffectConstants.CLICK)
        postDelayed({
            clicking = false
            onTap()
        }, 160)
        return true
    }
}

private fun uniform(c: Context, dp: Int): FloatArray {
    val v = dp * c.resources.displayMetrics.density
    return floatArrayOf(v, v, v, v)
}

/**
 * Card sezione della home in stile Echo 4.1.2 Expressive:
 * superficie tonale M3 Expressive (colorSurfaceContainerHigh) con contorno sottile hairline,
 * badge icona "twelve-sided cookie" a 12 lobi (art_twelve_sided_cookie) con accenti tonali dinamici,
 * tipografia Expressive e freccia in pillola.
 */
class HomeTile(
    context: Context,
    iconRes: Int,
    title: String,
    sub: String,
    accentIndex: Int = 0,
    onTap: () -> Unit
) : PressTile(
    context,
    tileColor = EchoMotion.color(context, MR.attr.colorSurfaceContainerHigh, Color.DKGRAY),
    restRadii = uniform(context, 26),
    veilColor = EchoMotion.color(context, androidx.appcompat.R.attr.colorPrimary, Color.CYAN),
    veilStrength = 0.14f,
    hairlineStroke = true,
    onTap = onTap
) {

    private val cookieBadge: EchoCookieBadge

    init {
        contentDescription = title
        minimumHeight = (82 * d).toInt()

        val (cookieBgAttr, cookieFgAttr) = when (accentIndex % 3) {
            0 -> MR.attr.colorPrimaryContainer to MR.attr.colorOnPrimaryContainer
            1 -> MR.attr.colorTertiaryContainer to MR.attr.colorOnTertiaryContainer
            else -> MR.attr.colorSecondaryContainer to MR.attr.colorOnSecondaryContainer
        }
        val cookieBg = EchoMotion.color(context, cookieBgAttr, Color.BLUE)
        val cookieFg = EchoMotion.color(context, cookieFgAttr, Color.WHITE)
        val onSurf = EchoMotion.color(context, MR.attr.colorOnSurface, Color.WHITE)
        val onSurfVar = EchoMotion.color(context, MR.attr.colorOnSurfaceVariant, Color.LTGRAY)
        val chevronPillBg = EchoMotion.color(context, MR.attr.colorSurfaceContainerHighest, Color.GRAY)

        cookieBadge = EchoCookieBadge(context, iconRes, cookieBg, cookieFg, iconDp = 24)

        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = title
                textSize = 16.5f
                setTextColor(onSurf)
                typeface = EchoMotion.semiBoldFont()
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            if (sub.isNotBlank()) addView(TextView(context).apply {
                text = sub
                textSize = 13f
                setTextColor(onSurfVar)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, (2 * d).toInt(), 0, 0)
            })
        }

        val chevronPill = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(chevronPillBg)
            }
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_chevron_left)
                rotation = 180f
                imageTintList = ColorStateList.valueOf(onSurfVar)
            }, LayoutParams((18 * d).toInt(), (18 * d).toInt(), Gravity.CENTER))
        }

        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding((14 * d).toInt(), (13 * d).toInt(), (14 * d).toInt(), (13 * d).toInt())
            addView(cookieBadge, LinearLayout.LayoutParams((52 * d).toInt(), (52 * d).toInt()).apply {
                rightMargin = (14 * d).toInt()
            })
            addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(chevronPill, LinearLayout.LayoutParams((32 * d).toInt(), (32 * d).toInt()).apply {
                leftMargin = (8 * d).toInt()
            })
        }
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
    }

    override fun onExpressivePress() {
        cookieBadge.spinAccent()
    }
}

/**
 * Pulsante segmentato del foglio Impostazioni in stile Echo 4.1.2 (dialog_settings.xml):
 * angoli esterni 22dp, cucitura interna 6dp, badge icona tonale e animazione morphing Expressive.
 */
class MenuButton(
    context: Context,
    iconRes: Int,
    label: String,
    subtitle: String? = null,
    fillColor: Int,
    textColor: Int,
    first: Boolean,
    last: Boolean,
    onTap: () -> Unit
) : PressTile(
    context,
    tileColor = fillColor,
    restRadii = context.resources.displayMetrics.density.let { dd ->
        val big = 22 * dd
        val small = 6 * dd
        val top = if (first) big else small
        val bottom = if (last) big else small
        floatArrayOf(top, top, bottom, bottom)
    },
    veilColor = EchoMotion.color(context, androidx.appcompat.R.attr.colorPrimary, textColor),
    veilStrength = 0.14f,
    hairlineStroke = true,
    onTap = onTap
) {
    init {
        contentDescription = label
        minimumHeight = (62 * d).toInt()

        val iconBg = EchoMotion.color(context, MR.attr.colorSecondaryContainer, Color.DKGRAY)
        val iconFg = EchoMotion.color(context, MR.attr.colorOnSecondaryContainer, textColor)
        val subCol = EchoMotion.color(context, MR.attr.colorOnSurfaceVariant, textColor)

        val iconCircle = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(iconBg)
            }
            addView(ImageView(context).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(iconFg)
            }, LayoutParams((20 * d).toInt(), (20 * d).toInt(), Gravity.CENTER))
        }

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = label
                textSize = 15f
                setTextColor(textColor)
                typeface = EchoMotion.semiBoldFont()
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            if (!subtitle.isNullOrBlank()) {
                addView(TextView(context).apply {
                    text = subtitle
                    textSize = 12.5f
                    setTextColor(subCol)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
        }

        val chevron = ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_left)
            rotation = 180f
            imageTintList = ColorStateList.valueOf(subCol)
            alpha = 0.7f
        }

        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (10 * d).toInt())
            addView(iconCircle, LinearLayout.LayoutParams((38 * d).toInt(), (38 * d).toInt()).apply {
                rightMargin = (14 * d).toInt()
            })
            addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(chevron, LinearLayout.LayoutParams((20 * d).toInt(), (20 * d).toInt()))
        }
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
    }
}

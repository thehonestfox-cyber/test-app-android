package it.pez8

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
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
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors
import com.google.android.material.R as MR
import kotlin.math.hypot
import kotlin.math.max

private fun isNight(c: Context) =
    (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

private fun mediumFont(): Typeface =
    if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, 500, false)
    else Typeface.create(Typeface.DEFAULT, Typeface.BOLD)

/**
 * Base dei pulsanti con l'animazione alla pressione (la stessa quando si tocca e quando si entra):
 * il pulsante si rimpicciolisce, un velo chiaro lo attraversa da sinistra a destra partendo dal punto
 * toccato, poi torna com'era, senza rimbalzo. Se si entra da qualche parte, il passaggio alla schermata
 * successiva parte a metà dell'animazione.
 *
 * [radii]: raggi degli angoli in px (alto-sx, alto-dx, basso-dx, basso-sx).
 */
open class PressTile(
    context: Context,
    private val tileColor: Int,
    radii: FloatArray,
    veilColor: Int = Color.WHITE,
    private val veilStrength: Float = 0.5f,
    private val focusedTileColor: Int = context.getColor(R.color.echo_events_highlight),
    private val onTap: () -> Unit
) : FrameLayout(context) {

    protected val d = resources.displayMetrics.density

    private val corners = floatArrayOf(
        radii[0], radii[0], radii[1], radii[1], radii[2], radii[2], radii[3], radii[3]
    )
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tileColor }
    private val veilPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = veilColor }
    private val rect = RectF()
    private val shape = Path()

    // stato dell'animazione
    private var press = 0f            // 0 = a riposo, 1 = premuto (rimpicciolito)
    private var veilProgress = 0f     // quanto il velo ha attraversato il pulsante
    private var veilAlpha = 0f
    private var touchX = 0f
    private var touchY = 0f
    private var downAt = 0L
    private var cancelled = false
    private var clicking = false
    private var pressAnim: ValueAnimator? = null
    private var veilAnim: ValueAnimator? = null
    private var fadeAnim: ValueAnimator? = null

    init {
        setWillNotDraw(false)
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = false
        if (Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
    }

    // ---------- Disegno ----------

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rect.set(0f, 0f, w.toFloat(), h.toFloat())
        // il perno resta fisso al centro: non va riassegnato a ogni frame dell'animazione
        pivotX = w / 2f
        pivotY = h / 2f
        shape.reset()
        shape.addRoundRect(rect, corners, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        bgPaint.color = if (isFocused) focusedTileColor else tileColor
        canvas.drawPath(shape, bgPaint)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        // velo chiaro: un cerchio che si allarga dal punto toccato, tagliato sul bordo arrotondato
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
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        invalidate()
    }

    override fun onDetachedFromWindow() {
        pressAnim?.cancel(); veilAnim?.cancel(); fadeAnim?.cancel()
        press = 0f; veilAlpha = 0f; veilProgress = 0f
        applyPress()
        setLayerType(LAYER_TYPE_NONE, null)
        super.onDetachedFromWindow()
    }

    // ---------- Animazione ----------

    // Durante l'animazione il pulsante diventa un livello GPU (si ridimensiona senza ridisegnare i figli);
    // a riposo il livello viene tolto, così non occupa memoria grafica per ogni pulsante della lista.
    private fun layerOn() {
        if (layerType != LAYER_TYPE_HARDWARE) setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    private fun layerOffIfIdle() {
        if (press == 0f && veilAlpha == 0f &&
            pressAnim?.isRunning != true && veilAnim?.isRunning != true && fadeAnim?.isRunning != true
        ) setLayerType(LAYER_TYPE_NONE, null)
    }

    private val endListener = object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator) {
            post { layerOffIfIdle() }   // dopo la fine vera dell'animazione
        }
    }

    private fun applyPress() {
        // si stringe di più in altezza che in larghezza, come nel video
        scaleX = 1f - 0.08f * press
        scaleY = 1f - 0.12f * press
    }

    private fun animatePress(to: Float, duration: Long, delay: Long) {
        pressAnim?.cancel()
        pressAnim = ValueAnimator.ofFloat(press, to).apply {
            this.duration = duration
            startDelay = delay
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { press = it.animatedValue as Float; applyPress() }
            addListener(endListener)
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
            duration = 320
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener { veilProgress = it.animatedValue as Float; invalidate() }
            addListener(endListener)
            start()
        }
        animatePress(1f, 110, 0)
    }

    private fun release() {
        val held = System.currentTimeMillis() - downAt
        // resta un attimo premuto e il velo finisce la corsa, poi torna a riposo senza rimbalzo
        animatePress(0f, 260, max(0L, 110 - held))
        fadeAnim?.cancel()
        fadeAnim = ValueAnimator.ofFloat(veilAlpha, 0f).apply {
            duration = 240
            startDelay = max(0L, 260 - held)
            addUpdateListener { veilAlpha = it.animatedValue as Float; invalidate() }
            addListener(endListener)
            start()
        }
    }

    // ---------- Input ----------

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

    /** Tocco, tasto OK del telecomando o accessibilità: stessa animazione, poi si entra. */
    override fun performClick(): Boolean {
        if (clicking) return true
        clicking = true
        // da tastiera/telecomando non c'è stato un "premuto": parte da sinistra, come nel video
        if (press == 0f && veilAlpha == 0f) pressIn(0f, height / 2f)
        release()
        playSoundEffect(SoundEffectConstants.CLICK)
        postDelayed({
            clicking = false
            onTap()
        }, 280)
        return true
    }
}

private fun uniform(c: Context, dp: Int): FloatArray {
    val v = dp * c.resources.displayMetrics.density
    return floatArrayOf(v, v, v, v)
}

// Echo 854: il binding delle categorie ordinarie sostituisce la tinta secondaria del layout con quella primaria.
private fun Context.tileColor(attr: Int) = MaterialColors.getColor(this, attr, "CategoryTile")

/** Stesso trattamento tonale per Home, sorgenti di Completa e paesi di Eventi. */
class CategoryTile(
    context: Context,
    iconRes: Int,
    title: String,
    sub: String,
    showSubtitle: Boolean = false,
    tintIcon: Boolean = true,
    accentedBadge: Boolean = false,
    onTap: () -> Unit
) : PressTile(
    context,
    context.tileColor(MR.attr.colorSurfaceContainerHigh),
    uniform(context, 20),
    veilColor = context.tileColor(MR.attr.colorOnSurface),
    veilStrength = if (isNight(context)) 0.14f else 0.08f,
    focusedTileColor = ColorUtils.blendARGB(context.tileColor(MR.attr.colorSurfaceContainerHigh),
        context.tileColor(MR.attr.colorOnSurface), 0.18f),
    onTap = onTap
) {
    init {
        contentDescription = if (!showSubtitle && sub.isNotBlank()) "$title, $sub" else title
        minimumHeight = (72 * d).toInt()
        val badgeSize = (44 * d).toInt()
        val iconSize = ((if (tintIcon) 24 else 32) * d).toInt()
        val chevronSize = (24 * d).toInt()

        val badge = FrameLayout(context).apply {
            val accent = context.tileColor(MR.attr.colorPrimaryContainer)
            background = GradientDrawable().apply {
                cornerRadius = 18 * d
                setColor(if (accentedBadge) accent else ColorUtils.blendARGB(
                    context.tileColor(MR.attr.colorSurfaceContainerLow), accent, 0.28f
                ))
            }
            addView(ImageView(context).apply {
                setImageResource(iconRes)
                if (tintIcon) {
                    val ink = if (accentedBadge) MR.attr.colorOnPrimaryContainer else MR.attr.colorOnSurface
                    imageTintList = ColorStateList.valueOf(context.tileColor(ink))
                }
            }, LayoutParams(iconSize, iconSize, Gravity.CENTER))
        }

        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = title
                textSize = 14f
                setTextColor(context.tileColor(MR.attr.colorOnSurface))
                typeface = mediumFont()
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            if (showSubtitle && sub.isNotBlank()) addView(TextView(context).apply {
                text = sub
                textSize = 12.5f
                setTextColor(context.tileColor(MR.attr.colorOnSurfaceVariant))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (2 * d).toInt() }
            })
        }

        val chevron = ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_left)
            rotation = 180f
            imageTintList = ColorStateList.valueOf(context.tileColor(MR.attr.colorOnSurfaceVariant))
            alpha = 0.72f
        }

        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            val inset = (10 * d).toInt()
            setPaddingRelative(inset, inset, (7 * d).toInt(), inset)
            addView(badge, LinearLayout.LayoutParams(badgeSize, badgeSize).apply {
                marginEnd = inset
            })
            addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (12 * d).toInt()
            })
            addView(chevron, LinearLayout.LayoutParams(chevronSize, chevronSize))
        }
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
    }
}

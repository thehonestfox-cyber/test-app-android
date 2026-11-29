package it.mio.iptv

import android.animation.ValueAnimator
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Animatable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.motion.MotionUtils
import com.google.android.material.R as MR
import kotlin.math.abs
import kotlin.math.min

/**
 * Echo 4.1.2 Expressive — Motore di animazione, feedback aptico e componenti Material 3 Expressive:
 *  - Spring physics (Material Expressive spatial & snappy springs)
 *  - Floating liquid navbar con pillola elastica scorrevole
 *  - Badge "twelve-sided cookie" a 12 lobi (art_twelve_sided_cookie)
 *  - Pulsanti Expressive con corner-radius morphing alla pressione
 *  - Equalizzatore animato "In riproduzione" (anim_now_playing)
 *  - Extended FAB e dock reattivi allo scorrimento
 */
object EchoMotion {

    fun isTv(ctx: Context): Boolean {
        val pm = ctx.packageManager
        return pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
            (ctx.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
    }

    fun isNight(ctx: Context): Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    fun color(ctx: Context, attr: Int, fallback: Int = Color.MAGENTA): Int =
        MaterialColors.getColor(ctx, attr, fallback)

    fun hairline(ctx: Context): Int = ContextCompat.getColor(ctx, R.color.amoled_fg_semi)

    fun mediumFont(): Typeface =
        if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, 500, false)
        else Typeface.create(Typeface.DEFAULT, Typeface.BOLD)

    fun semiBoldFont(): Typeface =
        if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, 600, false)
        else Typeface.create(Typeface.DEFAULT, Typeface.BOLD)

    fun interpolator(ctx: Context) = MotionUtils.resolveThemeInterpolator(
        ctx,
        MR.attr.motionEasingEmphasizedDecelerateInterpolator,
        FastOutSlowInInterpolator()
    )

    fun durationMedium(ctx: Context): Long =
        MotionUtils.resolveThemeDuration(ctx, MR.attr.motionDurationMedium1, 280).toLong()

    fun durationShort(ctx: Context): Long =
        MotionUtils.resolveThemeDuration(ctx, MR.attr.motionDurationShort2, 140).toLong()

    fun spatialSpring(target: Float = 1f): SpringForce = SpringForce(target).apply {
        stiffness = 460f
        dampingRatio = 0.72f
    }

    fun snappySpring(target: Float = 1f): SpringForce = SpringForce(target).apply {
        stiffness = 780f
        dampingRatio = 0.76f
    }

    fun hapticTap(view: View) {
        if (!isTv(view.context)) {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
    }

    fun hapticTick(view: View) {
        if (!isTv(view.context)) {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    /** Piccolo rimbalzo Expressive su tocco / selezione. */
    fun springPop(view: View, dip: Float = 0.93f) {
        view.scaleX = dip
        view.scaleY = dip
        SpringAnimation(view, DynamicAnimation.SCALE_X, 1f).apply {
            spring = snappySpring(1f)
            start()
        }
        SpringAnimation(view, DynamicAnimation.SCALE_Y, 1f).apply {
            spring = snappySpring(1f)
            start()
        }
    }

    /** Transizione di schermata in stile Echo MaterialSharedAxis (Z + leggero slide). */
    fun revealScreen(view: View) {
        val d = view.resources.displayMetrics.density
        view.animate().cancel()
        view.alpha = 0f
        view.scaleX = 0.975f
        view.scaleY = 0.975f
        view.translationY = 10f * d
        view.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(durationMedium(view.context).coerceIn(180L, 280L))
            .setInterpolator(interpolator(view.context))
            .start()
    }

    /** Extended FAB dinamico: si comprime scorrendo in giù e si riapre scorrendo in su (Echo 4.1.2). */
    fun attachScrollAwareFab(scrollView: ScrollView, fab: ExtendedFloatingActionButton) {
        val d = scrollView.resources.displayMetrics.density
        val threshold = (10 * d).toInt()
        scrollView.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            if (fab.visibility != View.VISIBLE) return@setOnScrollChangeListener
            val dy = scrollY - oldScrollY
            when {
                scrollY <= threshold -> if (!fab.isExtended) fab.extend()
                dy > threshold -> if (fab.isExtended) fab.shrink()
                dy < -threshold -> if (!fab.isExtended) fab.extend()
            }
        }
    }

    /** Nasconde dolcemente la floating navbar scorrendo in basso e la fa risalire scorrendo in alto. */
    fun attachScrollAwareDock(scrollView: ScrollView, dockProvider: () -> EchoFloatingNavDock?) {
        val d = scrollView.resources.displayMetrics.density
        val threshold = (14 * d).toInt()
        scrollView.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            val dock = dockProvider() ?: return@setOnScrollChangeListener
            if (!dock.shouldStayAllowed) return@setOnScrollChangeListener
            val dy = scrollY - oldScrollY
            when {
                scrollY <= threshold -> dock.setScrollCollapsed(false)
                dy > threshold -> dock.setScrollCollapsed(true)
                dy < -threshold -> dock.setScrollCollapsed(false)
            }
        }
    }

    fun attachScrollAwareDock(rv: RecyclerView, dockProvider: () -> EchoFloatingNavDock?) {
        val d = rv.resources.displayMetrics.density
        val threshold = (12 * d).toInt()
        rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val dock = dockProvider() ?: return
                if (!dock.shouldStayAllowed) return
                when {
                    !recyclerView.canScrollVertically(-1) -> dock.setScrollCollapsed(false)
                    dy > threshold -> dock.setScrollCollapsed(true)
                    dy < -threshold -> dock.setScrollCollapsed(false)
                }
            }
        })
    }
}

/**
 * Badge "twelve-sided cookie" di Echo Expressive (art_twelve_sided_cookie) con icona centrata
 * e rotazione elastica opzionale al tocco.
 */
class EchoCookieBadge(
    context: Context,
    iconRes: Int,
    containerColor: Int,
    iconColor: Int,
    iconDp: Int = 22
) : FrameLayout(context) {

    private val d = resources.displayMetrics.density
    private val cookieView: ImageView
    private val iconView: ImageView
    private var spinAngle = 0f

    init {
        cookieView = ImageView(context).apply {
            val dr = ContextCompat.getDrawable(context, R.drawable.art_twelve_sided_cookie)?.mutate()
            if (dr != null) {
                DrawableCompat.setTint(dr, containerColor)
                setImageDrawable(dr)
            }
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        iconView = ImageView(context).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(iconColor)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        addView(cookieView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val iconPx = (iconDp * d).toInt()
        addView(iconView, LayoutParams(iconPx, iconPx, Gravity.CENTER))
    }

    fun setColors(containerColor: Int, iconColor: Int) {
        cookieView.drawable?.mutate()?.let {
            DrawableCompat.setTint(it, containerColor)
            cookieView.setImageDrawable(it)
        }
        iconView.imageTintList = ColorStateList.valueOf(iconColor)
    }

    fun spinAccent() {
        spinAngle += 30f
        SpringAnimation(cookieView, DynamicAnimation.ROTATION, spinAngle).apply {
            spring = SpringForce(spinAngle).apply {
                stiffness = 380f
                dampingRatio = 0.65f
            }
            start()
        }
    }
}

/**
 * Pulsante Material 3 Expressive in stile Echo 4.1.2:
 * pillola piena a riposo (28dp) che si trasforma fluidamente in squircle (12dp) alla pressione
 * con ritorno a molla e feedback aptico.
 */
class EchoExpressiveButton(
    context: Context,
    label: String,
    iconRes: Int? = null,
    private val fillColor: Int,
    private val contentColor: Int,
    private val strokeColor: Int = Color.TRANSPARENT,
    private val onTap: () -> Unit
) : FrameLayout(context) {

    private val d = resources.displayMetrics.density
    private val restRadius = 26f * d
    private val pressedRadius = 12f * d
    private val bgDrawable = GradientDrawable().apply {
        cornerRadius = restRadius
        setColor(fillColor)
        if (strokeColor != Color.TRANSPARENT) setStroke((1 * d).toInt().coerceAtLeast(1), strokeColor)
    }
    private var radiusAnim: ValueAnimator? = null
    private var pressedDown = false

    init {
        isClickable = true
        isFocusable = true
        minimumHeight = (48 * d).toInt()
        background = RippleDrawable(
            ColorStateList.valueOf((contentColor and 0x00FFFFFF) or 0x26000000),
            bgDrawable,
            null
        )
        foreground = focusRingDrawable(focusColor(context), (3 * d).toInt(), false, restRadius, fill = true)

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding((18 * d).toInt(), (10 * d).toInt(), (20 * d).toInt(), (10 * d).toInt())
            if (iconRes != null) {
                addView(ImageView(context).apply {
                    setImageResource(iconRes)
                    imageTintList = ColorStateList.valueOf(contentColor)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }, LinearLayout.LayoutParams((20 * d).toInt(), (20 * d).toInt()).apply {
                    rightMargin = (8 * d).toInt()
                })
            }
            addView(TextView(context).apply {
                text = label
                textSize = 14f
                typeface = EchoMotion.semiBoldFont()
                setTextColor(contentColor)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
            })
        }
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    private fun morphCorner(to: Float, duration: Long) {
        radiusAnim?.cancel()
        radiusAnim = ValueAnimator.ofFloat(bgDrawable.cornerRadius, to).apply {
            this.duration = duration
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { bgDrawable.cornerRadius = it.animatedValue as Float }
            start()
        }
    }

    private fun animateScale(to: Float) {
        SpringAnimation(this, DynamicAnimation.SCALE_X, to).apply {
            spring = EchoMotion.snappySpring(to)
            start()
        }
        SpringAnimation(this, DynamicAnimation.SCALE_Y, to).apply {
            spring = EchoMotion.snappySpring(to)
            start()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressedDown = true
                morphCorner(pressedRadius, 95L)
                animateScale(0.95f)
            }
            MotionEvent.ACTION_UP -> {
                if (pressedDown) {
                    pressedDown = false
                    morphCorner(restRadius, 220L)
                    animateScale(1f)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                if (pressedDown) {
                    pressedDown = false
                    morphCorner(restRadius, 200L)
                    animateScale(1f)
                }
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        EchoMotion.hapticTap(this)
        if (!pressedDown) {
            morphCorner(pressedRadius, 80L)
            postDelayed({ morphCorner(restRadius, 220L) }, 90L)
            EchoMotion.springPop(this, 0.94f)
        }
        onTap()
        return super.performClick()
    }
}

/**
 * Indicatore "In riproduzione" animato di Echo (anim_now_playing: 3 barre equalizzatore fluide).
 */
class EchoNowPlayingBadge(
    context: Context,
    tintColor: Int,
    sizeDp: Int = 20
) : ImageView(context) {

    private var active = false

    init {
        scaleType = ScaleType.FIT_CENTER
        imageTintList = ColorStateList.valueOf(tintColor)
        setImageResource(R.drawable.anim_now_playing)
        val px = (sizeDp * resources.displayMetrics.density).toInt()
        layoutParams = ViewGroup.LayoutParams(px, px)
    }

    fun setPlaying(playing: Boolean) {
        active = playing
        visibility = if (playing) View.VISIBLE else View.GONE
        syncAnim()
    }

    fun setTint(color: Int) {
        imageTintList = ColorStateList.valueOf(color)
    }

    private fun syncAnim() {
        val anim = drawable as? Animatable ?: return
        if (active && isAttachedToWindow && visibility == View.VISIBLE) {
            if (!anim.isRunning) anim.start()
        } else {
            if (anim.isRunning) anim.stop()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncAnim()
    }

    override fun onDetachedFromWindow() {
        (drawable as? Animatable)?.stop()
        super.onDetachedFromWindow()
    }
}

/**
 * Echo 4.1.2 Expressive — Floating Liquid Bottom Navigation Bar.
 * Pillola sospesa arrotondata (32dp) con indicatore liquido animato da SpringAnimation
 * che si allunga elasticamente durante lo scorrimento da una scheda all'altra.
 */
class EchoFloatingNavDock(
    context: Context,
    private val tabs: List<TabSpec>,
    private val onSelect: (String) -> Unit
) : FrameLayout(context) {

    data class TabSpec(
        val id: String,
        val label: String,
        val iconSelected: Int,
        val iconUnselected: Int
    )

    private val d = resources.displayMetrics.density
    private val dockBgColor = EchoMotion.color(context, R.attr.navBackground, Color.DKGRAY)
    private val pillColor = EchoMotion.color(context, R.attr.navBarBackground, Color.GRAY)
    private val activeFgColor = EchoMotion.color(context, R.attr.navBarForeground, Color.WHITE)
    private val inactiveFgColor = EchoMotion.color(context, MR.attr.colorOnSurfaceVariant, Color.LTGRAY)
    private val strokeColor = EchoMotion.hairline(context)

    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pillColor }
    private val pillRect = RectF()
    private val tabRow: LinearLayout
    private val tabHolders = mutableListOf<TabHolder>()

    private var selectedIndex = 0
    private var pillCenterX = -1f
    private var targetCenterX = -1f
    private var pillAnim: SpringAnimation? = null
    private val pillHolder = FloatValueHolder(0f)

    var shouldStayAllowed: Boolean = true
        private set
    private var scrollCollapsed: Boolean = false
    private var currentlyVisible: Boolean = true

    private class TabHolder(
        val container: LinearLayout,
        val icon: ImageView,
        val label: TextView
    )

    init {
        setWillNotDraw(false)
        clipToPadding = false
        clipChildren = false
        elevation = 8f * d

        background = GradientDrawable().apply {
            cornerRadius = 32f * d
            setColor(dockBgColor)
            setStroke((1 * d).toInt().coerceAtLeast(1), strokeColor)
        }

        tabRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((8 * d).toInt(), (6 * d).toInt(), (8 * d).toInt(), (6 * d).toInt())
        }

        tabs.forEachIndexed { idx, spec ->
            val icon = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageResource(if (idx == 0) spec.iconSelected else spec.iconUnselected)
                imageTintList = ColorStateList.valueOf(if (idx == 0) activeFgColor else inactiveFgColor)
            }
            val lbl = TextView(context).apply {
                text = spec.label
                textSize = 11f
                typeface = if (idx == 0) EchoMotion.semiBoldFont() else EchoMotion.mediumFont()
                setTextColor(if (idx == 0) activeFgColor else inactiveFgColor)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
                gravity = Gravity.CENTER
            }
            val item = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                contentDescription = spec.label
                setPadding((6 * d).toInt(), (4 * d).toInt(), (6 * d).toInt(), (4 * d).toInt())
                foreground = focusRingDrawable(focusColor(context), (2.5f * d).toInt(), false, 24f * d, fill = true)
                addView(icon, LinearLayout.LayoutParams((22 * d).toInt(), (22 * d).toInt()).apply {
                    bottomMargin = (3 * d).toInt()
                })
                addView(lbl, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                setOnClickListener {
                    EchoMotion.hapticTap(this)
                    selectByIndex(idx, animate = true, notify = true)
                }
            }
            tabHolders += TabHolder(item, icon, lbl)
            tabRow.addView(item, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        }

        addView(tabRow, LayoutParams(LayoutParams.MATCH_PARENT, (64 * d).toInt()))
    }

    fun selectTab(id: String, animate: Boolean = true) {
        val idx = tabs.indexOfFirst { it.id == id }
        if (idx >= 0) selectByIndex(idx, animate = animate, notify = false)
    }

    private fun selectByIndex(index: Int, animate: Boolean, notify: Boolean) {
        val changed = index != selectedIndex
        selectedIndex = index
        tabHolders.forEachIndexed { i, h ->
            val on = i == index
            val spec = tabs[i]
            h.icon.setImageResource(if (on) spec.iconSelected else spec.iconUnselected)
            h.icon.imageTintList = ColorStateList.valueOf(if (on) activeFgColor else inactiveFgColor)
            h.label.setTextColor(if (on) activeFgColor else inactiveFgColor)
            h.label.typeface = if (on) EchoMotion.semiBoldFont() else EchoMotion.mediumFont()
            h.label.alpha = if (on) 1f else 0.80f
            if (on && animate) {
                EchoMotion.springPop(h.icon, 0.80f)
            }
        }
        movePillTo(index, animate && changed)
        if (notify) onSelect(tabs[index].id)
    }

    private fun centerFor(index: Int): Float {
        if (width <= 0 || tabs.isEmpty()) return 0f
        val item = tabHolders.getOrNull(index)?.container ?: return width / 2f
        return tabRow.left + item.left + item.width / 2f
    }

    private fun movePillTo(index: Int, animate: Boolean) {
        if (width <= 0) return
        val dest = centerFor(index)
        targetCenterX = dest
        if (!animate || pillCenterX < 0f) {
            pillAnim?.cancel()
            pillCenterX = dest
            invalidate()
            return
        }
        pillAnim?.cancel()
        pillHolder.value = pillCenterX
        pillAnim = SpringAnimation(pillHolder).apply {
            spring = SpringForce(dest).apply {
                stiffness = 360f
                dampingRatio = 0.68f
            }
            addUpdateListener { _, value, _ ->
                pillCenterX = value
                invalidate()
            }
            start()
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val dest = centerFor(selectedIndex)
        if (pillCenterX < 0f || !changed) {
            targetCenterX = dest
            if (pillAnim?.isRunning != true) pillCenterX = dest
        } else {
            targetCenterX = dest
            if (pillAnim?.isRunning != true) pillCenterX = dest
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (pillCenterX < 0f || tabs.isEmpty()) return
        val slotW = (tabRow.width - tabRow.paddingLeft - tabRow.paddingRight) / tabs.size.toFloat()
        val baseHalfW = min(slotW * 0.44f, 36f * d)
        // Effetto "liquid": mentre la pillola viaggia tra due tab si allunga elasticamente
        val travel = abs(targetCenterX - pillCenterX)
        val liquidStretch = min(travel * 0.24f, 18f * d)
        val halfW = baseHalfW + liquidStretch
        val top = 8f * d
        val bottom = top + 30f * d
        pillRect.set(pillCenterX - halfW, top, pillCenterX + halfW, bottom)
        canvas.drawRoundRect(pillRect, 15f * d, 15f * d, pillPaint)
    }

    fun setAllowed(allowed: Boolean) {
        shouldStayAllowed = allowed
        if (!allowed) scrollCollapsed = false
        updateDockVisibility(animate = true)
    }

    fun setScrollCollapsed(collapsed: Boolean) {
        if (scrollCollapsed == collapsed) return
        scrollCollapsed = collapsed
        updateDockVisibility(animate = true)
    }

    private fun updateDockVisibility(animate: Boolean) {
        val show = shouldStayAllowed && !scrollCollapsed
        if (show == currentlyVisible && (visibility == View.VISIBLE) == show) return
        currentlyVisible = show
        animate().cancel()
        val offY = (height.takeIf { it > 0 }?.toFloat() ?: (72f * d)) + 36f * d
        if (!animate) {
            translationY = if (show) 0f else offY
            alpha = if (show) 1f else 0f
            visibility = if (show) View.VISIBLE else View.GONE
            return
        }
        if (show) {
            visibility = View.VISIBLE
            if (alpha <= 0.05f) translationY = offY
            animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(EchoMotion.durationMedium(context).coerceIn(200L, 300L))
                .setInterpolator(EchoMotion.interpolator(context))
                .start()
        } else {
            animate()
                .translationY(offY)
                .alpha(0f)
                .setDuration(EchoMotion.durationShort(context).coerceIn(130L, 200L))
                .setInterpolator(DecelerateInterpolator())
                .withEndAction {
                    if (!currentlyVisible) visibility = View.GONE
                }
                .start()
        }
    }
}

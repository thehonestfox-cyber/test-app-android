package it.pez8

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Animatable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import java.util.concurrent.ConcurrentHashMap
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.R as MR

/** Sfondo chiaro dietro ai loghi, così si vedono anche col tema scuro. */
fun logoBackground(ctx: Context, radiusDp: Int) = GradientDrawable().apply {
    cornerRadius = radiusDp * ctx.resources.displayMetrics.density
    setColor(0xFFF1F1F1.toInt())
}

private val skyRe = Regex("""\bSKY\b""", RegexOption.IGNORE_CASE)
private const val LIST_LOGOS = "https://raw.githubusercontent.com/tv-logo/tv-logos/"

/** Loghi da provare: per i canali Sky solo quelli della lista (assets/logos_it.txt), mai da altri siti. */
private fun logoCandidates(ch: Channel): List<String> =
    if (ch.category == "SKY" || skyRe.containsMatchIn(ch.name)) ch.logos.filter { it.startsWith(LIST_LOGOS) }
    else ch.logos

private val logoGood = ConcurrentHashMap<String, String>()   // canale -> logo che si e' caricato
private val logoBad = ConcurrentHashMap<String, Long>()       // logo -> quando e' fallito
private const val BAD_MS = 10 * 60_000L

/**
 * Carica il logo del canale provando gli URL uno dopo l'altro; se nessuno va, mostra l'icona TV.
 * Ricorda il logo che ha funzionato (si riparte da quello) e salta per 10 minuti quelli falliti,
 * cosi' non si rifanno richieste inutili a ogni riga o card che si ricostruisce.
 */
fun loadChannelLogo(
    iv: ImageView, ch: Channel, usePlaylistLogo: Boolean = false, onImageReady: (() -> Unit)? = null
) {
    iv.tag = ch.url
    val candidates = if (usePlaylistLogo) ch.logos else logoCandidates(ch)
    val good = logoGood[ch.url]
    val now = System.currentTimeMillis()
    val list = if (good != null && good in candidates) listOf(good)
    else candidates.filter { (logoBad[it] ?: 0L) + BAD_MS < now }
    showLogo(iv, ch, list, 0, onImageReady)
}

private fun showLogo(iv: ImageView, ch: Channel, list: List<String>, idx: Int, onImageReady: (() -> Unit)?) {
    if (idx >= list.size) {
        iv.dispose()
        iv.imageTintList = ColorStateList.valueOf(0xFF777777.toInt())
        iv.setImageResource(R.drawable.ic_tv)
        return
    }
    iv.imageTintList = null
    val url = list[idx]
    iv.load(url) {
        crossfade(false)
        size(160, 112)   // loghi piccoli: decodifica leggera, scorrimento fluido
        allowRgb565(true)
        if (onImageReady != null) allowHardware(false) // Copertina acquisita su Canvas software.
        listener(
            onSuccess = { _, _ ->
                logoGood[ch.url] = url
                if (iv.tag == ch.url) onImageReady?.invoke()
            },
            onError = { _, _ ->
                logoBad[url] = System.currentTimeMillis()
                if (logoGood[ch.url] == url) logoGood.remove(ch.url)
                if (iv.tag == ch.url) showLogo(iv, ch, list, idx + 1, onImageReady)
            }
        )
    }
}

/** Lista con intestazioni di categoria e righe di canali (logo + nome). */
class ChannelAdapter(
    private val ctx: Context,
    private val onClick: (Channel) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    sealed class Row {
        data class Header(val title: String, val count: Int) : Row()
        data class Item(val ch: Channel, val ordinal: Int = 0) : Row()
    }

    private class HeaderHolder(val tv: TextView) : RecyclerView.ViewHolder(tv)
    private class ItemHolder(
        val card: MaterialCardView, val logo: ImageView, val badge: MaterialButton,
        val name: TextView, val sub: TextView, val more: ImageView?
    ) : RecyclerView.ViewHolder(card)

    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    private var rows: List<Row> = emptyList()
    private var urlIndex: Map<String, Int>? = null
    private var selectedUrl: String? = null
    private var selectedPos: Int = -1
    private var playing = false
    private val playbackPayload = Any()
    private var serverActions: ((Channel) -> Unit)? = null

    fun setServerRows(onMore: ((Channel) -> Unit)?) {
        val styleChanged = (onMore == null) != (serverActions == null)
        serverActions = onMore
        if (styleChanged && rows.isNotEmpty()) notifyDataSetChanged()
    }

    fun firstChannel(): Channel? = (rows.firstOrNull { it is Row.Item } as? Row.Item)?.ch

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()
    private fun col(attr: Int) = MaterialColors.getColor(ctx, attr, Color.MAGENTA)

    // Colori letti una sola volta (risolvere gli attributi del tema a ogni riga rallenta molto le TV)
    private val cSurfVar by lazy { col(MR.attr.colorSurfaceVariant) }
    private val cOnSurf by lazy { col(MR.attr.colorOnSurface) }
    private val cOnSurfVar by lazy { col(MR.attr.colorOnSurfaceVariant) }
    private val cServerLogo by lazy { ColorUtils.blendARGB(col(MR.attr.colorSurfaceContainerHighest), Color.WHITE, 0.66f) }
    private val cServerSub by lazy { ColorUtils.setAlphaComponent(cOnSurf, 168) }

    fun submit(r: List<Row>, prebuiltIndex: Map<String, Int>? = null, animateCategoryChange: Boolean = false) {
        val previous = rows
        if (r === previous || (r.size == previous.size && r.size <= 500 && r == previous)) return
        rows = r
        urlIndex = prebuiltIndex
        selectedPos = selectedUrl?.let { findPos(it) } ?: -1
        // Le righe numerate vanno ribindate quando il filtro cambia la loro posizione visibile.
        if (!animateCategoryChange || serverActions != null) {
            notifyDataSetChanged()
            return
        }

        // Un filtro di categoria conserva al massimo un blocco contiguo di canali.
        // Notifiche a intervalli (niente diff quadratico sui cambi di playlist molto grandi).
        val sharedCount = minOf(previous.size, r.size)
        val from = if (previous.size <= r.size) 0 else categoryBlockStart(previous, r)
        val to = if (r.size < previous.size) 0 else categoryBlockStart(r, previous)
        if (sharedCount == 0 || from < 0 || to < 0) {
            if (previous.isNotEmpty()) notifyItemRangeRemoved(0, previous.size)
            if (r.isNotEmpty()) notifyItemRangeInserted(0, r.size)
            return
        }
        val removedAfter = previous.size - from - sharedCount
        if (removedAfter > 0) notifyItemRangeRemoved(from + sharedCount, removedAfter)
        if (from > 0) notifyItemRangeRemoved(0, from)
        if (to > 0) notifyItemRangeInserted(0, to)
        val insertedAfter = r.size - to - sharedCount
        if (insertedAfter > 0) notifyItemRangeInserted(to + sharedCount, insertedAfter)
    }

    private fun categoryBlockStart(list: List<Row>, block: List<Row>): Int {
        val header = block.firstOrNull() as? Row.Header ?: return -1
        val start = list.indexOf(header)
        if (start < 0 || list.size - start < block.size) return -1
        return if (list.subList(start, start + block.size) == block) start else -1
    }

    private fun findPos(url: String): Int {
        urlIndex?.let { return it[url] ?: -1 }
        return rows.indexOfFirst { it is Row.Item && it.ch.url == url }
    }

    // Aggiorna solo le righe che cambiano in O(1) grazie all'indice precalcolato
    fun select(url: String?) {
        val old = selectedUrl
        if (old == url) return
        val oldPos = selectedPos
        selectedUrl = url
        val newPos = if (url != null) findPos(url) else -1
        selectedPos = newPos
        if (oldPos in rows.indices) notifyItemChanged(oldPos, playbackPayload)
        if (newPos in rows.indices && newPos != oldPos) notifyItemChanged(newPos, playbackPayload)
    }

    fun setPlaying(active: Boolean) {
        if (playing == active) return
        playing = active
        if (selectedPos in rows.indices) notifyItemChanged(selectedPos, playbackPayload)
    }

    private fun bindPlayback(h: ItemHolder, position: Int) {
        val active = playing && position == selectedPos
        h.badge.visibility = if (active) View.VISIBLE else View.GONE
        animateBadge(h, active && h.itemView.isAttachedToWindow)
        androidx.core.view.ViewCompat.setStateDescription(h.card, if (active) "In riproduzione" else null)
    }

    private fun animateBadge(h: ItemHolder, active: Boolean) {
        val animation = h.badge.icon as Animatable
        if (active && ValueAnimator.areAnimatorsEnabled()) {
            if (!animation.isRunning) animation.start()
        } else if (animation.isRunning) animation.stop()
    }

    override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) {
        if (holder is ItemHolder) animateBadge(holder, holder.badge.visibility == View.VISIBLE)
    }

    override fun onViewDetachedFromWindow(holder: RecyclerView.ViewHolder) {
        if (holder is ItemHolder) animateBadge(holder, false)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (holder is ItemHolder && payloads.isNotEmpty() && payloads.all { it === playbackPayload }) {
            bindPlayback(holder, position)
        } else super.onBindViewHolder(holder, position, payloads)
    }

    fun positionOf(url: String): Int = findPos(url)

    // Se sopra la riga con il focus c'è un'intestazione tagliata o fuori vista, la lista scorre fino a mostrarla
    private fun revealHeaderAbove(v: View) {
        val rv = v.parent as? RecyclerView ?: return
        val pos = rv.getChildAdapterPosition(v)
        if (pos <= 0 || rows.getOrNull(pos - 1) !is Row.Header) return
        rv.post {
            val lm = rv.layoutManager as? LinearLayoutManager ?: return@post
            val header = lm.findViewByPosition(pos - 1)
            if (header == null || header.top < 0) lm.scrollToPositionWithOffset(pos - 1, 0)
        }
    }

    override fun getItemCount() = rows.size

    override fun getItemViewType(position: Int): Int {
        val type = if (rows[position] is Row.Header) 0 else 1
        return if (serverActions != null) type + 2 else type
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val server = viewType >= 2
        if (viewType % 2 == 0) {
            val t = TextView(ctx).apply {
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(col(androidx.appcompat.R.attr.colorPrimary))
                setPadding(dp(if (server) 24 else 4), dp(16), dp(if (server) 16 else 4), dp(4))
                androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
                layoutParams = RecyclerView.LayoutParams(MATCH, WRAP)
            }
            return HeaderHolder(t)
        }
        val logo = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(if (server) 4 else 6), dp(4), dp(if (server) 4 else 6), dp(4))
            background = if (server) GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(cServerLogo)
            } else logoBackground(ctx, 8)
            if (server) clipToOutline = true
        }
        val cover = FrameLayout(ctx).apply { addView(logo, FrameLayout.LayoutParams(MATCH, MATCH)) }
        val badge = LayoutInflater.from(ctx).inflate(R.layout.echo_channel_now_playing, cover, false) as MaterialButton
        cover.addView(badge)
        val name = TextView(ctx).apply {
            textSize = 16f
            if (!server) setTypeface(typeface, Typeface.BOLD)
            setTextColor(col(MR.attr.colorOnSurface))
            maxLines = if (server) 2 else 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val sub = TextView(ctx).apply {
            textSize = if (server) 14f else 13f
            setTextColor(col(MR.attr.colorOnSurfaceVariant))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(name)
            addView(sub)
        }
        val more = if (server) ImageView(ctx).apply {
            setImageResource(R.drawable.ic_more_horiz)
            scaleType = ImageView.ScaleType.CENTER
            isFocusable = true
            useEchoToolbarFeedback()
        } else null
        val row = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            // Il riempimento grigio arriva ai bordi; gli inset sono solo del contenuto.
            if (server) setPadding(dp(24), dp(4), dp(12), dp(4))
            else setPadding(dp(12), dp(10), dp(12), dp(10))
            addView(cover, LinearLayout.LayoutParams(dp(64), dp(if (server) 64 else 44)).apply {
                marginEnd = dp(if (server) 8 else 14)
            })
            addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
            more?.let { addView(it, LinearLayout.LayoutParams(dp(48), dp(48))) }
        }
        val card = MaterialCardView(ctx).apply {
            radius = dp(16).toFloat()
            cardElevation = 0f
            isClickable = true
            isFocusable = true
            if (server) {
                // Il tema Material3 assegna comunque un bordo alla card con sfondo trasparente.
                strokeWidth = 0
                useCategoryFeedback()
            } else useGrayCardFocus()
            addView(row)
            layoutParams = RecyclerView.LayoutParams(MATCH, WRAP).apply { topMargin = if (server) 0 else dp(6) }
        }
        // Le intestazioni di categoria non prendono il focus: salendo col telecomando la lista non le
        // scopriva più e la prima categoria restava nascosta sopra. Qui la si riporta in vista.
        card.onFocusChangeListener = View.OnFocusChangeListener { v, has ->
            if (has) revealHeaderAbove(v)
        }
        return ItemHolder(card, logo, badge, name, sub, more)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val r = rows[position]) {
            is Row.Header -> (holder as HeaderHolder).tv.text = "${r.title} · ${r.count}"
            is Row.Item -> {
                val h = holder as ItemHolder
                val ch = r.ch
                val server = h.more != null
                // Alcuni nomi dal provider conservano il separatore dopo la rimozione di «FHD».
                val name = if (server) ch.name.trimEnd { it.isWhitespace() || it == '•' || it == '·' }.ifBlank { ch.name }
                else ch.name
                h.name.text = if (server && r.ordinal > 0) "${r.ordinal}. $name" else name
                h.sub.text = ch.quality.ifEmpty { "Diretta" }
                h.card.setCardBackgroundColor(if (server) Color.TRANSPARENT else cSurfVar)
                h.name.setTextColor(cOnSurf)
                h.sub.setTextColor(if (server) cServerSub else cOnSurfVar)
                bindPlayback(h, position)
                h.card.setOnClickListener { onClick(ch) }
                h.more?.apply {
                    imageTintList = ColorStateList.valueOf(cOnSurf)
                    contentDescription = "Altro: $name"
                    setOnClickListener { serverActions?.invoke(ch) }
                }
                loadChannelLogo(h.logo, ch, usePlaylistLogo = server)
            }
        }
    }
}

/**
 * Pillole categoria riciclate in un RecyclerView orizzontale:
 * istantaneo anche con centinaia di categorie (a differenza di un HorizontalScrollView con centinaia di pulsanti).
 */
class CategoryChipAdapter(
    private val ctx: Context,
    private val onSelect: (String?) -> Unit
) : RecyclerView.Adapter<CategoryChipAdapter.Holder>() {

    data class ChipItem(val label: String, val category: String?)

    class Holder(val card: MaterialCardView, val tv: TextView) : RecyclerView.ViewHolder(card) {
        var anim: ValueAnimator? = null
        var boundChecked: Boolean? = null
    }

    private var items: List<ChipItem> = emptyList()
    private var selectedCategory: String? = null
    private var selectedPos: Int = 0

    private val argb = ArgbEvaluator()
    private val morphInterp = PathInterpolator(0.2f, 0f, 0f, 1f)
    private val bounceInterp = OvershootInterpolator(1.6f)

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()
    private fun col(attr: Int) = MaterialColors.getColor(ctx, attr, Color.MAGENTA)

    private val cSelBg by lazy { col(MR.attr.colorSecondaryContainer) }
    private val cSelFg by lazy { col(MR.attr.colorOnSecondaryContainer) }
    private val cDefBg by lazy { col(MR.attr.colorSurfaceContainerHighest) }
    private val cDefFg by lazy { col(MR.attr.colorOnSurface) }
    private val radiusPill by lazy { dp(20).toFloat() }
    private val radiusChecked by lazy { dp(10).toFloat() }

    fun submit(newItems: List<ChipItem>, selected: String?) {
        if (newItems == items && selected == selectedCategory) return
        items = newItems
        selectedCategory = selected
        selectedPos = items.indexOfFirst { it.category == selected }.coerceAtLeast(0)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val tv = TextView(ctx).apply {
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
            maxLines = 1
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        val card = MaterialCardView(ctx).apply {
            radius = radiusPill
            cardElevation = 0f
            strokeWidth = 0
            isClickable = true
            isFocusable = true
            useCategoryFeedback()
            addView(tv, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = resources.getDimensionPixelSize(R.dimen.echo_tab_spacing)
            }
        }
        return Holder(card, tv)
    }

    private fun applyState(holder: Holder, checked: Boolean, animate: Boolean) {
        holder.anim?.cancel()
        holder.anim = null
        val targetBg = if (checked) cSelBg else cDefBg
        val targetFg = if (checked) cSelFg else cDefFg
        val targetRad = if (checked) radiusChecked else radiusPill
        val prevChecked = holder.boundChecked
        holder.boundChecked = checked
        if (!animate || prevChecked == null || prevChecked == checked) {
            holder.card.setCardBackgroundColor(targetBg)
            holder.tv.setTextColor(targetFg)
            holder.card.radius = targetRad
            holder.card.scaleX = 1f
            holder.card.scaleY = 1f
            return
        }
        val startBg = if (prevChecked) cSelBg else cDefBg
        val startFg = if (prevChecked) cSelFg else cDefFg
        val startRad = if (prevChecked) radiusChecked else radiusPill
        holder.anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 240L
            interpolator = morphInterp
            addUpdateListener { va ->
                val f = va.animatedValue as Float
                holder.card.setCardBackgroundColor(argb.evaluate(f, startBg, targetBg) as Int)
                holder.tv.setTextColor(argb.evaluate(f, startFg, targetFg) as Int)
                holder.card.radius = startRad + (targetRad - startRad) * f
            }
            start()
        }
        holder.card.animate().cancel()
        if (checked) {
            holder.card.scaleX = 0.92f
            holder.card.scaleY = 0.92f
            holder.card.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(260L)
                .setInterpolator(bounceInterp)
                .start()
        } else {
            holder.card.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(180L)
                .start()
        }
    }

    override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.contains(PAYLOAD_SEL)) {
            val checked = items[position].category == selectedCategory
            applyState(holder, checked, animate = true)
            return
        }
        onBindViewHolder(holder, position)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        val checked = item.category == selectedCategory
        holder.tv.text = item.label
        applyState(holder, checked, animate = false)
        holder.card.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
            val tapped = items[pos]
            if (tapped.category == selectedCategory) return@setOnClickListener
            val prev = selectedPos
            selectedCategory = tapped.category
            selectedPos = pos
            if (prev in items.indices) notifyItemChanged(prev, PAYLOAD_SEL)
            notifyItemChanged(pos, PAYLOAD_SEL)
            onSelect(tapped.category)
        }
    }

    companion object {
        private const val PAYLOAD_SEL = "sel"
    }
}


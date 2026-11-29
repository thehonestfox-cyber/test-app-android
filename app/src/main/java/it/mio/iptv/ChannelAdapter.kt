package it.mio.iptv

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import java.util.concurrent.ConcurrentHashMap
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.R as MR

/** Sfondo chiaro dietro ai loghi, così si vedono anche col tema scuro. */
fun logoBackground(ctx: Context, radiusDp: Int) = GradientDrawable().apply {
    cornerRadius = radiusDp * ctx.resources.displayMetrics.density
    setColor(0xFFF3F6FA.toInt())
}

private val skyRe = Regex("""\bSKY\b""", RegexOption.IGNORE_CASE)
private const val LIST_LOGOS = "https://raw.githubusercontent.com/tv-logo/tv-logos/"

/** Loghi da provare: per i canali Sky solo quelli della lista (assets/logos_it.txt), mai da altri siti. */
private fun logoCandidates(ch: Channel): List<String> =
    if (ch.category == "SKY" || skyRe.containsMatchIn(ch.name)) ch.logos.filter { it.startsWith(LIST_LOGOS) }
    else ch.logos

private val logoGood = ConcurrentHashMap<String, String>()
private val logoBad = ConcurrentHashMap<String, Long>()
private const val BAD_MS = 10 * 60_000L

fun loadChannelLogo(iv: ImageView, ch: Channel) {
    iv.tag = ch.url
    val good = logoGood[ch.url]
    val now = System.currentTimeMillis()
    val list = if (good != null) listOf(good)
    else logoCandidates(ch).filter { (logoBad[it] ?: 0L) + BAD_MS < now }
    showLogo(iv, ch, list, 0)
}

private fun showLogo(iv: ImageView, ch: Channel, list: List<String>, idx: Int) {
    if (idx >= list.size) {
        iv.dispose()
        iv.imageTintList = ColorStateList.valueOf(0xFF6A747E.toInt())
        iv.setImageResource(R.drawable.ic_tv)
        return
    }
    iv.imageTintList = null
    val url = list[idx]
    iv.load(url) {
        crossfade(false)
        size(160, 112)
        allowRgb565(true)
        listener(
            onSuccess = { _, _ -> logoGood[ch.url] = url },
            onError = { _, _ ->
                logoBad[url] = System.currentTimeMillis()
                if (logoGood[ch.url] == url) logoGood.remove(ch.url)
                if (iv.tag == ch.url) showLogo(iv, ch, list, idx + 1)
            }
        )
    }
}

/**
 * Lista canali in stile Echo 4.1.2 Expressive:
 * intestazioni di categoria con pillola contatore, card tonali arrotondate (18dp)
 * e equalizzatore animato (anim_now_playing) sul canale in riproduzione.
 */
class ChannelAdapter(
    private val ctx: Context,
    private val onClick: (Channel) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    sealed class Row {
        data class Header(val title: String, val count: Int) : Row()
        data class Item(val ch: Channel) : Row()
    }

    private class HeaderHolder(val row: LinearLayout, val title: TextView, val count: TextView) :
        RecyclerView.ViewHolder(row)

    private class ItemHolder(
        val card: MaterialCardView,
        val logo: ImageView,
        val name: TextView,
        val sub: TextView,
        val eqWrap: FrameLayout,
        val eq: EchoNowPlayingBadge
    ) : RecyclerView.ViewHolder(card)

    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    private var rows: List<Row> = emptyList()
    private var urlIndex: Map<String, Int>? = null
    private var selectedUrl: String? = null
    private var selectedPos: Int = -1

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()
    private fun col(attr: Int) = MaterialColors.getColor(ctx, attr, Color.MAGENTA)

    private val cPrimary by lazy { col(androidx.appcompat.R.attr.colorPrimary) }
    private val cPrimaryCont by lazy { col(MR.attr.colorPrimaryContainer) }
    private val cOnPrimaryCont by lazy { col(MR.attr.colorOnPrimaryContainer) }
    private val cSel by lazy { col(R.attr.pezSelection) }
    private val cSurfCont by lazy { col(MR.attr.colorSurfaceContainer) }
    private val cSurfHigh by lazy { col(MR.attr.colorSurfaceContainerHigh) }
    private val cOnSurf by lazy { col(MR.attr.colorOnSurface) }
    private val cOnSurfVar by lazy { col(MR.attr.colorOnSurfaceVariant) }
    private val cOnSec by lazy { col(MR.attr.colorOnSecondaryContainer) }

    fun submit(r: List<Row>, prebuiltIndex: Map<String, Int>? = null) {
        if (r === rows || (r.size == rows.size && r.size <= 500 && r == rows)) return
        rows = r
        urlIndex = prebuiltIndex
        selectedPos = selectedUrl?.let { findPos(it) } ?: -1
        notifyDataSetChanged()
    }

    private fun findPos(url: String): Int {
        urlIndex?.let { return it[url] ?: -1 }
        return rows.indexOfFirst { it is Row.Item && it.ch.url == url }
    }

    fun select(url: String?) {
        val old = selectedUrl
        if (old == url) return
        val oldPos = selectedPos
        selectedUrl = url
        val newPos = if (url != null) findPos(url) else -1
        selectedPos = newPos
        if (oldPos in rows.indices) notifyItemChanged(oldPos)
        if (newPos in rows.indices && newPos != oldPos) notifyItemChanged(newPos)
    }

    fun positionOf(url: String): Int = findPos(url)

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

    override fun getItemViewType(position: Int) = if (rows[position] is Row.Header) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        if (viewType == 0) {
            val title = TextView(ctx).apply {
                textSize = 14f
                typeface = EchoMotion.semiBoldFont()
                setTextColor(cPrimary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val count = TextView(ctx).apply {
                textSize = 11.5f
                typeface = EchoMotion.mediumFont()
                setTextColor(cOnSurfVar)
                includeFontPadding = false
                setPadding(dp(9), dp(3), dp(9), dp(3))
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(cSurfHigh)
                }
            }
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(18), dp(4), dp(6))
                addView(title, LinearLayout.LayoutParams(0, WRAP, 1f))
                addView(count, LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(8) })
                layoutParams = RecyclerView.LayoutParams(MATCH, WRAP)
            }
            return HeaderHolder(row, title, count)
        }

        val logo = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(6), dp(4), dp(6), dp(4))
            background = logoBackground(ctx, 12)
            clipToOutline = true
        }
        val name = TextView(ctx).apply {
            textSize = 15.5f
            typeface = EchoMotion.semiBoldFont()
            setTextColor(cOnSurf)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val sub = TextView(ctx).apply {
            textSize = 12.5f
            setTextColor(cOnSurfVar)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(name)
            addView(sub)
        }
        val eq = EchoNowPlayingBadge(ctx, cOnPrimaryCont, sizeDp = 18)
        val eqWrap = FrameLayout(ctx).apply {
            visibility = View.GONE
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(cPrimaryCont)
            }
            addView(eq, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
        }
        val row = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            addView(logo, LinearLayout.LayoutParams(dp(64), dp(44)).apply { rightMargin = dp(14) })
            addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(eqWrap, LinearLayout.LayoutParams(dp(34), dp(34)).apply { leftMargin = dp(10) })
        }
        val card = MaterialCardView(ctx).apply {
            radius = dp(18).toFloat()
            cardElevation = 0f
            isClickable = true
            isFocusable = true
            enableFocusRing()
            addView(row)
            layoutParams = RecyclerView.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) }
        }
        val ring = card.onFocusChangeListener
        card.onFocusChangeListener = View.OnFocusChangeListener { v, has ->
            ring?.onFocusChange(v, has)
            if (has) revealHeaderAbove(v)
        }
        return ItemHolder(card, logo, name, sub, eqWrap, eq)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val r = rows[position]) {
            is Row.Header -> {
                val h = holder as HeaderHolder
                h.title.text = r.title
                h.count.text = r.count.toString()
            }
            is Row.Item -> {
                val h = holder as ItemHolder
                val ch = r.ch
                h.name.text = ch.name
                h.sub.text = ch.quality.ifEmpty { "Diretta" }
                val sel = ch.url == selectedUrl
                h.card.setCardBackgroundColor(if (sel) cSel else cSurfCont)
                h.card.radius = dp(if (sel) 22 else 16).toFloat()
                h.name.setTextColor(if (sel) cOnSec else cOnSurf)
                h.sub.setTextColor(if (sel) cOnSec else cOnSurfVar)
                h.eqWrap.visibility = if (sel) View.VISIBLE else View.GONE
                h.eq.setPlaying(sel)
                h.card.setOnClickListener {
                    EchoMotion.hapticTick(it)
                    EchoMotion.springPop(it, 0.97f)
                    onClick(ch)
                }
                loadChannelLogo(h.logo, ch)
            }
        }
    }
}

/**
 * Pill-style category cards in stile Echo 4.1.2 Expressive:
 * non selezionato = card morbida (14dp); selezionato = pillola Expressive piena (24dp)
 * con accento tonale PrimaryContainer, rimbalzo elastico e feedback aptico.
 */
class CategoryChipAdapter(
    private val ctx: Context,
    private val onSelect: (String?) -> Unit
) : RecyclerView.Adapter<CategoryChipAdapter.Holder>() {

    data class ChipItem(val label: String, val category: String?)

    class Holder(val card: MaterialCardView, val tv: TextView) : RecyclerView.ViewHolder(card)

    private var items: List<ChipItem> = emptyList()
    private var selectedCategory: String? = null
    private var selectedPos: Int = 0

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()
    private fun col(attr: Int) = MaterialColors.getColor(ctx, attr, Color.MAGENTA)

    private val cSelBg by lazy { col(MR.attr.colorPrimaryContainer) }
    private val cSelFg by lazy { col(MR.attr.colorOnPrimaryContainer) }
    private val cDefBg by lazy { col(MR.attr.colorSurfaceContainerHigh) }
    private val cDefFg by lazy { col(MR.attr.colorOnSurfaceVariant) }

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
            typeface = EchoMotion.semiBoldFont()
            includeFontPadding = false
            maxLines = 1
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(9), dp(16), dp(9))
        }
        val card = MaterialCardView(ctx).apply {
            radius = dp(14).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            isClickable = true
            isFocusable = true
            enableFocusRing()
            addView(tv, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(8)
            }
        }
        return Holder(card, tv)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        val checked = item.category == selectedCategory
        holder.tv.text = item.label
        holder.card.radius = dp(if (checked) 24 else 14).toFloat()
        holder.card.setCardBackgroundColor(if (checked) cSelBg else cDefBg)
        holder.tv.setTextColor(if (checked) cSelFg else cDefFg)
        holder.card.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
            val tapped = items[pos]
            EchoMotion.hapticTick(it)
            EchoMotion.springPop(it, 0.92f)
            if (tapped.category == selectedCategory) return@setOnClickListener
            val prev = selectedPos
            selectedCategory = tapped.category
            selectedPos = pos
            if (prev in items.indices) notifyItemChanged(prev)
            notifyItemChanged(pos)
            onSelect(tapped.category)
        }
    }
}

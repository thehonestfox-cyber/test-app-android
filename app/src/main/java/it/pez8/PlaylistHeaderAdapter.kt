package it.pez8

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView

/** Metadati e comandi scorrono con le righe riciclate, senza entrare nell'indice dei canali. */
internal class PlaylistHeaderAdapter(private val content: View) : RecyclerView.Adapter<PlaylistHeaderAdapter.Holder>() {
    class Holder(val container: FrameLayout) : RecyclerView.ViewHolder(container)

    override fun getItemCount() = 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(FrameLayout(parent.context).apply {
        layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    })

    override fun onBindViewHolder(holder: Holder, position: Int) {
        if (content.parent === holder.container) return
        (content.parent as? ViewGroup)?.removeView(content)
        holder.container.addView(content)
    }
}

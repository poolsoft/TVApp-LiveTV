package com.tvapp.livetv.vod

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tvapp.livetv.databinding.ItemVodContinueHeaderBinding

class VodContinueHeaderAdapter(
    private val continueAdapter: VodPosterAdapter,
) : RecyclerView.Adapter<VodContinueHeaderAdapter.ViewHolder>() {

    private var visible = false
    private var railHeightPx = 0
    private var labelVisible = true
    private var boundRecycler: RecyclerView? = null

    fun setVisible(show: Boolean) {
        if (visible == show) return
        visible = show
        if (show) notifyItemInserted(0) else notifyItemRemoved(0)
    }

    fun setGeometry(railHeightPx: Int, labelVisible: Boolean) {
        val degisti = this.railHeightPx != railHeightPx || this.labelVisible != labelVisible
        this.railHeightPx = railHeightPx
        this.labelVisible = labelVisible
        if (degisti && visible) {
            notifyItemChanged(0)
        }
    }

    fun focusItem(targetIndex: Int) {
        val recycler = boundRecycler ?: return
        recycler.post {
            recycler.scrollToPosition(targetIndex)
            recycler.postDelayed({
                val vh = recycler.findViewHolderForAdapterPosition(targetIndex)
                vh?.itemView?.requestFocus() ?: recycler.requestFocus()
            }, 60L)
        }
    }

    override fun getItemCount(): Int = if (visible) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemVodContinueHeaderBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind()
    }

    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)
        if (boundRecycler === holder.recycler) boundRecycler = null
    }

    inner class ViewHolder(
        private val binding: ItemVodContinueHeaderBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        val recycler: RecyclerView get() = binding.vodRecyclerContinue

        init {
            binding.vodRecyclerContinue.layoutManager =
                LinearLayoutManager(binding.root.context, RecyclerView.HORIZONTAL, false)
            binding.vodRecyclerContinue.adapter = continueAdapter
        }

        fun bind() {
            boundRecycler = binding.vodRecyclerContinue
            binding.vodContinueLabel.visibility = if (labelVisible) View.VISIBLE else View.GONE
            if (railHeightPx > 0) {
                val params = binding.vodRecyclerContinue.layoutParams
                if (params.height != railHeightPx) {
                    params.height = railHeightPx
                    binding.vodRecyclerContinue.layoutParams = params
                }
            }
        }
    }
}

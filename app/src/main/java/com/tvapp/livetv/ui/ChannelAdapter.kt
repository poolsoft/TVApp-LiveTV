package com.tvapp.livetv.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.media.tv.TvContract
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.tvapp.livetv.web.StreamHealthStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import com.tvapp.livetv.R
import com.tvapp.livetv.data.ProgramSummary
import com.tvapp.livetv.databinding.ItemChannelBinding
import com.tvapp.livetv.model.LiveChannel
import com.tvapp.livetv.image.ChannelLogoLoader

class ChannelAdapter(
    private val onSelected: (LiveChannel) -> Unit,
    private val onManage: (LiveChannel) -> Unit,
    private val onFocused: (LiveChannel, Int, Int) -> Unit,
    private val isParentalLocked: (LiveChannel) -> Boolean,
) : RecyclerView.Adapter<ChannelAdapter.ChannelViewHolder>() {
    private val channels = mutableListOf<LiveChannel>()
    private val channelIndexBySourceKey = mutableMapOf<String, Int>()
    private val programs = mutableMapOf<String, ProgramSummary>()
    private val healthStatuses = mutableMapOf<String, StreamHealthStatus>()
    private var multiViewSlots = emptyMap<String, Int>()

    fun showMultiViewSelection(keys: List<String>) {
        val slots = keys.mapIndexed { index, key -> key to index + 1 }.toMap()
        if (slots == multiViewSlots) return
        val changed = (multiViewSlots.keys + slots.keys).filter { multiViewSlots[it] != slots[it] }
        multiViewSlots = slots
        changed.forEach { key -> channelIndexBySourceKey[key]?.let { notifyItemChanged(it) } }
    }
    private var rowOptions = ChannelRowOptions()
    private var showIptvMembership = false
    private var selectedSourceKey: String? = null
    private var lastFocusedPosition: Int = RecyclerView.NO_POSITION
    private val prefetchHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var pendingPrefetchRunnable: Runnable? = null
    /** Positions of rows bound with a program progress bar; advanced by the
     *  1-minute program tick instead of full adapter refreshes. */
    private val programBoundPositions = mutableSetOf<Int>()
    private var programTickJob: Job? = null
    private var programTickScope: CoroutineScope? = null

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long {
        val anahtar = channels.getOrNull(position)?.sourceKey ?: return RecyclerView.NO_ID
        return stabilKimlikUret(anahtar)
    }

    fun submitList(items: List<LiveChannel>) {
        programBoundPositions.clear()
        val previous = channels.toList()
        if (previous.isEmpty() || items.isEmpty() || maxOf(previous.size, items.size) > DIFF_ESIK_SAYISI) {
            channels.clear()
            channels.addAll(items)
            rebuildChannelIndex()
            notifyDataSetChanged()
            return
        }
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = previous.size
            override fun getNewListSize() = items.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                previous[oldItemPosition].sourceKey == items[newItemPosition].sourceKey

            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                previous[oldItemPosition] == items[newItemPosition]
        })
        channels.clear()
        channels.addAll(items)
        rebuildChannelIndex()
        diff.dispatchUpdatesTo(this)
    }

    fun appendItems(items: List<LiveChannel>) {
        programBoundPositions.clear()
        if (items.isEmpty()) return
        val start = channels.size
        channels.addAll(items)
        items.forEachIndexed { offset, channel ->
            channelIndexBySourceKey[channel.sourceKey] = start + offset
        }
        notifyItemRangeInserted(start, items.size)
    }

    fun select(sourceKey: String) {
        val eskiAnahtar = selectedSourceKey
        if (eskiAnahtar == sourceKey) return
        val yeniIndeks = channelIndexBySourceKey[sourceKey] ?: return
        selectedSourceKey = sourceKey
        eskiAnahtar?.let { anahtar ->
            channelIndexBySourceKey[anahtar]?.let { eskiIndeks ->
                notifyItemChanged(eskiIndeks, PAYLOAD_SELECTION)
            }
        }
        notifyItemChanged(yeniIndeks, PAYLOAD_SELECTION)
    }

    /** Starts a 60-second tick that re-binds only rows showing a program
     *  progress bar, so elapsed-time progress stays current without full
     *  adapter refreshes or per-second work. */
    fun startProgramTicker(scope: CoroutineScope) {
        if (programTickScope == scope) return
        programTickScope = scope
        programTickJob?.cancel()
        programTickJob = scope.launch {
            while (isActive) {
                delay(PROGRAM_TICK_MILLIS)
                refreshProgramProgress()
            }
        }
    }

    fun stopProgramTicker() {
        programTickJob?.cancel()
        programTickJob = null
        programTickScope = null
    }

    fun cancelPendingPrefetch() {
        pendingPrefetchRunnable?.let { prefetchHandler.removeCallbacks(it) }
        pendingPrefetchRunnable = null
    }

    private fun refreshProgramProgress() {
        if (!rowOptions.showProgress) return
        val positions = programBoundPositions.filter { it in channels.indices }.ifEmpty { return }
        positions.forEach { position ->
            notifyItemChanged(position, PAYLOAD_PROGRAM)
        }
    }

    fun submitPrograms(items: Map<String, ProgramSummary>) {
        val previous = programs.toMap()
        programs.clear()
        programs.putAll(items)
        val changedKeys = buildSet {
            previous.forEach { (key, value) -> if (items[key] != value) add(key) }
            items.forEach { (key, value) -> if (previous[key] != value) add(key) }
        }
        changedKeys.forEach { sourceKey ->
            channelIndexBySourceKey[sourceKey]?.let { index ->
                notifyItemChanged(index, PAYLOAD_PROGRAM)
            }
        }
    }

    fun submitProgram(sourceKey: String, program: ProgramSummary?) {
        val previous = programs[sourceKey]
        if (previous == program) return
        if (program == null) programs.remove(sourceKey) else programs[sourceKey] = program
        channelIndexBySourceKey[sourceKey]?.let { index ->
            notifyItemChanged(index, PAYLOAD_PROGRAM)
        }
    }

    fun submitHealthStatuses(items: Map<String, StreamHealthStatus>) {
        val previous = healthStatuses.toMap()
        healthStatuses.clear()
        healthStatuses.putAll(items)
        val changedKeys = buildSet {
            previous.forEach { (key, value) -> if (items[key] != value) add(key) }
            items.forEach { (key, value) -> if (previous[key] != value) add(key) }
        }
        changedKeys.forEach { sourceKey ->
            channelIndexBySourceKey[sourceKey]?.let { index ->
                notifyItemChanged(index, PAYLOAD_HEALTH)
            }
        }
    }

    fun submitHealthStatus(sourceKey: String, status: StreamHealthStatus?) {
        val previous = healthStatuses[sourceKey]
        if (previous == status) return
        if (status == null) healthStatuses.remove(sourceKey) else healthStatuses[sourceKey] = status
        channelIndexBySourceKey[sourceKey]?.let { index ->
            notifyItemChanged(index, PAYLOAD_HEALTH)
        }
    }

    private fun rebuildChannelIndex() {
        channelIndexBySourceKey.clear()
        channels.forEachIndexed { index, channel ->
            channelIndexBySourceKey[channel.sourceKey] = index
        }
    }

    fun applyRowOptions(options: ChannelRowOptions) {
        if (!options.showLogo) cancelPendingPrefetch()
        if (!options.showProgress) {
            stopProgramTicker()
            programBoundPositions.clear()
        }
        if (rowOptions == options) return
        rowOptions = options
        notifyItemRangeChanged(0, itemCount)
    }

    override fun onViewRecycled(holder: ChannelViewHolder) {
        val pos = holder.bindingAdapterPosition
        if (pos != RecyclerView.NO_POSITION) {
            programBoundPositions.remove(pos)
        }
        holder.onRecycled()
        super.onViewRecycled(holder)
    }

    fun showIptvMembership(show: Boolean) {
        if (showIptvMembership == show) return
        showIptvMembership = show
        notifyItemRangeChanged(0, itemCount)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ChannelViewHolder {
        val binding = ItemChannelBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ChannelViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ChannelViewHolder, position: Int) {
        val channel = channels[position]
        holder.bind(channel, programs[channel.sourceKey])
    }

    override fun onBindViewHolder(
        holder: ChannelViewHolder,
        position: Int,
        payloads: MutableList<Any>,
    ) {
        if (payloads.isEmpty()) {
            onBindViewHolder(holder, position)
            return
        }
        val channel = channels[position]
        if (PAYLOAD_PROGRAM in payloads && (rowOptions.showProgram || rowOptions.showProgress)) {
            holder.bindProgram(channel, programs[channel.sourceKey])
        }
        if (PAYLOAD_SELECTION in payloads) holder.bindSelection(channel)
        if (PAYLOAD_HEALTH in payloads) holder.bindHealth(channel)
    }

    override fun getItemCount(): Int = channels.size

    inner class ChannelViewHolder(
        private val binding: ItemChannelBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        private var appliedTheme: com.tvapp.livetv.settings.OsdTheme? = null
        private var appliedPalette: com.tvapp.livetv.settings.AppColorPalette? = null
        private var boundChannel: LiveChannel? = null

        init {
            val metrics = binding.root.resources.displayMetrics
            val rowHeight = (metrics.heightPixels * ROW_HEIGHT_FRACTION).toInt()
            val logoWidth = (rowHeight * LOGO_WIDTH_FRACTION).toInt()
            val logoHeight = (rowHeight * LOGO_HEIGHT_FRACTION).toInt()
            val numberWidth = (metrics.widthPixels * NUMBER_WIDTH_FRACTION).toInt()

            if (binding.root.layoutParams.height != rowHeight) {
                binding.root.layoutParams = binding.root.layoutParams.apply { height = rowHeight }
            }
            if (binding.channelLogo.layoutParams.width != logoWidth ||
                binding.channelLogo.layoutParams.height != logoHeight
            ) {
                binding.channelLogo.layoutParams = binding.channelLogo.layoutParams.apply {
                    width = logoWidth
                    height = logoHeight
                }
            }
            if (binding.channelNumber.layoutParams.width != numberWidth) {
                binding.channelNumber.layoutParams = binding.channelNumber.layoutParams.apply {
                    width = numberWidth
                }
            }

            binding.root.setOnClickListener {
                val channel = boundChannel ?: return@setOnClickListener
                select(channel.sourceKey)
                onSelected(channel)
            }
            binding.root.setOnLongClickListener {
                val channel = boundChannel ?: return@setOnLongClickListener false
                onManage(channel)
                true
            }
            binding.root.setOnFocusChangeListener { view, hasFocus ->
                if (!hasFocus) return@setOnFocusChangeListener
                val channel = boundChannel ?: return@setOnFocusChangeListener
                val pos = bindingAdapterPosition
                onFocused(channel, pos, channels.size)
                if (rowOptions.showLogo && pos in channels.indices) {
                    val movingUp = lastFocusedPosition != RecyclerView.NO_POSITION && pos < lastFocusedPosition
                    lastFocusedPosition = pos
                    prefetchAround(view, pos, movingUp)
                }
            }
        }

        fun bind(channel: LiveChannel, program: ProgramSummary?) = with(binding) {
            boundChannel = channel
            if (appliedTheme != rowOptions.osdTheme || appliedPalette != rowOptions.colorPalette) {
                root.background = AppPaletteAppearance.kanalSatirArkaPlani(
                    root.context,
                    rowOptions.osdTheme,
                    rowOptions.colorPalette,
                )
                channelPlayingIndicator.setBackgroundColor(rowOptions.colorPalette.anaVurgu)
                programProgress.progressTintList = ColorStateList.valueOf(rowOptions.colorPalette.anaVurgu)
                appliedTheme = rowOptions.osdTheme
                appliedPalette = rowOptions.colorPalette
            }
            val displayNumber = channel.displayNumber.ifBlank { "-" }
            channelNumber.text = displayNumber
            channelNumber.setTextSize(
                TypedValue.COMPLEX_UNIT_SP,
                when (displayNumber.length) {
                    in 0..3 -> 16f
                    4 -> 13f
                    else -> 11f
                },
            )
            channelName.text = multiViewSlots[channel.sourceKey]?.let {
                root.context.getString(R.string.multiview_selected_name, it, channel.displayName)
            } ?: channel.displayName
            channelQuality.visibility = View.GONE
            channelTypeIcon.setImageResource(
                when {
                    channel.isRadioChannel() -> R.drawable.ic_radio
                    channel.iptvContentType == "VOD" -> R.drawable.ic_vod
                    channel.source == LiveChannel.Source.IPTV -> R.drawable.ic_live
                    else -> R.drawable.ic_channel_tv
                },
            )
            channelTypeIcon.contentDescription = root.context.getString(
                if (channel.iptvContentType == "VOD") R.string.iptv_library_vod
                else R.string.channel_type,
            )
            channelMainListMarker.visibility = if (
                showIptvMembership && channel.source == LiveChannel.Source.IPTV && channel.inMainList
            ) View.VISIBLE else View.INVISIBLE
            val ebeveynKilitli = isParentalLocked(channel)
            val locked = channel.encrypted || channel.locked || ebeveynKilitli
            channelEncryptedIcon.visibility = if (locked) View.VISIBLE else View.INVISIBLE
            channelEncryptedIcon.contentDescription = root.context.getString(
                if (ebeveynKilitli) R.string.locked_channel else R.string.encrypted_channel,
            )
            channelHiddenIcon.visibility = View.GONE
            channelFavoriteIcon.visibility = View.GONE
            channelProgram.visibility = if (rowOptions.showProgram) View.VISIBLE else View.GONE
            programProgress.visibility = if (rowOptions.showProgress) View.VISIBLE else View.GONE
            sourceBadge.visibility = View.GONE
            if (rowOptions.showProgram || rowOptions.showProgress) {
                bindProgram(channel, program)
            }
            if (rowOptions.showLogo) {
                channelLogo.visibility = View.VISIBLE
                val fallbackLogo = if (channel.isRadioChannel()) {
                    R.drawable.ic_radio
                } else {
                    R.drawable.ic_tv
                }
                if (channel.source == LiveChannel.Source.IPTV) {
                    ChannelLogoLoader.load(channelLogo, channel.logoUrl, fallbackLogo)
                } else {
                    ChannelLogoLoader.load(
                        channelLogo,
                        TvContract.buildChannelLogoUri(channel.id),
                        fallbackLogo,
                    )
                }
            } else {
                ChannelLogoLoader.clearImage(channelLogo)
                channelLogo.visibility = View.GONE
            }
            bindSelection(channel)
            bindHealth(channel)
        }

        fun onRecycled() {
            ChannelLogoLoader.clearImage(binding.channelLogo)
        }

        fun bindProgram(channel: LiveChannel, program: ProgramSummary?) = with(binding) {
            if (!rowOptions.showProgram && !rowOptions.showProgress) return
            if (rowOptions.showProgram) {
                channelProgram.text = program?.title.orEmpty().ifBlank {
                    root.context.getString(R.string.no_program_information)
                }
            }
            if (rowOptions.showProgress) {
                (this@ChannelAdapter).programBoundPositions.add(bindingAdapterPosition)
                val now = System.currentTimeMillis()
                programProgress.progress = if (program == null) {
                    0
                } else {
                    val duration = (program.endTimeMillis - program.startTimeMillis).coerceAtLeast(1L)
                    (((now - program.startTimeMillis) * 100L / duration).coerceIn(0L, 100L)).toInt()
                }
            }
            if (rowOptions.showSourceBadge) {
                sourceBadge.text = channel.source.name
            }
        }

        fun bindSelection(channel: LiveChannel) {
            val isSelected = channel.sourceKey == selectedSourceKey
            binding.root.isSelected = isSelected
            binding.channelPlayingIndicator.visibility = if (isSelected) View.VISIBLE else View.INVISIBLE
        }

        fun bindHealth(channel: LiveChannel) {
            val dot = binding.channelHealthDot
            val status = if (channel.source == LiveChannel.Source.IPTV) {
                healthStatuses[channel.sourceKey]
            } else {
                null
            }
            if (status == null) {
                dot.visibility = View.GONE
                return
            }
            val color = when (status) {
                StreamHealthStatus.WORKING -> COLOR_HEALTH_WORKING
                StreamHealthStatus.BROKEN -> COLOR_HEALTH_BROKEN
                StreamHealthStatus.TIMEOUT -> COLOR_HEALTH_TIMEOUT
            }
            dot.backgroundTintList = ColorStateList.valueOf(color)
            dot.visibility = View.VISIBLE
        }

        private fun prefetchAround(view: View, position: Int, movingUp: Boolean) {
            if (position !in channels.indices) return
            val appContext = view.context.applicationContext
            pendingPrefetchRunnable?.let { prefetchHandler.removeCallbacks(it) }
            val task = Runnable {
                if (position !in channels.indices) return@Runnable
                // Direction-aware window: nearest rows first so the next focused row's
                // logo is almost always in cache. TIF logos resolve from the system
                // cache instantly; only IPTV URLs hit the network.
                val baslangic = (position - PREFETCH_YARICAP).coerceAtLeast(0)
                val bitis = (position + PREFETCH_YARICAP).coerceAtMost(channels.lastIndex)
                val nearestFirst: Sequence<LiveChannel> = if (movingUp) {
                    (position - 1 downTo baslangic).asSequence().map { channels[it] } +
                        ((position + 1)..bitis).asSequence().map { channels[it] }
                } else {
                    ((position + 1)..bitis).asSequence().map { channels[it] } +
                        (position - 1 downTo baslangic).asSequence().map { channels[it] }
                }
                val candidates = nearestFirst
                    .map { candidate ->
                        if (candidate.source == LiveChannel.Source.IPTV) candidate.logoUrl
                        else TvContract.buildChannelLogoUri(candidate.id)
                    }
                ChannelLogoLoader.prefetch(appContext, candidates)
            }
            pendingPrefetchRunnable = task
            prefetchHandler.postDelayed(task, PREFETCH_DEBOUNCE_MILLIS)
        }
    }

    private companion object {
        const val ROW_HEIGHT_FRACTION = 0.105f
        const val LOGO_WIDTH_FRACTION = 0.58f
        const val LOGO_HEIGHT_FRACTION = 0.45f
        const val NUMBER_WIDTH_FRACTION = 0.042f
        const val PAYLOAD_PROGRAM = "program"
        const val PAYLOAD_SELECTION = "selection"
        const val PAYLOAD_HEALTH = "health"
        const val COLOR_HEALTH_WORKING = 0xFF26D97F.toInt()
        const val COLOR_HEALTH_BROKEN = 0xFFFF4D5A.toInt()
        const val COLOR_HEALTH_TIMEOUT = 0xFFFFD43B.toInt()
        const val PROGRAM_TICK_MILLIS = 60_000L
        const val PREFETCH_DEBOUNCE_MILLIS = 250L
        const val DIFF_ESIK_SAYISI = 400
        const val PREFETCH_YARICAP = 8

        fun stabilKimlikUret(anahtar: String): Long {
            var ozet = -3750763034362895579L // FNV-1a 64-bit offset basis
            for (i in anahtar.indices) {
                ozet = (ozet xor anahtar[i].code.toLong()) * 1099511628211L
            }
            return ozet
        }
    }
}

data class ChannelRowOptions(
    val osdTheme: com.tvapp.livetv.settings.OsdTheme = com.tvapp.livetv.settings.OsdTheme.DEFAULT,
    val colorPalette: com.tvapp.livetv.settings.AppColorPalette = com.tvapp.livetv.settings.AppColorPalette.OCEAN_BLUE,
    val showLogo: Boolean = false,
    val showProgram: Boolean = true,
    val showProgress: Boolean = true,
    val showSourceBadge: Boolean = false,
)

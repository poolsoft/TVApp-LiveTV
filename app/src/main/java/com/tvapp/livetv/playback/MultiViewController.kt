package com.tvapp.livetv.playback

import android.content.DialogInterface
import android.graphics.Color
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.doOnLayout
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tvapp.livetv.MainActivity
import com.tvapp.livetv.R
import com.tvapp.livetv.diagnostics.CrashReportStore
import com.tvapp.livetv.platform.DeviceResourcePolicy
import com.tvapp.livetv.data.IptvPageAnchor
import com.tvapp.livetv.data.IptvPageDirection
import com.tvapp.livetv.data.IptvRepository
import com.tvapp.livetv.databinding.ActivityMainBinding
import com.tvapp.livetv.model.LiveChannel
import com.tvapp.livetv.settings.AppColorPalette
import com.tvapp.livetv.settings.MultiViewPreset
import com.tvapp.livetv.settings.MultiViewPresetStore
import com.tvapp.livetv.ui.AppPaletteAppearance
import com.tvapp.livetv.ui.MultiViewChannelAdapter
import com.tvapp.livetv.ui.MultiViewFocusResolver
import com.tvapp.livetv.ui.OsdCoordinator
import com.tvapp.livetv.ui.PlaybackSurfaceMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MultiViewController(
    private val activity: MainActivity,
    private val binding: ActivityMainBinding,
    private val playback: TifPlaybackController,
    private val iptvPlayback: IptvPlaybackController,
    private val secondaryIptvPlayback: IptvPlaybackController,
    private val iptvRepository: IptvRepository,
    private val deviceResourcePolicy: DeviceResourcePolicy,
    private val osdCoordinator: OsdCoordinator,
    private val debugLog: CrashReportStore,
    private val scope: LifecycleCoroutineScope,
    private val getCurrentChannel: () -> LiveChannel?,
    private val getAllChannels: () -> List<LiveChannel>,
    private val getIptvLibraryChannels: () -> List<LiveChannel>,
    private val isChannelPanelContentIptvLibrary: () -> Boolean,
    private val isVodMode: () -> Boolean,
    private val openVodLibrary: () -> Unit,
    private val hasIptvAccess: ((() -> Unit) -> Boolean),
    private val playSelectedChannel: (LiveChannel, Boolean) -> Unit,
    private val endBlackout: (String) -> Unit,
    private val showChannelPanel: (Boolean) -> Unit,
    private val hideChannelPanel: () -> Unit,
    private val setInfoBarVisible: (Boolean) -> Unit,
    private val updateChannelActionLabels: () -> Unit,
    private val cancelFocusedTuneJob: () -> Unit,
    private val cancelChannelPanelJob: () -> Unit,
    private val isChannelLocked: (LiveChannel) -> Boolean = { false },
) {
    val multiViewDraft = linkedMapOf<String, LiveChannel>()
    var multiViewAdding = false
    var multiViewDraftInitialized = false
    var restoredMultiViewKeys: List<String>? = null

    var iptvOverlayActive = false
        private set
    var iptvOverlayChannel: LiveChannel? = null
        private set
    var iptvOverlayAudioActive = false
        private set
    var iptvOverlayFullscreen = false
        private set

    var iptvGridActive = false
        private set
    var gridActiveIndex = 0
        private set
    var gridFullscreenIndex: Int? = null
        private set
    var gridChannels: List<LiveChannel> = emptyList()
        private set

    private var gridLongPressHandled = false
    private var gridLongPressJob: Job? = null
    private var gridTifViewportGeneration = 0
    private var gridReturnChannel: LiveChannel? = null
    private val presetStore by lazy { MultiViewPresetStore(activity) }
    val gridSelectedKeys = mutableListOf<String>()
    private val gridCells = mutableListOf<FrameLayout>()
    private val gridPlayerViews = mutableListOf<PlayerView>()
    private val gridLabels = mutableListOf<TextView>()
    val gridControllers = mutableListOf<IptvPlaybackController>()
    private val renderedGridKeys = mutableListOf<String?>()
    private var renderedGridTifKey: String? = null
    private var colorPalette: AppColorPalette = AppColorPalette.OCEAN_BLUE

    fun setColorPalette(palette: AppColorPalette) {
        colorPalette = palette
        if (iptvOverlayActive) {
            applyPipSurfaceStyle()
        }
    }
    private var gridTifSurfaceLayoutListenerAttached = false
    private var lastAppliedGridLayoutSignature: String? = null

    private val Int.dp: Int
        get() = (this * activity.resources.displayMetrics.density).toInt()

    fun prepareIptvGrid() {
        if (gridCells.isNotEmpty()) return
        repeat(4) { index ->
            val cell = activity.layoutInflater.inflate(
                R.layout.view_iptv_grid_cell,
                binding.iptvGrid,
                false,
            ) as FrameLayout
            val playerView = cell.findViewById<PlayerView>(R.id.grid_player)
            val label = cell.findViewById<TextView>(R.id.grid_label)
            cell.layoutParams = GridLayout.LayoutParams(
                GridLayout.spec(index / 2, 1, GridLayout.FILL, 1f),
                GridLayout.spec(index % 2, 1, GridLayout.FILL, 1f),
            ).apply {
                width = 0
                height = 0
                setMargins(3.dp, 3.dp, 3.dp, 3.dp)
            }
            cell.setOnClickListener {
                if (index in gridChannels.indices) {
                    gridActiveIndex = index
                    updateIptvGridFocus()
                    openActiveGridChannel()
                }
            }
            binding.iptvGrid.addView(cell)
            cell.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                if (iptvGridActive) positionGridTifSurface()
            }
            gridCells += cell
            gridPlayerViews += playerView
            gridLabels += label
            renderedGridKeys += null
            gridControllers += IptvPlaybackController(
                context = activity,
                playerView = playerView,
                profile = gridProfileForCellCount(deviceResourcePolicy.maximumGridStreams),
            ).apply {
                onHealthChanged = {
                    if (iptvGridActive && gridFullscreenIndex != null && gridFullscreenIndex != index) pause()
                }
                onPlaybackError = { error ->
                    debugLog.recordDebug(
                        "IPTV_GRID_FAILURE | cell=$index, ${error.errorCodeName}",
                    )
                }
            }
        }
    }

    fun availableMultiViewChannels(): List<LiveChannel> = buildList {
        addAll(getAllChannels())
        // Always include IPTV library channels for MultiView/PiP channel switching.
        // The channel panel may be hidden during MultiView, but we still need access
        // to all available IPTV channels for replacement selection.
        addAll(getIptvLibraryChannels())
    }.asSequence()
        .filter { it.source == LiveChannel.Source.TIF || it.source == LiveChannel.Source.IPTV }
        .filter {
            it.source != LiveChannel.Source.IPTV ||
                it.iptvContentType != "VOD"
        }
        .filterNot(isChannelLocked)
        .distinctBy { it.sourceKey }
        .toList()

    fun checkSourceConnections(selected: List<LiveChannel>, proceed: () -> Unit) {
        val background = getCurrentChannel()?.sourceKey
        val grid = gridChannels.map { it.sourceKey }
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { iptvRepository.connectionLimitViolation(selected) } }
            if (background != getCurrentChannel()?.sourceKey || grid != gridChannels.map { it.sourceKey }) return@launch
            result.onSuccess { violation ->
                if (violation == null) proceed() else Toast.makeText(
                    activity,
                    activity.getString(R.string.iptv_source_connection_limit_reached, violation.first, violation.second),
                    Toast.LENGTH_LONG,
                ).show()
            }.onFailure { debugLog.recordDebug("IPTV_CONNECTION_LIMIT_FAILURE | ${it.javaClass.simpleName}") }
        }
    }

    fun startIptvOverlay(channel: LiveChannel, connectionsChecked: Boolean = false) {
        if (!hasIptvAccess { startIptvOverlay(channel) }) return
        if (channel.isVodContent()) {
            Toast.makeText(activity, R.string.multiview_live_only, Toast.LENGTH_SHORT).show()
            return
        }
        if (isChannelLocked(channel)) {
            Toast.makeText(activity, R.string.multiview_channel_locked, Toast.LENGTH_SHORT).show()
            return
        }
        if (channel.source == LiveChannel.Source.IPTV && channel.uri.isBlank()) {
            scope.launch {
                val resolved = withContext(Dispatchers.IO) {
                    iptvRepository.channel(channel.sourceKey)
                } ?: return@launch
                if (!activity.isFinishing && !activity.isDestroyed) {
                    startIptvOverlay(resolved.copy(displayNumber = channel.displayNumber), connectionsChecked)
                }
            }
            return
        }
        val background = if (iptvGridActive) {
            gridChannels.firstOrNull { it.sourceKey != channel.sourceKey } ?: gridReturnChannel
        } else getCurrentChannel()
        if (background == null) return
        if (channel.source != LiveChannel.Source.IPTV) {
            Toast.makeText(activity, R.string.iptv_pip_requires_iptv, Toast.LENGTH_LONG).show()
            return
        }
        if (channel.sourceKey == background.sourceKey) {
            Toast.makeText(activity, R.string.iptv_pip_requires_different_channel, Toast.LENGTH_LONG).show()
            return
        }
        if (!connectionsChecked) {
            checkSourceConnections(listOf(background, channel)) { startIptvOverlay(channel, connectionsChecked = true) }
            return
        }
        if (iptvGridActive) {
            stopIptvGrid(resumePrevious = false)
            playSelectedChannel(background, false)
        }
        iptvOverlayActive = true
        iptvOverlayChannel = channel
        iptvOverlayAudioActive = false
        iptvOverlayFullscreen = false
        multiViewDraftInitialized = true
        multiViewDraft.clear()
        listOf(background, channel).forEach { multiViewDraft[it.sourceKey] = it }
        endBlackout("IPTV_OVERLAY")
        osdCoordinator.setPlaybackMode(PlaybackSurfaceMode.IPTV_OVERLAY)
        applyPipSurfaceStyle()
        binding.secondaryIptvPlayerView.visibility = View.VISIBLE
        binding.secondaryIptvPlayerView.setOnClickListener { switchOverlayToMultiView() }
        secondaryIptvPlayback.setMuted(true)
        secondaryIptvPlayback.play(channel)
        updatePipAudioBadge()
        hideChannelPanel()
        debugLog.recordDebug("IPTV_OVERLAY_START | channel=${channel.sourceKey}")
    }

    private fun applyPipSurfaceStyle() {
        val view = binding.secondaryIptvPlayerView
        val params = view.layoutParams as FrameLayout.LayoutParams
        if (iptvOverlayFullscreen) {
            view.layoutParams = params.apply {
                width = FrameLayout.LayoutParams.MATCH_PARENT
                height = FrameLayout.LayoutParams.MATCH_PARENT
                gravity = Gravity.FILL
                setMargins(0, 0, 0, 0)
            }
            view.elevation = 16.dp.toFloat()
            view.clipToOutline = false
            view.setBackgroundColor(Color.BLACK)
            view.foreground = null
        } else {
            val width = (activity.resources.displayMetrics.widthPixels * 0.32f).toInt()
            val height = (width * 9f / 16f).toInt()
            view.layoutParams = params.apply {
                this.width = width
                this.height = height
                gravity = Gravity.END or Gravity.BOTTOM
                setMargins(20.dp, 20.dp, 20.dp, 20.dp)
            }
            view.elevation = 16.dp.toFloat()
            view.background = AppPaletteAppearance.pipArkaPlan(binding.root.context)
            view.outlineProvider = ViewOutlineProvider.BACKGROUND
            view.clipToOutline = true
            view.foreground = if (iptvOverlayAudioActive) {
                AppPaletteAppearance.pipAktifCerceveArkaPlani(binding.root.context, colorPalette)
            } else {
                ContextCompat.getDrawable(activity, R.drawable.bg_pip_border_idle)
            }
        }
    }

    fun toggleOverlayFullscreen() {
        if (!iptvOverlayActive) return
        iptvOverlayFullscreen = !iptvOverlayFullscreen
        applyPipSurfaceStyle()
        updatePipAudioBadge()
    }

    fun exitOverlayFullscreen(): Boolean {
        if (!iptvOverlayActive || !iptvOverlayFullscreen) return false
        iptvOverlayFullscreen = false
        applyPipSurfaceStyle()
        updatePipAudioBadge()
        return true
    }

    fun setOverlayAudioActive(pipActive: Boolean, showFeedback: Boolean = true) {
        if (!iptvOverlayActive) return
        iptvOverlayAudioActive = pipActive
        if (pipActive) {
            playback.setMuted(true)
            iptvPlayback.setMuted(true)
            secondaryIptvPlayback.setMuted(false)
        } else {
            secondaryIptvPlayback.setMuted(true)
            playback.setMuted(false)
            iptvPlayback.setMuted(false)
        }
        applyPipSurfaceStyle()
        updatePipAudioBadge()
        if (showFeedback) {
            val message = if (pipActive) {
                activity.getString(
                    R.string.pip_audio_pip,
                    iptvOverlayChannel?.displayName.orEmpty(),
                )
            } else {
                activity.getString(R.string.pip_audio_main)
            }
            Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
        }
    }

    fun toggleOverlayAudio() {
        setOverlayAudioActive(!iptvOverlayAudioActive, showFeedback = true)
    }

    fun reapplyOverlayAudioOnMainSwitch() {
        if (!iptvOverlayActive) return
        if (iptvOverlayAudioActive) {
            playback.setMuted(true)
            iptvPlayback.setMuted(true)
            secondaryIptvPlayback.setMuted(false)
        } else {
            secondaryIptvPlayback.setMuted(true)
        }
    }

    fun swapOverlayWithMain() {
        if (!iptvOverlayActive) return
        val pipChannel = iptvOverlayChannel ?: return
        val mainChannel = getCurrentChannel()
        val wasPipAudio = iptvOverlayAudioActive
        stopIptvOverlay()
        playSelectedChannel(pipChannel, false)
        if (mainChannel != null &&
            mainChannel.source == LiveChannel.Source.IPTV &&
            mainChannel.sourceKey != pipChannel.sourceKey
        ) {
            startIptvOverlay(mainChannel, connectionsChecked = true)
            if (wasPipAudio) {
                setOverlayAudioActive(false, showFeedback = false)
            }
        } else if (mainChannel != null && mainChannel.source != LiveChannel.Source.IPTV) {
            Toast.makeText(activity, R.string.pip_swap_tif_closed, Toast.LENGTH_SHORT).show()
        }
    }

    fun showPipActionsDialog() {
        if (!iptvOverlayActive) return
        val actions = listOf(
            activity.getString(R.string.pip_fullscreen_toggle) to { toggleOverlayFullscreen() },
            activity.getString(R.string.pip_channel_change) to { showPipChannelReplacementPicker() },
            activity.getString(R.string.pip_swap_with_main) to { swapOverlayWithMain() },
            activity.getString(R.string.pip_to_multiview) to { switchOverlayToMultiView() },
            activity.getString(R.string.pip_close_action) to { stopIptvOverlay() },
        )
        val themedContext = ContextThemeWrapper(activity, R.style.Theme_TVApp_Dialog)
        AlertDialog.Builder(themedContext, R.style.Theme_TVApp_Dialog)
            .setTitle(iptvOverlayChannel?.displayName ?: activity.getString(R.string.iptv_pip))
            .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                actions.getOrNull(which)?.second?.invoke()
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    fun zapIptvOverlayChannel(offset: Int) {
        if (!iptvOverlayActive) return
        val currentPip = iptvOverlayChannel ?: return
        val mainKey = getCurrentChannel()?.sourceKey
        val pool = availableMultiViewChannels().filter {
            it.source == LiveChannel.Source.IPTV && it.sourceKey != mainKey
        }
        if (pool.size < 2) return
        val currentIndex = pool.indexOfFirst { it.sourceKey == currentPip.sourceKey }
        val baseIndex = if (currentIndex < 0) 0 else currentIndex
        val next = pool[Math.floorMod(baseIndex + offset, pool.size)]
        startIptvOverlay(next)
    }

    private fun updatePipAudioBadge() {
        val badge = binding.pipAudioBadge
        val channel = iptvOverlayChannel
        if (!iptvOverlayActive || channel == null) {
            badge.visibility = View.GONE
            return
        }
        val textRes = if (iptvOverlayAudioActive) R.string.pip_badge_audio_on else R.string.pip_badge_audio_off
        badge.text = activity.getString(textRes, channel.displayName)
        badge.visibility = View.VISIBLE
    }

    /** Aktif PiP (overlay) ve arka plan kanalini dogrudan 2 hucreli MultiView'e gecirir. */
    fun switchOverlayToMultiView() {
        if (!iptvOverlayActive) return
        val pipChannel = iptvOverlayChannel ?: return
        val targets = listOfNotNull(getCurrentChannel(), pipChannel).distinctBy { it.sourceKey }
        if (targets.isEmpty()) return
        startIptvGrid(targets)
    }

    fun stopIptvOverlay() {
        if (!iptvOverlayActive) return
        iptvOverlayActive = false
        iptvOverlayChannel = null
        iptvOverlayAudioActive = false
        iptvOverlayFullscreen = false
        binding.secondaryIptvPlayerView.setOnClickListener(null)
        binding.secondaryIptvPlayerView.clipToOutline = false
        binding.secondaryIptvPlayerView.foreground = null
        binding.secondaryIptvPlayerView.background = null
        binding.pipAudioBadge.visibility = View.GONE
        osdCoordinator.setPlaybackMode(PlaybackSurfaceMode.SINGLE)
        secondaryIptvPlayback.stop()
        playback.setMuted(false)
        iptvPlayback.setMuted(false)
        binding.secondaryIptvPlayerView.visibility = View.GONE
        debugLog.recordDebug("IPTV_OVERLAY_STOP")
    }

    fun beginMultiViewChannelSelection() {
        cancelFocusedTuneJob()
        multiViewAdding = true
        showChannelPanel(false)
        updateChannelActionLabels()
        cancelChannelPanelJob()
    }

    fun toggleMultiViewChannel(channel: LiveChannel) {
        multiViewDraftInitialized = true
        val selectingFromList = multiViewAdding
        scope.launch {
            val resolved = if (channel.source == LiveChannel.Source.IPTV && channel.uri.isBlank()) {
                withContext(Dispatchers.IO) { iptvRepository.channel(channel.sourceKey) } ?: return@launch
            } else channel
            if (selectingFromList && !multiViewAdding) return@launch
            when {
                resolved.sourceKey in multiViewDraft -> multiViewDraft.remove(resolved.sourceKey)
                resolved.iptvContentType == "VOD" ->
                    Toast.makeText(activity, R.string.multiview_live_only, Toast.LENGTH_SHORT).show()
                multiViewDraft.size >= deviceResourcePolicy.maximumGridStreams ->
                    Toast.makeText(
                        activity,
                        activity.getString(R.string.iptv_grid_maximum, deviceResourcePolicy.maximumGridStreams),
                        Toast.LENGTH_SHORT,
                    ).show()
                resolved.source == LiveChannel.Source.TIF && multiViewDraft.values.any { it.source == LiveChannel.Source.TIF } ->
                    Toast.makeText(activity, R.string.multiview_requires_single_tuner, Toast.LENGTH_SHORT).show()
                else -> {
                    val violation = withContext(Dispatchers.IO) {
                        iptvRepository.connectionLimitViolation(multiViewDraft.values.toList() + resolved)
                    }
                    if (selectingFromList && !multiViewAdding) return@launch
                    if (violation == null) multiViewDraft[resolved.sourceKey] = resolved
                    else Toast.makeText(
                        activity,
                        activity.getString(R.string.iptv_source_connection_limit_reached, violation.first, violation.second),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
            if (multiViewAdding) updateChannelActionLabels()
        }
    }

    fun showIptvGridPicker(initialSelection: List<LiveChannel>? = null) {
        if (isVodMode()) {
            openVodLibrary()
            return
        }
        val restored = restoredMultiViewKeys
        if (initialSelection == null && restored != null) {
            restoredMultiViewKeys = null
            val known = getAllChannels().associateBy { it.sourceKey }
            scope.launch {
                val selection = withContext(Dispatchers.IO) {
                    restored.take(4).mapNotNull { known[it] ?: iptvRepository.channel(it) }
                }
                if (!activity.isFinishing && !activity.isDestroyed) showIptvGridPicker(selection)
            }
            return
        }
        val initial = initialSelection ?: when {
            iptvOverlayActive && (!multiViewDraftInitialized || multiViewDraft.size <= 2) ->
                listOfNotNull(getCurrentChannel(), iptvOverlayChannel)
            iptvGridActive -> gridChannels
            multiViewDraftInitialized -> multiViewDraft.values.toList()
            else -> multiViewDraft.values.toList()
        }
        multiViewDraftInitialized = true
        multiViewDraft.clear()
        initial.forEach { multiViewDraft[it.sourceKey] = it }
        cancelFocusedTuneJob()
        hideChannelPanel()
        val themedContext = ContextThemeWrapper(activity, R.style.Theme_TVApp_Dialog)
        val dialogView = LayoutInflater.from(themedContext).inflate(R.layout.dialog_multiview_picker, null)
        val selectionLabel: TextView = dialogView.findViewById(R.id.picker_selection_label)
        val recyclerView: RecyclerView = dialogView.findViewById(R.id.picker_recycler)
        recyclerView.layoutManager = LinearLayoutManager(themedContext)
        var dialog: AlertDialog? = null
        lateinit var adapter: MultiViewChannelAdapter

        fun refreshPickerUi() {
            adapter.submitList(multiViewDraft.values.toList(), multiViewDraft)
            recyclerView.layoutParams = recyclerView.layoutParams.apply {
                height = (multiViewDraft.size.coerceIn(1, 4) * 52).dp
            }
            recyclerView.visibility = if (multiViewDraft.isEmpty()) View.GONE else View.VISIBLE
            selectionLabel.text = if (multiViewDraft.isEmpty()) {
                activity.getString(R.string.multiview_picker_none_selected)
            } else {
                activity.getString(
                    R.string.multiview_picker_filter,
                    activity.getString(R.string.multiview_selected_filter),
                    multiViewDraft.size,
                )
            }
            dialog?.let { activeDialog ->
                activeDialog.getButton(DialogInterface.BUTTON_POSITIVE)?.isEnabled = multiViewDraft.isNotEmpty()
                if (multiViewDraft.isEmpty()) {
                    activeDialog.getButton(DialogInterface.BUTTON_NEUTRAL)?.requestFocus()
                }
            }
        }

        adapter = MultiViewChannelAdapter(showCheckboxes = true) { channel, _ ->
            multiViewDraft.remove(channel.sourceKey)
            refreshPickerUi()
        }
        recyclerView.adapter = adapter
        refreshPickerUi()

        fun startSelected() {
            val selected = multiViewDraft.values.toList()
            if (selected.isEmpty()) return
            if (selected.size == 1 && selected.single().source == LiveChannel.Source.IPTV &&
                selected.single().sourceKey != getCurrentChannel()?.sourceKey && getCurrentChannel() != null
            ) {
                AlertDialog.Builder(themedContext, R.style.Theme_TVApp_Dialog)
                    .setTitle(R.string.multiview_single_mode)
                    .setItems(arrayOf(activity.getString(R.string.pip_start_action), activity.getString(R.string.iptv_grid_start))) { _, mode ->
                        dialog?.dismiss()
                        if (mode == 0) startIptvOverlay(selected.single()) else startIptvGrid(selected)
                    }.setNegativeButton(R.string.cancel, null).show()
            } else {
                dialog?.dismiss()
                startIptvGrid(selected)
            }
        }

        fun addChannels() {
            dialog?.dismiss()
            showIndependentChannelBrowserDialog(
                titleRes = R.string.multiview_add_channels,
                multiSelect = true,
                iptvOnly = false,
                onMultiDone = { showIptvGridPicker(multiViewDraft.values.toList()) },
            )
        }

        fun clearSelection() {
            multiViewDraft.clear()
            refreshPickerUi()
        }

        dialogView.findViewById<View>(R.id.picker_action_red)?.setOnClickListener { clearSelection() }
        dialogView.findViewById<View>(R.id.picker_action_green)?.setOnClickListener { startSelected() }
        dialogView.findViewById<View>(R.id.picker_action_yellow)?.setOnClickListener { addChannels() }
        dialogView.findViewById<View>(R.id.picker_action_blue)?.setOnClickListener {
            showPresetsDialog(multiViewDraft.values.toList()) { dialog?.dismiss() }
        }

        val createdDialog = AlertDialog.Builder(themedContext, R.style.Theme_TVApp_Dialog)
            .setView(dialogView)
            .setPositiveButton(R.string.iptv_grid_start, null)
            .setNeutralButton(R.string.multiview_add_channels, null)
            .setNegativeButton(R.string.close, null)
            .create()
        dialog = createdDialog
        createdDialog.setOnShowListener {
            createdDialog.getButton(DialogInterface.BUTTON_POSITIVE).apply {
                isEnabled = multiViewDraft.isNotEmpty()
                setOnClickListener { startSelected() }
            }
            createdDialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener { addChannels() }
            when {
                multiViewDraft.isEmpty() -> createdDialog.getButton(DialogInterface.BUTTON_NEUTRAL).requestFocus()
                iptvOverlayActive -> createdDialog.getButton(DialogInterface.BUTTON_POSITIVE).requestFocus()
                else -> recyclerView.requestFocus()
            }
        }
        createdDialog.setOnKeyListener { _, code, event ->
            if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) return@setOnKeyListener false
            when (code) {
                KeyEvent.KEYCODE_PROG_GREEN -> { startSelected(); true }
                KeyEvent.KEYCODE_PROG_YELLOW -> { addChannels(); true }
                KeyEvent.KEYCODE_PROG_BLUE -> {
                    showPresetsDialog(multiViewDraft.values.toList()) { createdDialog.dismiss() }
                    true
                }
                KeyEvent.KEYCODE_PROG_RED -> {
                    clearSelection()
                    true
                }
                else -> false
            }
        }
        createdDialog.show()
    }

    /** MultiView hazir sablonlarini listeler, acar, kaydeder veya siler. */
    fun showPresetsDialog(
        currentSelection: List<LiveChannel> = emptyList(),
        onStarted: (() -> Unit)? = null,
    ) {
        val themedContext = ContextThemeWrapper(activity, R.style.Theme_TVApp_Dialog)
        val presets = presetStore.loadAll()
        val hasSelection = currentSelection.isNotEmpty()
        if (!hasSelection && presets.isEmpty()) {
            Toast.makeText(activity, R.string.multiview_preset_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val items = mutableListOf<String>()
        if (hasSelection) {
            items += "+ ${activity.getString(R.string.multiview_preset_save)}"
        }
        presets.forEach { preset ->
            items += activity.getString(R.string.multiview_preset_row, preset.name, preset.channelKeys.size)
        }
        val presetOffset = if (hasSelection) 1 else 0
        val dialog = AlertDialog.Builder(themedContext, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.multiview_presets)
            .setItems(items.toTypedArray()) { _, which ->
                if (hasSelection && which == 0) {
                    showSavePresetDialog(currentSelection) {
                        showPresetsDialog(currentSelection, onStarted)
                    }
                } else {
                    val preset = presets.getOrNull(which - presetOffset) ?: return@setItems
                    onStarted?.invoke()
                    openPreset(preset)
                }
            }
            .setNegativeButton(R.string.close, null)
            .create()
        dialog.setOnShowListener {
            dialog.listView?.setOnItemLongClickListener { _, _, position, _ ->
                val preset = presets.getOrNull(position - presetOffset) ?: return@setOnItemLongClickListener false
                AlertDialog.Builder(themedContext, R.style.Theme_TVApp_Dialog)
                    .setMessage(activity.getString(R.string.multiview_preset_delete_confirm, preset.name))
                    .setPositiveButton(R.string.multiview_preset_delete) { _, _ ->
                        presetStore.delete(preset.id)
                        Toast.makeText(
                            activity,
                            activity.getString(R.string.multiview_preset_deleted, preset.name),
                            Toast.LENGTH_SHORT,
                        ).show()
                        dialog.dismiss()
                        showPresetsDialog(currentSelection, onStarted)
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
                true
            }
        }
        dialog.show()
    }

    private fun showSavePresetDialog(
        channelsToSave: List<LiveChannel>,
        onSaved: (() -> Unit)? = null,
    ) {
        val distinct = channelsToSave.distinctBy { it.sourceKey }.take(4)
        if (distinct.isEmpty()) return
        val themedContext = ContextThemeWrapper(activity, R.style.Theme_TVApp_Dialog)
        val input = EditText(themedContext).apply {
            setHint(R.string.multiview_preset_name_hint)
            setText(MultiViewPresetStore.suggestName(distinct.map { it.displayName }))
            setTextColor(ContextCompat.getColor(themedContext, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(themedContext, R.color.text_secondary))
            setSingleLine(true)
            setSelection(text?.length ?: 0)
        }
        AlertDialog.Builder(themedContext, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.multiview_preset_save_title)
            .setView(input)
            .setPositiveButton(R.string.save) { _, _ ->
                val name = input.text?.toString()?.trim().orEmpty()
                val saved = presetStore.save(name, distinct.map { it.sourceKey })
                if (saved != null) {
                    Toast.makeText(
                        activity,
                        activity.getString(R.string.multiview_preset_saved, saved.name),
                        Toast.LENGTH_SHORT,
                    ).show()
                    onSaved?.invoke()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun openPreset(preset: MultiViewPreset) {
        val known = (getAllChannels() + getIptvLibraryChannels()).associateBy { it.sourceKey }
        scope.launch {
            val resolved = withContext(Dispatchers.IO) {
                preset.channelKeys.take(4).mapNotNull { key ->
                    known[key] ?: iptvRepository.channel(key)
                }
            }
            if (activity.isFinishing || activity.isDestroyed) return@launch
            if (resolved.isEmpty()) {
                Toast.makeText(activity, R.string.multiview_preset_missing_channels, Toast.LENGTH_SHORT).show()
                return@launch
            }
            startIptvGrid(resolved)
        }
    }

    fun startIptvGrid(selected: List<LiveChannel>, connectionsChecked: Boolean = false) {
        val distinct = selected.distinctBy { it.sourceKey }
        if (distinct.isEmpty()) return
        if (distinct.size > deviceResourcePolicy.maximumGridStreams) {
            Toast.makeText(
                activity,
                activity.getString(R.string.iptv_grid_maximum, deviceResourcePolicy.maximumGridStreams),
                Toast.LENGTH_SHORT,
            ).show()
            return
        }
        if (distinct.count { it.source == LiveChannel.Source.TIF } > 1) {
            Toast.makeText(activity, R.string.multiview_requires_single_tuner, Toast.LENGTH_LONG).show()
            return
        }
        if (distinct.any(isChannelLocked)) {
            Toast.makeText(activity, R.string.multiview_channel_locked, Toast.LENGTH_SHORT).show()
            return
        }
        if (distinct.any { it.source == LiveChannel.Source.IPTV } &&
            !hasIptvAccess { startIptvGrid(distinct) }
        ) return
        if (!connectionsChecked) {
            checkSourceConnections(distinct) { startIptvGrid(distinct, connectionsChecked = true) }
            return
        }
        prepareIptvGrid()
        stopIptvOverlay()
        val previousActiveKey = gridChannels.getOrNull(gridActiveIndex)?.sourceKey
        if (!iptvGridActive) {
            gridReturnChannel = getCurrentChannel()
            playback.stop()
            iptvPlayback.stop()
        }
        gridChannels = distinct
        gridSelectedKeys.clear()
        gridSelectedKeys += distinct.map { it.sourceKey }
        gridActiveIndex = distinct.indexOfFirst { it.sourceKey == (previousActiveKey ?: getCurrentChannel()?.sourceKey) }
            .takeIf { it >= 0 } ?: 0
        gridFullscreenIndex = null
        iptvGridActive = true
        osdCoordinator.setPlaybackMode(PlaybackSurfaceMode.IPTV_GRID)
        endBlackout("IPTV_GRID")
        binding.iptvPlayerView.visibility = View.GONE
        binding.audioOnlyPanel.visibility = View.GONE
        hideChannelPanel()
        setInfoBarVisible(false)
        renderIptvGrid()
        debugLog.recordDebug("MULTIVIEW_START | channels=${gridChannels.joinToString { it.sourceKey }}")
    }

    fun renderIptvGrid(forceTifRetune: Boolean = false) {
        multiViewDraftInitialized = true
        multiViewDraft.clear()
        gridChannels.forEach { multiViewDraft[it.sourceKey] = it }
        val tifChannel = gridChannels.firstOrNull { it.source == LiveChannel.Source.TIF }
        gridControllers.forEachIndexed { index, controller ->
            val channel = gridChannels.getOrNull(index)
            gridCells[index].visibility = if (channel == null) View.INVISIBLE else View.VISIBLE
            gridLabels[index].text = channel?.displayName.orEmpty()
            if (channel == null || channel.source == LiveChannel.Source.TIF) {
                if (renderedGridKeys[index] != null) controller.stop()
                renderedGridKeys[index] = null
                gridPlayerViews[index].visibility = View.GONE
            } else {
                gridPlayerViews[index].visibility = View.VISIBLE
                if (renderedGridKeys[index] != channel.sourceKey) {
                    controller.stop()
                    controller.setMuted(index != gridActiveIndex)
                    controller.play(channel)
                    renderedGridKeys[index] = channel.sourceKey
                }
            }
        }
        if (tifChannel == null) {
            if (renderedGridTifKey != null) playback.stop()
            renderedGridTifKey = null
            binding.tvView.visibility = View.GONE
        } else {
            if (renderedGridTifKey != tifChannel.sourceKey) {
                binding.tvView.visibility = View.GONE
                playback.stop()
                binding.tvView.setVideoSize(0, 0)
                renderedGridTifKey = tifChannel.sourceKey
            }
        }
        applyIptvGridLayout(forceTifRetune)
        updateIptvGridFocus()
        binding.iptvGrid.post { positionGridTifSurface(forceRetune = forceTifRetune) }
    }

    private fun applyIptvGridLayout(forceTifRetune: Boolean = false) {
        val count = gridChannels.size
        val fullscreen = gridFullscreenIndex
        val layoutSignature = "$count|$fullscreen"
        if (layoutSignature == lastAppliedGridLayoutSignature) {
            if (forceTifRetune) {
                binding.iptvGrid.post { positionGridTifSurface(forceRetune = true) }
            }
            return
        }
        lastAppliedGridLayoutSignature = layoutSignature
        gridCells.forEachIndexed { index, cell ->
            if (index !in gridChannels.indices) {
                cell.visibility = View.GONE
                cell.layoutParams = GridLayout.LayoutParams(
                    GridLayout.spec(index / 2, 1, GridLayout.FILL, 0f),
                    GridLayout.spec(index % 2, 1, GridLayout.FILL, 0f),
                ).apply {
                    width = 0
                    height = 0
                }
                return@forEachIndexed
            }
            if (fullscreen != null && fullscreen != index) {
                gridControllers[index].pause()
                cell.visibility = View.GONE
                return@forEachIndexed
            }
            cell.visibility = View.VISIBLE
            val rowSpec: GridLayout.Spec
            val columnSpec: GridLayout.Spec
            when {
                fullscreen == index || count == 1 -> {
                    rowSpec = GridLayout.spec(0, 2, GridLayout.FILL, 1f)
                    columnSpec = GridLayout.spec(0, 2, GridLayout.FILL, 1f)
                }
                count <= 2 -> {
                    rowSpec = GridLayout.spec(0, 2, GridLayout.FILL, 1f)
                    columnSpec = GridLayout.spec(index.coerceIn(0, 1), 1, GridLayout.FILL, 1f)
                }
                count == 3 && index == 0 -> {
                    rowSpec = GridLayout.spec(0, 2, GridLayout.FILL, 1f)
                    columnSpec = GridLayout.spec(0, 1, GridLayout.FILL, 1f)
                }
                count == 3 -> {
                    rowSpec = GridLayout.spec((index - 1).coerceIn(0, 1), 1, GridLayout.FILL, 1f)
                    columnSpec = GridLayout.spec(1, 1, GridLayout.FILL, 1f)
                }
                else -> {
                    rowSpec = GridLayout.spec((index / 2).coerceIn(0, 1), 1, GridLayout.FILL, 1f)
                    columnSpec = GridLayout.spec((index % 2).coerceIn(0, 1), 1, GridLayout.FILL, 1f)
                }
            }
            cell.layoutParams = GridLayout.LayoutParams(rowSpec, columnSpec).apply {
                width = 0
                height = 0
                val margin = if (fullscreen == index) 0 else 3.dp
                setMargins(margin, margin, margin, margin)
            }
        }
        binding.iptvGrid.requestLayout()
        if (!gridTifSurfaceLayoutListenerAttached) {
            gridTifSurfaceLayoutListenerAttached = true
            binding.iptvGrid.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                if (iptvGridActive) positionGridTifSurface()
            }
        }
        binding.iptvGrid.post(::positionGridTifSurface)
        binding.iptvGrid.doOnLayout {
            if (!iptvGridActive) return@doOnLayout
            gridControllers.forEachIndexed { index, controller ->
                if (gridCells[index].visibility == View.VISIBLE &&
                    gridChannels.getOrNull(index)?.source == LiveChannel.Source.IPTV
                ) {
                    controller.reattachVideoSurface()
                    controller.goLive()
                    controller.play()
                }
            }
        }
    }

    private fun positionGridTifSurface(forceRetune: Boolean = false) {
        val tifIndex = gridChannels.indexOfFirst { it.source == LiveChannel.Source.TIF }
        if (!iptvGridActive || tifIndex !in gridCells.indices) return
        if (gridFullscreenIndex != null && gridFullscreenIndex != tifIndex) {
            gridTifViewportGeneration++
            binding.tvView.visibility = View.GONE
            return
        }
        val cell = gridCells[tifIndex]
        binding.tvView.fitSurfaceToBounds = true
        if (cell.width <= 0 || cell.height <= 0) return
        val targetLeft = (binding.iptvGrid.x + cell.x).toInt()
        val targetTop = (binding.iptvGrid.y + cell.y).toInt()
        val params = binding.tvView.layoutParams as FrameLayout.LayoutParams
        val boundsUnchanged = binding.tvView.visibility == View.VISIBLE &&
            params.width == cell.width &&
            params.height == cell.height &&
            params.leftMargin == targetLeft &&
            params.topMargin == targetTop
        if (boundsUnchanged && !forceRetune) {
            return
        }
        if (!boundsUnchanged) {
            binding.tvView.layoutParams = params.apply {
                width = cell.width
                height = cell.height
                leftMargin = targetLeft
                topMargin = targetTop
                rightMargin = 0
                bottomMargin = 0
                gravity = Gravity.TOP or Gravity.START
            }
            binding.tvView.visibility = View.VISIBLE
        }
        val generation = ++gridTifViewportGeneration
        val channel = gridChannels[tifIndex]
        val retuneBlock = {
            binding.tvView.post {
                if (!iptvGridActive || generation != gridTifViewportGeneration ||
                    gridChannels.getOrNull(tifIndex)?.sourceKey != channel.sourceKey ||
                    binding.tvView.visibility != View.VISIBLE
                ) return@post
                playback.stop()
                playback.setMuted(gridActiveIndex != tifIndex)
                playback.play(channel)
                debugLog.recordDebug("MULTIVIEW_TIF_VIEWPORT | width=${binding.tvView.width}, height=${binding.tvView.height}")
            }
        }
        if (boundsUnchanged && binding.tvView.width > 0 && binding.tvView.height > 0) {
            retuneBlock()
        } else {
            binding.tvView.doOnLayout { retuneBlock() }
        }
    }

    fun restorePrimaryPlayerSurfaces() {
        binding.tvView.fitSurfaceToBounds = false
        listOf<View>(binding.tvView, binding.iptvPlayerView).forEach { view ->
            view.layoutParams = (view.layoutParams as FrameLayout.LayoutParams).apply {
                width = FrameLayout.LayoutParams.MATCH_PARENT
                height = FrameLayout.LayoutParams.MATCH_PARENT
                setMargins(0, 0, 0, 0)
                gravity = Gravity.FILL
            }
        }
    }

    fun updateIptvGridFocus() {
        val tifIndex = gridChannels.indexOfFirst { it.source == LiveChannel.Source.TIF }
        if (!iptvGridActive) return
        gridCells.forEachIndexed { index, cell ->
            cell.background = ContextCompat.getDrawable(
                activity,
                if (index == gridActiveIndex) R.drawable.bg_grid_cell_selected else R.drawable.bg_grid_cell,
            )
            gridControllers[index].setMuted(
                index != gridActiveIndex ||
                    gridChannels.getOrNull(index)?.source != LiveChannel.Source.IPTV,
            )
        }
        playback.setMuted(gridActiveIndex != tifIndex)
        debugLog.recordDebug(
            "MULTIVIEW_FOCUS | slot=$gridActiveIndex, channel=${gridChannels.getOrNull(gridActiveIndex)?.sourceKey}",
        )
    }

    fun moveIptvGridFocus(keyCode: Int) {
        if (gridFullscreenIndex != null) return
        val candidate = MultiViewFocusResolver.nextFocus(
            keyCode,
            gridActiveIndex,
            gridChannels.size,
        )
        if (candidate in gridChannels.indices && candidate != gridActiveIndex) {
            gridActiveIndex = candidate
            updateIptvGridFocus()
        }
    }

    fun zapIptvGridChannel(offset: Int) {
        val current = gridChannels.getOrNull(gridActiveIndex) ?: return
        val pool = availableMultiViewChannels().filter { candidate ->
            candidate.source == current.source &&
                gridChannels.none {
                    it.sourceKey == candidate.sourceKey && it.sourceKey != current.sourceKey
                }
        }
        val currentIndex = pool.indexOfFirst { it.sourceKey == current.sourceKey }
        if (currentIndex < 0 || pool.size < 2) return
        replaceIptvGridChannel(
            gridActiveIndex,
            pool[Math.floorMod(currentIndex + offset, pool.size)],
        )
    }

    fun replaceIptvGridChannel(index: Int, replacement: LiveChannel, connectionsChecked: Boolean = false) {
        if (index !in gridChannels.indices) return
        if (isChannelLocked(replacement)) {
            Toast.makeText(activity, R.string.multiview_channel_locked, Toast.LENGTH_SHORT).show()
            return
        }
        if (replacement.source == LiveChannel.Source.TIF &&
            gridChannels.withIndex().any { it.index != index && it.value.source == LiveChannel.Source.TIF }
        ) return
        if (replacement.source == LiveChannel.Source.IPTV && replacement.uri.isBlank()) {
            scope.launch {
                val resolved = withContext(Dispatchers.IO) {
                    iptvRepository.channel(replacement.sourceKey)
                } ?: return@launch
                if (iptvGridActive) {
                    replaceIptvGridChannel(
                        index,
                        resolved.copy(displayNumber = replacement.displayNumber),
                        connectionsChecked,
                    )
                }
            }
            return
        }
        if (!connectionsChecked) {
            checkSourceConnections(gridChannels.toMutableList().apply { this[index] = replacement }) {
                if (iptvGridActive) replaceIptvGridChannel(index, replacement, connectionsChecked = true)
            }
            return
        }
        val wasTif = gridChannels[index].source == LiveChannel.Source.TIF
        val isTif = replacement.source == LiveChannel.Source.TIF
        gridChannels = gridChannels.toMutableList().apply { this[index] = replacement }
        gridSelectedKeys.clear()
        gridSelectedKeys += gridChannels.map { it.sourceKey }
        if (gridFullscreenIndex != null) gridFullscreenIndex = index
        renderIptvGrid(forceTifRetune = wasTif && isTif)
    }

    fun stopIptvGrid(resumePrevious: Boolean) {
        if (!iptvGridActive) return
        val focused = gridChannels.getOrNull(gridActiveIndex)
        val fallback = gridReturnChannel
        iptvGridActive = false
        lastAppliedGridLayoutSignature = null
        gridTifViewportGeneration++
        gridLongPressJob?.cancel()
        gridFullscreenIndex = null
        gridControllers.forEach(IptvPlaybackController::stop)
        renderedGridKeys.indices.forEach { renderedGridKeys[it] = null }
        renderedGridTifKey = null
        playback.stop()
        playback.setMuted(false)
        restorePrimaryPlayerSurfaces()
        osdCoordinator.setPlaybackMode(PlaybackSurfaceMode.SINGLE)
        gridChannels = emptyList()
        gridSelectedKeys.clear()
        gridReturnChannel = null
        if (resumePrevious) (focused ?: fallback)?.let {
            playSelectedChannel(it, false)
        }
        debugLog.recordDebug("MULTIVIEW_STOP | resume=$resumePrevious, channel=${focused?.sourceKey}")
    }

    fun openActiveGridChannelFullscreen() {
        if (gridChannels.getOrNull(gridActiveIndex) == null) return
        gridFullscreenIndex = gridActiveIndex
        applyIptvGridLayout()
        updateIptvGridFocus()
    }

    fun closeActiveGridChannelFullscreen() {
        gridFullscreenIndex = null
        applyIptvGridLayout()
        updateIptvGridFocus()
    }

    fun openActiveGridChannel() {
        if (gridFullscreenIndex != null) {
            closeActiveGridChannelFullscreen()
        } else {
            openActiveGridChannelFullscreen()
        }
    }

    fun closeActiveGridChannel() {
        val mutable = gridChannels.toMutableList()
        if (gridActiveIndex !in mutable.indices) return
        mutable.removeAt(gridActiveIndex)
        if (mutable.isEmpty()) {
            stopIptvGrid(resumePrevious = true)
            return
        }
        gridChannels = mutable
        gridSelectedKeys.clear()
        gridSelectedKeys += mutable.map { it.sourceKey }
        gridActiveIndex = gridActiveIndex.coerceAtMost(mutable.lastIndex)
        gridFullscreenIndex = null
        renderIptvGrid()
    }

    fun showActiveGridChannelActions() {
        val channel = gridChannels.getOrNull(gridActiveIndex) ?: return
        val actions = mutableListOf<Pair<String, () -> Unit>>(
            activity.getString(R.string.grid_channel_change) to { showGridChannelReplacementPicker() },
            activity.getString(R.string.grid_channel_close) to { closeActiveGridChannel() },
            activity.getString(R.string.multiview_add_channels) to { showIptvGridPicker() },
            activity.getString(R.string.multiview_preset_save) to { showSavePresetDialog(gridChannels) },
        )
        val pipBackground = if (gridChannels.size == 2) gridChannels.firstOrNull { it.sourceKey != channel.sourceKey } else gridReturnChannel
        val canUsePip = gridChannels.size <= 2 && channel.source == LiveChannel.Source.IPTV &&
            pipBackground != null && pipBackground.sourceKey != channel.sourceKey
        if (canUsePip) {
            actions += activity.getString(R.string.multiview_to_pip) to {
                stopIptvGrid(resumePrevious = false)
                pipBackground?.let { playSelectedChannel(it, false) }
                startIptvOverlay(channel)
            }
        }
        AlertDialog.Builder(activity, R.style.Theme_TVApp_Dialog)
            .setTitle(channel.displayName)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                actions.getOrNull(which)?.second?.invoke()
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    fun showGridChannelReplacementPicker() {
        val targetIndex = gridActiveIndex
        val hasOtherTif = gridChannels.withIndex().any {
            it.index != targetIndex && it.value.source == LiveChannel.Source.TIF
        }
        showIndependentChannelBrowserDialog(
            titleRes = R.string.grid_channel_change,
            multiSelect = false,
            iptvOnly = false,
            excludeKeys = gridChannels.map { it.sourceKey }.toSet(),
            forbidTif = hasOtherTif,
            onSingleSelected = { selected ->
                replaceIptvGridChannel(targetIndex, selected)
            },
        )
    }

    fun showPipChannelReplacementPicker() {
        if (!iptvOverlayActive) return
        showIndependentChannelBrowserDialog(
            titleRes = R.string.pip_channel_change,
            multiSelect = false,
            iptvOnly = true,
            excludeKeys = setOfNotNull(getCurrentChannel()?.sourceKey, iptvOverlayChannel?.sourceKey),
            forbidTif = true,
            onSingleSelected = { selected ->
                startIptvOverlay(selected)
            },
        )
    }

    private data class IndependentSourceOption(
        val id: Long?,
        val name: String,
    )

    private fun showIndependentChannelBrowserDialog(
        titleRes: Int,
        multiSelect: Boolean,
        iptvOnly: Boolean,
        excludeKeys: Set<String> = emptySet(),
        forbidTif: Boolean = false,
        onSingleSelected: ((LiveChannel) -> Unit)? = null,
        onMultiDone: (() -> Unit)? = null,
    ) {
        val themedContext = ContextThemeWrapper(activity, R.style.Theme_TVApp_Dialog)
        val dialogView = LayoutInflater.from(themedContext)
            .inflate(R.layout.dialog_multiview_channel_replace, null)
        val titleView = dialogView.findViewById<TextView>(R.id.replace_title)
        val sourceButton = dialogView.findViewById<TextView>(R.id.replace_source_button)
        val categoryButton = dialogView.findViewById<TextView>(R.id.replace_category_button)
        val searchEdit = dialogView.findViewById<EditText>(R.id.replace_search)
        val countView = dialogView.findViewById<TextView>(R.id.replace_count)
        val prevPageButton = dialogView.findViewById<TextView>(R.id.replace_prev_page)
        val nextPageButton = dialogView.findViewById<TextView>(R.id.replace_next_page)
        val recyclerView = dialogView.findViewById<RecyclerView>(R.id.replace_recycler)
        val hintYellow = dialogView.findViewById<View>(R.id.replace_hint_yellow)
        val hintBlue = dialogView.findViewById<View>(R.id.replace_hint_blue)
        val hintGreen = dialogView.findViewById<View>(R.id.replace_hint_green)

        titleView.setText(titleRes)
        hintGreen.visibility = if (multiSelect) View.VISIBLE else View.GONE

        val mainListLabel = activity.getString(R.string.multiview_source_main_list)
        val allCategoriesLabel = activity.getString(R.string.multiview_filter_all)
        val tifFilterToken = "__SOURCE_TIF__"
        val iptvFilterToken = "__SOURCE_IPTV__"

        var sourceOptions = listOf(IndependentSourceOption(null, mainListLabel))
        var selectedSource = sourceOptions.first()
        var selectedCategoryToken: String? = null
        var availableCategories: List<String> = emptyList()
        var currentPage = 0
        var totalMatching = 0
        var hasPrevious = false
        var hasNext = false
        var firstAnchor: IptvPageAnchor? = null
        var lastAnchor: IptvPageAnchor? = null
        var currentItems: List<LiveChannel> = emptyList()
        var loadJob: Job? = null
        var searchDebounceJob: Job? = null
        var activeDialog: AlertDialog? = null

        lateinit var adapter: MultiViewChannelAdapter

        fun categoryDisplayName(token: String?): String = when (token) {
            null -> allCategoriesLabel
            tifFilterToken -> activity.getString(R.string.multiview_filter_tif)
            iptvFilterToken -> activity.getString(R.string.multiview_filter_iptv)
            else -> token
        }

        fun updateHeaderLabels() {
            sourceButton.text = activity.getString(R.string.multiview_source_label, selectedSource.name)
            categoryButton.text = activity.getString(
                R.string.multiview_category_label,
                categoryDisplayName(selectedCategoryToken),
            )
            prevPageButton.visibility = if (hasPrevious) View.VISIBLE else View.GONE
            nextPageButton.visibility = if (hasNext) View.VISIBLE else View.GONE
            val countText = if (selectedSource.id != null && (hasPrevious || hasNext || currentPage > 0)) {
                activity.getString(R.string.multiview_replace_page_count, totalMatching, currentPage + 1)
            } else {
                activity.getString(R.string.multiview_replace_count, totalMatching)
            }
            countView.text = if (multiSelect) {
                "$countText · ${activity.getString(R.string.multiview_selection_count, multiViewDraft.size)}"
            } else {
                countText
            }
        }

        fun loadChannels(direction: IptvPageDirection = IptvPageDirection.FIRST) {
            loadJob?.cancel()
            val query = searchEdit.text?.toString()?.trim().orEmpty()
            val sourceId = selectedSource.id
            if (sourceId == null) {
                val base = getAllChannels().asSequence()
                    .filter { it.source == LiveChannel.Source.TIF || it.source == LiveChannel.Source.IPTV }
                    .filter { !it.isVodContent() }
                    .filterNot { it.sourceKey in excludeKeys }
                    .filterNot(isChannelLocked)
                    .filter { !iptvOnly || it.source == LiveChannel.Source.IPTV }
                    .filter { !forbidTif || it.source != LiveChannel.Source.TIF }
                    .filter { ch ->
                        when (selectedCategoryToken) {
                            null -> true
                            tifFilterToken -> ch.source == LiveChannel.Source.TIF
                            iptvFilterToken -> ch.source == LiveChannel.Source.IPTV
                            else -> ch.groupTitle == selectedCategoryToken
                        }
                    }
                    .filter { ch ->
                        query.isEmpty() ||
                            ch.displayName.contains(query, ignoreCase = true) ||
                            ch.displayNumber.contains(query, ignoreCase = true)
                    }
                    .distinctBy { it.sourceKey }
                    .toList()
                currentItems = base
                totalMatching = base.size
                currentPage = 0
                hasPrevious = false
                hasNext = false
                firstAnchor = null
                lastAnchor = null
                adapter.submitList(base, if (multiSelect) multiViewDraft else emptyMap())
                updateHeaderLabels()
                return
            }

            val anchor = when (direction) {
                IptvPageDirection.NEXT -> lastAnchor
                IptvPageDirection.PREVIOUS -> firstAnchor
                else -> null
            }
            if ((direction == IptvPageDirection.NEXT || direction == IptvPageDirection.PREVIOUS) && anchor == null) {
                return
            }

            loadJob = scope.launch {
                val categoryParam = selectedCategoryToken?.takeIf {
                    it != tifFilterToken && it != iptvFilterToken
                }
                val (count, page) = withContext(Dispatchers.IO) {
                    val total = iptvRepository.libraryChannelCount(
                        sourceId = sourceId,
                        category = categoryParam,
                        contentType = "LIVE",
                        query = query,
                    )
                    val loaded = iptvRepository.libraryLiveChannelsWindow(
                        sourceId = sourceId,
                        category = categoryParam,
                        contentType = "LIVE",
                        limit = INDEPENDENT_PICKER_PAGE_SIZE,
                        direction = direction,
                        anchor = anchor,
                        query = query,
                    )
                    total to loaded
                }
                if (activeDialog?.isShowing != true || selectedSource.id != sourceId) return@launch
                val filtered = page.channels.asSequence()
                    .filter { !it.isVodContent() }
                    .filterNot { it.sourceKey in excludeKeys }
                    .filterNot(isChannelLocked)
                    .toList()
                currentPage = when (direction) {
                    IptvPageDirection.NEXT -> currentPage + 1
                    IptvPageDirection.PREVIOUS -> (currentPage - 1).coerceAtLeast(0)
                    else -> 0
                }
                totalMatching = count
                firstAnchor = page.firstAnchor
                lastAnchor = page.lastAnchor
                hasPrevious = currentPage > 0
                hasNext = (currentPage + 1) * INDEPENDENT_PICKER_PAGE_SIZE < count && page.lastAnchor != null
                currentItems = filtered
                adapter.submitList(filtered, if (multiSelect) multiViewDraft else emptyMap())
                updateHeaderLabels()
            }
        }

        fun refreshCategoriesForSelectedSource(onLoaded: () -> Unit) {
            val sourceId = selectedSource.id
            if (sourceId == null) {
                availableCategories = getAllChannels().asSequence()
                    .filter { !iptvOnly || it.source == LiveChannel.Source.IPTV }
                    .filter { !forbidTif || it.source != LiveChannel.Source.TIF }
                    .mapNotNull { it.groupTitle?.takeIf(String::isNotBlank) }
                    .distinct()
                    .sorted()
                    .toList()
                onLoaded()
                return
            }
            scope.launch {
                val cats = withContext(Dispatchers.IO) {
                    iptvRepository.sourceCategories(sourceId)
                }
                if (activeDialog?.isShowing != true || selectedSource.id != sourceId) return@launch
                availableCategories = cats
                onLoaded()
            }
        }

        fun openSourceChoiceDialog() {
            val labels = sourceOptions.map { it.name }.toTypedArray()
            AlertDialog.Builder(themedContext, R.style.Theme_TVApp_Dialog)
                .setTitle(R.string.multiview_source_pick)
                .setItems(labels) { _, which ->
                    val chosen = sourceOptions.getOrNull(which) ?: return@setItems
                    if (chosen.id == selectedSource.id) return@setItems
                    selectedSource = chosen
                    selectedCategoryToken = null
                    currentPage = 0
                    firstAnchor = null
                    lastAnchor = null
                    refreshCategoriesForSelectedSource {
                        loadChannels(IptvPageDirection.FIRST)
                    }
                }
                .setNegativeButton(R.string.close, null)
                .show()
        }

        fun openCategoryChoiceDialog() {
            val tokens = mutableListOf<String?>(null)
            val labels = mutableListOf(allCategoriesLabel)
            if (selectedSource.id == null && !iptvOnly && !forbidTif) {
                tokens += tifFilterToken
                labels += activity.getString(R.string.multiview_filter_tif)
                tokens += iptvFilterToken
                labels += activity.getString(R.string.multiview_filter_iptv)
            }
            availableCategories.forEach { cat ->
                tokens += cat
                labels += cat
            }
            AlertDialog.Builder(themedContext, R.style.Theme_TVApp_Dialog)
                .setTitle(R.string.multiview_category_pick)
                .setItems(labels.toTypedArray()) { _, which ->
                    val chosen = tokens.getOrNull(which)
                    selectedCategoryToken = chosen
                    currentPage = 0
                    firstAnchor = null
                    lastAnchor = null
                    loadChannels(IptvPageDirection.FIRST)
                }
                .setNegativeButton(R.string.close, null)
                .show()
        }

        fun toggleMultiSelectionInBrowser(channel: LiveChannel, adapterPos: Int) {
            multiViewDraftInitialized = true
            scope.launch {
                val resolved = if (channel.source == LiveChannel.Source.IPTV && channel.uri.isBlank()) {
                    withContext(Dispatchers.IO) { iptvRepository.channel(channel.sourceKey) } ?: return@launch
                } else channel
                if (activeDialog?.isShowing != true) return@launch
                when {
                    resolved.sourceKey in multiViewDraft -> multiViewDraft.remove(resolved.sourceKey)
                    resolved.isVodContent() ->
                        Toast.makeText(activity, R.string.multiview_live_only, Toast.LENGTH_SHORT).show()
                    multiViewDraft.size >= deviceResourcePolicy.maximumGridStreams ->
                        Toast.makeText(
                            activity,
                            activity.getString(R.string.iptv_grid_maximum, deviceResourcePolicy.maximumGridStreams),
                            Toast.LENGTH_SHORT,
                        ).show()
                    resolved.source == LiveChannel.Source.TIF && multiViewDraft.values.any { it.source == LiveChannel.Source.TIF } ->
                        Toast.makeText(activity, R.string.multiview_requires_single_tuner, Toast.LENGTH_SHORT).show()
                    else -> {
                        val violation = withContext(Dispatchers.IO) {
                            iptvRepository.connectionLimitViolation(multiViewDraft.values.toList() + resolved)
                        }
                        if (activeDialog?.isShowing != true) return@launch
                        if (violation == null) multiViewDraft[resolved.sourceKey] = resolved
                        else Toast.makeText(
                            activity,
                            activity.getString(R.string.iptv_source_connection_limit_reached, violation.first, violation.second),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
                adapter.updateSelectedKeys(multiViewDraft)
                if (adapterPos in currentItems.indices) {
                    adapter.notifyItemChanged(adapterPos)
                } else {
                    adapter.notifyDataSetChanged()
                }
                updateHeaderLabels()
            }
        }

        adapter = MultiViewChannelAdapter(showCheckboxes = multiSelect) { selected, pos ->
            if (multiSelect) {
                toggleMultiSelectionInBrowser(selected, pos)
            } else {
                activeDialog?.dismiss()
                onSingleSelected?.invoke(selected)
            }
        }
        recyclerView.layoutManager = LinearLayoutManager(themedContext)
        recyclerView.adapter = adapter

        sourceButton.setOnClickListener { openSourceChoiceDialog() }
        categoryButton.setOnClickListener { openCategoryChoiceDialog() }
        hintYellow.setOnClickListener { openSourceChoiceDialog() }
        hintBlue.setOnClickListener { openCategoryChoiceDialog() }
        prevPageButton.setOnClickListener { if (hasPrevious) loadChannels(IptvPageDirection.PREVIOUS) }
        nextPageButton.setOnClickListener { if (hasNext) loadChannels(IptvPageDirection.NEXT) }
        hintGreen.setOnClickListener {
            if (multiSelect) {
                activeDialog?.dismiss()
                onMultiDone?.invoke()
            }
        }

        searchEdit.doAfterTextChanged {
            searchDebounceJob?.cancel()
            searchDebounceJob = scope.launch {
                delay(220L)
                currentPage = 0
                firstAnchor = null
                lastAnchor = null
                loadChannels(IptvPageDirection.FIRST)
            }
        }

        val builder = AlertDialog.Builder(themedContext, R.style.Theme_TVApp_Dialog)
            .setView(dialogView)
            .setNegativeButton(R.string.close, null)
        if (multiSelect) {
            builder.setPositiveButton(R.string.multiview_done_action) { _, _ ->
                onMultiDone?.invoke()
            }
        }
        val createdDialog = builder.create()
        activeDialog = createdDialog
        createdDialog.setOnDismissListener {
            loadJob?.cancel()
            searchDebounceJob?.cancel()
        }
        createdDialog.setOnShowListener {
            recyclerView.requestFocus()
        }
        createdDialog.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_PROG_YELLOW -> { openSourceChoiceDialog(); true }
                KeyEvent.KEYCODE_PROG_BLUE -> { openCategoryChoiceDialog(); true }
                KeyEvent.KEYCODE_PROG_GREEN -> {
                    if (multiSelect) {
                        createdDialog.dismiss()
                        onMultiDone?.invoke()
                        true
                    } else false
                }
                KeyEvent.KEYCODE_CHANNEL_UP -> {
                    if (hasNext) { loadChannels(IptvPageDirection.NEXT); true } else false
                }
                KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    if (hasPrevious) { loadChannels(IptvPageDirection.PREVIOUS); true } else false
                }
                else -> false
            }
        }
        createdDialog.show()

        scope.launch {
            val loadedSources = withContext(Dispatchers.IO) {
                iptvRepository.sources()
                    .filter { it.channelCount > 0 }
                    .map { IndependentSourceOption(it.source.id, it.source.name) }
            }
            if (activeDialog?.isShowing != true) return@launch
            sourceOptions = listOf(IndependentSourceOption(null, mainListLabel)) + loadedSources
            refreshCategoriesForSelectedSource {
                loadChannels(IptvPageDirection.FIRST)
            }
        }
    }

    fun handleGridKeyEvent(event: KeyEvent): Boolean {
        when (event.keyCode) {
            KeyEvent.KEYCODE_PROG_GREEN -> if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                showIptvGridPicker()
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER -> {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    gridLongPressHandled = false
                    gridLongPressJob?.cancel()
                    gridLongPressJob = scope.launch {
                        delay(ViewConfiguration.getLongPressTimeout().toLong())
                        gridLongPressHandled = true
                        showActiveGridChannelActions()
                    }
                } else if (event.action == KeyEvent.ACTION_UP) {
                    gridLongPressJob?.cancel()
                    if (!gridLongPressHandled) {
                        openActiveGridChannel()
                    }
                }
            }
            KeyEvent.KEYCODE_BACK -> if (event.action == KeyEvent.ACTION_DOWN) {
                if (gridFullscreenIndex != null) {
                    closeActiveGridChannelFullscreen()
                } else {
                    stopIptvGrid(resumePrevious = true)
                }
            }
            KeyEvent.KEYCODE_CHANNEL_UP -> if (event.action == KeyEvent.ACTION_DOWN) {
                zapIptvGridChannel(1)
            }
            KeyEvent.KEYCODE_CHANNEL_DOWN -> if (event.action == KeyEvent.ACTION_DOWN) {
                zapIptvGridChannel(-1)
            }
            else -> if (event.action == KeyEvent.ACTION_DOWN) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT,
                    KeyEvent.KEYCODE_DPAD_RIGHT -> moveIptvGridFocus(event.keyCode)
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        if (gridChannels.size <= 2 && gridFullscreenIndex == null) {
                            zapIptvGridChannel(1)
                        } else {
                            moveIptvGridFocus(event.keyCode)
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (gridChannels.size <= 2 && gridFullscreenIndex == null) {
                            zapIptvGridChannel(-1)
                        } else {
                            moveIptvGridFocus(event.keyCode)
                        }
                    }
                }
            }
        }
        return true
    }

    fun release() {
        gridControllers.forEach(IptvPlaybackController::release)
    }

    private companion object {
        const val INDEPENDENT_PICKER_PAGE_SIZE = 150
    }
}

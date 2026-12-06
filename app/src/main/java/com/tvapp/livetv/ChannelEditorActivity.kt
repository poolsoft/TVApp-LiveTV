package com.tvapp.livetv

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.EditText
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.tvapp.livetv.data.ChannelRepository
import com.tvapp.livetv.data.IptvRepository
import com.tvapp.livetv.data.AppBackupRepository
import com.tvapp.livetv.data.XmlTvRepository
import com.tvapp.livetv.data.TifRepository
import com.tvapp.livetv.databinding.ActivityChannelEditorBinding
import com.tvapp.livetv.diagnostics.CrashReportStore
import com.tvapp.livetv.diagnostics.EditorKeyTrace
import com.tvapp.livetv.model.LiveChannel
import com.tvapp.livetv.playback.IptvPlaybackController
import com.tvapp.livetv.platform.DeviceCapabilitiesSession
import com.tvapp.livetv.platform.ExperienceMode
import com.tvapp.livetv.platform.resolveExperienceMode
import com.tvapp.livetv.settings.ChannelSourceFilterStore
import com.tvapp.livetv.settings.ExperienceModePreferencesStore
import com.tvapp.livetv.settings.ParentalControlStore
import com.tvapp.livetv.settings.EditorPreviewStore
import com.tvapp.livetv.ui.ChannelEditorAdapter
import com.tvapp.livetv.ui.EditorPreviewRules
import com.tvapp.livetv.ui.PreviewMoveAction
import com.tvapp.livetv.ui.PreviewSurface
import com.tvapp.livetv.ui.selectedIptvKeys
import com.tvapp.livetv.ui.ParentalPinDialog
import com.tvapp.livetv.billing.IptvAccessDialogs
import com.tvapp.livetv.billing.IptvEntitlementManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ChannelEditorActivity : TvRemoteActivity() {
    private enum class Mode { NORMAL, MULTI_SELECT, MOVE }

    private lateinit var binding: ActivityChannelEditorBinding
    private lateinit var repository: ChannelRepository
    private val iptvRepository by lazy { IptvRepository(this) }
    private lateinit var crashReportStore: CrashReportStore
    private lateinit var adapter: ChannelEditorAdapter
    private lateinit var iptvPreview: IptvPlaybackController
    private lateinit var parentalControlStore: ParentalControlStore
    private lateinit var previewStore: EditorPreviewStore
    private lateinit var xmlTvRepository: XmlTvRepository
    private val channels = mutableListOf<LiveChannel>()
    private val selectedKeys = linkedSetOf<String>()
    private val movingKeys = linkedSetOf<String>()
    private var originalOrder: List<LiveChannel> = emptyList()
    private var mode = Mode.NORMAL
    private var focusedChannel: LiveChannel? = null
    private var previewJob: Job? = null
    private var channelLoadJob: Job? = null
    private var moveTargetJob: Job? = null
    private var moveTargetInput = ""
    private var navigationNumberJob: Job? = null
    private var navigationNumberInput = ""
    private var previewSourceKey: String? = null
    /**
     * GERÇEKTEN çalan önizleme. [previewSourceKey] planlanan kanalı tutar; gezinmenin bedeli
     * yalnız çalan akış için ödenir (PERF-028 eki).
     */
    private var previewActiveSurface: PreviewSurface? = null
    private var previewActiveKey: String? = null
    private var previewEnabled = true
    private var lastKeyTraceMs = 0L
    private var appliedModeLabelSignature: ModeLabelSignature? = null
    private var operationInProgress = false
    private var restoredStateApplied = false
    private var restoredFocusedKey: String? = null
    private var restoredMode: Mode = Mode.NORMAL
    private lateinit var backupRepository: AppBackupRepository
    private var oncekiUyduKanallari: List<LiveChannel> = emptyList()
    private val openTunerSetupLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        uyduTaramaFarkiylaYenile()
    }
    private val editIptvSources = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            loadChannels(syncMessage = true)
            setResult(RESULT_OK)
        }
    }
    private val createBackupFile = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        uri?.let(::exportBackup)
    }
    private val openBackupFile = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        uri?.let(::confirmImportBackup)
    }
    private val openXmlTvFile = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        uri?.let { importXmlTv { xmlTvRepository.importDocument(it) } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityChannelEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        crashReportStore = CrashReportStore(this)
        crashReportStore.recordDebug("EDITOR_CREATE | savedState=${savedInstanceState != null}")
        if (savedInstanceState != null) {
            crashReportStore.recordRecreation(
                "Activity restored after a child/system screen",
            )
            restoredFocusedKey = savedInstanceState.getString(STATE_FOCUSED_SOURCE_KEY)
            restoredMode = runCatching {
                Mode.valueOf(savedInstanceState.getString(STATE_MODE).orEmpty())
            }.getOrDefault(Mode.NORMAL).takeUnless { it == Mode.MOVE } ?: Mode.NORMAL
            selectedKeys.addAll(
                savedInstanceState.getStringArrayList(STATE_SELECTED_KEYS).orEmpty(),
            )
        }
        repository = ChannelRepository(this)
        backupRepository = AppBackupRepository(this)
        parentalControlStore = ParentalControlStore(this)
        previewStore = EditorPreviewStore(this)
        previewEnabled = previewStore.enabled
        xmlTvRepository = XmlTvRepository(this)
        adapter = ChannelEditorAdapter(
            ::onChannelFocused,
            ::onChannelClicked,
        ) { channel -> parentalControlStore.isLocked(channel.sourceKey) }
        // PERF-028: önizleme PRIMARY profilde açılıyordu = tam ekran oynatmanın
        // konfigürasyonu (çözünürlük/bit hızı sınırsız, 20 sn'ye kadar tampon, 8 MB ön-indirme).
        // 260dp'lik önizleme kutusu için Multi-View'ın iki hücrede kullandığı tavanlı profil
        // yeterlidir; aynı kare 720p/3 Mbps olarak çözülür ve bekçi daha hafif çalışır.
        iptvPreview = IptvPlaybackController(
            this,
            binding.previewIptv,
            EditorPreviewRules.previewProfile,
        )
        binding.channelList.layoutManager = LinearLayoutManager(this)
        binding.channelList.adapter = adapter
        // PERF-028: satırlar sabit yükseklikte (58dp; ad ve kaynak satırı maxLines=1), bu
        // yüzden tam adapter yenilemelerinde RecyclerView yeniden ölçmek zorunda değil.
        binding.channelList.setHasFixedSize(true)
        setupEditorSidebar()
        setupPreviewToggle()
        setupMobileColorActions()
        updateModeLabels()
        loadChannels(
            syncMessage = false,
            preferredKey = restoredFocusedKey
                ?: intent.getStringExtra(EXTRA_CURRENT_SOURCE_KEY),
        )
    }

    private fun setupEditorSidebar() {
        listOf(
            binding.sidebarRedButton to EditorColor.RED,
            binding.sidebarGreenButton to EditorColor.GREEN,
            binding.sidebarYellowButton to EditorColor.YELLOW,
            binding.sidebarBlueButton to EditorColor.BLUE,
        ).forEach { (button, color) ->
            button.setOnClickListener { handleEditorColor(color) }
            button.setOnFocusChangeListener { _, _ -> updateToolHint() }
        }
        binding.sidebarRemoveButton.setOnClickListener { confirmRemoveSelectedIptv() }
        binding.sidebarRemoveButton.setOnFocusChangeListener { _, _ -> updateToolHint() }
    }

    /**
     * PERF-028 eki: önizlemeyi kapatma düğmesi. Önizleme, editörde tuner ve ağ bedeli ödeten tek
     * bileşen; kullanıcı gezinmeyi ondan bağımsız olarak deneyebilsin diye sol çubuğa kondu.
     */
    private fun setupPreviewToggle() {
        binding.sidebarPreviewToggle.setOnClickListener { togglePreview() }
        binding.sidebarPreviewToggle.setOnFocusChangeListener { _, _ -> updateToolHint() }
        applyPreviewToggleState()
    }

    private fun togglePreview() {
        previewEnabled = !previewEnabled
        previewStore.enabled = previewEnabled
        applyPreviewToggleState()
        crashReportStore.recordDebug("EDITOR_PREVIEW | action=TOGGLE enabled=$previewEnabled")
        val channel = focusedChannel
        if (!previewEnabled) {
            stopPreviewPlayback()
        } else if (channel != null && mode != Mode.MOVE && !parentalControlStore.isLocked(channel.sourceKey)) {
            schedulePreview(channel)
        }
        updateToolHint()
    }

    /** Düğmenin simgesi ve üstüne gelince okunan anlatım önizlemenin güncel durumunu taşır. */
    private fun applyPreviewToggleState() {
        binding.sidebarPreviewToggleIcon.setImageResource(
            if (previewEnabled) R.drawable.ic_tv else R.drawable.ic_tv_off,
        )
        val alpha = if (previewEnabled) 1f else 0.45f
        binding.sidebarPreviewToggle.alpha = alpha
    }

    private fun setupMobileColorActions() {
        fun bind(views: List<View>, color: EditorColor) {
            views.forEach { view ->
                view.isClickable = true
                view.isFocusable = false
                view.minimumWidth = (48 * resources.displayMetrics.density).toInt()
                view.minimumHeight = (48 * resources.displayMetrics.density).toInt()
                view.setOnClickListener { handleEditorColor(color) }
            }
        }
        bind(listOf(binding.redActionIcon, binding.redAction), EditorColor.RED)
        bind(listOf(binding.greenActionIcon, binding.greenAction), EditorColor.GREEN)
        bind(listOf(binding.yellowActionIcon, binding.yellowAction), EditorColor.YELLOW)
        bind(listOf(binding.blueActionIcon, binding.blueAction), EditorColor.BLUE)
    }

    private fun handleEditorColor(color: EditorColor) {
        if (operationInProgress) return
        clearNavigationNumberInput()
        when (color) {
            EditorColor.RED -> if (mode == Mode.MOVE) showMoveTargetEditor() else toggleSkipped()
            EditorColor.GREEN -> when (mode) {
                Mode.NORMAL -> startSingleMove()
                Mode.MULTI_SELECT -> startMultiMove()
                Mode.MOVE -> commitMove()
            }
            EditorColor.YELLOW -> when (mode) {
                Mode.NORMAL -> {
                    mode = Mode.MULTI_SELECT
                    updateModeLabels()
                }
                Mode.MULTI_SELECT -> showMultiNumberEditor()
                Mode.MOVE -> cancelMode()
            }
            EditorColor.BLUE -> if (mode == Mode.NORMAL) showSourceManagement()
        }
    }

    private fun loadChannels(syncMessage: Boolean, preferredKey: String? = focusedChannel?.sourceKey) {
        channelLoadJob?.cancel()
        channelLoadJob = lifecycleScope.launch {
            val startedAt = SystemClock.elapsedRealtime()
            val result = withContext(Dispatchers.IO) {
                repository.channels(
                    includeHidden = true,
                    refreshSources = syncMessage,
                ).mapCatching { it to iptvRepository.sourceNames() }
            }
            result.onSuccess { (loaded, sourceNames) ->
                val repositoryFinishedAt = SystemClock.elapsedRealtime()
                crashReportStore.recordDebug(
                    "EDITOR_CHANNEL_LOAD_SUCCESS | count=${loaded.size}, sync=$syncMessage, " +
                        "repository=${repositoryFinishedAt - startedAt}ms",
                )
                val previousCount = channels.size
                channels.clear()
                channels.addAll(loaded)
                adapter.setSourceNames(sourceNames)
                adapter.submitList(loaded) {
                    crashReportStore.recordDebug(
                        "EDITOR_CHANNEL_RENDER_SUCCESS | count=${loaded.size}, " +
                            "diffAndDispatch=${SystemClock.elapsedRealtime() - repositoryFinishedAt}ms, " +
                            "total=${SystemClock.elapsedRealtime() - startedAt}ms",
                    )
                }
                binding.channelCount.text = resources.getQuantityString(
                    R.plurals.channel_count,
                    loaded.size,
                    loaded.size,
                )
                if (syncMessage) {
                    val added = (loaded.size - previousCount).coerceAtLeast(0)
                    binding.syncStatus.text = getString(R.string.sync_complete, added)
                }
                if (!restoredStateApplied) {
                    restoredStateApplied = true
                    mode = restoredMode
                    selectedKeys.retainAll(loaded.mapTo(hashSetOf()) { it.sourceKey })
                    adapter.setSelection(selectedKeys)
                    updateModeLabels()
                }
                if (loaded.isEmpty()) {
                    focusedChannel = null
                    stopPreviewPlayback()
                    binding.previewName.setText(R.string.no_channels_title)
                    binding.previewNumber.text = ""
                    binding.previewState.text = ""
                    binding.sidebarRedButton.requestFocus()
                } else {
                    focusChannel(preferredKey ?: loaded.firstOrNull()?.sourceKey)
                }
            }.onFailure { error ->
                crashReportStore.recordDebug(
                    "EDITOR_CHANNEL_LOAD_FAILURE | ${error.javaClass.name}: ${error.message}",
                )
                binding.syncStatus.text = error.message ?: error.javaClass.simpleName
            }
        }
    }

    private fun focusChannel(sourceKey: String?) {
        val index = channels.indexOfFirst { it.sourceKey == sourceKey }.takeIf { it >= 0 } ?: 0
        if (channels.isEmpty()) return
        binding.channelList.scrollToPosition(index)
        binding.channelList.post {
            binding.channelList.findViewHolderForAdapterPosition(index)?.itemView?.requestFocus()
        }
    }

    private fun pageChannels(direction: Int) {
        if (channels.isEmpty() || mode == Mode.MOVE) return
        val layoutManager = binding.channelList.layoutManager as? LinearLayoutManager ?: return
        val first = layoutManager.findFirstVisibleItemPosition().coerceAtLeast(0)
        val last = layoutManager.findLastVisibleItemPosition().coerceAtLeast(first)
        val pageSize = (last - first).coerceAtLeast(1)
        val currentIndex = channels.indexOfFirst {
            it.sourceKey == focusedChannel?.sourceKey
        }.takeIf { it >= 0 } ?: first
        val targetIndex = (currentIndex + direction * pageSize).coerceIn(0, channels.lastIndex)
        focusChannel(channels[targetIndex].sourceKey)
    }

    /** Önizleme başlığı: sıra numarası, ad ve durum etiketi. Oynatma başlatmaz. */
    private fun bindPreviewHeader(channel: LiveChannel) {
        val index = channels.indexOfFirst { it.sourceKey == channel.sourceKey }
        val displayNumber = if (index >= 0) (index + 1).toString() else channel.displayNumber
        binding.previewNumber.text = displayNumber
        binding.previewName.text = channel.displayName
        binding.previewState.text = when {
            !previewEnabled -> getString(R.string.editor_preview_off_state)
            parentalControlStore.isLocked(channel.sourceKey) -> getString(R.string.locked_channel)
            channel.hidden -> getString(R.string.channel_skipped)
            channel.favorite -> getString(R.string.channel_favorite)
            else -> getString(R.string.channel_active)
        }
    }

    private fun onChannelFocused(channel: LiveChannel) {
        updateToolHint()
        focusedChannel = channel
        bindPreviewHeader(channel)
        if (mode == Mode.NORMAL) {
            updateModeLabels()
        }
        previewJob?.cancel()
        val locked = parentalControlStore.isLocked(channel.sourceKey)
        // PERF-028 eki: gezinme sırasında tuner ve oynatıcıya emir gönderilmez. Odaklanma bir tuş
        // basımıdır; uydu/DVB ayarlaması 1-2 sn sürdüğü için "her odaklanmada iki yüzeyi de
        // serbest bırak" kuralı gezinmenin tamamını sürücü emirleri ve yeniden yerleşimle
        // dolduruyordu (kullanıcı raporu: "aşağı yukarı giderken çok takılıyor"). Karar
        // EditorPreviewRules.moveAction içinde: çalan bir şey yoksa dokunulmaz, IPTV akışı kesilir,
        // TIF yüzeyi yeni ayarlamaya bırakılır. Kilitli kanalda kutu yine anında karartılır.
        when (
            EditorPreviewRules.moveAction(
                previewEnabled = previewEnabled,
                locked = locked,
                activeSurface = previewActiveSurface,
                activeSourceKey = previewActiveKey,
                nextSourceKey = channel.sourceKey,
            )
        ) {
            PreviewMoveAction.NOTHING -> Unit
            PreviewMoveAction.STOP_IPTV -> stopIptvPreview()
            PreviewMoveAction.RELEASE_ALL -> stopPreviewPlayback()
        }
        if (!EditorPreviewRules.schedulesPlayback(
                moveMode = mode == Mode.MOVE,
                locked = locked,
                previewEnabled = previewEnabled,
                activeSourceKey = previewActiveKey,
                nextSourceKey = channel.sourceKey,
            )
        ) {
            return
        }
        schedulePreview(channel)
    }

    /** Önizlemeyi kullanıcının satırda yerleştiği ana kadar erteler ve o kanalı açar. */
    private fun schedulePreview(channel: LiveChannel) {
        previewSourceKey = channel.sourceKey
        previewJob = lifecycleScope.launch {
            delay(PREVIEW_DELAY_MS)
            if (!previewEnabled || mode == Mode.MOVE) return@launch
            val surface = if (channel.source == LiveChannel.Source.IPTV) {
                PreviewSurface.IPTV
            } else {
                PreviewSurface.TIF
            }
            runCatching {
                when (surface) {
                    PreviewSurface.TIF -> {
                        if (previewActiveSurface == PreviewSurface.IPTV) stopIptvPreview()
                        if (binding.previewTv.visibility != View.VISIBLE) {
                            binding.previewTv.visibility = View.VISIBLE
                        }
                        binding.previewTv.tune(channel.inputId, android.net.Uri.parse(channel.uri))
                        previewActiveSurface = surface
                        previewActiveKey = channel.sourceKey
                    }
                    PreviewSurface.IPTV -> {
                        if (EditorPreviewRules.releasesTunerSurface(surface, previewActiveSurface)) {
                            binding.previewTv.reset()
                            binding.previewTv.visibility = View.GONE
                        }
                        if (binding.previewIptv.visibility != View.VISIBLE) {
                            binding.previewIptv.visibility = View.VISIBLE
                        }
                        iptvPreview.play(channel)
                        previewActiveSurface = surface
                        previewActiveKey = channel.sourceKey
                    }
                }
            }.onFailure { binding.syncStatus.text = it.message ?: it.javaClass.simpleName }
            // PERF-028 eki: önizlemenin gerçekte açılıp açılmadığı loglarda hiç görünmüyordu;
            // "önizlemeyi bekliyor" şikâyetini ölçülebilir kılmak için tek satır.
            crashReportStore.recordDebug(
                "EDITOR_PREVIEW | action=TUNE surface=$surface key=${channel.sourceKey}",
            )
        }
    }

    /**
     * Çalışan önizlemeyi tamamen keser: oynayan yüzey serbest bırakılır, önizleme kutusu
     * karartılır. Kesilecek bir şey yoksa binder çağrısı ve yeniden yerleşim üretilmez —
     * [android.widget.TvView] yerleşimde görünür başlar, bu yüzden yüzeyin görünürlüğü değil
     * gerçekten ayarlanmış olup olmaması ölçü alınır.
     */
    private fun stopPreviewPlayback() {
        previewJob?.cancel()
        previewSourceKey = null
        val activeSurface = previewActiveSurface
        previewActiveSurface = null
        previewActiveKey = null
        when (activeSurface) {
            PreviewSurface.TIF -> {
                binding.previewTv.reset()
                binding.previewTv.visibility = View.GONE
            }
            PreviewSurface.IPTV -> {
                if (::iptvPreview.isInitialized) iptvPreview.stop()
                binding.previewIptv.visibility = View.GONE
            }
            null -> Unit
        }
        if (activeSurface != null) {
            crashReportStore.recordDebug("EDITOR_PREVIEW | action=RELEASE was=$activeSurface")
        }
    }

    /**
     * Yalnız IPTV akışını keser: indirme, çözme ve bekçi bırakılır. Tuner yüzeyine dokunulmaz;
     * onun bedeli (uydu kilidi) gezinme sırasında ödenmeyecek en pahalı kalemdir.
     */
    private fun stopIptvPreview() {
        if (previewActiveSurface != PreviewSurface.IPTV) return
        previewActiveSurface = null
        previewActiveKey = null
        iptvPreview.stop()
        binding.previewIptv.visibility = View.GONE
        crashReportStore.recordDebug("EDITOR_PREVIEW | action=STOP_IPTV")
    }

    private fun onChannelClicked(channel: LiveChannel) {
        if (operationInProgress) return
        // UI-016: dokunma profilinde satira dokunmak odak DEGILDIR — satirlar
        // focusableInTouchMode tasimadigi icin odak programatik olarak odaklanan ilk
        // kanalda kalir. Kirmizi/yesil araclar focusedChannel'i okudugu icin dokunulan
        // kanali hedef yapmak zorundayiz, yoksa yanlis kanal atlaniyor/tasiniyor.
        // Onizleme oynatmasi bilerek baslatilmaz: telefonda dokunma onizleme demek degil.
        if (inputProfile.usesTouchTargets) {
            focusedChannel = channel
            bindPreviewHeader(channel)
            updateToolHint()
        }
        when (mode) {
            Mode.NORMAL -> showChannelProperties(channel)
            Mode.MULTI_SELECT -> toggleSelection(channel.sourceKey)
            Mode.MOVE -> commitMove()
        }
    }

    private fun toggleSelection(sourceKey: String) {
        if (!selectedKeys.add(sourceKey)) selectedKeys.remove(sourceKey)
        adapter.setSelection(selectedKeys)
        updateModeLabels()
    }

    private fun toggleSkipped() {
        val channel = focusedChannel ?: return
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                repository.setHidden(channel.sourceKey, !channel.hidden)
            }
            loadChannels(syncMessage = false, preferredKey = channel.sourceKey)
        }
    }

    private fun startSingleMove() {
        val channel = focusedChannel ?: return
        movingKeys.clear()
        movingKeys.add(channel.sourceKey)
        enterMoveMode()
    }

    private fun startMultiMove() {
        if (selectedKeys.isEmpty()) return
        movingKeys.clear()
        movingKeys.addAll(selectedKeys)
        enterMoveMode()
    }

    private fun enterMoveMode() {
        previewJob?.cancel()
        // PERF-028 eki: tasima modunda onizleme acilmaz; calisan bir akis varsa burada, mod
        // gecisinde bir kez kesilir. Odak hareketleri artık kesme yapmiyor.
        stopPreviewPlayback()
        clearMoveTargetInput()
        originalOrder = channels.toList()
        mode = Mode.MOVE
        adapter.setSelection(selectedKeys, movingKeys)
        updateModeLabels()
    }

    private fun moveBlock(offset: Int) {
        if (movingKeys.isEmpty()) return
        if (movingKeys.size == 1) {
            val movingKey = movingKeys.first()
            val currentIndex = channels.indexOfFirst { it.sourceKey == movingKey }
            if (currentIndex < 0) return
            val targetIndex = (currentIndex + offset).coerceIn(0, channels.lastIndex)
            if (targetIndex == currentIndex) return

            val movingChannel = channels.removeAt(currentIndex)
            channels.add(targetIndex, movingChannel)
            adapter.moveItem(currentIndex, targetIndex)

            focusedChannel = movingChannel
            binding.previewNumber.text = (targetIndex + 1).toString()
            binding.previewName.text = movingChannel.displayName
            binding.channelList.scrollToPosition(targetIndex)
            return
        }

        val moving = channels.filter { it.sourceKey in movingKeys }
        val firstIndex = channels.indexOfFirst { it.sourceKey in movingKeys }
        val remaining = channels.filterNot { it.sourceKey in movingKeys }
        val insertionIndex = (firstIndex + offset).coerceIn(0, remaining.size)
        val reordered = remaining.toMutableList().apply { addAll(insertionIndex, moving) }
        if (reordered.map { it.sourceKey } == channels.map { it.sourceKey }) return
        channels.clear()
        channels.addAll(reordered)
        adapter.submitList(reordered)
        adapter.setSelection(selectedKeys, movingKeys)
        val targetFirstIndex = channels.indexOfFirst { it.sourceKey in movingKeys }
        if (targetFirstIndex >= 0) {
            focusedChannel = channels[targetFirstIndex]
            binding.previewNumber.text = (targetFirstIndex + 1).toString()
            binding.previewName.text = focusedChannel?.displayName
            focusChannel(channels[targetFirstIndex].sourceKey)
        }
    }

    private fun commitMove() {
        if (moveTargetInput.isNotEmpty()) {
            commitMoveTargetInput()
            return
        }
        val order = channels.map { it.sourceKey }
        val preferredKey = focusedChannel?.sourceKey
        mode = Mode.NORMAL
        movingKeys.clear()
        adapter.setSelection(selectedKeys)
        updateModeLabels()
        binding.syncStatus.setText(R.string.order_saved)
        persistOrder(preferredKey) { repository.replaceOrder(order) }
    }

    private fun appendMoveTargetDigit(digit: Int) {
        if (moveTargetInput.length >= MAX_CHANNEL_NUMBER_DIGITS) moveTargetInput = ""
        moveTargetInput += digit
        binding.syncStatus.text = getString(R.string.move_target_preview, moveTargetInput)
        moveTargetJob?.cancel()
        moveTargetJob = lifecycleScope.launch {
            delay(MOVE_TARGET_DELAY_MS)
            commitMoveTargetInput()
        }
    }

    private fun appendNavigationDigit(digit: Int) {
        if (navigationNumberInput.length >= MAX_CHANNEL_NUMBER_DIGITS) {
            navigationNumberInput = ""
        }
        navigationNumberInput += digit
        binding.syncStatus.text = getString(
            R.string.editor_channel_number_preview,
            navigationNumberInput,
        )
        navigationNumberJob?.cancel()
        navigationNumberJob = lifecycleScope.launch {
            delay(NAVIGATION_NUMBER_DELAY_MS)
            focusEnteredChannelNumber()
        }
    }

    private fun focusEnteredChannelNumber() {
        val entered = navigationNumberInput
        navigationNumberInput = ""
        navigationNumberJob?.cancel()
        navigationNumberJob = null
        val target = channels.firstOrNull { it.displayNumber == entered }
            ?: entered.toIntOrNull()
                ?.takeIf { it in 1..channels.size }
                ?.let { channels[it - 1] }
        if (target == null) {
            binding.syncStatus.setText(R.string.channel_number_not_found)
            return
        }
        focusChannel(target.sourceKey)
        updateModeLabels()
    }

    private fun clearNavigationNumberInput() {
        navigationNumberJob?.cancel()
        navigationNumberJob = null
        navigationNumberInput = ""
    }

    private fun commitMoveTargetInput() {
        val number = moveTargetInput.toIntOrNull()
        clearMoveTargetInput()
        if (number == null || number !in 1..channels.size) {
            showError(R.string.invalid_channel_number)
            return
        }
        moveCurrentSelectionToNumber(number)
    }

    private fun moveCurrentSelectionToNumber(number: Int) {
        if (movingKeys.isEmpty()) return
        val keysToMove = movingKeys.toSet()
        val preferredKey = channels.firstOrNull { it.sourceKey in keysToMove }?.sourceKey
        val activeOrder = channels.map { it.sourceKey }
        persistOrder(preferredKey) {
            repository.moveChannelsToNumber(keysToMove, number, activeOrder)
        }
    }

    private fun showMoveTargetEditor() {
        if (movingKeys.isEmpty()) return
        val currentPosition = channels.indexOfFirst { it.sourceKey in movingKeys }
            .takeIf { it >= 0 }
            ?.plus(1)
            ?: 1
        val input = EditText(ContextThemeWrapper(this, R.style.Theme_TVApp_Dialog)).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(currentPosition.toString())
            selectAll()
        }
        AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.move_target_order)
            .setMessage(getString(R.string.selected_channel_count, movingKeys.size))
            .setView(input)
            .setPositiveButton(R.string.move) { _, _ ->
                val number = input.text.toString().toIntOrNull()
                if (number == null || number !in 1..channels.size) {
                    showError(R.string.invalid_channel_number)
                } else {
                    moveCurrentSelectionToNumber(number)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun clearMoveTargetInput() {
        moveTargetJob?.cancel()
        moveTargetJob = null
        moveTargetInput = ""
    }

    private fun cancelMode() {
        clearMoveTargetInput()
        if (mode == Mode.MOVE && originalOrder.isNotEmpty()) {
            channels.clear()
            channels.addAll(originalOrder)
            adapter.submitList(originalOrder)
        }
        selectedKeys.clear()
        movingKeys.clear()
        mode = Mode.NORMAL
        adapter.setSelection(emptySet())
        updateModeLabels()
        focusChannel(focusedChannel?.sourceKey)
    }

    private fun updateModeLabels() {
        // PERF-028: bu fonksiyon her odak hareketinde çağrılıyordu (NORMAL modda
        // onChannelFocused) ve her çağrıda ~12 metin/erişilebilirlik alanı yeniden yazılarak
        // requestLayout üretiyordu; üstelik seçim boş olsa bile IPTV seçimi için tüm kanal
        // listesi (15.000+ satır) taranıyordu. Etiketler odağa göre değişmez: yalnızca mod ya
        // da seçim değiştiğinde yazılır. updateToolHint() her çağrıda çalışmaya devam eder,
        // çünkü o hangi araç düğmesinin odaklı olduğuna bakıyor.
        val hasSelectedIptv = selectedKeys.isNotEmpty() &&
            selectedIptvKeys(channels, selectedKeys).isNotEmpty()
        val signature = ModeLabelSignature(
            mode = mode,
            selectedCount = selectedKeys.size,
            movingCount = movingKeys.size,
            hasSelectedIptv = hasSelectedIptv,
        )
        if (signature != appliedModeLabelSignature) {
            appliedModeLabelSignature = signature
            binding.modeTitle.text = when (mode) {
                Mode.NORMAL -> getString(R.string.editor_mode_normal)
                Mode.MULTI_SELECT -> getString(R.string.editor_mode_multi, selectedKeys.size)
                Mode.MOVE -> getString(R.string.editor_mode_move, movingKeys.size)
            }
            binding.greenAction.text = when (mode) {
                Mode.NORMAL -> getString(R.string.move_channel)
                Mode.MULTI_SELECT -> getString(R.string.move_selected)
                Mode.MOVE -> getString(R.string.save_order)
            }
            binding.redAction.text = when (mode) {
                Mode.NORMAL, Mode.MULTI_SELECT -> getString(R.string.skip_channel)
                Mode.MOVE -> getString(R.string.move_target_order)
            }
            binding.yellowAction.text = when (mode) {
                Mode.NORMAL -> getString(R.string.multi_select)
                Mode.MULTI_SELECT -> getString(R.string.move_selected_to_number)
                Mode.MOVE -> getString(R.string.cancel)
            }

            val blueEnabled = mode == Mode.NORMAL
            val blueAlpha = if (blueEnabled) 1.0f else 0.35f
            binding.blueAction.alpha = blueAlpha
            binding.blueActionIcon.alpha = blueAlpha
            binding.sidebarBlueButton.isEnabled = blueEnabled
            binding.sidebarBlueButton.alpha = blueAlpha

            binding.sidebarRedButton.contentDescription = binding.redAction.text
            binding.sidebarGreenButton.contentDescription = binding.greenAction.text
            binding.sidebarYellowButton.contentDescription = binding.yellowAction.text
            binding.sidebarBlueButton.contentDescription = binding.blueAction.text
            binding.sidebarRemoveButton.visibility =
                if (mode == Mode.MULTI_SELECT) View.VISIBLE else View.GONE
            binding.sidebarRemoveButton.isEnabled = hasSelectedIptv
            binding.sidebarRemoveButton.alpha = if (hasSelectedIptv) 1f else 0.35f
            binding.sidebarYellowButton.nextFocusDownId = if (mode == Mode.MULTI_SELECT) {
                R.id.sidebar_remove_button
            } else {
                R.id.sidebar_blue_button
            }
        }
        updateToolHint()
    }

    /** [updateModeLabels] çıktısını belirleyen girdiler; bunlar değişmediğinde aynı metinler
     *  yeniden yazılmaz.
     */
    private data class ModeLabelSignature(
        val mode: Mode,
        val selectedCount: Int,
        val movingCount: Int,
        val hasSelectedIptv: Boolean,
    )

    private fun updateToolHint() {
        // UI-016: satir eylemleri odak uzerinden anlatiliyordu; dokunma profilinde odak
        // olmadigi icin satir hep "OK Ozelikler" yazardi; anlatilan sey MOD'un
        // kendisidir ve dokunma jestiyle soylenir.
        if (!inputProfile.hasDpadInput) {
            binding.editorToolHint.setText(
                when (mode) {
                    Mode.NORMAL -> R.string.editor_touch_hint_normal
                    Mode.MULTI_SELECT -> R.string.editor_touch_hint_multi
                    Mode.MOVE -> R.string.editor_touch_hint_move
                },
            )
            return
        }
        val hint = when {
            binding.sidebarRemoveButton.hasFocus() -> getString(R.string.editor_remove_selected_iptv_hint)
            binding.sidebarPreviewToggle.hasFocus() -> getString(
                if (previewEnabled) R.string.editor_preview_on_hint else R.string.editor_preview_off_hint,
            )
            binding.sidebarRedButton.hasFocus() -> getString(
                if (mode == Mode.MOVE) R.string.editor_target_hint else R.string.editor_skip_hint,
            )
            binding.sidebarGreenButton.hasFocus() -> getString(
                if (mode == Mode.MOVE) R.string.editor_save_hint else R.string.editor_move_hint,
            )
            binding.sidebarYellowButton.hasFocus() -> getString(
                when (mode) {
                    Mode.NORMAL -> R.string.editor_multi_hint
                    Mode.MULTI_SELECT -> R.string.editor_target_hint
                    Mode.MOVE -> R.string.editor_cancel_hint
                },
            )
            binding.sidebarBlueButton.hasFocus() -> getString(R.string.editor_sources_hint)
            else -> getString(R.string.editor_ok_hint)
        }
        // PERF-028 eki: bu satır her odak hareketinde yazılıyordu; aynı metni yeniden yazmak
        // gereksiz requestLayout üretir. Odak araç düğmeleri arasında gezinirken metin zaten
        // değiştiği için davranış aynı kalır, liste gezinmesinde ise hiç yazılmaz.
        if (binding.editorToolHint.text != hint) {
            binding.editorToolHint.text = hint
        }
    }

    private fun confirmRemoveSelectedIptv() {
        if (mode != Mode.MULTI_SELECT || operationInProgress) return
        val keys = selectedIptvKeys(channels, selectedKeys)
        if (keys.isEmpty()) return
        AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.editor_remove_selected_iptv)
            .setMessage(getString(R.string.editor_remove_selected_iptv_confirm, keys.size))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.remove_from_channel_list) { _, _ ->
                operationInProgress = true
                previewJob?.cancel()
                channelLoadJob?.cancel()
                if (previewSourceKey in keys || previewActiveKey in keys) {
                    stopPreviewPlayback()
                }
                val preferredKey = focusedChannel?.sourceKey?.takeUnless { it in keys }
                    ?: channels.firstOrNull { it.sourceKey !in keys }?.sourceKey
                lifecycleScope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { iptvRepository.setChannelsSelected(keys, false) }
                    }
                    operationInProgress = false
                    result.onSuccess {
                        selectedKeys.removeAll(keys.toSet())
                        adapter.setSelection(selectedKeys)
                        updateModeLabels()
                        binding.syncStatus.text = getString(R.string.editor_removed_iptv, keys.size)
                        setResult(RESULT_OK)
                        loadChannels(syncMessage = false, preferredKey = preferredKey)
                    }.onFailure { error ->
                        crashReportStore.recordDebug("EDITOR_REMOVE_IPTV_FAILURE | ${error.javaClass.simpleName}")
                        binding.syncStatus.setText(R.string.editor_remove_iptv_failed)
                    }
                }
            }
            .show()
    }

    private fun showChannelProperties(channel: LiveChannel) {
        val actions = arrayOf(
            getString(if (channel.favorite) R.string.remove_favorite else R.string.add_favorite),
            getString(R.string.change_channel_number),
            getString(R.string.change_channel_name),
            getString(
                if (parentalControlStore.isLocked(channel.sourceKey)) {
                    R.string.unlock_channel
                } else {
                    R.string.lock_channel
                },
            ),
        )
        AlertDialog.Builder(this)
            .setTitle(channel.displayName)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> updateChannel(channel.sourceKey) {
                        repository.setFavorite(channel.sourceKey, !channel.favorite)
                    }
                    1 -> showNumberEditor(channel)
                    2 -> showNameEditor(channel)
                    3 -> toggleChannelLock(channel)
                }
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun toggleChannelLock(channel: LiveChannel) {
        if (parentalControlStore.isLocked(channel.sourceKey)) {
            ParentalPinDialog.verify(this, getString(R.string.unlock_channel)) {
                setChannelLocked(channel, false)
            }
            return
        }
        if (parentalControlStore.hasPin()) {
            setChannelLocked(channel, true)
        } else {
            ParentalPinDialog.create(this) { setChannelLocked(channel, true) }
        }
    }

    private fun setChannelLocked(channel: LiveChannel, locked: Boolean) {
        parentalControlStore.setLocked(channel.sourceKey, locked)
        if (locked && focusedChannel?.sourceKey == channel.sourceKey) {
            stopPreviewPlayback()
        }
        binding.syncStatus.text = getString(
            if (locked) {
                R.string.lock_channel
            } else {
                R.string.unlock_channel
            },
        )
        adapter.notifyChannelStateChanged(channel.sourceKey)
        setResult(RESULT_OK)
    }

    private fun showNumberEditor(channel: LiveChannel) {
        val input = EditText(ContextThemeWrapper(this, R.style.Theme_TVApp_Dialog)).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(channel.displayNumber)
            selectAll()
        }
        AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.move_to_channel_number)
            .setView(input)
            .setPositiveButton(R.string.save) { _, _ ->
                val number = input.text.toString().toIntOrNull()
                when {
                    number == null || number !in 1..channels.size -> {
                        showError(R.string.invalid_channel_number)
                    }
                    else -> updateChannel(channel.sourceKey) {
                        repository.moveChannelsToNumber(
                            setOf(channel.sourceKey),
                            number,
                            channels.map { it.sourceKey },
                        )
                    }
                }
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun showMultiNumberEditor() {
        if (selectedKeys.isEmpty()) {
            cancelMode()
            return
        }
        val firstSelectedKey = channels.firstOrNull { it.sourceKey in selectedKeys }?.sourceKey
        val input = EditText(ContextThemeWrapper(this, R.style.Theme_TVApp_Dialog)).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText("1")
            selectAll()
        }
        AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.target_start_number)
            .setMessage(getString(R.string.selected_channel_count, selectedKeys.size))
            .setView(input)
            .setPositiveButton(R.string.move) { _, _ ->
                val number = input.text.toString().toIntOrNull()
                if (number == null || number !in 1..channels.size) {
                    showError(R.string.invalid_channel_number)
                } else {
                    val keysToMove = selectedKeys.toSet()
                    val activeOrder = channels.map { it.sourceKey }
                    persistOrder(firstSelectedKey) {
                        repository.moveChannelsToNumber(keysToMove, number, activeOrder)
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showNameEditor(channel: LiveChannel) {
        val input = EditText(ContextThemeWrapper(this, R.style.Theme_TVApp_Dialog)).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            setText(channel.displayName)
            selectAll()
        }
        AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.change_channel_name)
            .setView(input)
            .setPositiveButton(R.string.save) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isBlank()) showError(R.string.invalid_channel_name)
                else updateChannel(channel.sourceKey) {
                    repository.setCustomName(channel.sourceKey, name)
                }
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun updateChannel(sourceKey: String, action: suspend () -> Unit) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { action() } }
            result.onSuccess {
                loadChannels(syncMessage = false, preferredKey = sourceKey)
            }.onFailure { error ->
                binding.syncStatus.text = error.message ?: error.javaClass.simpleName
                AlertDialog.Builder(this@ChannelEditorActivity)
                    .setMessage(error.message ?: error.javaClass.simpleName)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        }
    }

    private fun persistOrder(preferredKey: String?, action: suspend () -> Unit) {
        if (operationInProgress) return
        crashReportStore.recordDebug(
            "ORDER_PERSIST_START | mode=$mode, moving=${movingKeys.size}, preferred=$preferredKey",
        )
        operationInProgress = true
        clearMoveTargetInput()
        previewJob?.cancel()
        binding.channelList.isEnabled = false
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { action() } }
            operationInProgress = false
            binding.channelList.isEnabled = true
            result.onSuccess {
                crashReportStore.recordDebug("ORDER_PERSIST_SUCCESS")
                selectedKeys.clear()
                movingKeys.clear()
                mode = Mode.NORMAL
                adapter.setSelection(emptySet())
                updateModeLabels()
                binding.syncStatus.setText(R.string.order_saved)
                loadChannels(syncMessage = false, preferredKey = preferredKey)
            }.onFailure { error ->
                crashReportStore.recordDebug(
                    "ORDER_PERSIST_FAILURE | ${error.javaClass.name}: ${error.message}",
                )
                binding.syncStatus.text = error.message ?: error.javaClass.simpleName
                AlertDialog.Builder(this@ChannelEditorActivity)
                    .setTitle(R.string.channel_move_failed)
                    .setMessage(error.message ?: error.javaClass.simpleName)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        }
    }

    private fun showError(message: Int) {
        AlertDialog.Builder(this).setMessage(message)
            .setPositiveButton(android.R.string.ok, null).show()
    }

    private fun showSourceManagement() {
        val experienceMode = resolveExperienceMode(
            DeviceCapabilitiesSession.get(this),
            mobileUiEnabled = BuildConfig.MOBILE_UI_ENABLED,
            override = ExperienceModePreferencesStore(this).load(),
        )
        val actions = buildList<Pair<String, () -> Unit>> {
            if (experienceMode == ExperienceMode.HYBRID_TV) {
                add(getString(R.string.sync_tif) to ::uyduTaramaFarkiylaYenile)
                repository.tunerSetupIntent()?.let { setupIntent ->
                    add(
                        getString(R.string.open_tuner_setup_tkgs) to {
                            oncekiUyduKanallari = channels.filter { it.source == LiveChannel.Source.TIF }
                            runCatching { openTunerSetupLauncher.launch(setupIntent) }
                                .onFailure { error ->
                                    binding.syncStatus.text = error.message ?: error.javaClass.simpleName
                                }
                        },
                    )
                }
                add(getString(R.string.tkgs_menu_title) to ::tkgsMenusuGoster)
                add(getString(R.string.channel_sources) to ::showChannelSources)
            }
            add(getString(R.string.iptv_sources_title) to ::openIptvSources)
            add(
                getString(R.string.xmltv_alternative_epg) to {
                    startActivity(Intent(this@ChannelEditorActivity, XmlTvSourcesActivity::class.java))
                },
            )
            add(getString(R.string.export_backup) to { createBackupFile.launch(defaultBackupFileName()) })
            add(
                getString(R.string.import_backup) to {
                    openBackupFile.launch(arrayOf("application/json", "text/plain"))
                },
            )
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.source_management)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun uyduTaramaFarkiylaYenile() {
        val bazAlinanOnceki = oncekiUyduKanallari.ifEmpty {
            channels.filter { it.source == LiveChannel.Source.TIF }
        }
        oncekiUyduKanallari = emptyList()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                repository.channels(includeHidden = true, refreshSources = true)
            }
            result.onSuccess { yeniListe ->
                val fark = com.tvapp.livetv.data.TifTaramaFarki.tifTaramaFarkiHesapla(
                    onceki = bazAlinanOnceki,
                    sonraki = yeniListe,
                )
                setResult(RESULT_OK)
                loadChannels(syncMessage = false)
                if (fark.degisiklikVarMi) {
                    val ozet = getString(
                        R.string.tif_scan_diff_summary,
                        fark.eklenenler.size,
                        fark.kaldirilanlar.size,
                    )
                    binding.syncStatus.text = ozet
                    val eklenenOnizleme = fark.eklenenler.take(10).joinToString("\n") { "+ ${it.displayName}" }
                    val kaldirilanOnizleme = fark.kaldirilanlar.take(5).joinToString("\n") { "- ${it.displayName}" }
                    val detay = listOf(ozet, eklenenOnizleme, kaldirilanOnizleme)
                        .filter(String::isNotBlank)
                        .joinToString("\n\n")
                    AlertDialog.Builder(this@ChannelEditorActivity, R.style.Theme_TVApp_Dialog)
                        .setTitle(R.string.tif_scan_diff_title)
                        .setMessage(detay)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                } else {
                    binding.syncStatus.setText(R.string.tif_scan_no_changes)
                }
            }.onFailure { error ->
                binding.syncStatus.text = error.message ?: error.javaClass.simpleName
            }
        }
    }

    private fun tkgsMenusuGoster() {
        val secenekler = arrayOf(
            getString(R.string.tkgs_assign_categories_preserve_order),
            getString(R.string.tkgs_apply_initial_order),
        )
        AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.tkgs_menu_title)
            .setItems(secenekler) { _, secim ->
                when (secim) {
                    0 -> tkgsKategorileriniUygula()
                    1 -> AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
                        .setTitle(R.string.tkgs_apply_initial_order)
                        .setMessage(R.string.tkgs_apply_initial_order_confirm)
                        .setPositiveButton(R.string.continue_action) { _, _ -> tkgsIlkKurulumSirasiUygula() }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                }
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun tkgsKategorileriniUygula() {
        if (operationInProgress) return
        operationInProgress = true
        lifecycleScope.launch {
            val sonuc = withContext(Dispatchers.IO) { runCatching { repository.tkgsKategorileriniAta() } }
            operationInProgress = false
            sonuc.onSuccess { adet ->
                binding.syncStatus.text = getString(R.string.tkgs_categories_applied, adet)
                setResult(RESULT_OK)
                loadChannels(syncMessage = false)
            }.onFailure { error ->
                binding.syncStatus.text = error.message ?: error.javaClass.simpleName
            }
        }
    }

    private fun tkgsIlkKurulumSirasiUygula() {
        if (operationInProgress) return
        operationInProgress = true
        lifecycleScope.launch {
            val sonuc = withContext(Dispatchers.IO) { runCatching { repository.tkgsIlkKurulumSirasiUygula() } }
            operationInProgress = false
            sonuc.onSuccess { adet ->
                binding.syncStatus.text = getString(R.string.tkgs_initial_order_applied, adet)
                setResult(RESULT_OK)
                loadChannels(syncMessage = false)
            }.onFailure { error ->
                binding.syncStatus.text = error.message ?: error.javaClass.simpleName
            }
        }
    }

    private fun openIptvSources() {
        if (IptvEntitlementManager(this).snapshot().accessGranted) {
            editIptvSources.launch(Intent(this, IptvSourcesActivity::class.java))
        } else {
            IptvAccessDialogs.requireAccess(this, ::openIptvSources)
        }
    }

    private fun showXmlTvManagement() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = getString(R.string.xmltv_url_hint)
            setSingleLine()
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_secondary))
            setBackgroundResource(R.drawable.bg_focusable)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        fun action(text: Int) = android.widget.TextView(this).apply {
            setText(text)
            setTextColor(getColor(R.color.text_primary))
            textSize = 16f
            gravity = android.view.Gravity.CENTER_VERTICAL
            isFocusable = true
            isClickable = true
            setBackgroundResource(R.drawable.bg_focusable)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val fileAction = action(R.string.xmltv_from_file)
        val savedAction = action(R.string.xmltv_saved_sources)
        val matchAction = action(R.string.xmltv_match_editor)
        val clearAction = action(R.string.xmltv_clear)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(android.widget.TextView(this@ChannelEditorActivity).apply {
                text = xmlTvRepository.sourceLabel() ?: getString(R.string.xmltv_not_configured)
                setTextColor(getColor(R.color.text_secondary))
                setPadding(0, 0, 0, dp(12))
            })
            addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            listOf(fileAction, savedAction, matchAction, clearAction).forEach { view ->
                addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply {
                    topMargin = dp(8)
                })
            }
        }
        val dialog = AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.xmltv_alternative_epg)
            .setView(container)
            .setPositiveButton(R.string.xmltv_add_url, null)
            .setNegativeButton(R.string.close, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val url = input.text.toString().trim()
                val scheme = runCatching { android.net.Uri.parse(url).scheme?.lowercase() }.getOrNull()
                if (scheme == "http" || scheme == "https") {
                    dialog.dismiss()
                    importXmlTv { xmlTvRepository.importUrl(url) }
                } else {
                    input.error = getString(R.string.xmltv_url_invalid)
                    input.requestFocus()
                }
            }
            fileAction.setOnClickListener {
                dialog.dismiss()
                openXmlTvFile.launch(arrayOf("application/xml", "text/xml", "*/*"))
            }
            savedAction.setOnClickListener {
                dialog.dismiss()
                showXmlTvSavedSources()
            }
            matchAction.setOnClickListener {
                dialog.dismiss()
                startActivity(Intent(this, XmlTvEpgEditorActivity::class.java))
            }
            clearAction.setOnClickListener {
                dialog.dismiss()
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { xmlTvRepository.clear() }
                    binding.syncStatus.setText(R.string.xmltv_cleared)
                }
            }
            input.requestFocus()
        }
        dialog.show()
    }

    private fun showXmlTvUrlEditor() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = getString(R.string.xmltv_url_hint)
            setSingleLine()
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_secondary))
            setBackgroundResource(R.drawable.bg_focusable)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val container = LinearLayout(this).apply {
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
        }
        val dialog = AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.xmltv_from_url)
            .setView(container)
            .setPositiveButton(R.string.update, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val url = input.text.toString().trim()
                val scheme = runCatching { android.net.Uri.parse(url).scheme?.lowercase() }.getOrNull()
                if (scheme == "http" || scheme == "https") {
                    dialog.dismiss()
                    importXmlTv { xmlTvRepository.importUrl(url) }
                } else {
                    input.error = getString(R.string.xmltv_url_invalid)
                    input.requestFocus()
                }
            }
            input.requestFocus()
        }
        dialog.show()
    }

    private fun showXmlTvSavedSources() {
        lifecycleScope.launch {
            val summaries = withContext(Dispatchers.IO) { xmlTvRepository.sourceSummaries() }
            if (summaries.isEmpty()) {
                binding.syncStatus.setText(R.string.xmltv_not_configured)
                return@launch
            }
            val labels = summaries.map { summary ->
                val source = summary.source
                getString(
                    R.string.xmltv_source_row_detailed,
                    source.name,
                    if (source.kind == XmlTvRepository.KIND_URL) getString(R.string.xmltv_source_url)
                    else getString(R.string.xmltv_source_file),
                    summary.channelCount,
                    summary.programCount,
                )
            }.toTypedArray()
            AlertDialog.Builder(this@ChannelEditorActivity, R.style.Theme_TVApp_Dialog)
                .setTitle(R.string.xmltv_saved_sources)
                .setItems(labels) { _, index -> showXmlTvSourceActions(summaries[index].source) }
                .setNegativeButton(R.string.close, null)
                .show()
        }
    }

    private fun showXmlTvSourceActions(source: com.tvapp.livetv.data.local.XmlTvSourceEntity) {
        val actions = if (source.kind == XmlTvRepository.KIND_URL) {
            arrayOf(getString(R.string.update), getString(R.string.delete))
        } else arrayOf(getString(R.string.delete))
        AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(source.name)
            .setMessage(source.location)
            .setItems(actions) { _, index ->
                if (source.kind == XmlTvRepository.KIND_URL && index == 0) {
                    importXmlTv { xmlTvRepository.refreshSource(source) }
                } else {
                    lifecycleScope.launch {
                        withContext(Dispatchers.IO) { xmlTvRepository.deleteSource(source.id) }
                        binding.syncStatus.setText(R.string.xmltv_source_deleted)
                    }
                }
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun importXmlTv(action: () -> Int) {
        operationInProgress = true
        binding.syncStatus.setText(R.string.xmltv_importing)
        lifecycleScope.launch {
            runCatching { withContext(Dispatchers.IO) { action() } }
                .onSuccess { count -> binding.syncStatus.text = getString(R.string.xmltv_import_complete, count) }
                .onFailure(::showBackupError)
            operationInProgress = false
        }
    }

    private fun defaultBackupFileName(): String {
        val timestamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        return "TVApp-backup-$timestamp.json"
    }

    private fun exportBackup(uri: android.net.Uri) {
        operationInProgress = true
        binding.syncStatus.text = getString(R.string.backup_exporting)
        lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    backupRepository.exportTo(uri, defaultBackupFileName())
                }
            }.onSuccess { result ->
                binding.syncStatus.text = if (result.fallbackLocation == null) {
                    getString(
                        R.string.backup_export_complete,
                        result.summary.channelCount,
                        result.summary.iptvSourceCount,
                    )
                } else {
                    getString(
                        R.string.backup_export_complete_fallback,
                        result.summary.channelCount,
                        result.summary.iptvSourceCount,
                        result.fallbackLocation,
                    )
                }
            }.onFailure { error ->
                binding.syncStatus.text = error.message ?: error.javaClass.simpleName
                showBackupError(error)
            }
            operationInProgress = false
        }
    }

    private fun confirmImportBackup(uri: android.net.Uri) {
        AlertDialog.Builder(this)
            .setTitle(R.string.import_backup)
            .setMessage(R.string.import_backup_confirm)
            .setPositiveButton(R.string.import_action) { _, _ -> importBackup(uri) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun importBackup(uri: android.net.Uri) {
        operationInProgress = true
        binding.syncStatus.text = getString(R.string.backup_importing)
        lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) { backupRepository.importFrom(uri) }
            }.onSuccess { summary ->
                binding.syncStatus.text = getString(
                    R.string.backup_import_complete,
                    summary.channelCount,
                    summary.iptvSourceCount,
                )
                setResult(RESULT_OK)
                loadChannels(syncMessage = false)
            }.onFailure { error ->
                binding.syncStatus.text = error.message ?: error.javaClass.simpleName
                showBackupError(error)
            }
            operationInProgress = false
        }
    }

    private fun showBackupError(error: Throwable) {
        crashReportStore.recordDebug(
            "BACKUP_FAILURE | ${error.javaClass.name}: ${error.message}",
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.backup_failed)
            .setMessage(error.message ?: error.javaClass.simpleName)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun showChannelSources() {
        val inputs = TifRepository(this).tunerInputs()
        if (inputs.isEmpty()) {
            showError(R.string.no_tuner_sources)
            return
        }
        val store = ChannelSourceFilterStore(this)
        val availableIds = inputs.mapTo(linkedSetOf()) { it.id }
        val enabledIds = store.enabledInputIds(availableIds).toMutableSet()
        val labels = inputs.map { input ->
            val label = input.loadLabel(this).toString().ifBlank { input.id }
            "$label\n${input.id.substringAfterLast('/')}"
        }.toTypedArray()
        val checked = inputs.map { it.id in enabledIds }.toBooleanArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.channel_sources)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                if (isChecked) enabledIds.add(inputs[which].id)
                else enabledIds.remove(inputs[which].id)
            }
            .setPositiveButton(R.string.save) { _, _ ->
                store.save(enabledIds)
                setResult(RESULT_OK)
                loadChannels(syncMessage = true)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * PERF-028 eki: kumanda gecikmesi olculmeden duzeltilmez. Bu sarmalayici iki sayiyi
     * hata gunlugune yazar:
     * - `queueDelayMs`: olayin arayuz kuyrugunda bekleme suresi; tuş gelmeden once ana is
     *   parcasinin ne kadar mesgul oldugunu gosterir (gezinmede "takilma" iste budur).
     * - `handleMs`: bu tuşun editörde toplam maliyeti; `traceMs` tercih/iz yaziminin maliyeti.
     * Olcum iki tuş arasindaki durum degisikliklerini de kapsar, cunku tuş islenene kadar olan
     * sure kuyruk gecikmesine yazilir.
     */
    override fun dispatchKeyEvent(rawEvent: KeyEvent): Boolean {
        val startedAt = SystemClock.uptimeMillis()
        val queueDelayMs = (startedAt - rawEvent.eventTime).coerceAtLeast(0L)
        lastKeyTraceMs = 0L
        val handled = handleEditorKeyEvent(rawEvent)
        if (rawEvent.action == KeyEvent.ACTION_DOWN) {
            crashReportStore.recordDebug(
                "EDITOR_KEY_TRACE | key=${KeyEvent.keyCodeToString(rawEvent.keyCode)} " +
                    "repeat=${rawEvent.repeatCount} queueDelayMs=$queueDelayMs " +
                    "handleMs=${SystemClock.uptimeMillis() - startedAt} traceMs=$lastKeyTraceMs",
            )
        }
        return handled
    }

    private fun handleEditorKeyEvent(rawEvent: KeyEvent): Boolean {
        val event = rawEvent.asTvRemoteEvent()
        if (operationInProgress) return true
        val editorColor = editorColorFor(event.keyCode)
        val handlesMoveDirection = mode == Mode.MOVE &&
            event.keyCode in setOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)
        val handlesMoveConfirm = mode == Mode.MOVE && event.keyCode in setOf(
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
        )
        val handlesPage = event.keyCode in setOf(
            KeyEvent.KEYCODE_CHANNEL_UP,
            KeyEvent.KEYCODE_CHANNEL_DOWN,
            KeyEvent.KEYCODE_PAGE_UP,
            KeyEvent.KEYCODE_PAGE_DOWN,
        )
        val handlesBack = event.keyCode == KeyEvent.KEYCODE_BACK
        val handlesEpg = event.keyCode == KeyEvent.KEYCODE_GUIDE
        val digit = digitForKeyCode(event.keyCode)

        // Vendor TV firmware may attach system actions to the key-up phase of color keys.
        // Consume the complete press once the editor owns that remote key.
        if (event.action != KeyEvent.ACTION_DOWN) {
            return if (
                editorColor != null || handlesMoveDirection || handlesPage || handlesBack ||
                handlesMoveConfirm || handlesEpg || digit != null
            ) {
                true
            } else {
                super.dispatchKeyEvent(event)
            }
        }
        if (event.repeatCount > 0 && !handlesMoveDirection) {
            return if (editorColor != null || handlesBack || handlesMoveConfirm || handlesEpg || digit != null) {
                true
            } else {
                super.dispatchKeyEvent(event)
            }
        }

        val traceStartedAt = SystemClock.uptimeMillis()
        crashReportStore.recordEditorEvent(
            "keyCode=${event.keyCode}, keyName=${KeyEvent.keyCodeToString(event.keyCode)}, " +
                "scanCode=${event.scanCode}, deviceId=${event.deviceId}, source=${event.source}, " +
                "mode=$mode, focused=${focusedChannel?.sourceKey}, selected=${selectedKeys.size}",
            // PERF-028 eki: ok tuslari icin tercih yazimi yok; commit() arayuz is parcasinda
            // senkron disk yazimi ve her tuş basiminda bedeli ödeniyordu.
            persistToPreferences = EditorKeyTrace.persistsToPreferences(event.keyCode),
        )
        lastKeyTraceMs = SystemClock.uptimeMillis() - traceStartedAt

        if (editorColor != null || handlesBack) clearNavigationNumberInput()

        when (editorColor) {
            null -> if (digit != null) {
                if (mode == Mode.MOVE) appendMoveTargetDigit(digit)
                else appendNavigationDigit(digit)
            } else when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> if (mode == Mode.MOVE) moveBlock(-1)
                    else if (!wrapEditorList(-1)) return super.dispatchKeyEvent(event)
                KeyEvent.KEYCODE_DPAD_DOWN -> if (mode == Mode.MOVE) moveBlock(1)
                    else if (!wrapEditorList(1)) return super.dispatchKeyEvent(event)
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (mode == Mode.MOVE) {
                    commitMove()
                } else {
                    return super.dispatchKeyEvent(event)
                }
                KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> pageChannels(-1)
                KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> pageChannels(1)
                KeyEvent.KEYCODE_GUIDE -> if (mode == Mode.NORMAL) {
                    startActivity(Intent(this, XmlTvEpgEditorActivity::class.java))
                }
                KeyEvent.KEYCODE_BACK -> if (mode == Mode.NORMAL) {
                    crashReportStore.recordEditorExit(
                        "BACK received in NORMAL mode; keyCode=${event.keyCode}, " +
                            "scanCode=${event.scanCode}, deviceId=${event.deviceId}, " +
                            "source=${event.source}, repeat=${event.repeatCount}",
                    )
                    finishWithFocusedChannel()
                } else {
                    cancelMode()
                }
                else -> return super.dispatchKeyEvent(event)
            }
            else -> handleEditorColor(editorColor)
        }
        return true
    }

    private fun wrapEditorList(direction: Int): Boolean {
        if (!binding.channelList.hasFocus() || channels.isEmpty()) return false
        val currentIndex = channels.indexOfFirst { it.sourceKey == focusedChannel?.sourceKey }
        val targetIndex = when {
            direction < 0 && currentIndex == 0 -> channels.lastIndex
            direction > 0 && currentIndex == channels.lastIndex -> 0
            else -> return false
        }
        focusChannel(channels[targetIndex].sourceKey)
        return true
    }

    private fun finishWithFocusedChannel() {
        setResult(
            RESULT_OK,
            Intent().putExtra(EXTRA_SELECTED_SOURCE_KEY, focusedChannel?.sourceKey),
        )
        finish()
    }

    private fun editorColorFor(keyCode: Int): EditorColor? = when (keyCode) {
        KeyEvent.KEYCODE_PROG_RED, KeyEvent.KEYCODE_F1 -> EditorColor.RED
        KeyEvent.KEYCODE_PROG_GREEN, KeyEvent.KEYCODE_F2 -> EditorColor.GREEN
        KeyEvent.KEYCODE_PROG_YELLOW, KeyEvent.KEYCODE_F3 -> EditorColor.YELLOW
        KeyEvent.KEYCODE_PROG_BLUE, KeyEvent.KEYCODE_F4 -> EditorColor.BLUE
        else -> null
    }

    private fun digitForKeyCode(keyCode: Int): Int? = when (keyCode) {
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> keyCode - KeyEvent.KEYCODE_0
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 ->
            keyCode - KeyEvent.KEYCODE_NUMPAD_0
        else -> null
    }

    override fun onStart() {
        super.onStart()
        if (!::iptvPreview.isInitialized) return
        // PERF-028: ekran görünür değilken önizleme kesilmiyordu (bırakma yalnız onDestroy
        // içindeydi). Görünür olunca odaklanan kanal için önizleme yeniden planlanır; taşıma
        // modunda ve kilitli kanalda önizleme açılmaz.
        val channel = focusedChannel ?: return
        if (!previewEnabled) return
        if (mode == Mode.MOVE || parentalControlStore.isLocked(channel.sourceKey)) return
        schedulePreview(channel)
    }

    override fun onStop() {
        super.onStop()
        // PERF-028: editör arka plana geçtiğinde (kaynak ekranı, sistem ayarları, ekran
        // kapanması) önizleme akışı indirmeye ve bekçiyi çalıştırmaya devam ediyordu.
        if (::iptvPreview.isInitialized) stopPreviewPlayback()
    }

    override fun onDestroy() {
        if (::crashReportStore.isInitialized) {
            crashReportStore.recordDebug(
                "EDITOR_DESTROY | finishing=$isFinishing, " +
                    "config=$isChangingConfigurations, mode=$mode",
            )
        }
        if (isChangingConfigurations && ::crashReportStore.isInitialized) {
            crashReportStore.recordRecreation(
                "onDestroy reported isChangingConfigurations=true; mode=$mode, " +
                    "focused=${focusedChannel?.sourceKey}",
            )
        }
        previewJob?.cancel()
        channelLoadJob?.cancel()
        moveTargetJob?.cancel()
        navigationNumberJob?.cancel()
        binding.previewTv.reset()
        iptvPreview.release()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_FOCUSED_SOURCE_KEY, focusedChannel?.sourceKey)
        outState.putString(STATE_MODE, mode.name)
        outState.putStringArrayList(STATE_SELECTED_KEYS, ArrayList(selectedKeys))
        super.onSaveInstanceState(outState)
    }

    companion object {
        const val EXTRA_CURRENT_SOURCE_KEY = "com.tvapp.livetv.extra.CURRENT_SOURCE_KEY"
        const val EXTRA_SELECTED_SOURCE_KEY = "com.tvapp.livetv.extra.SELECTED_SOURCE_KEY"
        // PERF-028: tek bir TIF ayarlamasi (uydu/DVB kilidi) 1-2 sn surebilir ve kanalda
    // gezinen kullanici her durusta tam bu bedeli oderdi. 450 ms yerine 900 ms'de
    // durunca acilir; gezinirken hic tetiklenmez. IPTVSecimActivity ile ayni tavan.
    private const val PREVIEW_DELAY_MS = 900L
        private const val MOVE_TARGET_DELAY_MS = 1_200L
        private const val NAVIGATION_NUMBER_DELAY_MS = 900L
        private const val MAX_CHANNEL_NUMBER_DIGITS = 4
        private const val STATE_FOCUSED_SOURCE_KEY = "editor-focused-source-key"
        private const val STATE_MODE = "editor-mode"
        private const val STATE_SELECTED_KEYS = "editor-selected-keys"
    }

    private enum class EditorColor { RED, GREEN, YELLOW, BLUE }
}

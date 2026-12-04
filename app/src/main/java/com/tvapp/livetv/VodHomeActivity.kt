package com.tvapp.livetv

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tvapp.livetv.data.IptvRepository
import com.tvapp.livetv.data.IptvSourceSummary
import com.tvapp.livetv.data.VodFilter
import com.tvapp.livetv.data.VodRepository
import com.tvapp.livetv.data.local.TVAppDatabase
import com.tvapp.livetv.data.local.VodCatalogItem
import com.tvapp.livetv.data.local.VodMetadataEntity
import com.tvapp.livetv.data.local.VodTmdbEntity
import com.tvapp.livetv.databinding.ActivityVodHomeBinding
import com.tvapp.livetv.diagnostics.CrashReportStore
import com.tvapp.livetv.playback.IptvResumeStore
import com.tvapp.livetv.playback.PlaybackHistoryStore
import com.tvapp.livetv.platform.AppShell
import com.tvapp.livetv.settings.DisplayPreferencesStore
import com.tvapp.livetv.vod.TmdbApiClient
import com.tvapp.livetv.vod.VodCardMetrics
import com.tvapp.livetv.vod.VodCategoryAdapter
import com.tvapp.livetv.vod.VodCategoryItem
import com.tvapp.livetv.vod.VodDisplayItem
import com.tvapp.livetv.vod.VodLayoutRules
import com.tvapp.livetv.vod.VodPosterAdapter
import com.tvapp.livetv.vod.VodTitleCleaner
import com.tvapp.livetv.vod.VodUiSupport
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Modern Grid Discovery VOD Home Screen.
 * Left panel: Source/playlist combo picker, Return to Live TV, Sort order, Categories.
 * Right panel: Continue Watching horizontal rail, 5-column paginated poster grid.
 */
class VodHomeActivity : TvRemoteActivity() {
    private lateinit var binding: ActivityVodHomeBinding
    private lateinit var repository: VodRepository
    private lateinit var iptv: IptvRepository
    private lateinit var debugLog: CrashReportStore
    private lateinit var history: PlaybackHistoryStore
    private lateinit var resumeStore: IptvResumeStore
    private lateinit var database: TVAppDatabase

    private lateinit var continueAdapter: VodPosterAdapter
    private lateinit var gridAdapter: VodPosterAdapter
    private lateinit var gridCategoryAdapter: VodCategoryAdapter
    private lateinit var gridLayoutManager: GridLayoutManager

    /** Son uygulanan geometri; aynı değer için tekrar View'a dokunulmaz (`UI-006`). */
    private var appliedGeometry: VodLayoutRules.VodGeometry? = null
    private var geometryPassPending = false

    private var gridCurrentPage = 0
    private var gridIsLoading = false
    private var gridHasMore = true
    private var gridLoadFailed = false
    private var gridOrder = "SOURCE"
    private var gridSection = "ALL"
    private var gridCategory: String? = null
    private var gridQuery: String = ""
    private var gridJob: Job? = null
    private val gridItems = mutableListOf<VodDisplayItem>()

    private val preferences by lazy { getSharedPreferences("vod-library", MODE_PRIVATE) }
    private var sources: List<IptvSourceSummary> = emptyList()
    private var sourceId = -1L

    private var lastPlayedSourceKey: String? = null
    private var lastFocusedGridPosition: Int = 0

    private var tmdbJob: Job? = null
    private val clockHandler = Handler(Looper.getMainLooper())
    private val clockRunnable = object : Runnable {
        override fun run() {
            updateClock()
            clockHandler.postDelayed(this, 10000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
        )
        binding = ActivityVodHomeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = VodRepository(this)
        iptv = IptvRepository(this)
        debugLog = CrashReportStore(this)
        history = PlaybackHistoryStore(this, "vod-playback-history")
        resumeStore = IptvResumeStore(this)
        database = TVAppDatabase.getInstance(this)
        val intentSourceId = intent.getLongExtra("source", -1L)
        sourceId = if (intentSourceId > 0L) intentSourceId else preferences.getLong("source", -1L)
        gridCategory = preferences.getString("category", null)
        gridOrder = preferences.getString("order", "SOURCE") ?: "SOURCE"

        setupRecyclerViews()
        setupClickListeners()
        setupResponsiveGeometry()
        updateClock()
        loadSourcesAndInitialData()
    }

    override fun onResume() {
        super.onResume()
        val palet = DisplayPreferencesStore(this).load().colorPalette
        gridAdapter.applyColorPalette(palet)
        continueAdapter.applyColorPalette(palet)
        clockHandler.post(clockRunnable)
        loadContinueWatching(shouldFocus = true)
    }

    override fun onPause() {
        super.onPause()
        clockHandler.removeCallbacks(clockRunnable)
    }

    private fun updateClock() {
        val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
        binding.vodClock.text = timeFormat.format(Date())
    }

    private fun setupRecyclerViews() {
        // Devam Et (İzlemeye Devam Et) Rayı
        continueAdapter = VodPosterAdapter(
            onItemClick = { displayItem -> onVodItemClicked(displayItem) },
            onItemFocused = { _, _ -> /* Odak animasyonu adapter içinde */ },
            onItemLongClick = { displayItem ->
                showContinueContextMenu(displayItem)
                true
            },
        )
        binding.vodRecyclerContinue.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        binding.vodRecyclerContinue.adapter = continueAdapter

        // Grid Afiş Adaptörü (Sütun sayısı ölçüye göre: en çok 5)
        gridAdapter = VodPosterAdapter(
            onItemClick = { displayItem -> onVodItemClicked(displayItem) },
            onItemFocused = { _, pos ->
                if (pos != RecyclerView.NO_POSITION) lastFocusedGridPosition = pos
            },
            onItemLongClick = { displayItem ->
                showPosterContextMenu(displayItem)
                true
            },
        )
        gridLayoutManager = GridLayoutManager(this, VodLayoutRules.MAX_GRID_SPAN)
        binding.vodRecyclerGrid.layoutManager = gridLayoutManager
        binding.vodRecyclerGrid.adapter = gridAdapter

        // Sonsuz kaydırma (Pagination)
        binding.vodRecyclerGrid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                super.onScrolled(recyclerView, dx, dy)
                if (dy > 0) {
                    val visibleItemCount = gridLayoutManager.childCount
                    val totalItemCount = gridLayoutManager.itemCount
                    val firstVisibleItemPosition = gridLayoutManager.findFirstVisibleItemPosition()

                    if (!gridIsLoading && gridHasMore) {
                        if ((visibleItemCount + firstVisibleItemPosition) >= totalItemCount - 8) {
                            loadNextGridPage()
                        }
                    }
                }
            }
        })

        // Sol Panel - Kategoriler
        gridCategoryAdapter = VodCategoryAdapter { catItem ->
            val allCatsLabel = getString(R.string.vod_all_categories)
            gridCategory = if (catItem.name == allCatsLabel || gridCategory == catItem.name) {
                null
            } else {
                catItem.name
            }
            preferences.edit().putString("category", gridCategory).apply()
            gridCategoryAdapter.setSelectedCategory(gridCategory ?: allCatsLabel)
            lastFocusedGridPosition = 0
            reloadGridData()
        }
        binding.vodGridRecyclerCategories.layoutManager = LinearLayoutManager(this)
        binding.vodGridRecyclerCategories.adapter = gridCategoryAdapter
    }

    /**
     * Ölçüye bağlı geometri (`UI-006`).
     *
     * `VodHomeActivity` manifestte landscape'e sabittir ve telefon ile aynı düzeni
     * kullanır; telefonda gövde yüksekliği ~260-360dp'ye iner. Sabit 175dp'lik Devam Et
     * rayı ve zorla 5 sütunlu ızgara bu alanda afiş ızgarasını kırpıyordu (liste yarım
     * ya da hiç görünmüyordu). Karar saf kuralla verilir, burada yalnız View'lara
     * uygulanır; TV/tablet ölçülerinde (gövde >= 380dp) hiçbir değer değişmez.
     */
    private fun setupResponsiveGeometry() {
        binding.root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> requestResponsiveGeometry() }
        requestResponsiveGeometry()
    }

    /** Bir sonraki geçişe kadar istekler tek seferde birleştirilir (yarış/tekrar yok). */
    private fun requestResponsiveGeometry() {
        if (geometryPassPending) return
        geometryPassPending = true
        binding.root.post {
            geometryPassPending = false
            applyResponsiveGeometry()
        }
    }

    private fun applyResponsiveGeometry() {
        if (isFinishing || isDestroyed) return
        val geometry = VodLayoutRules.geometry(binding.vodBody.height.toDp())
        if (geometry != appliedGeometry) {
            appliedGeometry = geometry
            val railHeight = geometry.railHeightDp.toPx()
            val railParams = binding.vodRecyclerContinue.layoutParams
            if (railParams.height != railHeight) {
                railParams.height = railHeight
                binding.vodRecyclerContinue.layoutParams = railParams
            }
            binding.vodContinueLabel.visibility = if (geometry.railLabelVisible) View.VISIBLE else View.GONE
            continueAdapter.applyMetrics(
                VodCardMetrics(geometry.railPosterHeightDp.toPx(), geometry.metaRowVisible)
            )
            gridAdapter.applyMetrics(
                VodCardMetrics(geometry.gridPosterHeightDp.toPx(), geometry.metaRowVisible)
            )
        }
        val span = VodLayoutRules.gridSpan(
            availableWidthPx = binding.vodRecyclerGrid.width,
            minCardWidthPx = VodLayoutRules.MIN_CARD_WIDTH_DP.toPx(),
        )
        if (span != gridLayoutManager.spanCount) gridLayoutManager.spanCount = span
    }

    private fun Int.toPx(): Int = (this * resources.displayMetrics.density).toInt()

    private fun Int.toDp(): Int = if (this <= 0) 0 else (this / resources.displayMetrics.density).toInt()

    private fun setupClickListeners() {
        // Liste Seçim Combo'su
        binding.vodSourceCombo.setOnClickListener {
            showSourceSelectionDialog()
        }

        // Canlı TV'ye Dön Butonu
        binding.vodBtnLiveTv.setOnClickListener {
            openLiveTv()
        }

        // Arama Kutusu
        binding.vodSearchBox.setOnClickListener {
            showSearchDialog()
        }

        // Sıralama Combo Butonu
        binding.vodSortCombo.setOnClickListener {
            showSortSelectionDialog()
        }

        // Yükleme hatasindan sonra OK ile yeniden dene (UI-002)
        binding.vodStatusRetry.setOnClickListener {
            retryGridLoad()
        }

        updateSortComboText()
    }

    private fun loadSourcesAndInitialData() {
        lifecycleScope.launch {
            try {
                sources = withContext(Dispatchers.IO) { iptv.sources() }.filter { it.source.enabled }
                if (sourceId > 0L && sources.none { it.source.id == sourceId }) {
                    sourceId = -1L
                    preferences.edit().putLong("source", -1L).apply()
                }
                updateSourceComboText()
                updateSortComboText()
                debugLog.recordDebug("VOD_LOAD_INIT | activeSourceId=$sourceId, availableSources=${sources.size}")
                loadGridCategories()
                reloadGridData()
                loadContinueWatching()
            } catch (e: Exception) {
                if (e !is CancellationException) {
                    debugLog.recordDebug("VOD Sources load failed: ${e.message}")
                    // Liste okunamazsa ekran bomboş kalmaz: ayni hata karti OK ile
                    // yeniden deneme yolu sunar (UI-002).
                    gridLoadFailed = true
                    renderGridStatus()
                }
            }
        }
    }

    private fun ensureSourceReady(targetSourceId: Long, onReady: () -> Unit) {
        debugLog.recordDebug("VOD_READY | sourceId=$targetSourceId, sourcesCount=${sources.size}")
        onReady()
    }

    private fun updateSourceComboText() {
        val active = sources.find { it.source.id == sourceId }
        val name = active?.source?.name ?: getString(R.string.vod_all_sources)
        binding.vodSourceComboText.text = name
        binding.vodBottomActiveSource.text = name
    }

    private fun showSourceSelectionDialog() {
        if (sources.isEmpty()) return
        val options = mutableListOf<String>()
        val ids = mutableListOf<Long>()

        options.add(getString(R.string.vod_all_sources))
        ids.add(-1L)

        sources.forEach { summary ->
            options.add(summary.source.name)
            ids.add(summary.source.id)
        }

        val currentIndex = ids.indexOf(sourceId).coerceAtLeast(0)

        AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.vod_select_source)
            .setSingleChoiceItems(options.toTypedArray(), currentIndex) { dialog, which ->
                val selectedId = ids[which]
                sourceId = selectedId
                preferences.edit().putLong("source", sourceId).apply()
                gridCategory = null
                preferences.edit().putString("category", null).apply()
                lastFocusedGridPosition = 0
                gridItems.clear()
                gridAdapter.submitList(emptyList())
                updateSourceComboText()
                dialog.dismiss()
                ensureSourceReady(sourceId) {
                    loadGridCategories()
                    reloadGridData()
                    loadContinueWatching(shouldFocus = false)
                }
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun loadContinueWatching(shouldFocus: Boolean = true) {
        lifecycleScope.launch {
            try {
                val resumeEntries = withContext(Dispatchers.IO) { resumeStore.entries() }
                if (resumeEntries.isEmpty()) {
                    binding.vodContinueContainer.visibility = View.GONE
                    if (shouldFocus) {
                        focusGridOrSavedPosition()
                    }
                    return@launch
                }
                val keys = resumeEntries.map { it.sourceKey }
                val items = withContext(Dispatchers.IO) {
                    repository.resumeItems(keys)
                }
                if (items.isEmpty()) {
                    binding.vodContinueContainer.visibility = View.GONE
                    if (shouldFocus) {
                        focusGridOrSavedPosition()
                    }
                    return@launch
                }
                val allKeys = items.map { it.sourceKey }
                val cachedTmdb = withContext(Dispatchers.IO) {
                    database.vodTmdbDao().getBySourceKeys(allKeys).associateBy { it.sourceKey }
                }
                val resumeStore = com.tvapp.livetv.playback.IptvResumeStore(this@VodHomeActivity)
                val displayItems = items.map { item ->
                    val pos = resumeStore.position(item.sourceKey)
                    val dur = resumeStore.duration(item.sourceKey).takeIf { it > 0L } ?: item.durationMillis ?: 0L
                    val percent = if (dur > 0L && pos > 0L) ((pos * 100L) / dur).toInt().coerceIn(0, 100) else 0
                    VodDisplayItem(item, cachedTmdb[item.sourceKey], percent)
                }
                binding.vodContinueContainer.visibility = View.VISIBLE
                continueAdapter.submitList(displayItems) {
                    if (isFinishing || isDestroyed) return@submitList
                    if (shouldFocus) {
                        val targetKey = lastPlayedSourceKey
                        val targetIndex = if (!targetKey.isNullOrEmpty()) {
                            displayItems.indexOfFirst { it.catalogItem.sourceKey == targetKey }
                        } else -1

                        if (targetIndex != -1) {
                            binding.vodRecyclerContinue.post {
                                binding.vodRecyclerContinue.scrollToPosition(targetIndex)
                                binding.vodRecyclerContinue.postDelayed({
                                    val vh = binding.vodRecyclerContinue.findViewHolderForAdapterPosition(targetIndex)
                                    vh?.itemView?.requestFocus() ?: binding.vodRecyclerContinue.requestFocus()
                                }, 60L)
                            }
                        } else {
                            focusGridOrSavedPosition()
                        }
                    }
                }
            } catch (e: Exception) {
                if (e !is CancellationException) {
                    binding.vodContinueContainer.visibility = View.GONE
                    if (shouldFocus) {
                        focusGridOrSavedPosition()
                    }
                }
            }
        }
    }

    private fun focusGridOrSavedPosition() {
        binding.vodRecyclerGrid.post {
            if (gridAdapter.itemCount > 0) {
                val targetPos = lastFocusedGridPosition.coerceIn(0, gridAdapter.itemCount - 1)
                binding.vodRecyclerGrid.scrollToPosition(targetPos)
                binding.vodRecyclerGrid.postDelayed({
                    val vh = binding.vodRecyclerGrid.findViewHolderForAdapterPosition(targetPos)
                    vh?.itemView?.requestFocus() ?: binding.vodRecyclerGrid.requestFocus()
                }, 60L)
            } else {
                binding.vodRecyclerGrid.requestFocus()
            }
        }
    }

    private fun showSortSelectionDialog() {
        val options = arrayOf(
            getString(R.string.vod_sort_default),
            getString(R.string.vod_sort_name_asc),
            getString(R.string.vod_sort_name_desc),
            getString(R.string.vod_sort_recent),
        )
        val orders = arrayOf("SOURCE", "NAME", "NAME_DESC", "ORDINAL_DESC")
        val currentIndex = orders.indexOf(gridOrder).coerceAtLeast(0)

        AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.vod_sort_title)
            .setSingleChoiceItems(options, currentIndex) { dialog, which ->
                setGridSort(orders[which], options[which])
                dialog.dismiss()
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun setGridSort(order: String, label: String) {
        if (gridOrder == order) return
        gridOrder = order
        preferences.edit().putString("order", gridOrder).apply()
        updateSortComboText()
        reloadGridData()
    }

    private fun updateSortComboText() {
        val label = when (gridOrder) {
            "NAME" -> getString(R.string.vod_sort_name_asc)
            "NAME_DESC" -> getString(R.string.vod_sort_name_desc)
            "ORDINAL_DESC" -> getString(R.string.vod_sort_recent)
            else -> getString(R.string.vod_sort_default)
        }
        binding.vodSortComboText.text = label
        binding.vodGridSelectedOrderLabel.text = label
    }

    private fun reloadGridData() {
        gridJob?.cancel()
        gridCurrentPage = 0
        gridHasMore = true
        gridLoadFailed = false
        gridItems.clear()
        gridAdapter.submitList(emptyList())
        loadNextGridPage()
        renderGridStatus()
    }

    /**
     * Yükleme, hata ve boş katalog katmanlarını tek noktadan yönetir (UI-002).
     *
     * Hata kartı yalnız ızgara boşken görünür; içerik ekranın üstündeyse sayfa
     * hatasında `gridHasMore` açık kaldığı için kaydırma zaten yeniden dener ve
     * içerik örtülmez. Boş katalog ("İçerik bulunamadı") ile hata ayrt edilir.
     */
    private fun renderGridStatus() {
        val status = decideVodGridStatus(
            itemsEmpty = gridItems.isEmpty(),
            isLoading = gridIsLoading,
            loadFailed = gridLoadFailed,
        )
        val retryWasVisible = binding.vodStatusRetry.visibility == View.VISIBLE
        val showPanel = status == VodGridStatus.Loading || status == VodGridStatus.Error

        binding.vodStatusPanel.visibility = if (showPanel) View.VISIBLE else View.GONE
        binding.vodStatusProgress.visibility = if (status == VodGridStatus.Loading) View.VISIBLE else View.GONE
        binding.vodStatusText.setText(if (status == VodGridStatus.Error) R.string.vod_load_failed else R.string.loading)
        binding.vodStatusRetry.visibility = if (status == VodGridStatus.Error) View.VISIBLE else View.GONE
        binding.vodStatusRetry.isFocusable = status == VodGridStatus.Error
        binding.vodGridEmptyState.visibility =
            if (status == VodGridStatus.EmptyCatalog) View.VISIBLE else View.GONE

        // Kart ilk kez açildiginda odak OK'a gider; kumanda ile tek basinca yeniden dener.
        if (status == VodGridStatus.Error && !retryWasVisible) binding.vodStatusRetry.requestFocus()
    }

    /** Hata kartindaki OK: ayni kaynak ve filtre ile listeyi bastan yukar. */
    private fun retryGridLoad() {
        reloadGridData()
    }

    private fun loadNextGridPage() {
        if (gridIsLoading || !gridHasMore) return
        gridIsLoading = true
        renderGridStatus()

        val sayfaIndeksi = gridCurrentPage
        gridJob = lifecycleScope.launch {
            try {
                val currentFilter = VodFilter(
                    section = gridSection,
                    category = gridCategory,
                    query = gridQuery,
                    order = gridOrder,
                )
                val (pageData, displayItems, totalCount) = withContext(Dispatchers.IO) {
                    val data = repository.page(sourceId, currentFilter, keys = emptyList(), page = sayfaIndeksi)
                    if (data.isEmpty()) {
                        val countVal = if (sayfaIndeksi == 0) repository.count(sourceId, currentFilter, emptyList()) else null
                        return@withContext Triple(data, emptyList<VodDisplayItem>(), countVal)
                    }
                    val keys = data.map { it.sourceKey }
                    val cachedTmdb = database.vodTmdbDao().getBySourceKeys(keys).associateBy { it.sourceKey }
                    val mapped = data.map { item ->
                        val pos = resumeStore.position(item.sourceKey)
                        val dur = resumeStore.duration(item.sourceKey).takeIf { it > 0L } ?: item.durationMillis ?: 0L
                        val percent = if (dur > 0L && pos > 0L) ((pos * 100L) / dur).toInt().coerceIn(0, 100) else 0
                        VodDisplayItem(item, cachedTmdb[item.sourceKey], percent)
                    }
                    val countVal = if (sayfaIndeksi == 0) repository.count(sourceId, currentFilter, emptyList()) else null
                    Triple(data, mapped, countVal)
                }

                if (pageData.isEmpty()) {
                    gridHasMore = false
                } else {
                    gridItems.addAll(displayItems)
                    gridAdapter.submitList(gridItems.toList())
                    gridCurrentPage++
                    val cachedMap = displayItems.mapNotNull { d -> d.tmdb?.let { d.catalogItem.sourceKey to it } }.toMap()
                    enrichMissingTmdb(pageData, cachedMap)
                }

                if (totalCount != null) {
                    binding.vodGridItemCount.text = if (totalCount > 0) "($totalCount)" else ""
                }
            } catch (e: Exception) {
                if (e !is CancellationException) {
                    debugLog.recordDebug("VOD Grid page load error: ${e.message}")
                    gridLoadFailed = true
                }
            } finally {
                gridIsLoading = false
                renderGridStatus()
            }
        }
    }

    private fun loadGridCategories() {
        lifecycleScope.launch {
            // Korumasiz DAO çagrisi koroutinin cozulmeden kalan yolundan sureci
            // dusuruyordu; artik kategori rayi bos kalsa da ızgara calismaya devam eder
            // (CRASH-004).
            val catStrings = runCatching {
                withContext(Dispatchers.IO) { repository.categories(sourceId, gridSection) }
            }.getOrElse { error ->
                if (error is CancellationException) throw error
                debugLog.recordDebug("VOD Categories load failed: ${error.message}")
                emptyList()
            }
            val list = mutableListOf<VodCategoryItem>()
            val allCatsLabel = getString(R.string.vod_all_categories)
            list.add(VodCategoryItem(name = allCatsLabel, count = 0))
            catStrings.filterNotNull().forEach {
                list.add(VodCategoryItem(name = it, count = 0))
            }
            val activeCat = gridCategory ?: allCatsLabel
            gridCategoryAdapter.submitList(list, activeCat)
            val activeIndex = list.indexOfFirst { it.name == activeCat }
            if (activeIndex > 0) {
                binding.vodGridRecyclerCategories.scrollToPosition(activeIndex)
            }
        }
    }

    private fun enrichMissingTmdb(items: List<VodCatalogItem>, cached: Map<String, VodTmdbEntity>) {
        tmdbJob?.cancel()
        tmdbJob = lifecycleScope.launch(Dispatchers.IO) {
            val missing = items.filter { it.logoUrl.isNullOrBlank() && it.sourceKey !in cached }.distinctBy { it.name }
            val batch = mutableMapOf<String, VodTmdbEntity>()
            suspend fun paketiYayinla() {
                if (batch.isEmpty()) return
                val snapshot = batch.toMap()
                batch.clear()
                withContext(Dispatchers.Main) {
                    gridAdapter.updateTmdbBatch(snapshot)
                    continueAdapter.updateTmdbBatch(snapshot)
                }
            }
            for (item in missing.take(15)) {
                try {
                    val cleaned = VodTitleCleaner.clean(item.name)
                    val isSeries = item.kind == "SERIES"
                    var tmdbResult = if (isSeries) {
                        TmdbApiClient.searchTvShow(cleaned.cleanTitle, cleaned.year)
                    } else {
                        TmdbApiClient.searchMovie(cleaned.cleanTitle, cleaned.year)
                    }

                    if (tmdbResult == null && !cleaned.year.isNullOrBlank()) {
                        tmdbResult = if (isSeries) {
                            TmdbApiClient.searchTvShow(cleaned.cleanTitle, null)
                        } else {
                            TmdbApiClient.searchMovie(cleaned.cleanTitle, null)
                        }
                    }

                    if (tmdbResult != null) {
                        val entity = VodTmdbEntity(
                            sourceKey = item.sourceKey,
                            tmdbId = tmdbResult.id,
                            title = tmdbResult.title,
                            originalTitle = tmdbResult.originalTitle,
                            overview = tmdbResult.overview,
                            posterUrl = tmdbResult.posterUrl,
                            backdropUrl = tmdbResult.backdropUrl,
                            rating = tmdbResult.rating,
                            releaseYear = tmdbResult.releaseYear,
                            genres = tmdbResult.genres.joinToString(", "),
                        )
                        database.vodTmdbDao().upsert(entity)
                        batch[item.sourceKey] = entity
                        if (batch.size >= 4) paketiYayinla()
                    }
                } catch (_: Exception) {
                    // Devam et
                }
            }
            paketiYayinla()
        }
    }

    private fun onVodItemClicked(displayItem: VodDisplayItem) {
        val item = displayItem.catalogItem
        if (item.kind == "SERIES") {
            val resumeStore = com.tvapp.livetv.playback.IptvResumeStore(this)
            val lastEpKey = resumeStore.lastEpisodeForSeries(item.sourceKey)
            if (!lastEpKey.isNullOrBlank()) {
                playLastWatchedEpisodeOrDialog(item, lastEpKey)
                return
            }
            showEpisodesDialog(item)
        } else {
            playItem(item)
        }
    }

    private fun playLastWatchedEpisodeOrDialog(seriesItem: VodCatalogItem, lastEpKey: String) {
        lifecycleScope.launch {
            val episodes = withContext(Dispatchers.IO) {
                repository.episodesForSeries(seriesItem.sourceKey)
            }
            val match = episodes.firstOrNull { it.sourceKey == lastEpKey }
            if (match != null) {
                playEpisode(match)
                return@launch
            }

            val meta = withContext(Dispatchers.IO) {
                database.vodDao().metadata(seriesItem.sourceKey)
            }
            val rawEpisodes = meta?.streamUrl
            if (!rawEpisodes.isNullOrBlank() && rawEpisodes.startsWith("[")) {
                try {
                    val jsonArray = org.json.JSONArray(rawEpisodes)
                    for (i in 0 until jsonArray.length()) {
                        val epObj = jsonArray.optJSONObject(i) ?: continue
                        val epUrl = epObj.optString("videoUrl").trim().ifEmpty { epObj.optString("url").trim() }
                        val generatedKey = "${seriesItem.sourceKey}:ep:${i}_${epUrl.hashCode()}"
                        if (generatedKey == lastEpKey) {
                            val season = epObj.optInt("season", epObj.optInt("season_number", 1)).coerceAtLeast(1)
                            val epNumber = epObj.optInt("episode", epObj.optInt("episode_number", i + 1)).coerceAtLeast(1)
                            val rawTitle = epObj.optString("title").trim().ifEmpty { epObj.optString("name").trim() }
                            val epTitle = episodeSubtitle(season, epNumber, rawTitle)
                            playDynamicEpisode(seriesItem, i, epTitle, epUrl)
                            return@launch
                        }
                    }
                } catch (_: Exception) {
                    // JSON ayrıştırılamadıysa diyaloga devam et
                }
            }
            showEpisodesDialog(seriesItem)
        }
    }

    /**
     * Bolum alt basligi: `S. Sezon E. Bolum` ve saglayicinin verdigi ad.
     *
     * Saglayici bazi kayitlarda ad alanina varsayilan degeri yazar ("3. Bölüm"
     * veya "Bölüm 3"); bu tekrar gosterilmez. Karsilastirma kurali
     * [VodUiSupport.isProviderDefaultEpisodeTitle] icinde tanimlidir.
     */
    private fun episodeSubtitle(
        season: Int,
        episode: Int,
        rawTitle: String,
        allowReversedDefault: Boolean = false,
    ): String {
        val isProviderDefault = rawTitle.isBlank() ||
            VodUiSupport.isProviderDefaultEpisodeTitle(rawTitle, episode, allowReversedDefault)
        return if (isProviderDefault) {
            getString(R.string.vod_season_episode_fmt, season, episode)
        } else {
            getString(R.string.vod_season_episode_title_fmt, season, episode, rawTitle.trim())
        }
    }

    private fun showEpisodesDialog(seriesItem: VodCatalogItem) {
        lifecycleScope.launch {
            val episodes = withContext(Dispatchers.IO) {
                repository.episodesForSeries(seriesItem.sourceKey)
            }
            if (episodes.isNotEmpty()) {
                val titles = episodes.map { ep ->
                    episodeSubtitle(ep.seasonNumber ?: 1, ep.episodeNumber ?: 1, ep.name)
                }.toTypedArray()

                AlertDialog.Builder(this@VodHomeActivity, R.style.Theme_TVApp_Dialog)
                    .setTitle(seriesItem.name)
                    .setItems(titles) { _, which ->
                        val selectedEp = episodes[which]
                        playEpisode(selectedEp)
                    }
                    .setNegativeButton(R.string.close, null)
                    .show()
                return@launch
            }

            // Check if episodes are stored as JSON in streamUrl
            val meta = withContext(Dispatchers.IO) {
                database.vodDao().metadata(seriesItem.sourceKey)
            }
            val rawEpisodes = meta?.streamUrl
            if (!rawEpisodes.isNullOrBlank() && rawEpisodes.startsWith("[")) {
                try {
                    val jsonArray = org.json.JSONArray(rawEpisodes)
                    if (jsonArray.length() > 0) {
                        val parsedEpisodes = mutableListOf<Pair<String, String>>()
                        for (i in 0 until jsonArray.length()) {
                            val epObj = jsonArray.optJSONObject(i)
                            if (epObj != null) {
                                val season = epObj.optInt("season", epObj.optInt("season_number", 1)).coerceAtLeast(1)
                                val epNumber = epObj.optInt("episode", epObj.optInt("episode_number", i + 1)).coerceAtLeast(1)
                                val rawTitle = epObj.optString("title").trim().ifEmpty {
                                    epObj.optString("name").trim()
                                }
                                val epTitle = episodeSubtitle(season, epNumber, rawTitle, allowReversedDefault = true)
                                val epUrl = epObj.optString("videoUrl").trim().ifEmpty {
                                    epObj.optString("url").trim()
                                }
                                if (epUrl.isNotEmpty()) {
                                    parsedEpisodes.add(Pair(epTitle, epUrl))
                                }
                            }
                        }

                        if (parsedEpisodes.isNotEmpty()) {
                            val titles = parsedEpisodes.map { it.first }.toTypedArray()
                            AlertDialog.Builder(this@VodHomeActivity, R.style.Theme_TVApp_Dialog)
                                .setTitle(seriesItem.name)
                                .setItems(titles) { _, which ->
                                    val (epTitle, epUrl) = parsedEpisodes[which]
                                    playDynamicEpisode(seriesItem, which, epTitle, epUrl)
                                }
                                .setNegativeButton(R.string.close, null)
                                .show()
                            return@launch
                        }
                    }
                } catch (e: Exception) {
                    debugLog.recordDebug("Parse dynamic JSON episodes failed: ${e.message}")
                }
            }

            Toast.makeText(this@VodHomeActivity, R.string.vod_no_episodes_found, Toast.LENGTH_SHORT).show()
        }
    }

    private fun playDynamicEpisode(seriesItem: VodCatalogItem, epIndex: Int, epTitle: String, epUrl: String) {
        val epKey = "${seriesItem.sourceKey}:ep:${epIndex}_${epUrl.hashCode()}"
        lastPlayedSourceKey = epKey
        val intent = Intent(this, AppShell.vodPlaybackHost).apply {
            putExtra(MainActivity.EXTRA_VOD_SOURCE_KEY, epKey)
            putExtra(MainActivity.EXTRA_VOD_STREAM_URL, epUrl)
            putExtra(MainActivity.EXTRA_VOD_TITLE, seriesItem.name)
            putExtra(MainActivity.EXTRA_VOD_EPISODE_TITLE, epTitle)
            putExtra(MainActivity.EXTRA_VOD_LOGO_URL, seriesItem.logoUrl)
            putExtra(MainActivity.EXTRA_VOD_START_OVER, false)
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(intent)
    }

    private fun playEpisode(episode: VodMetadataEntity) {
        lastPlayedSourceKey = episode.sourceKey
        val season = episode.seasonNumber ?: 1
        val epNum = episode.episodeNumber
        val subTitle = if (epNum != null) {
            episodeSubtitle(season, epNum, episode.name)
        } else episode.name

        val intent = Intent(this, AppShell.vodPlaybackHost).apply {
            putExtra(MainActivity.EXTRA_VOD_SOURCE_KEY, episode.sourceKey)
            putExtra(MainActivity.EXTRA_VOD_STREAM_URL, episode.streamUrl)
            putExtra(MainActivity.EXTRA_VOD_TITLE, episode.name)
            putExtra(MainActivity.EXTRA_VOD_EPISODE_TITLE, subTitle)
            putExtra(MainActivity.EXTRA_VOD_LOGO_URL, episode.logoUrl)
            putExtra(MainActivity.EXTRA_VOD_START_OVER, false)
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(intent)
    }

    private fun playItem(item: VodCatalogItem) {
        lastPlayedSourceKey = item.sourceKey
        lifecycleScope.launch {
            val (url, logo) = withContext(Dispatchers.IO) {
                var meta = database.vodDao().metadata(item.sourceKey)
                if (meta == null && item.sourceKey.contains(":ep:")) {
                    val parentKey = item.sourceKey.substringBefore(":ep:")
                    val parentMeta = database.vodDao().metadata(parentKey)
                    if (parentMeta != null && !parentMeta.streamUrl.isNullOrBlank() && parentMeta.streamUrl.startsWith("[")) {
                        try {
                            val epArray = org.json.JSONArray(parentMeta.streamUrl)
                            val epPart = item.sourceKey.substringAfter(":ep:")
                            val epIdx = epPart.substringBefore('_').toIntOrNull() ?: 0
                            if (epIdx in 0 until epArray.length()) {
                                val epObj = epArray.optJSONObject(epIdx)
                                val epUrl = epObj?.optString("videoUrl")?.trim()?.ifEmpty { epObj.optString("url").trim() }
                                if (!epUrl.isNullOrEmpty()) {
                                    meta = parentMeta.copy(sourceKey = item.sourceKey, streamUrl = epUrl)
                                }
                            }
                        } catch (e: Exception) {
                            debugLog.recordDebug("Parse dynamic JSON episode in playItem failed: ${e.message}")
                        }
                    }
                }
                if (meta != null && !meta.streamUrl.isNullOrBlank()) {
                    Pair(meta.streamUrl, meta.logoUrl ?: item.logoUrl)
                } else {
                    val ch = database.iptvDao().getChannel(item.sourceKey)
                    Pair(ch?.streamUrl, ch?.logoUrl ?: item.logoUrl)
                }
            }
            val intent = Intent(this@VodHomeActivity, AppShell.vodPlaybackHost).apply {
                putExtra(MainActivity.EXTRA_VOD_SOURCE_KEY, item.sourceKey)
                putExtra(MainActivity.EXTRA_VOD_STREAM_URL, url)
                putExtra(MainActivity.EXTRA_VOD_TITLE, item.name)
                putExtra(MainActivity.EXTRA_VOD_LOGO_URL, logo)
                putExtra(MainActivity.EXTRA_VOD_START_OVER, false)
                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(intent)
        }
    }

    private fun showPosterContextMenu(displayItem: VodDisplayItem) {
        val title = displayItem.tmdb?.title
            ?: VodTitleCleaner.clean(displayItem.catalogItem.name).cleanTitle
        val options = arrayOf(
            getString(R.string.vod_watch_later),
            getString(R.string.close),
        )

        AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(title)
            .setItems(options) { dialog, which ->
                when (which) {
                    0 -> {
                        val duration = displayItem.catalogItem.durationMillis ?: 0L
                        resumeStore.markWatchLater(displayItem.catalogItem.sourceKey, duration)
                        Toast.makeText(this, R.string.vod_added_to_continue, Toast.LENGTH_SHORT).show()
                        lastPlayedSourceKey = displayItem.catalogItem.sourceKey
                        loadContinueWatching(shouldFocus = true)
                    }
                    1 -> dialog.dismiss()
                }
            }
            .show()
    }

    private fun showContinueContextMenu(displayItem: VodDisplayItem) {
        val title = displayItem.tmdb?.title
            ?: VodTitleCleaner.clean(displayItem.catalogItem.name).cleanTitle
        val options = arrayOf(
            getString(R.string.multiview_remove_channel),
            getString(R.string.close),
        )

        AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(title)
            .setItems(options) { dialog, which ->
                when (which) {
                    0 -> {
                        resumeStore.clear(displayItem.catalogItem.sourceKey)
                        if (lastPlayedSourceKey == displayItem.catalogItem.sourceKey) {
                            lastPlayedSourceKey = null
                        }
                        loadContinueWatching(shouldFocus = true)
                    }
                    1 -> dialog.dismiss()
                }
            }
            .show()
    }

    private fun openLiveTv(targetSource: String? = null) {
        // UI-014: hedef kabuk flavor'dan gelir. TV'de MainActivity (degismez), mobilde
        // MobileMainActivity; boylece "Canli TV'ye Don" telefonda TV arayuzunu acmiyor.
        val intent = Intent(this, AppShell.liveHost).apply {
            putExtra(MainActivity.EXTRA_LIVE_MODE, true)
            if (targetSource != null) {
                putExtra(MainActivity.EXTRA_LIVE_TARGET_SOURCE, targetSource)
            }
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(intent)
        finish()
    }

    private fun showSearchDialog() {
        val input = android.widget.EditText(this).apply {
            hint = getString(R.string.vod_search_name_hint)
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_secondary))
            if (gridQuery.isNotEmpty()) setText(gridQuery)
        }

        AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.vod_search_hint)
            .setView(input)
            .setPositiveButton(R.string.apply) { _, _ ->
                val query = input.text.toString().trim()
                gridQuery = query
                reloadGridData()
            }
            .setNeutralButton(R.string.clear_search) { _, _ ->
                gridQuery = ""
                reloadGridData()
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    override fun onBackPressed() {
        openLiveTv()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_BACK -> {
                    openLiveTv()
                    return true
                }
                KeyEvent.KEYCODE_PROG_RED -> {
                    openLiveTv()
                    return true
                }
                KeyEvent.KEYCODE_PROG_YELLOW -> {
                    showSourceSelectionDialog()
                    return true
                }
                KeyEvent.KEYCODE_PROG_BLUE -> {
                    showSearchDialog()
                    return true
                }
                KeyEvent.KEYCODE_CHANNEL_UP,
                KeyEvent.KEYCODE_PAGE_UP -> {
                    if (binding.vodRecyclerGrid.hasFocus()) {
                        gridSayfaAtla(-1)
                        return true
                    }
                }
                KeyEvent.KEYCODE_CHANNEL_DOWN,
                KeyEvent.KEYCODE_PAGE_DOWN -> {
                    if (binding.vodRecyclerGrid.hasFocus()) {
                        gridSayfaAtla(1)
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun gridSayfaAtla(yon: Int) {
        val toplam = gridAdapter.itemCount
        if (toplam == 0) return
        val adim = (gridLayoutManager.spanCount.coerceAtLeast(1)) * 3
        val hedef = (lastFocusedGridPosition + yon * adim).coerceIn(0, toplam - 1)
        lastFocusedGridPosition = hedef
        if (yon > 0 && !gridIsLoading && gridHasMore && hedef >= toplam - 10) {
            loadNextGridPage()
        }
        binding.vodRecyclerGrid.scrollToPosition(hedef)
        binding.vodRecyclerGrid.post {
            binding.vodRecyclerGrid.findViewHolderForAdapterPosition(hedef)?.itemView?.requestFocus()
        }
    }
}

/**
 * VOD ana ekranindaki ızgara durum katmani (UI-002).
 *
 * Dört durum birbiriyle karismaz: hata, yukleme ve bos katalog ayirt edilir; ekranda
 * icerik varken katman hicbir sey örtmez.
 */
internal enum class VodGridStatus {
    Hidden,
    Loading,
    Error,
    EmptyCatalog,
}

/**
 * Durum kararini View'lardan ayiran saf fonksiyon; birim testlerde dogrudan calisir.
 * Hata yuklemeyi yener; bos katalog yalnizca yukleme bitip hata olmadiginda gosterilir.
 */
internal fun decideVodGridStatus(
    itemsEmpty: Boolean,
    isLoading: Boolean,
    loadFailed: Boolean,
): VodGridStatus = when {
    !itemsEmpty -> VodGridStatus.Hidden
    loadFailed -> VodGridStatus.Error
    isLoading -> VodGridStatus.Loading
    else -> VodGridStatus.EmptyCatalog
}

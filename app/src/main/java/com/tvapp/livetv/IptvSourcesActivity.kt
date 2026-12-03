package com.tvapp.livetv

import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.OpenableColumns
import android.view.KeyEvent
import android.view.View
import android.view.ViewConfiguration
import android.text.InputType
import android.widget.EditText
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Spinner
import android.view.Gravity
import android.view.ContextThemeWrapper
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.tvapp.livetv.data.IptvRepository
import com.tvapp.livetv.data.IptvImportProgress
import com.tvapp.livetv.data.IptvImportStage
import com.tvapp.livetv.data.IptvSourceSummary
import com.tvapp.livetv.databinding.ActivityIptvSourcesBinding
import com.tvapp.livetv.diagnostics.CrashReportStore
import com.tvapp.livetv.ui.SourceListEmptyState
import com.tvapp.livetv.ui.SourceListHint
import com.tvapp.livetv.ui.SourceListRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

class IptvSourcesActivity : TvRemoteActivity() {
    private lateinit var binding: ActivityIptvSourcesBinding
    private lateinit var repository: IptvRepository
    private lateinit var debugLog: CrashReportStore
    private var sources: List<IptvSourceSummary> = emptyList()
    private var selectedSourcePosition = -1
    private var selectedSourceId: Long? = null
    private var activeOperationSourceName: String? = null
    private var sourceListLongPressHandled = false
    private var sourceListLongPressJob: Job? = null
    private var webManager: com.tvapp.livetv.web.IptvWebManager? = null
    private var webDialog: AlertDialog? = null
    private var webStartJob: Job? = null
    private var webSessionText = ""
    private var operationBusy = false
    private var sourcesLoaded = false
    private val operationGate = com.tvapp.livetv.web.IptvOperationGate()

    private val selectChannels = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            setResult(RESULT_OK)
            loadSources()
        }
    }

    private val openPlaylist = registerForActivityResult(ActivityResultContracts.OpenDocument()) {
            uri ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        importDocument(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityIptvSourcesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        repository = IptvRepository(this)
        debugLog = CrashReportStore(this)

        binding.importUrlButton.setOnClickListener { showM3uUrlDialog() }
        binding.importFileButton.setOnClickListener {
            openPlaylist.launch(arrayOf("audio/x-mpegurl", "application/x-mpegurl", "text/*", "*/*"))
        }
        binding.importXtreamButton.setOnClickListener(::showXtreamDialog)
        binding.importGithubManifestButton?.setOnClickListener { showGithubManifestDialog() }
        binding.bulkRefreshButton?.setOnClickListener { showBulkRefreshDialog() }
        binding.importStalkerButton.setOnClickListener(::showStalkerDialog)
        binding.webManageButton.setOnClickListener { showWebManagement() }
        binding.closeButton?.setOnClickListener {
            setResult(RESULT_OK)
            finish()
        }
        binding.iptvBtnClose.setOnClickListener {
            setResult(RESULT_OK)
            finish()
        }
        binding.sourceList.onItemClickListener = AdapterView.OnItemClickListener {
                _, _, position, _ ->
            selectedSourcePosition = position
            selectedSourceId = sources.getOrNull(position)?.source?.id
            sources.getOrNull(position)?.let { summary ->
                if (summary.source.kind == IptvRepository.KIND_JSON_VOD) {
                    showJsonVodActions(summary)
                } else if (summary.source.kind == IptvRepository.KIND_URL || BuildConfig.MOBILE_UI_ENABLED) {
                    showSourceActions(summary)
                } else {
                    openChannelSelection(summary.source.id, summary.source.name)
                }
            }
        }
        binding.sourceList.setOnItemLongClickListener { _, _, position, _ ->
            selectedSourcePosition = position
            selectedSourceId = sources.getOrNull(position)?.source?.id
            sources.getOrNull(position)?.let { summary ->
                if (summary.source.kind == IptvRepository.KIND_JSON_VOD) {
                    showJsonVodActions(summary)
                } else {
                    showSourceActions(summary)
                }
                true
            } ?: false
        }
        binding.sourceList.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long,
            ) {
                selectedSourcePosition = position
                selectedSourceId = sources.getOrNull(position)?.source?.id
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {
                selectedSourcePosition = -1
            }
        }
        loadSources()
        binding.importUrlButton.requestFocus()
    }

    private fun showWebManagement() {
        val persistentSession = com.tvapp.livetv.web.WebAdminHost.activeSession()
        if (persistentSession != null) {
            webSessionText = getString(
                R.string.web_session,
                persistentSession.first,
                persistentSession.second,
                getString(R.string.web_security),
            )
            val statusMsg = com.tvapp.livetv.web.WebAdminHost.latestMessage()
            val fullMsg = if (statusMsg.isNotBlank()) "$webSessionText\n\n$statusMsg" else webSessionText
            webDialog = AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
                .setTitle(R.string.web_manage)
                .setMessage(fullMsg)
                .setPositiveButton(R.string.web_stop) { _, _ ->
                    com.tvapp.livetv.settings.WebAdminPreferencesStore(this).alwaysOnEnabled = false
                    com.tvapp.livetv.web.WebAdminHost.stopPersistent()
                    stopWebManagement()
                }
                .setNegativeButton(R.string.close, null)
                .create().also { dialog ->
                    dialog.setOnDismissListener { webDialog = null }
                    dialog.show()
                }
            return
        }
        if (operationGate.isBusy) return
        if (webManager != null) {
            if (webSessionText.isNotEmpty()) showWebSession()
            return
        }
        AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.web_manage)
            .setMessage(R.string.web_security)
            .setPositiveButton(R.string.web_start) { _, _ -> startWebManagement() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun startWebManagement() {
        val manager = com.tvapp.livetv.web.IptvWebManager(this, lifecycleScope, operationGate,
            onState = { busy, message, changed ->
                setBusy(busy)
                binding.importStatus.text = message
                webDialog?.setMessage("$webSessionText\n\n$message")
                if (changed) { setResult(RESULT_OK); loadSources() }
            },
            onExpired = { stopWebManagement() },
        )
        webManager = manager
        setBusy(false)
        webStartJob = lifecycleScope.launch {
            try {
                val (address, code) = manager.start()
                webSessionText = getString(R.string.web_session, address, code, getString(R.string.web_security))
                showWebSession()
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled
            } catch (error: Exception) {
                debugLog.recordDebug("IPTV_WEB START_FAILURE | ${error.javaClass.simpleName}")
                stopWebManagement()
                binding.importStatus.setText(R.string.web_no_network)
            }
        }
    }

    private fun showWebSession() {
        if (webDialog?.isShowing == true) return
        webDialog = AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.web_manage)
            .setMessage(webSessionText)
            .setPositiveButton(R.string.web_stop) { _, _ -> stopWebManagement() }
            .setNegativeButton(R.string.close, null)
            .create().also { dialog ->
                dialog.setOnDismissListener { webDialog = null }
                dialog.show()
            }
    }

    private fun stopWebManagement() {
        webManager?.stop()
        webManager = null
        webSessionText = ""
        val dialog = webDialog
        webDialog = null
        dialog?.setOnDismissListener(null)
        dialog?.dismiss()
        setBusy(operationBusy)
    }

    private fun showM3uUrlDialog() {
        val name = credentialField(R.string.source_name_hint)
        val url = credentialField(R.string.iptv_url, InputType.TYPE_TEXT_VARIATION_URI)
        val status = TextView(this).apply {
            setTextColor(getColor(R.color.accent))
            textSize = 13f
            visibility = View.GONE
        }
        val padding = (24 * resources.displayMetrics.density).toInt()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 2, padding, 0)
            addView(name)
            addView(url)
            addView(status, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = padding / 2 })
        }
        val dialog = AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.import_iptv_url)
            .setView(content)
            .setPositiveButton(R.string.import_action, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            val submit = dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
            submit.setOnClickListener {
                val enteredUrl = url.text.toString().trim()
                val enteredName = name.text.toString().trim().ifBlank {
                    Uri.parse(enteredUrl).lastPathSegment
                        ?.substringBeforeLast('.')
                        ?.takeIf(String::isNotBlank)
                        ?: Uri.parse(enteredUrl).host.orEmpty()
                }
                when {
                    enteredUrl.isBlank() -> url.error = getString(R.string.iptv_url_required)
                    enteredName.isBlank() -> name.error = getString(R.string.iptv_source_name_required)
                    else -> {
                        if (!beginLocalOperation()) return@setOnClickListener
                        submit.isEnabled = false
                        activeOperationSourceName = enteredName
                        status.visibility = View.VISIBLE
                        status.setText(R.string.iptv_importing)
                        debugLog.recordDebug("IPTV_URL_IMPORT START")
                        lifecycleScope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching {
                                    repository.importUrl(enteredUrl, enteredName, ::showImportProgress)
                                }
                            }
                            result.onSuccess { imported ->
                                finishLocalOperation()
                                debugLog.recordDebug(
                                    "IPTV_URL_IMPORT SUCCESS | source=${imported.sourceId}, channels=${imported.channelCount}",
                                )
                                status.text = getString(
                                    R.string.iptv_import_complete,
                                    imported.channelCount,
                                )
                                binding.importStatus.text = status.text
                                activeOperationSourceName = null
                                loadSources()
                                setResult(RESULT_OK)
                                delay(URL_SUCCESS_MESSAGE_MILLIS)
                                dialog.dismiss()
                                openChannelSelection(imported.sourceId, imported.sourceName)
                            }.onFailure { error ->
                                finishLocalOperation()
                                debugLog.recordDebug(
                                    "IPTV_URL_IMPORT FAILURE | ${error.javaClass.name}: ${error.message}",
                                )
                                status.text = getString(
                                    R.string.iptv_url_import_failed,
                                    error.message ?: error.javaClass.simpleName,
                                )
                                activeOperationSourceName = null
                                submit.isEnabled = true
                                url.requestFocus()
                            }
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun importDocument(uri: Uri) {
        lifecycleScope.launch {
            // ContentResolver meta veri sorgusu disk G/Ç yapabilir; ana thread'i meşgul etmesin.
            val defaultName = withContext(Dispatchers.IO) {
                documentName(uri).substringBeforeLast('.').ifBlank { "IPTV" }
            }
            promptSourceName(defaultName) { name ->
                runImport("IPTV_FILE_IMPORT", name, openSelectionAfter = true) {
                    repository.importDocument(uri, name)
                }
            }
        }
    }

    private fun promptSourceName(defaultName: String, onConfirmed: (String) -> Unit) {
        val input = EditText(ContextThemeWrapper(this, R.style.Theme_TVApp_Dialog)).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setText(defaultName)
            selectAll()
        }
        val dialog = AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.iptv_source_name)
            .setView(input)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text.toString().trim()
                if (name.isBlank()) {
                    input.error = getString(R.string.iptv_source_name_required)
                } else {
                    dialog.dismiss()
                    onConfirmed(name)
                }
            }
        }
        dialog.show()
    }

    private fun showXtreamDialog(unused: View) {
        val name = credentialField(R.string.source_name_hint)
        val server = credentialField(R.string.server_url_hint, InputType.TYPE_TEXT_VARIATION_URI)
        val username = credentialField(R.string.username_hint)
        val password = credentialField(
            R.string.password_hint,
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
        )
        showSourceDialog(R.string.add_xtream_title, listOf(name, server, username, password)) {
            val values = listOf(name, server, username, password).map { it.text.toString().trim() }
            if (values.any(String::isBlank)) return@showSourceDialog false
            runImport("IPTV_XTREAM_IMPORT", values[0], openSelectionAfter = true) {
                repository.importXtream(values[1], values[2], values[3], values[0])
            }
            true
        }
    }

    private fun showStalkerDialog(unused: View) {
        val name = credentialField(R.string.source_name_hint)
        val portal = credentialField(R.string.portal_url_hint, InputType.TYPE_TEXT_VARIATION_URI)
        val mac = credentialField(R.string.mac_address_hint)
        showSourceDialog(R.string.add_stalker_title, listOf(name, portal, mac)) {
            val values = listOf(name, portal, mac).map { it.text.toString().trim() }
            if (values.any(String::isBlank)) return@showSourceDialog false
            runImport("IPTV_STALKER_IMPORT", values[0], openSelectionAfter = true) {
                repository.importStalker(values[1], values[2], values[0])
            }
            true
        }
    }

    private fun showGithubManifestDialog() {
        if (operationGate.isBusy) return
        val userField = credentialField(R.string.github_username_hint).apply {
            setText(com.tvapp.livetv.data.GithubManifestRepository.DEFAULT_USER)
        }
        val typeSpinner = Spinner(ContextThemeWrapper(this, R.style.Theme_TVApp_Dialog)).apply {
            val options = listOf(
                getString(R.string.github_live_lists),
                getString(R.string.github_vod_lists),
            )
            adapter = ArrayAdapter(this@IptvSourcesActivity, android.R.layout.simple_spinner_dropdown_item, options)
        }
        val padding = (24 * resources.displayMetrics.density).toInt()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 2, padding, 0)
            addView(TextView(this@IptvSourcesActivity).apply {
                text = getString(R.string.github_guide_note)
                setTextColor(getColor(R.color.text_secondary))
                textSize = 13f
                setPadding(0, 0, 0, padding / 4)
            })
            addView(userField)
            addView(TextView(this@IptvSourcesActivity).apply {
                text = getString(R.string.github_manifest_type)
                setTextColor(getColor(R.color.text_primary))
                textSize = 14f
                setPadding(0, padding / 2, 0, padding / 4)
            })
            addView(typeSpinner)
        }
        val dialog = AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.import_github_manifest)
            .setView(content)
            .setPositiveButton(R.string.github_fetch_lists, null)
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            val submit = dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
            submit.setOnClickListener {
                val enteredUser = userField.text.toString().trim().ifEmpty {
                    com.tvapp.livetv.data.GithubManifestRepository.DEFAULT_USER
                }
                val selectedFile = if (typeSpinner.selectedItemPosition == 1) {
                    com.tvapp.livetv.data.GithubManifestRepository.VOD_FILE
                } else {
                    com.tvapp.livetv.data.GithubManifestRepository.DEFAULT_FILE
                }
                dialog.dismiss()
                fetchAndShowManifest(enteredUser, selectedFile)
            }
        }
        dialog.show()
    }

    private fun fetchAndShowManifest(username: String, fileName: String) {
        if (!beginLocalOperation()) return
        binding.importStatus.text = getString(R.string.github_loading_manifest)
        webManager?.updateLocalProgress(binding.importStatus.text.toString())
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                com.tvapp.livetv.data.GithubManifestRepository().fetchManifest(username, fileName)
            }
            finishLocalOperation()
            result.onSuccess { items ->
                if (items.isEmpty()) {
                    binding.importStatus.setText(R.string.github_manifest_empty)
                    return@onSuccess
                }
                val manifestUrls = items.map { it.url.trim() }.toSet()
                val currentGithubSources = sources.filter {
                    val u = it.source.username.orEmpty()
                    u.equals("github:$username", ignoreCase = true)
                }
                val removedSources = currentGithubSources.filter { it.source.location.trim() !in manifestUrls }

                if (removedSources.isNotEmpty()) {
                    showRemovedGithubSourcesDialog(removedSources) {
                        showManifestSelectionDialog(items, username)
                    }
                } else {
                    showManifestSelectionDialog(items, username)
                }
            }.onFailure { error ->
                debugLog.recordDebug("IPTV_GITHUB_FETCH FAILURE | ${error.javaClass.simpleName}: ${error.message}")
                binding.importStatus.setText(R.string.github_manifest_error)
            }
        }
    }

    private fun showRemovedGithubSourcesDialog(
        removedSources: List<IptvSourceSummary>,
        onDone: () -> Unit,
    ) {
        val names = removedSources.joinToString("\n") { "• ${it.source.name}" }
        val message = "${getString(R.string.github_removed_dialog_message)}\n\n$names"
        AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.github_removed_dialog_title)
            .setMessage(message)
            .setPositiveButton(R.string.delete) { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        removedSources.forEach { summary ->
                            runCatching { repository.delete(summary.source) }
                        }
                    }
                    loadSources()
                    onDone()
                }
            }
            .setNegativeButton(R.string.cancel) { _, _ ->
                onDone()
            }
            .setCancelable(false)
            .show()
    }

    private fun showManifestSelectionDialog(items: List<com.tvapp.livetv.data.GithubManifestItem>, username: String) {
        val selectionView = layoutInflater.inflate(R.layout.dialog_github_manifest_selection, null)
        val recycler = selectionView.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.manifest_recycler)
        val btnSelectAll = selectionView.findViewById<android.widget.Button>(R.id.btn_select_all)
        val btnDeselectAll = selectionView.findViewById<android.widget.Button>(R.id.btn_deselect_all)
        val btnCancel = selectionView.findViewById<android.widget.Button>(R.id.btn_cancel)
        val btnAdd = selectionView.findViewById<android.widget.Button>(R.id.btn_add_selected)

        recycler.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this)
        val manifestAdapter = com.tvapp.livetv.ui.GithubManifestAdapter(items) { count ->
            btnAdd.text = "${getString(R.string.github_add_selected)} ($count)"
            btnAdd.isEnabled = count > 0
        }
        recycler.adapter = manifestAdapter

        val dialog = AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setView(selectionView)
            .create()

        btnSelectAll.setOnClickListener { manifestAdapter.selectAll() }
        btnDeselectAll.setOnClickListener { manifestAdapter.deselectAll() }
        btnCancel.setOnClickListener { dialog.dismiss() }
        btnAdd.setOnClickListener {
            val selected = manifestAdapter.getSelectedItems()
            if (selected.isEmpty()) return@setOnClickListener
            dialog.dismiss()
            startBulkImport(selected, username)
        }
        dialog.show()
    }

    private fun startBulkImport(items: List<com.tvapp.livetv.data.GithubManifestItem>, username: String) {
        if (!beginLocalOperation()) return
        debugLog.recordDebug("IPTV_GITHUB_BULK_IMPORT START count=${items.size} user=$username")
        lifecycleScope.launch {
            val total = items.size
            var successCount = 0
            for ((index, item) in items.withIndex()) {
                activeOperationSourceName = item.name
                binding.importStatus.text = getString(R.string.iptv_source_bulk_progress, index + 1, total, item.name)
                webManager?.updateLocalProgress(binding.importStatus.text.toString())
                val existing = withContext(Dispatchers.IO) {
                    repository.sources().find { it.source.location.trim() == item.url.trim() }
                }
                withContext(Dispatchers.IO) {
                    runCatching {
                        val isJsonVod = item.sourceFormat.equals("json", ignoreCase = true) || item.url.endsWith(".json", ignoreCase = true)
                        if (isJsonVod) {
                            repository.registerJsonVodSource(item.url, item.name, username = "github:$username")
                        } else if (existing != null) {
                            // Update existing source
                            repository.refresh(existing.source, ::showImportProgress)
                        } else {
                            // Import new source with github username tag
                            repository.importUrl(item.url, item.name, ::showImportProgress, username = "github:$username")
                        }
                    }.onSuccess {
                        successCount++
                    }.onFailure { error ->
                        debugLog.recordDebug("IPTV_BULK_IMPORT ITEM_FAIL | ${item.name} | ${error.message}")
                    }
                }
            }
            activeOperationSourceName = null
            finishLocalOperation()
            binding.importStatus.text = getString(R.string.iptv_source_bulk_import_complete, successCount)
            loadSources()
            setResult(RESULT_OK)
        }
    }

    private fun showBulkRefreshDialog() {
        if (operationGate.isBusy) return
        val refreshable = sources.filter {
            it.source.kind in listOf(
                IptvRepository.KIND_URL,
                IptvRepository.KIND_XTREAM,
                IptvRepository.KIND_STALKER,
            )
        }
        if (refreshable.isEmpty()) {
            binding.importStatus.setText(R.string.bulk_refresh_none_selected)
            return
        }
        val names = refreshable.map { it.source.name }.toTypedArray()
        val checked = BooleanArray(refreshable.size) { true }

        AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.bulk_refresh_title)
            .setMultiChoiceItems(names, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton(R.string.bulk_refresh_start) { _, _ ->
                val selected = refreshable.filterIndexed { index, _ -> checked[index] }
                if (selected.isNotEmpty()) {
                    startBulkRefresh(selected)
                } else {
                    binding.importStatus.setText(R.string.bulk_refresh_none_selected)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun startBulkRefresh(targets: List<IptvSourceSummary>) {
        if (!beginLocalOperation()) return
        lifecycleScope.launch {
            val total = targets.size
            var successCount = 0
            for ((index, summary) in targets.withIndex()) {
                activeOperationSourceName = summary.source.name
                binding.importStatus.text = getString(
                    R.string.bulk_refresh_progress,
                    index + 1,
                    total,
                    summary.source.name,
                )
                webManager?.updateLocalProgress(binding.importStatus.text.toString())
                withContext(Dispatchers.IO) {
                    runCatching {
                        repository.refresh(summary.source, ::showImportProgress)
                    }.onSuccess {
                        successCount++
                    }.onFailure { error ->
                        debugLog.recordDebug("IPTV_BULK_REFRESH ITEM_FAIL | ${summary.source.name} | ${error.message}")
                    }
                }
            }
            activeOperationSourceName = null
            finishLocalOperation()
            binding.importStatus.text = getString(R.string.bulk_refresh_completed, successCount)
            loadSources()
            setResult(RESULT_OK)
        }
    }

    private fun credentialField(hint: Int, variation: Int = InputType.TYPE_TEXT_VARIATION_NORMAL) =
        EditText(ContextThemeWrapper(this, R.style.Theme_TVApp_Dialog)).apply {
            this.hint = getString(hint)
            inputType = InputType.TYPE_CLASS_TEXT or variation
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_secondary))
            isSingleLine = true
        }

    private fun showSourceDialog(
        title: Int,
        fields: List<EditText>,
        submit: () -> Boolean,
    ) {
        val padding = (24 * resources.displayMetrics.density).toInt()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 2, padding, 0)
            fields.forEach { field -> addView(field) }
        }
        val dialog = AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(title)
            .setView(content)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                if (submit()) dialog.dismiss() else fields.firstOrNull { it.text.isNullOrBlank() }
                    ?.apply { error = getString(R.string.required_fields); requestFocus() }
            }
        }
        dialog.show()
    }

    private fun showSourceActions(summary: IptvSourceSummary) {
        if (operationGate.isBusy) return
        val actions = buildList {
            if (!BuildConfig.MOBILE_UI_ENABLED) {
                add(SourceAction.SELECT to getString(R.string.select_iptv_channels))
            }
            if (summary.source.kind != IptvRepository.KIND_DOCUMENT) {
                add(SourceAction.REFRESH to getString(R.string.refresh_iptv_source))
            }
            if (summary.source.kind == IptvRepository.KIND_URL) {
                add(SourceAction.EDIT_URL to getString(R.string.edit_iptv_source_url))
            }
            add(SourceAction.RENAME to getString(R.string.rename_iptv_source))
            val toggleLabel = if (summary.source.enabled) {
                getString(R.string.disable_iptv_source)
            } else {
                getString(R.string.enable_iptv_source)
            }
            add(SourceAction.TOGGLE_ENABLED to toggleLabel)
            add(SourceAction.PLAYBACK_OPTIONS to getString(R.string.iptv_source_playback_options))
            add(SourceAction.NETWORK_OPTIONS to getString(R.string.iptv_source_network_options))
            if (summary.source.kind == IptvRepository.KIND_XTREAM) add(SourceAction.ACCOUNT to getString(R.string.xtream_account_info))
            add(SourceAction.DELETE to getString(R.string.delete))
        }
        val padding = (20 * resources.displayMetrics.density).toInt()
        val actionViews = mutableListOf<TextView>()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 2, padding, 0)
            if (!BuildConfig.MOBILE_UI_ENABLED) {
                addView(TextView(this@IptvSourcesActivity).apply {
                    text = getString(
                        R.string.iptv_source_selection_summary,
                        summary.selectedChannelCount,
                        summary.channelCount,
                    )
                    setTextColor(getColor(R.color.text_secondary))
                    textSize = 14f
                    setPadding(4, 0, 4, padding / 2)
                })
            }
            actions.forEach { (_, label) ->
                addView(TextView(this@IptvSourcesActivity).apply {
                    text = label
                    setTextColor(getColor(R.color.text_primary))
                    textSize = 17f
                    gravity = Gravity.CENTER_VERTICAL
                    isFocusable = true
                    isClickable = true
                    setBackgroundResource(R.drawable.bg_focusable)
                    setPadding(padding, 0, padding, 0)
                    actionViews += this
                }, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (52 * resources.displayMetrics.density).toInt(),
                ).apply { topMargin = (6 * resources.displayMetrics.density).toInt() })
            }
        }
        val dialog = AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(summary.source.name)
            .setView(android.widget.ScrollView(this).apply { addView(content) })
            .setNegativeButton(R.string.close, null)
            .create()
        actionViews.forEach { view ->
            view.setOnClickListener {
                val index = actionViews.indexOf(view)
                dialog.dismiss()
                performSourceAction(summary, actions[index].first)
            }
        }
        dialog.setOnShowListener { actionViews.firstOrNull()?.requestFocus() }
        dialog.show()
    }

    private fun showJsonVodActions(summary: IptvSourceSummary) {
        if (operationGate.isBusy) return
        val items = arrayOf(
            getString(R.string.open_page),
            getString(R.string.refresh_iptv_source),
            getString(R.string.edit_iptv_source_url),
            getString(R.string.delete),
        )
        AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(summary.source.name)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        startActivity(
                            Intent(this, VodHomeActivity::class.java).apply {
                                putExtra("source", summary.source.id)
                            }
                        )
                    }
                    1 -> {
                        runImport("IPTV_JSON_VOD_REFRESH", summary.source.name) {
                            repository.refresh(summary.source)
                        }
                    }
                    2 -> promptSourceUrl(summary)
                    3 -> confirmDeleteSource(summary)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun performSourceAction(summary: IptvSourceSummary, action: SourceAction) {
        if (operationGate.isBusy) return
        selectedSourceId = summary.source.id
        when (action) {
            SourceAction.SELECT -> openChannelSelection(summary.source.id, summary.source.name)
            SourceAction.REFRESH -> runImport("IPTV_REFRESH", summary.source.name) {
                repository.refresh(summary.source)
            }
            SourceAction.RENAME -> promptSourceName(summary.source.name) { name ->
                renameSource(summary, name)
            }
            SourceAction.TOGGLE_ENABLED -> toggleSourceEnabled(summary)
            SourceAction.EDIT_URL -> promptSourceUrl(summary)
            SourceAction.DELETE -> confirmDeleteSource(summary)
            SourceAction.PLAYBACK_OPTIONS -> showSourcePlaybackOptions(summary)
            SourceAction.NETWORK_OPTIONS -> showSourceNetworkOptions(summary)
            SourceAction.ACCOUNT -> showXtreamAccount(summary)
        }
    }

    private fun toggleSourceEnabled(summary: IptvSourceSummary) {
        if (!beginLocalOperation()) return
        lifecycleScope.launch {
            val nextState = !summary.source.enabled
            val result = withContext(Dispatchers.IO) {
                runCatching { repository.setSourceEnabled(summary.source.id, nextState) }
            }
            finishLocalOperation()
            result.onSuccess {
                setResult(RESULT_OK)
                loadSources()
            }.onFailure(::showError)
        }
    }

    private fun showXtreamAccount(summary: IptvSourceSummary) {
        val info = TextView(ContextThemeWrapper(this, R.style.Theme_TVApp_Dialog)).apply {
            setTextColor(getColor(R.color.text_primary))
            textSize = 16f
            val padding = (24 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding, padding, padding)
            setText(R.string.loading)
        }
        val dialog = AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(getString(R.string.xtream_account_info) + " · " + summary.source.name)
            .setView(info).setNegativeButton(R.string.close, null).create()
        val job = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { repository.xtreamAccount(summary.source.id) } }
            result.onSuccess { account ->
                val unknown = getString(R.string.xtream_unknown)
                val expiry = account.expiresAtMillis?.let {
                    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it))
                } ?: unknown
                info.text = getString(R.string.xtream_account_details, account.status ?: unknown, expiry,
                    account.activeConnections?.toString() ?: unknown, account.maximumConnections?.toString() ?: unknown)
                loadSources()
            }.onFailure { info.setText(R.string.xtream_account_load_failed) }
        }
        dialog.setOnDismissListener { job.cancel() }
        dialog.show()
    }

    private fun showSourceNetworkOptions(summary: IptvSourceSummary) {
        val source = summary.source
        val fields = listOf(
            credentialField(R.string.iptv_default_user_agent).apply { setText(source.defaultUserAgent) },
            credentialField(R.string.iptv_default_referrer).apply { setText(source.defaultReferrer) },
            credentialField(R.string.iptv_default_origin).apply { setText(source.defaultOrigin) },
            credentialField(R.string.iptv_source_max_connections).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(source.maximumConnections?.toString())
            },
        )
        val padding = (20 * resources.displayMetrics.density).toInt()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
            addView(TextView(this@IptvSourcesActivity).apply {
                setTextColor(getColor(R.color.text_secondary))
                text = getString(R.string.iptv_source_network_hint,
                    source.reportedMaximumConnections?.toString() ?: getString(R.string.xtream_unknown))
            })
            fields.forEach { field ->
                addView(TextView(this@IptvSourcesActivity).apply {
                    text = field.hint
                    setTextColor(getColor(R.color.text_primary))
                    setPadding(0, padding / 2, 0, 0)
                })
                addView(field)
            }
        }
        val dialog = AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(getString(R.string.iptv_source_network_options) + " · " + source.name)
            .setView(android.widget.ScrollView(this).apply { addView(content) })
            .setPositiveButton(R.string.save, null).setNegativeButton(R.string.cancel, null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val values = fields.map { it.text.toString() }
                val maximumText = values[3].trim()
                val maximum = maximumText.toIntOrNull()
                if (maximumText.isNotEmpty() && (maximum == null || maximum <= 0)) {
                    fields[3].error = getString(R.string.iptv_invalid_connection_limit)
                    fields[3].requestFocus()
                    return@setOnClickListener
                }
                if (!beginLocalOperation()) return@setOnClickListener
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
                lifecycleScope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { repository.saveSourceNetworkOptions(source.id, values[0], values[1], values[2], maximum) }
                    }
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                    finishLocalOperation()
                    result.onSuccess { dialog.dismiss(); setResult(RESULT_OK); loadSources() }.onFailure(::showError)
                }
            }
            fields.first().requestFocus()
        }
        dialog.show()
    }

    private fun showSourcePlaybackOptions(summary: IptvSourceSummary) {
        val source = summary.source
        var options = com.tvapp.livetv.settings.IptvSourcePlaybackOptions(
            source.liveBufferSeconds, source.vodBufferSeconds, source.maximumVideoHeight, source.automaticRecovery,
            source.continuousLiveReconnect,
            source.liveReconnectLeadMillis,
        )
        val global = com.tvapp.livetv.settings.IptvPlaybackPreferencesStore(this).load()
        val padding = (16 * resources.displayMetrics.density).toInt()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 2, padding, padding / 2)
        }
        val refreshRows = mutableListOf<() -> Unit>()
        fun bufferLabel(value: Int) = if (value == 0) getString(R.string.automatic_abr)
            else getString(R.string.seconds_value, value)
        fun qualityLabel(value: Int) = if (value == 0) getString(R.string.iptv_quality_auto)
            else getString(R.string.iptv_maximum_video_height_value, value)
        fun inherited(value: String) = getString(R.string.inherit_playback_setting_value, value)
        fun <T> addChoice(title: Int, values: List<T?>, labels: List<String>, current: () -> T?, update: (T?) -> Unit) {
            val row = TextView(this).apply {
                textSize = 16f
                setTextColor(getColor(R.color.text_primary))
                gravity = Gravity.CENTER_VERTICAL
                setPadding(padding, padding / 2, padding, padding / 2)
                com.tvapp.livetv.ui.TvUiComponents.applyFocusableRow(this)
            }
            val refresh = { row.text = getString(title) + ": " + labels[values.indexOf(current()).coerceAtLeast(0)] }
            refreshRows += refresh
            refresh()
            row.setOnClickListener {
                AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
                    .setTitle(title)
                    .setSingleChoiceItems(labels.toTypedArray(), values.indexOf(current()).coerceAtLeast(0)) { dialog, index ->
                        update(values[index])
                        refresh()
                        dialog.dismiss()
                        row.requestFocus()
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
            content.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = padding / 2 })
        }
        val buffers = listOf<Int?>(null) + com.tvapp.livetv.settings.IptvPlaybackPreferences.BUFFER_OPTIONS
        val bufferLabels = listOf(inherited(bufferLabel(global.targetBufferSeconds))) + buffers.drop(1).map { bufferLabel(it!!) }
        addChoice(R.string.iptv_source_live_buffer, buffers, bufferLabels,
            { options.liveBufferSeconds }) { options = options.copy(liveBufferSeconds = it) }
        addChoice(R.string.iptv_source_vod_buffer, buffers, bufferLabels,
            { options.vodBufferSeconds }) { options = options.copy(vodBufferSeconds = it) }
        val heights = listOf<Int?>(null) + com.tvapp.livetv.settings.IptvPlaybackPreferences.QUALITY_HEIGHT_OPTIONS
        addChoice(R.string.iptv_maximum_video_height, heights,
            listOf(inherited(qualityLabel(global.maximumVideoHeight))) + heights.drop(1).map { qualityLabel(it!!) },
            { options.maximumVideoHeight }) { options = options.copy(maximumVideoHeight = it) }
        addChoice(R.string.iptv_automatic_recovery, listOf<Boolean?>(null, true, false),
            listOf(inherited(getString(if (global.automaticRecovery) R.string.on else R.string.off)), getString(R.string.on), getString(R.string.off)),
            { options.automaticRecovery }) { options = options.copy(automaticRecovery = it) }
        addChoice(R.string.iptv_continuous_live_reconnect, listOf<Boolean?>(false, true),
            listOf(getString(R.string.off), getString(R.string.on)),
            { options.continuousLiveReconnect }) { options = options.copy(continuousLiveReconnect = it == true) }
        val leads = (250..5_000 step 250).map { it as Int? }
        addChoice(R.string.iptv_live_reconnect_lead, leads,
            leads.map { getString(R.string.milliseconds_value, it!!) },
            { options.reconnectLeadMillis() }) { options = options.copy(liveReconnectLeadMillis = it ?: 3_000) }
        val scroll = android.widget.ScrollView(this).apply { addView(content) }
        val dialog = AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(getString(R.string.iptv_source_playback_options_title, source.name))
            .setView(scroll)
            .setPositiveButton(R.string.save, null)
            .setNeutralButton(R.string.reset_source_playback_options, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                options = com.tvapp.livetv.settings.IptvSourcePlaybackOptions()
                refreshRows.forEach { it() }
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                if (!beginLocalOperation()) return@setOnClickListener
                save.isEnabled = false
                lifecycleScope.launch {
                    val result = withContext(Dispatchers.IO) { runCatching { repository.saveSourcePlaybackOptions(source.id, options) } }
                    save.isEnabled = true
                    finishLocalOperation()
                    result.onSuccess {
                        dialog.dismiss()
                        setResult(RESULT_OK)
                        binding.importStatus.setText(R.string.iptv_source_playback_options_saved)
                        loadSources()
                    }.onFailure(::showError)
                }
            }
            content.getChildAt(0)?.requestFocus()
        }
        dialog.show()
    }

    private fun promptSourceUrl(summary: IptvSourceSummary) {
        val input = credentialField(R.string.iptv_url, InputType.TYPE_TEXT_VARIATION_URI).apply {
            setText(summary.source.location)
            selectAll()
        }
        val dialog = AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.edit_iptv_source_url)
            .setView(input)
            .setPositiveButton(R.string.update, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val url = input.text.toString().trim()
                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                    input.error = getString(R.string.iptv_url_required)
                    input.requestFocus()
                } else {
                    dialog.dismiss()
                    runImport("IPTV_URL_UPDATE", summary.source.name) {
                        repository.updateUrl(summary.source, url)
                    }
                }
            }
            input.requestFocus()
        }
        dialog.show()
    }

    private fun renameSource(summary: IptvSourceSummary, name: String) {
        if (!beginLocalOperation()) return
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { repository.rename(summary.source, name) }
            }
            finishLocalOperation()
            result.onSuccess {
                setResult(RESULT_OK)
                binding.importStatus.setText(R.string.iptv_source_renamed)
                loadSources()
            }.onFailure(::showError)
        }
    }

    private fun deleteSource(summary: IptvSourceSummary) {
        if (!beginLocalOperation()) return
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { repository.delete(summary.source) }
            }
            finishLocalOperation()
            result.onSuccess {
                debugLog.recordDebug(
                    "IPTV_SOURCE_DELETED | source=${summary.source.id}, kind=${summary.source.kind}",
                )
                setResult(RESULT_OK)
                binding.importStatus.setText(R.string.iptv_source_deleted)
                loadSources()
            }.onFailure(::showError)
        }
    }

    private fun runImport(
        event: String,
        sourceName: String,
        openSelectionAfter: Boolean = false,
        action: suspend ((IptvImportProgress) -> Unit) -> com.tvapp.livetv.data.IptvImportResult,
    ) {
        if (!beginLocalOperation()) return
        activeOperationSourceName = sourceName
        binding.importStatus.text = getString(
            R.string.iptv_source_progress,
            sourceName,
            getString(R.string.iptv_importing),
        )
        debugLog.recordDebug("$event START")
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { action(::showImportProgress) }
            }
            finishLocalOperation()
            result.onSuccess { imported ->
                debugLog.recordDebug(
                    "$event SUCCESS | source=${imported.sourceId}, channels=${imported.channelCount}",
                )
                binding.importStatus.text = getString(
                    R.string.iptv_source_import_complete,
                    imported.sourceName,
                    imported.channelCount,
                )
                activeOperationSourceName = null
                loadSources()
                setResult(RESULT_OK)
                if (openSelectionAfter) {
                    openChannelSelection(imported.sourceId, imported.sourceName)
                }
            }.onFailure { error ->
                debugLog.recordDebug("$event FAILURE | ${error.javaClass.name}: ${error.message}")
                activeOperationSourceName = null
                showError(error)
            }
        }
    }

    private fun loadSources() {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { repository.sources() } }
            result.onSuccess { loaded ->
                sources = loaded
                webManager?.updateLocalSources(loaded)
                val targetPos = selectedSourceId?.let { id -> loaded.indexOfFirst { it.source.id == id } }?.takeIf { it >= 0 }
                    ?: if (loaded.isEmpty()) -1 else selectedSourcePosition.coerceIn(0, loaded.lastIndex)
                selectedSourcePosition = targetPos
                if (targetPos >= 0) {
                    selectedSourceId = loaded.getOrNull(targetPos)?.source?.id
                }
                binding.sourceList.adapter = object : ArrayAdapter<IptvSourceSummary>(
                    this@IptvSourcesActivity,
                    R.layout.item_iptv_source,
                    loaded,
                ) {
                    override fun getView(
                        position: Int,
                        convertView: View?,
                        parent: android.view.ViewGroup,
                    ): View {
                        val view = convertView ?: layoutInflater.inflate(R.layout.item_iptv_source, parent, false)
                        val summary = getItem(position) ?: return view
                        val nameView = view.findViewById<TextView>(R.id.source_item_name)
                        val locationView = view.findViewById<TextView>(R.id.source_item_location)
                        val detailsView = view.findViewById<TextView>(R.id.source_item_details)

                        val githubBadge = if (summary.source.username?.startsWith("github:") == true) {
                            " · [${getString(R.string.github_badge, summary.source.username.removePrefix("github:"))}]"
                        } else ""
                        val disabledBadge = if (!summary.source.enabled) " · [${getString(R.string.iptv_source_disabled)}]" else ""
                        val title = "${summary.source.name} · ${sourceTypeLabel(summary.source.kind)}$githubBadge$disabledBadge"
                        nameView.text = title
                        nameView.setCompoundDrawablesRelativeWithIntrinsicBounds(
                            sourceIcon(summary.source.kind),
                            0,
                            0,
                            0,
                        )
                        nameView.compoundDrawablePadding = (8 * resources.displayMetrics.density).toInt()

                        val isUrlOrHasLocation = summary.source.kind == IptvRepository.KIND_URL ||
                            summary.source.location.startsWith("http://") ||
                            summary.source.location.startsWith("https://")
                        if (isUrlOrHasLocation && summary.source.location.isNotBlank()) {
                            locationView.text = summary.source.location
                            locationView.visibility = View.VISIBLE
                        } else {
                            locationView.visibility = View.GONE
                        }

                        val updatedAt = summary.source.lastUpdatedAt.takeIf { it > 0L }?.let {
                            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it))
                        } ?: getString(R.string.never)

                        val detailsText = when {
                            summary.source.kind == IptvRepository.KIND_JSON_VOD -> {
                                if (summary.vodCount > 0) {
                                    getString(R.string.iptv_source_vod_stats_line, summary.vodCount, updatedAt)
                                } else {
                                    getString(R.string.vod_archive_description)
                                }
                            }
                            summary.channelCount == 0 && summary.vodCount > 0 -> {
                                getString(R.string.iptv_source_vod_stats_line, summary.vodCount, updatedAt)
                            }
                            summary.channelCount > 0 && summary.vodCount > 0 -> {
                                getString(
                                    R.string.iptv_source_hybrid_stats_line,
                                    summary.channelCount,
                                    summary.selectedChannelCount,
                                    summary.vodCount,
                                    updatedAt,
                                )
                            }
                            else -> {
                                getString(
                                    R.string.iptv_source_stats_line,
                                    summary.channelCount,
                                    summary.selectedChannelCount,
                                    updatedAt,
                                )
                            }
                        }
                        detailsView.text = detailsText
                        view.alpha = if (summary.source.enabled) 1.0f else 0.55f
                        return view
                    }
                }
                if (selectedSourcePosition >= 0) {
                    binding.sourceList.setSelection(selectedSourcePosition)
                    binding.sourceList.post {
                        if (!isFinishing && !isDestroyed) {
                            binding.sourceList.requestFocus()
                            binding.sourceList.setSelection(selectedSourcePosition)
                        }
                    }
                }
                sourcesLoaded = true
                applySourceListEmptyState(loaded.size)
            }.onFailure(::showError)
        }
    }

    /**
     * UI-003: liste gerçekten boş olduğunda (ilk okuma bitmiş ve satır kalmamış)
     * iki dilli yönlendirme kartını gösterir ve alttaki ipucu satırını "nasıl
     * eklenir" yönlendirmesine çevirir. Yükleme sürerken kart gizli kalır; böylece
     * ekranda hiçbir zaman kanıtlanmamış bir "kaynak yok" iddiası durmaz.
     * Kart eylem düğmesi taşımaz: ekleme bu ekranın panel düğmeleriyle yapılır.
     */
    private fun applySourceListEmptyState(itemCount: Int) {
        val state = SourceListRules.emptyState(sourcesLoaded, itemCount)
        binding.sourceListEmptyPanel.visibility =
            if (state == SourceListEmptyState.Empty) View.VISIBLE else View.GONE
        binding.sourceListHintLine?.setText(
            when (SourceListRules.hintFor(state, inputProfile.hasDpadInput)) {
                SourceListHint.AddSource -> R.string.iptv_sources_empty_hint
                SourceListHint.RowActions -> R.string.iptv_source_remote_hint
                SourceListHint.RowActionsTouch -> R.string.source_list_touch_hint
            },
        )
    }

    private fun showError(error: Throwable) {
        binding.importStatus.text = error.message ?: error.javaClass.simpleName
    }

    /** Okuma aşaması on binlerce batch ilerlemesi üretebilir; ana thread'e saniyede
     *  ~8 güncellemeden fazlası arayüzü gereksiz şişirir. Diğer aşamalar her zaman iletilir. */
    private var lastProgressUiUpdateAt = 0L

    private fun showImportProgress(progress: IptvImportProgress) {
        val now = SystemClock.elapsedRealtime()
        if (progress.stage == IptvImportStage.READING &&
            now - lastProgressUiUpdateAt < PROGRESS_UPDATE_MIN_INTERVAL_MS
        ) {
            return
        }
        lastProgressUiUpdateAt = now
        val stage = when (progress.stage) {
            IptvImportStage.CONNECTING -> getString(R.string.iptv_import_connecting)
            IptvImportStage.READING -> getString(
                R.string.iptv_import_reading,
                progress.processedChannels,
            )
            IptvImportStage.SAVING -> getString(R.string.iptv_import_saving)
            IptvImportStage.FINISHING -> getString(R.string.iptv_import_finishing)
        }
        binding.root.post {
            binding.importStatus.text = activeOperationSourceName?.let { sourceName ->
                getString(R.string.iptv_source_progress, sourceName, stage)
            } ?: stage
            webManager?.updateLocalProgress(binding.importStatus.text.toString())
        }
    }

    private fun setBusy(busy: Boolean) {
        operationBusy = busy || operationGate.isBusy
        binding.root.keepScreenOn = operationBusy || webManager != null
        val editable = !operationBusy
        binding.importUrlButton.isEnabled = editable
        binding.importFileButton.isEnabled = editable
        binding.importXtreamButton.isEnabled = editable
        binding.importStalkerButton.isEnabled = editable
        binding.importGithubManifestButton?.isEnabled = editable
        binding.bulkRefreshButton?.isEnabled = editable
        binding.webManageButton.isEnabled = editable
        binding.sourceList.isEnabled = editable
        binding.importProgress.visibility = if (operationBusy) View.VISIBLE else View.GONE
        binding.importProgress.isIndeterminate = true
    }

    private fun beginLocalOperation(): Boolean {
        if (!operationGate.tryAcquire()) return false
        webManager?.updateLocalProgress(getString(R.string.iptv_importing))
        setBusy(true)
        return true
    }

    private suspend fun finishLocalOperation() {
        try {
            if (webManager != null) {
                withContext(Dispatchers.IO) { runCatching { repository.sources() } }
                    .onSuccess { webManager?.updateLocalSources(it) }
                webManager?.updateLocalProgress(getString(R.string.web_ready))
            }
        } finally {
            operationGate.release()
            setBusy(false)
        }
    }

    private fun sourceTypeLabel(kind: String): String = getString(
        when (kind) {
            IptvRepository.KIND_URL -> R.string.source_type_m3u_url
            IptvRepository.KIND_DOCUMENT -> R.string.source_type_m3u_file
            IptvRepository.KIND_XTREAM -> R.string.source_type_xtream
            IptvRepository.KIND_STALKER -> R.string.source_type_stalker
            IptvRepository.KIND_JSON_VOD -> R.string.vod_archive_label
            else -> R.string.source_type_m3u
        },
    )

    private fun sourceIcon(kind: String): Int = when (kind) {
        IptvRepository.KIND_URL -> R.drawable.ic_link
        IptvRepository.KIND_DOCUMENT -> R.drawable.ic_file
        IptvRepository.KIND_XTREAM -> R.drawable.ic_server
        IptvRepository.KIND_STALKER -> R.drawable.ic_portal
        IptvRepository.KIND_JSON_VOD -> R.drawable.ic_vod
        else -> R.drawable.ic_source_iptv
    }

    private fun sourceRowText(summary: IptvSourceSummary): String {
        val updatedAt = summary.source.lastUpdatedAt.takeIf { it > 0L }?.let {
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it))
        } ?: getString(R.string.never)
        return if (summary.source.kind == IptvRepository.KIND_URL) {
            getString(
                R.string.iptv_source_row_url_detailed,
                summary.source.name,
                sourceTypeLabel(summary.source.kind),
                summary.source.location,
                summary.channelCount,
                summary.selectedChannelCount,
                updatedAt,
            )
        } else {
            getString(
                R.string.iptv_source_row_detailed,
                summary.source.name,
                sourceTypeLabel(summary.source.kind),
                summary.channelCount,
                summary.selectedChannelCount,
                updatedAt,
            )
        }
    }

    private fun documentName(uri: Uri): String {
        var cursor: Cursor? = null
        return try {
            cursor = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            if (cursor?.moveToFirst() == true) cursor.getString(0) else uri.lastPathSegment.orEmpty()
        } finally {
            cursor?.close()
        }
    }

    private fun openChannelSelection(sourceId: Long, sourceName: String) {
        if (operationGate.isBusy) return
        selectChannels.launch(
            Intent(this, IptvChannelSelectionActivity::class.java)
                .putExtra(IptvChannelSelectionActivity.EXTRA_SOURCE_ID, sourceId)
                .putExtra(IptvChannelSelectionActivity.EXTRA_SOURCE_NAME, sourceName),
        )
    }

    private fun confirmDeleteSource(summary: IptvSourceSummary) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.delete_iptv_source_confirm, summary.source.name))
            .setPositiveButton(R.string.delete) { _, _ -> deleteSource(summary) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private enum class SourceAction { SELECT, REFRESH, EDIT_URL, RENAME, TOGGLE_ENABLED, DELETE, PLAYBACK_OPTIONS, NETWORK_OPTIONS, ACCOUNT }

    override fun dispatchKeyEvent(rawEvent: KeyEvent): Boolean {
        val event = rawEvent.asTvRemoteEvent()
        if (binding.sourceList.hasFocus()) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        sourceListLongPressHandled = false
                        sourceListLongPressJob?.cancel()
                        sourceListLongPressJob = lifecycleScope.launch {
                            delay(ViewConfiguration.getLongPressTimeout().toLong())
                            sourceListLongPressHandled = true
                            val pos = selectedSourcePosition.takeIf { it in sources.indices }
                                ?: binding.sourceList.selectedItemPosition.takeIf { it in sources.indices }
                            pos?.let { showSourceActions(sources[it]) }
                        }
                    } else if (event.action == KeyEvent.ACTION_UP) {
                        sourceListLongPressJob?.cancel()
                        if (sourceListLongPressHandled) {
                            sourceListLongPressHandled = false
                            return true
                        }
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onStop() {
        webStartJob?.cancel()
        stopWebManagement()
        super.onStop()
    }

    override fun onDestroy() {
        sourceListLongPressJob?.cancel()
        stopWebManagement()
        super.onDestroy()
    }

    private companion object {
        const val URL_SUCCESS_MESSAGE_MILLIS = 900L
        const val PROGRESS_UPDATE_MIN_INTERVAL_MS = 120L
    }
}

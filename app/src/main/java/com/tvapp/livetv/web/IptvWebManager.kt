package com.tvapp.livetv.web

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.view.KeyEvent
import com.tvapp.livetv.MainActivity
import com.tvapp.livetv.R
import com.tvapp.livetv.data.IptvImportProgress
import com.tvapp.livetv.data.IptvImportStage
import com.tvapp.livetv.data.IptvRepository
import com.tvapp.livetv.data.IptvSourceSummary
import com.tvapp.livetv.diagnostics.CrashReportStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID

internal class IptvWebManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val operationGate: IptvOperationGate,
    private val enableTimeout: Boolean = true,
    private val onState: (busy: Boolean, message: String, changed: Boolean) -> Unit,
    private val onExpired: () -> Unit,
) {
    private val repository = IptvRepository(context)
    private val channelRepository by lazy { com.tvapp.livetv.data.ChannelRepository(context) }
    private val parentalControlStore by lazy { com.tvapp.livetv.settings.ParentalControlStore(context) }
    private val healthChecker = IptvStreamHealthChecker(context)
    private var server: IptvWebServer? = null
    private var expiry: Job? = null
    private val sessionTimeout = WebSessionTimeout()
    private var stopped = false
    @Volatile private var message = context.getString(R.string.web_ready)
    @Volatile private var sources: List<IptvSourceSummary> = emptyList()

    fun updateLocalSources(loaded: List<IptvSourceSummary>) {
        sources = loaded
    }

    fun updateLocalProgress(status: String) {
        message = status
    }

    suspend fun start(): Pair<String, String> {
        val started = withContext(Dispatchers.IO) {
            IptvChannelHealthStore.ensureLoaded(context)
            sources = repository.sources()
            val addresses = NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .sortedBy { if (it.name.startsWith("wlan") || it.name.startsWith("eth")) 0 else 1 }
                .flatMap { it.inetAddresses.toList() }
            val address = addresses.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
                ?: error(context.getString(R.string.web_no_network))
            val labels = JSONObject()
            LABELS.forEach { (key, id) -> labels.put(key, context.getString(id)) }
            val page = context.resources.openRawResource(R.raw.iptv_web).bufferedReader().use { it.readText() }
                .replace("__LABELS__", labels.toString().replace("<", "\\u003c"))
            IptvWebServer(
                address = address,
                page = page,
                onPaired = sessionTimeout::touch,
                secondaryCodeVerifier = { candidate ->
                    com.tvapp.livetv.settings.WebAdminPreferencesStore(context).verifyPermanentPassword(candidate)
                },
                api = ::api,
            ).also {
                synchronized(this@IptvWebManager) {
                    if (stopped) { it.close(); throw CancellationException("Screen closed") }
                    server = it
                }
            }
        }
        started.start()
        sessionTimeout.touch()
        if (enableTimeout) {
            expiry = scope.launch {
                while (true) {
                    delay(1_000)
                    if (sessionTimeout.isExpired(operationGate.isBusy)) {
                        stop()
                        onExpired()
                        break
                    }
                }
            }
        }
        return started.url to started.pairingCode
    }

    fun currentSession(): Pair<String, String>? = server?.let { it.url to it.pairingCode }

    fun isAlive(): Boolean = !stopped && server?.isAlive() == true

    fun stop() {
        healthChecker.stopCheck()
        synchronized(this) { stopped = true; server?.close(); server = null }
        expiry?.cancel()
        expiry = null
    }

    private suspend fun api(path: String, data: JSONObject): WebReply {
        if (path == "/state") {
            val rows = JSONArray()
            sources.forEach { summary ->
                val source = summary.source
                rows.put(JSONObject().put("id", source.id).put("name", source.name)
                    .put("kind", source.kind).put("enabled", source.enabled).put("channels", summary.channelCount)
                    .put("selected", summary.selectedChannelCount).put("updated", source.lastUpdatedAt)
                    .put("canRefresh", source.kind != IptvRepository.KIND_DOCUMENT)
                    .put("url", if (source.kind == IptvRepository.KIND_URL) source.location else ""))
            }
            return WebReply(200, JSONObject().put("sources", rows).put("busy", operationGate.isBusy).put("message", message).toString())
        }
        val action = data.optString("action")
        youtubeCanliKomutuIsle(action, data)?.let { return it }
        if (action == "github_manifest") {
            sessionTimeout.touch()
            val user = data.optString("username", com.tvapp.livetv.data.GithubManifestRepository.DEFAULT_USER)
            val file = data.optString("file", com.tvapp.livetv.data.GithubManifestRepository.DEFAULT_FILE)
            val result = com.tvapp.livetv.data.GithubManifestRepository().fetchManifest(user, file)
            val itemsArray = JSONArray()
            result.getOrNull()?.forEach { item ->
                itemsArray.put(
                    JSONObject()
                        .put("name", item.name)
                        .put("url", item.url)
                        .put("poster", item.poster.orEmpty())
                        .put("description", item.description.orEmpty())
                        .put("format", item.sourceFormat.orEmpty())
                )
            }
            val replyJson = JSONObject()
                .put("success", result.isSuccess)
                .put("items", itemsArray)
            if (result.isFailure) {
                replyJson.put("error", result.exceptionOrNull()?.message.orEmpty())
            }
            return WebReply(200, replyJson.toString())
        }
        if (action == "toggle_source_enabled") {
            sessionTimeout.touch()
            val id = data.optLong("id")
            val targetSource = repository.sources().firstOrNull { it.source.id == id }?.source
            if (targetSource != null) {
                withContext(Dispatchers.IO) {
                    repository.setSourceEnabled(id, !targetSource.enabled)
                    sources = repository.sources()
                }
                degisiklikBildir()
                return WebReply(200, JSONObject().put("success", true).put("enabled", !targetSource.enabled).toString())
            }
            return WebReply(404, JSONObject().put("error", "Source not found").toString())
        }
        if (action == "source_categories") {
            sessionTimeout.touch()
            val sourceId = data.optLong("sourceId")
            val cats = withContext(Dispatchers.IO) { repository.sourceCategories(sourceId) }
            val catArr = JSONArray()
            cats.forEach { catArr.put(it) }
            return WebReply(200, JSONObject().put("categories", catArr).toString())
        }
        if (action == "source_channels") {
            sessionTimeout.touch()
            val sourceId = data.optLong("sourceId")
            val rawCategory = data.optString("category")
            val category = if (rawCategory.isBlank() || rawCategory == "ALL") null else rawCategory
            val query = data.optString("query").trim()
            val selectedOnly = data.optBoolean("selectedOnly", false)
            val healthFilter = data.optString("healthFilter", "all")
            val page = data.optInt("page", 0).coerceAtLeast(0)
            val pageSize = data.optInt("pageSize", 100).coerceIn(20, 1000)

            val sonuc = withContext(Dispatchers.IO) {
                val seciliSayisi = repository.selectedChannelCount(sourceId)
                if (healthFilter == "all") {
                    val count = repository.selectionCount(sourceId, category, query, selectedOnly)
                    val maxPage = if (count == 0) 0 else (count - 1) / pageSize
                    val guvenliSayfa = page.coerceAtMost(maxPage)
                    val list = repository.selectionPage(sourceId, category, query, selectedOnly, pageSize, guvenliSayfa * pageSize)
                    KaynakSayfaSonucu(count, guvenliSayfa, seciliSayisi, list)
                } else {
                    val eslesenler = kaynakFiltreliKanallariTopla(
                        kaynakId = sourceId,
                        kategori = category,
                        sorgu = query,
                        sadeceSecililer = selectedOnly,
                        saglikFiltresi = healthFilter,
                    )
                    val maxPage = if (eslesenler.isEmpty()) 0 else (eslesenler.size - 1) / pageSize
                    val guvenliSayfa = page.coerceAtMost(maxPage)
                    KaynakSayfaSonucu(eslesenler.size, guvenliSayfa, seciliSayisi, eslesenler.drop(guvenliSayfa * pageSize).take(pageSize))
                }
            }

            val arr = JSONArray()
            sonuc.kanallar.forEach { c ->
                val health = healthChecker.resultFor(c.sourceKey)
                arr.put(
                    JSONObject()
                        .put("key", c.sourceKey)
                        .put("name", c.displayName)
                        .put("group", c.groupTitle.orEmpty())
                        .put("selected", c.selected)
                        .put("logo", c.logoUrl.orEmpty())
                        .put("health", health?.status?.wireValue.orEmpty())
                        .put("healthDetail", health?.detail.orEmpty())
                )
            }
            return WebReply(200, JSONObject()
                .put("total", sonuc.toplam)
                .put("selectedTotal", sonuc.seciliToplam)
                .put("page", sonuc.sayfa)
                .put("pageSize", pageSize)
                .put("channels", arr)
                .toString())
        }
        if (action == "set_channel_selection") {
            sessionTimeout.touch()
            val selected = data.optBoolean("selected", true)
            val sourceId = data.optLong("sourceId", -1L)
            val keys = jsonAnahtarListesi(data.optJSONArray("keys"))
            var kaynakOtomatikAktifEdildi = false
            if (keys.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    repository.setChannelsSelected(keys, selected)
                    if (selected) {
                        kaynakOtomatikAktifEdildi = secilenKaynagiGerekirseEtkinlestir(sourceId, keys)
                    }
                    sources = repository.sources()
                }
                degisiklikBildir()
            }
            return WebReply(
                200,
                JSONObject()
                    .put("success", true)
                    .put("count", keys.size)
                    .put("sourceAutoEnabled", kaynakOtomatikAktifEdildi)
                    .toString(),
            )
        }
        if (action == "play_channel") {
            sessionTimeout.touch()
            val key = data.optString("key").trim()
            if (key.isBlank()) return WebReply(400, JSONObject().put("success", false).toString())
            val kanalAdi = withContext(Dispatchers.IO) {
                repository.channel(key)?.displayName
                    ?: channelRepository.channels(includeHidden = true)
                        .getOrElse { emptyList() }
                        .firstOrNull { it.sourceKey == key }
                        ?.displayName
            } ?: return WebReply(404, JSONObject().put("success", false).put("error", "Channel not found").toString())

            val canliIletildi = WebAdminHost.kanalOynatmaIstegiGonder(key)
            if (!canliIletildi) {
                runCatching {
                    val intent = Intent(context, MainActivity::class.java).apply {
                        setData(Uri.parse("tvapp://channel?sourceKey=${Uri.encode(key)}"))
                        addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                Intent.FLAG_ACTIVITY_CLEAR_TOP,
                        )
                    }
                    context.startActivity(intent)
                }
            }
            return WebReply(
                200,
                JSONObject()
                    .put("success", true)
                    .put("name", kanalAdi)
                    .toString(),
            )
        }
        if (action == "play_channel_pip") {
            sessionTimeout.touch()
            val key = data.optString("key").trim()
            if (key.isBlank()) return WebReply(400, JSONObject().put("success", false).toString())
            val kanal = withContext(Dispatchers.IO) {
                repository.channel(key)
                    ?: channelRepository.channels(includeHidden = true)
                        .getOrElse { emptyList() }
                        .firstOrNull { it.sourceKey == key }
            } ?: return WebReply(404, JSONObject().put("success", false).put("error", "Channel not found").toString())
            if (kanal.source != com.tvapp.livetv.model.LiveChannel.Source.IPTV || kanal.isVodContent()) {
                return WebReply(400, JSONObject().put("success", false).toString())
            }
            val canliIletildi = WebAdminHost.pipOynatmaIstegiGonder(key)
            if (!canliIletildi) {
                runCatching {
                    val intent = Intent(context, MainActivity::class.java).apply {
                        setData(Uri.parse("tvapp://channel?sourceKey=${Uri.encode(key)}&pip=1"))
                        addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                Intent.FLAG_ACTIVITY_CLEAR_TOP,
                        )
                    }
                    context.startActivity(intent)
                }
            }
            return WebReply(
                200,
                JSONObject()
                    .put("success", true)
                    .put("name", kanal.displayName)
                    .toString(),
            )
        }
        if (action == "remote_key") {
            sessionTimeout.touch()
            val keyCode = data.optInt("keyCode", -1)
            val longPress = data.optBoolean("longPress", false)
            if (keyCode !in IZINLI_KUMANDA_TUSLARI) {
                return WebReply(400, JSONObject().put("success", false).toString())
            }
            val iletildi = WebAdminHost.kumandaTusuIstegiGonder(keyCode, longPress)
            return WebReply(
                200,
                JSONObject()
                    .put("success", true)
                    .put("delivered", iletildi)
                    .toString(),
            )
        }
        if (action == "remote_volume") {
            sessionTimeout.touch()
            val dir = data.optString("direction", "").lowercase()
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return WebReply(500, JSONObject().put("success", false).toString())
            val adjust = when (dir) {
                "up" -> AudioManager.ADJUST_RAISE
                "down" -> AudioManager.ADJUST_LOWER
                "mute" -> AudioManager.ADJUST_TOGGLE_MUTE
                else -> return WebReply(400, JSONObject().put("success", false).toString())
            }
            runCatching {
                audioManager.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    adjust,
                    AudioManager.FLAG_SHOW_UI,
                )
            }
            return WebReply(200, JSONObject().put("success", true).toString())
        }
        if (action == "xmltv_list") {
            sessionTimeout.touch()
            val ozetler = withContext(Dispatchers.IO) {
                com.tvapp.livetv.data.XmlTvRepository(context).sourceSummaries()
            }
            val arr = JSONArray()
            ozetler.forEach { item ->
                val s = item.source
                arr.put(
                    JSONObject()
                        .put("id", s.id)
                        .put("name", s.name)
                        .put("kind", s.kind)
                        .put("url", if (s.kind == com.tvapp.livetv.data.XmlTvRepository.KIND_URL) s.location else "")
                        .put("enabled", s.enabled)
                        .put("channels", item.channelCount)
                        .put("programs", item.programCount)
                        .put("updated", s.lastUpdatedAt)
                        .put("error", s.lastError.orEmpty()),
                )
            }
            return WebReply(200, JSONObject().put("sources", arr).toString())
        }
        if (action == "xmltv_add") {
            sessionTimeout.touch()
            val url = runCatching { httpUrl(data) }.getOrNull()
                ?: return WebReply(400, JSONObject().put("success", false).toString())
            val name = data.optString("name").trim().takeIf { it.isNotBlank() }
            val importedCount = withContext(Dispatchers.IO) {
                runCatching {
                    com.tvapp.livetv.data.XmlTvRepository(context).importUrl(url, nameOverride = name)
                }.getOrElse { -1 }
            }
            if (importedCount < 0) {
                return WebReply(400, JSONObject().put("success", false).toString())
            }
            degisiklikBildir()
            return WebReply(200, JSONObject().put("success", true).put("count", importedCount).toString())
        }
        if (action == "xmltv_refresh") {
            sessionTimeout.touch()
            val id = data.optLong("id", -1L)
            if (id <= 0L) return WebReply(400, JSONObject().put("success", false).toString())
            val importedCount = withContext(Dispatchers.IO) {
                val repo = com.tvapp.livetv.data.XmlTvRepository(context)
                val source = repo.sources().firstOrNull { it.id == id } ?: return@withContext -1
                runCatching { repo.refreshSource(source) }.getOrElse { -2 }
            }
            if (importedCount < 0) {
                return WebReply(400, JSONObject().put("success", false).toString())
            }
            degisiklikBildir()
            return WebReply(200, JSONObject().put("success", true).put("count", importedCount).toString())
        }
        if (action == "xmltv_toggle") {
            sessionTimeout.touch()
            val id = data.optLong("id", -1L)
            val enabled = data.optBoolean("enabled", true)
            if (id <= 0L) return WebReply(400, JSONObject().put("success", false).toString())
            withContext(Dispatchers.IO) {
                com.tvapp.livetv.data.XmlTvRepository(context).setSourceEnabled(id, enabled)
            }
            degisiklikBildir()
            return WebReply(200, JSONObject().put("success", true).toString())
        }
        if (action == "xmltv_delete") {
            sessionTimeout.touch()
            val id = data.optLong("id", -1L)
            if (id <= 0L) return WebReply(400, JSONObject().put("success", false).toString())
            withContext(Dispatchers.IO) {
                com.tvapp.livetv.data.XmlTvRepository(context).deleteSource(id)
            }
            degisiklikBildir()
            return WebReply(200, JSONObject().put("success", true).toString())
        }
        if (action == "remote_text") {
            sessionTimeout.touch()
            val text = data.optString("text")
            val replace = data.optBoolean("replace", false)
            val submit = data.optBoolean("submit", false)
            val delivered = WebAdminHost.aktifInputaMetinGonder(
                metin = text,
                temizle = replace,
                enterGonder = submit,
            )
            return WebReply(
                200,
                JSONObject()
                    .put("success", true)
                    .put("delivered", delivered)
                    .toString(),
            )
        }
        if (action == "youtube_pip_start") {
            sessionTimeout.touch()
            val rawUrl = data.optString("url")
            val videoId = YoutubeAdresCozumleyici.videoIdCoz(rawUrl)
                ?: return WebReply(400, JSONObject().put("success", false).toString())
            val delivered = WebAdminHost.youtubePipIstegiGonder(videoId)
            return WebReply(
                200,
                JSONObject()
                    .put("success", true)
                    .put("videoId", videoId)
                    .put("delivered", delivered)
                    .toString(),
            )
        }
        if (action == "youtube_pip_stop") {
            sessionTimeout.touch()
            WebAdminHost.youtubePipIstegiGonder(null)
            return WebReply(200, JSONObject().put("success", true).toString())
        }
        if (action == "remote_bring_front") {
            sessionTimeout.touch()
            runCatching {
                val intent = Intent(context, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP,
                    )
                }
                context.startActivity(intent)
            }
            return WebReply(200, JSONObject().put("success", true).toString())
        }
        if (action == "xmltv_list") {
            sessionTimeout.touch()
            val ozetler = withContext(Dispatchers.IO) {
                com.tvapp.livetv.data.XmlTvRepository(context).sourceSummaries()
            }
            val arr = JSONArray()
            ozetler.forEach { item ->
                val s = item.source
                arr.put(
                    JSONObject()
                        .put("id", s.id)
                        .put("name", s.name)
                        .put("kind", s.kind)
                        .put("url", if (s.kind == com.tvapp.livetv.data.XmlTvRepository.KIND_URL) s.location else "")
                        .put("enabled", s.enabled)
                        .put("channels", item.channelCount)
                        .put("programs", item.programCount)
                        .put("updated", s.lastUpdatedAt)
                        .put("error", s.lastError.orEmpty()),
                )
            }
            return WebReply(200, JSONObject().put("sources", arr).toString())
        }
        if (action == "xmltv_add") {
            sessionTimeout.touch()
            val url = runCatching { httpUrl(data) }.getOrNull()
                ?: return WebReply(400, JSONObject().put("success", false).toString())
            val name = data.optString("name").trim().takeIf { it.isNotBlank() }
            val importedCount = withContext(Dispatchers.IO) {
                runCatching {
                    com.tvapp.livetv.data.XmlTvRepository(context).importUrl(url, nameOverride = name)
                }.getOrElse { -1 }
            }
            if (importedCount < 0) {
                return WebReply(400, JSONObject().put("success", false).toString())
            }
            degisiklikBildir()
            return WebReply(200, JSONObject().put("success", true).put("count", importedCount).toString())
        }
        if (action == "xmltv_refresh") {
            sessionTimeout.touch()
            val id = data.optLong("id", -1L)
            if (id <= 0L) return WebReply(400, JSONObject().put("success", false).toString())
            val importedCount = withContext(Dispatchers.IO) {
                val repo = com.tvapp.livetv.data.XmlTvRepository(context)
                val source = repo.sources().firstOrNull { it.id == id } ?: return@withContext -1
                runCatching { repo.refreshSource(source) }.getOrElse { -2 }
            }
            if (importedCount < 0) {
                return WebReply(400, JSONObject().put("success", false).toString())
            }
            degisiklikBildir()
            return WebReply(200, JSONObject().put("success", true).put("count", importedCount).toString())
        }
        if (action == "xmltv_toggle") {
            sessionTimeout.touch()
            val id = data.optLong("id", -1L)
            val enabled = data.optBoolean("enabled", true)
            if (id <= 0L) return WebReply(400, JSONObject().put("success", false).toString())
            withContext(Dispatchers.IO) {
                com.tvapp.livetv.data.XmlTvRepository(context).setSourceEnabled(id, enabled)
            }
            degisiklikBildir()
            return WebReply(200, JSONObject().put("success", true).toString())
        }
        if (action == "xmltv_delete") {
            sessionTimeout.touch()
            val id = data.optLong("id", -1L)
            if (id <= 0L) return WebReply(400, JSONObject().put("success", false).toString())
            withContext(Dispatchers.IO) {
                com.tvapp.livetv.data.XmlTvRepository(context).deleteSource(id)
            }
            degisiklikBildir()
            return WebReply(200, JSONObject().put("success", true).toString())
        }
        if (action == "remote_text") {
            sessionTimeout.touch()
            val text = data.optString("text")
            val replace = data.optBoolean("replace", false)
            val submit = data.optBoolean("submit", false)
            val delivered = WebAdminHost.aktifInputaMetinGonder(
                metin = text,
                temizle = replace,
                enterGonder = submit,
            )
            return WebReply(
                200,
                JSONObject()
                    .put("success", true)
                    .put("delivered", delivered)
                    .toString(),
            )
        }
        if (action == "youtube_pip_start") {
            sessionTimeout.touch()
            val rawUrl = data.optString("url")
            val videoId = YoutubeAdresCozumleyici.videoIdCoz(rawUrl)
                ?: return WebReply(400, JSONObject().put("success", false).toString())
            val delivered = WebAdminHost.youtubePipIstegiGonder(videoId)
            return WebReply(
                200,
                JSONObject()
                    .put("success", true)
                    .put("videoId", videoId)
                    .put("delivered", delivered)
                    .toString(),
            )
        }
        if (action == "youtube_pip_stop") {
            sessionTimeout.touch()
            WebAdminHost.youtubePipIstegiGonder(null)
            return WebReply(200, JSONObject().put("success", true).toString())
        }
        if (action == "remote_state") {
            sessionTimeout.touch()
            val durum = WebAdminHost.canliDurumOku()
            return WebReply(
                200,
                JSONObject()
                    .put("channelName", durum.kanalAdi)
                    .put("channelNumber", durum.kanalNo)
                    .put("program", durum.programAdi)
                    .put("pipActive", durum.pipAktif)
                    .put("pipChannelName", durum.pipKanalAdi)
                    .put("pipAudioActive", durum.pipSesAktif)
                    .put("multiViewActive", durum.multiViewAktif)
                    .toString(),
            )
        }
        if (action == "watch_stats") {
            sessionTimeout.touch()
            val ozet = withContext(Dispatchers.IO) {
                com.tvapp.livetv.data.IzlemeIstatistikStore(context).ozetOlustur()
            }
            val kanallarArr = JSONArray()
            ozet.enCokIzlenenKanallar.forEach { k ->
                kanallarArr.put(
                    JSONObject()
                        .put("name", k.kanalAdi)
                        .put("source", k.kaynakTuru)
                        .put("category", k.kategori)
                        .put("seconds", k.toplamSaniye)
                        .put("count", k.izlenmeSayisi),
                )
            }
            val katArr = JSONArray()
            ozet.enCokIzlenenKategoriler.forEach { c ->
                katArr.put(
                    JSONObject()
                        .put("category", c.kategori)
                        .put("seconds", c.toplamSaniye),
                )
            }
            return WebReply(
                200,
                JSONObject()
                    .put("totalSeconds", ozet.toplamSaniye)
                    .put("todaySeconds", ozet.bugunSaniye)
                    .put("last7DaysSeconds", ozet.son7GunSaniye)
                    .put("totalTunes", ozet.toplamGecis)
                    .put("tifSeconds", ozet.uyduSaniye)
                    .put("iptvSeconds", ozet.iptvSaniye)
                    .put("topChannels", kanallarArr)
                    .put("topCategories", katArr)
                    .toString(),
            )
        }
        if (action == "watch_stats_clear") {
            sessionTimeout.touch()
            withContext(Dispatchers.IO) {
                com.tvapp.livetv.data.IzlemeIstatistikStore(context).temizle()
            }
            return WebReply(200, JSONObject().put("success", true).toString())
        }
        if (action == "xmltv_list") {
            sessionTimeout.touch()
            val ozetler = withContext(Dispatchers.IO) {
                com.tvapp.livetv.data.XmlTvRepository(context).sourceSummaries()
            }
            val arr = JSONArray()
            ozetler.forEach { item ->
                val s = item.source
                arr.put(
                    JSONObject()
                        .put("id", s.id)
                        .put("name", s.name)
                        .put("kind", s.kind)
                        .put("url", if (s.kind == com.tvapp.livetv.data.XmlTvRepository.KIND_URL) s.location else "")
                        .put("enabled", s.enabled)
                        .put("channels", item.channelCount)
                        .put("programs", item.programCount)
                        .put("updated", s.lastUpdatedAt)
                        .put("error", s.lastError.orEmpty()),
                )
            }
            return WebReply(200, JSONObject().put("sources", arr).toString())
        }
        if (action == "xmltv_add") {
            sessionTimeout.touch()
            val url = runCatching { httpUrl(data) }.getOrNull()
                ?: return WebReply(400, JSONObject().put("success", false).toString())
            val name = data.optString("name").trim().takeIf { it.isNotBlank() }
            val importedCount = withContext(Dispatchers.IO) {
                runCatching {
                    com.tvapp.livetv.data.XmlTvRepository(context).importUrl(url, nameOverride = name)
                }.getOrElse { -1 }
            }
            if (importedCount < 0) {
                return WebReply(400, JSONObject().put("success", false).toString())
            }
            degisiklikBildir()
            return WebReply(200, JSONObject().put("success", true).put("count", importedCount).toString())
        }
        if (action == "xmltv_refresh") {
            sessionTimeout.touch()
            val id = data.optLong("id", -1L)
            if (id <= 0L) return WebReply(400, JSONObject().put("success", false).toString())
            val importedCount = withContext(Dispatchers.IO) {
                val repo = com.tvapp.livetv.data.XmlTvRepository(context)
                val source = repo.sources().firstOrNull { it.id == id } ?: return@withContext -1
                runCatching { repo.refreshSource(source) }.getOrElse { -2 }
            }
            if (importedCount < 0) {
                return WebReply(400, JSONObject().put("success", false).toString())
            }
            degisiklikBildir()
            return WebReply(200, JSONObject().put("success", true).put("count", importedCount).toString())
        }
        if (action == "xmltv_toggle") {
            sessionTimeout.touch()
            val id = data.optLong("id", -1L)
            val enabled = data.optBoolean("enabled", true)
            if (id <= 0L) return WebReply(400, JSONObject().put("success", false).toString())
            withContext(Dispatchers.IO) {
                com.tvapp.livetv.data.XmlTvRepository(context).setSourceEnabled(id, enabled)
            }
            degisiklikBildir()
            return WebReply(200, JSONObject().put("success", true).toString())
        }
        if (action == "xmltv_delete") {
            sessionTimeout.touch()
            val id = data.optLong("id", -1L)
            if (id <= 0L) return WebReply(400, JSONObject().put("success", false).toString())
            withContext(Dispatchers.IO) {
                com.tvapp.livetv.data.XmlTvRepository(context).deleteSource(id)
            }
            degisiklikBildir()
            return WebReply(200, JSONObject().put("success", true).toString())
        }
        if (action == "remote_text") {
            sessionTimeout.touch()
            val text = data.optString("text")
            val replace = data.optBoolean("replace", false)
            val submit = data.optBoolean("submit", false)
            val delivered = WebAdminHost.aktifInputaMetinGonder(
                metin = text,
                temizle = replace,
                enterGonder = submit,
            )
            return WebReply(
                200,
                JSONObject()
                    .put("success", true)
                    .put("delivered", delivered)
                    .toString(),
            )
        }
        if (action == "youtube_pip_start") {
            sessionTimeout.touch()
            val rawUrl = data.optString("url")
            val videoId = YoutubeAdresCozumleyici.videoIdCoz(rawUrl)
                ?: return WebReply(400, JSONObject().put("success", false).toString())
            val delivered = WebAdminHost.youtubePipIstegiGonder(videoId)
            return WebReply(
                200,
                JSONObject()
                    .put("success", true)
                    .put("videoId", videoId)
                    .put("delivered", delivered)
                    .toString(),
            )
        }
        if (action == "youtube_pip_stop") {
            sessionTimeout.touch()
            WebAdminHost.youtubePipIstegiGonder(null)
            return WebReply(200, JSONObject().put("success", true).toString())
        }
        if (action == "delete_catalog_channels") {
            sessionTimeout.touch()
            val explicitKeys = jsonAnahtarListesi(data.optJSONArray("keys"))
            val onlyBroken = data.optBoolean("onlyBroken", false)
            val sourceId = data.optLong("sourceId", -1L)
            val targetKeys = if (explicitKeys.isNotEmpty()) {
                explicitKeys
            } else if (onlyBroken && sourceId > 0L) {
                val rawCategory = data.optString("category")
                val category = if (rawCategory.isBlank() || rawCategory == "ALL") null else rawCategory
                val query = data.optString("query").trim()
                val selectedOnly = data.optBoolean("selectedOnly", false)
                withContext(Dispatchers.IO) {
                    kaynakFiltreliKanallariTopla(
                        kaynakId = sourceId,
                        kategori = category,
                        sorgu = query,
                        sadeceSecililer = selectedOnly,
                        saglikFiltresi = "broken",
                    ).map { it.sourceKey }
                }
            } else if (onlyBroken) {
                healthChecker.allBrokenKeys().toList()
            } else {
                emptyList()
            }
            val deleted = if (targetKeys.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    val count = repository.deleteChannels(targetKeys)
                    IptvChannelHealthStore.removeKeys(context, targetKeys)
                    sources = repository.sources()
                    count
                }
            } else 0
            if (deleted > 0) degisiklikBildir()
            return WebReply(200, JSONObject().put("success", true).put("deleted", deleted).toString())
        }
        if (action == "editor_reorder") {
            sessionTimeout.touch()
            val toKey = data.optString("toKey")
            val konum = if (data.optString("position", "before").equals("after", ignoreCase = true)) {
                BirakmaKonumu.ALT
            } else {
                BirakmaKonumu.UST
            }
            val tasinacakAnahtarlar = jsonAnahtarListesi(data.optJSONArray("keys")).ifEmpty {
                listOfNotNull(data.optString("fromKey").takeIf(String::isNotBlank))
            }.toSet()
            if (tasinacakAnahtarlar.isEmpty() || toKey.isBlank() || toKey in tasinacakAnahtarlar) {
                return WebReply(200, JSONObject().put("success", false).toString())
            }
            val moved = withContext(Dispatchers.IO) {
                val mevcutSira = channelRepository.channels(includeHidden = true)
                    .getOrElse { emptyList() }
                    .map { it.sourceKey }
                val yeniSira = WebKanalDuzenleyiciMantigi.blokTasiHedefKanala(
                    mevcutSira = mevcutSira,
                    tasinacakAnahtarlar = tasinacakAnahtarlar,
                    hedefAnahtar = toKey,
                    konum = konum,
                )
                if (yeniSira == mevcutSira) return@withContext false
                channelRepository.replaceOrder(yeniSira)
                true
            }
            if (moved) degisiklikBildir()
            return WebReply(200, JSONObject().put("success", moved).toString())
        }
        if (action == "editor_move_to_number") {
            sessionTimeout.touch()
            val tasinacakAnahtarlar = jsonAnahtarListesi(data.optJSONArray("keys")).ifEmpty {
                listOfNotNull(data.optString("key").takeIf(String::isNotBlank))
            }.toSet()
            val hedefNumara = data.optInt("targetNumber", -1)
            if (tasinacakAnahtarlar.isEmpty() || hedefNumara <= 0) {
                return WebReply(400, JSONObject().put("success", false).toString())
            }
            val moved = withContext(Dispatchers.IO) {
                val mevcutSira = channelRepository.channels(includeHidden = true)
                    .getOrElse { emptyList() }
                    .map { it.sourceKey }
                if (mevcutSira.isEmpty()) return@withContext false
                val guvenliNumara = hedefNumara.coerceIn(1, mevcutSira.size)
                channelRepository.moveChannelsToNumber(tasinacakAnahtarlar, guvenliNumara, mevcutSira)
                true
            }
            if (moved) degisiklikBildir()
            return WebReply(200, JSONObject().put("success", moved).toString())
        }
        if (action == "editor_move_step") {
            sessionTimeout.touch()
            val tasinacakAnahtarlar = jsonAnahtarListesi(data.optJSONArray("keys")).ifEmpty {
                listOfNotNull(data.optString("key").takeIf(String::isNotBlank))
            }.toSet()
            val adim = data.optInt("offset", 0)
            if (tasinacakAnahtarlar.isEmpty() || adim == 0) {
                return WebReply(200, JSONObject().put("success", false).toString())
            }
            val moved = withContext(Dispatchers.IO) {
                val mevcutSira = channelRepository.channels(includeHidden = true)
                    .getOrElse { emptyList() }
                    .map { it.sourceKey }
                val yeniSira = WebKanalDuzenleyiciMantigi.blokAdimTasi(mevcutSira, tasinacakAnahtarlar, adim)
                if (yeniSira == mevcutSira) return@withContext false
                channelRepository.replaceOrder(yeniSira)
                true
            }
            if (moved) degisiklikBildir()
            return WebReply(200, JSONObject().put("success", moved).toString())
        }
        if (action == "health_check_start") {
            sessionTimeout.touch()
            val explicitKeys = jsonAnahtarListesi(data.optJSONArray("keys"))
            val healthFilter = data.optString("healthFilter", "all")
            val targetKeys = if (explicitKeys.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    explicitKeys.distinct()
                        .filter { anahtar -> repository.channel(anahtar) != null }
                        .take(MAX_HEALTH_CHECK_KEYS)
                }
            } else if (data.has("sourceId")) {
                val sourceId = data.optLong("sourceId")
                val rawCategory = data.optString("category")
                val category = if (rawCategory.isBlank() || rawCategory == "ALL") null else rawCategory
                val query = data.optString("query").trim()
                val selectedOnly = data.optBoolean("selectedOnly", false)
                withContext(Dispatchers.IO) {
                    kaynakFiltreliKanallariTopla(
                        kaynakId = sourceId,
                        kategori = category,
                        sorgu = query,
                        sadeceSecililer = selectedOnly,
                        saglikFiltresi = healthFilter,
                        maksimumAdet = MAX_HEALTH_CHECK_KEYS,
                    ).map { it.sourceKey }
                }
            } else {
                val rawCategory = data.optString("category")
                val category = if (rawCategory.isBlank() || rawCategory == "ALL") null else rawCategory
                val query = data.optString("query").trim().lowercase()
                val filter = data.optString("filter", "all")
                val lockedKeys = parentalControlStore.snapshot().lockedSourceKeys
                withContext(Dispatchers.IO) {
                    channelRepository.channels(includeHidden = true).getOrElse { emptyList() }
                        .asSequence()
                        .filter { it.source == com.tvapp.livetv.model.LiveChannel.Source.IPTV }
                        .filter { category == null || it.groupTitle == category }
                        .filter {
                            query.isEmpty() ||
                                it.displayName.lowercase().contains(query) ||
                                it.displayNumber.lowercase().contains(query) ||
                                it.groupTitle?.lowercase()?.contains(query) == true
                        }
                        .filter { ch ->
                            when (filter) {
                                "fav" -> ch.favorite
                                "hidden" -> ch.hidden
                                "locked" -> ch.locked || (ch.sourceKey in lockedKeys)
                                "working", "broken", "unchecked" ->
                                    WebKanalDuzenleyiciMantigi.saglikDurumuEslesiyorMu(
                                        filter,
                                        healthChecker.resultFor(ch.sourceKey)?.status,
                                    )
                                else -> true
                            }
                        }
                        .map { it.sourceKey }
                        .take(MAX_HEALTH_CHECK_KEYS)
                        .toList()
                }
            }
            healthChecker.startCheck(targetKeys, scope) { key ->
                withContext(Dispatchers.IO) {
                    repository.channel(key)?.let { kanal -> repository.withSourceHeaders(kanal) }
                }
            }
            val snap = healthChecker.snapshot()
            return WebReply(
                200,
                JSONObject()
                    .put("started", targetKeys.isNotEmpty())
                    .put("running", snap.running)
                    .put("total", snap.total)
                    .put("checked", snap.checked)
                    .put("working", snap.working)
                    .put("broken", snap.broken)
                    .toString(),
            )
        }
        if (action == "health_check_stop") {
            sessionTimeout.touch()
            healthChecker.stopCheck()
            val snap = healthChecker.snapshot()
            return WebReply(
                200,
                JSONObject()
                    .put("running", snap.running)
                    .put("total", snap.total)
                    .put("checked", snap.checked)
                    .put("working", snap.working)
                    .put("broken", snap.broken)
                    .toString(),
            )
        }
        if (action == "health_check_status") {
            sessionTimeout.touch()
            val requestedKeys = jsonAnahtarListesi(data.optJSONArray("keys"))
            val snap = healthChecker.snapshot()
            val resultsJson = JSONObject()
            healthChecker.resultsForKeys(requestedKeys).forEach { (key, res) ->
                resultsJson.put(
                    key,
                    JSONObject()
                        .put("status", res.status.wireValue)
                        .put("detail", res.detail)
                        .put("code", res.httpCode ?: JSONObject.NULL),
                )
            }
            return WebReply(
                200,
                JSONObject()
                    .put("running", snap.running)
                    .put("total", snap.total)
                    .put("checked", snap.checked)
                    .put("working", snap.working)
                    .put("broken", snap.broken)
                    .put("results", resultsJson)
                    .toString(),
            )
        }
        if (action == "set_filtered_channel_selection") {
            sessionTimeout.touch()
            val sourceId = data.optLong("sourceId")
            val rawCategory = data.optString("category")
            val category = if (rawCategory.isBlank() || rawCategory == "ALL") null else rawCategory
            val query = data.optString("query").trim()
            val selectedOnly = data.optBoolean("selectedOnly", false)
            val healthFilter = data.optString("healthFilter", "all")
            val selected = data.optBoolean("selected", true)
            var kaynakOtomatikAktifEdildi = false
            val count = withContext(Dispatchers.IO) {
                val affected = if (healthFilter == "all" && !selectedOnly) {
                    repository.setFilteredChannelsSelected(sourceId, category, query, selected)
                } else {
                    val hedefler = kaynakFiltreliKanallariTopla(
                        kaynakId = sourceId,
                        kategori = category,
                        sorgu = query,
                        sadeceSecililer = selectedOnly,
                        saglikFiltresi = healthFilter,
                    ).map { it.sourceKey }
                    if (hedefler.isNotEmpty()) {
                        repository.setChannelsSelected(hedefler, selected)
                    }
                    hedefler.size
                }
                if (selected && affected > 0) {
                    kaynakOtomatikAktifEdildi = secilenKaynagiGerekirseEtkinlestir(sourceId, emptyList())
                }
                sources = repository.sources()
                affected
            }
            degisiklikBildir()
            return WebReply(
                200,
                JSONObject()
                    .put("success", true)
                    .put("count", count)
                    .put("sourceAutoEnabled", kaynakOtomatikAktifEdildi)
                    .toString(),
            )
        }
        if (action == "editor_categories") {
            sessionTimeout.touch()
            val allChannels = withContext(Dispatchers.IO) {
                channelRepository.channels(includeHidden = true).getOrElse { emptyList() }
            }
            val cats = allChannels.mapNotNull { it.groupTitle?.takeIf(String::isNotBlank) }
                .distinct().sortedWith(String.CASE_INSENSITIVE_ORDER)
            val arr = JSONArray()
            cats.forEach { arr.put(it) }
            return WebReply(200, JSONObject().put("categories", arr).toString())
        }
        if (action == "editor_channels") {
            sessionTimeout.touch()
            val (allChannels, iptvKaynakAdlari) = withContext(Dispatchers.IO) {
                val yuklenen = channelRepository.channels(includeHidden = true).getOrElse { emptyList() }
                val kaynakAdlari = repository.sourceNames()
                yuklenen to kaynakAdlari
            }
            return editorKanallariSayfala(
                data = data,
                kanallar = allChannels,
                iptvKaynakAdlari = iptvKaynakAdlari,
                degisenAnahtarlar = emptySet(),
            )
        }
        if (action == "editor_sort_preview") {
            sessionTimeout.touch()
            val criterionRaw = data.optString("criterion")
            val kriter = WebSiralamaKriteri.fromWire(criterionRaw) ?: return WebReply(400)
            val scope = data.optString("scope", "all")
            val seciliAnahtarlar = if (scope == "selected") {
                jsonAnahtarListesi(data.optJSONArray("keys")).toSet()
            } else {
                emptySet()
            }
            val (allChannels, iptvKaynakAdlari) = withContext(Dispatchers.IO) {
                val yuklenen = channelRepository.channels(includeHidden = true).getOrElse { emptyList() }
                val kaynakAdlari = repository.sourceNames()
                yuklenen to kaynakAdlari
            }
            val sonuc = if (scope == "selected" && seciliAnahtarlar.size < 2) {
                WebSiralamaSonucu(allChannels.map { it.sourceKey }, emptySet())
            } else {
                WebKanalDuzenleyiciMantigi.kanallariKriterleSirala(
                    kanallar = allChannels,
                    seciliAnahtarlar = seciliAnahtarlar,
                    kriter = kriter,
                ) { healthChecker.resultFor(it)?.status }
            }
            val kanalHaritasi = allChannels.associateBy { it.sourceKey }
            val onizlemeKanallari = sonuc.yeniSira.mapIndexedNotNull { idx, key ->
                kanalHaritasi[key]?.copy(displayNumber = (idx + 1).toString())
            }
            return editorKanallariSayfala(
                data = data,
                kanallar = onizlemeKanallari,
                iptvKaynakAdlari = iptvKaynakAdlari,
                degisenAnahtarlar = sonuc.degisenAnahtarlar,
                ekstraAlanlar = mapOf("changedCount" to sonuc.degisenAnahtarlar.size),
            )
        }
        if (action == "editor_sort_apply") {
            sessionTimeout.touch()
            val criterionRaw = data.optString("criterion")
            val kriter = WebSiralamaKriteri.fromWire(criterionRaw) ?: return WebReply(400)
            val scope = data.optString("scope", "all")
            val seciliAnahtarlar = if (scope == "selected") {
                jsonAnahtarListesi(data.optJSONArray("keys")).toSet()
            } else {
                emptySet()
            }
            if (scope == "selected" && seciliAnahtarlar.size < 2) {
                return WebReply(200, JSONObject().put("success", true).put("changedCount", 0).toString())
            }
            val degisenSayisi = withContext(Dispatchers.IO) {
                val allChannels = channelRepository.channels(includeHidden = true).getOrElse { emptyList() }
                val sonuc = WebKanalDuzenleyiciMantigi.kanallariKriterleSirala(
                    kanallar = allChannels,
                    seciliAnahtarlar = seciliAnahtarlar,
                    kriter = kriter,
                ) { healthChecker.resultFor(it)?.status }
                if (sonuc.degisenAnahtarlar.isNotEmpty()) {
                    channelRepository.replaceOrder(sonuc.yeniSira)
                }
                sonuc.degisenAnahtarlar.size
            }
            if (degisenSayisi > 0) degisiklikBildir()
            return WebReply(
                200,
                JSONObject()
                    .put("success", true)
                    .put("changedCount", degisenSayisi)
                    .toString(),
            )
        }
        if (action == "editor_update_channel") {
            sessionTimeout.touch()
            val key = data.optString("key")
            if (key.isBlank()) return WebReply(400)

            withContext(Dispatchers.IO) {
                if (data.has("customName")) {
                    val newName = data.optString("customName").trim().takeIf { it.isNotBlank() }
                    channelRepository.setCustomName(key, newName)
                }
                if (data.has("customNumber")) {
                    val num = data.optInt("customNumber", -1)
                    if (num > 0) {
                        val mevcutSira = channelRepository.channels(includeHidden = true)
                            .getOrElse { emptyList() }
                            .map { it.sourceKey }
                        if (mevcutSira.isNotEmpty()) {
                            channelRepository.moveChannelsToNumber(
                                setOf(key),
                                num.coerceIn(1, mevcutSira.size),
                                mevcutSira,
                            )
                        }
                    }
                }
                if (data.has("favorite")) {
                    channelRepository.setFavorite(key, data.getBoolean("favorite"))
                }
                if (data.has("hidden")) {
                    channelRepository.setHidden(key, data.getBoolean("hidden"))
                }
                if (data.has("locked")) {
                    parentalControlStore.setLocked(key, data.getBoolean("locked"))
                }
                if (data.optBoolean("removeFromMain", false)) {
                    repository.setChannelSelected(key, false)
                    sources = repository.sources()
                }
            }
            degisiklikBildir()
            return WebReply(200, JSONObject().put("success", true).toString())
        }
        if (action == "xmltv_list") {
            sessionTimeout.touch()
            val ozetler = withContext(Dispatchers.IO) {
                com.tvapp.livetv.data.XmlTvRepository(context).sourceSummaries()
            }
            val arr = JSONArray()
            ozetler.forEach { item ->
                val s = item.source
                arr.put(
                    JSONObject()
                        .put("id", s.id)
                        .put("name", s.name)
                        .put("kind", s.kind)
                        .put("url", if (s.kind == com.tvapp.livetv.data.XmlTvRepository.KIND_URL) s.location else "")
                        .put("enabled", s.enabled)
                        .put("channels", item.channelCount)
                        .put("programs", item.programCount)
                        .put("updated", s.lastUpdatedAt)
                        .put("error", s.lastError.orEmpty()),
                )
            }
            return WebReply(200, JSONObject().put("sources", arr).toString())
        }
        if (action == "xmltv_add") {
            sessionTimeout.touch()
            val url = runCatching { httpUrl(data) }.getOrNull()
                ?: return WebReply(400, JSONObject().put("success", false).toString())
            val name = data.optString("name").trim().takeIf { it.isNotBlank() }
            val importedCount = withContext(Dispatchers.IO) {
                runCatching {
                    com.tvapp.livetv.data.XmlTvRepository(context).importUrl(url, nameOverride = name)
                }.getOrElse { -1 }
            }
            if (importedCount < 0) {
                return WebReply(400, JSONObject().put("success", false).toString())
            }
            degisiklikBildir()
            return WebReply(200, JSONObject().put("success", true).put("count", importedCount).toString())
        }
        if (action == "xmltv_refresh") {
            sessionTimeout.touch()
            val id = data.optLong("id", -1L)
            if (id <= 0L) return WebReply(400, JSONObject().put("success", false).toString())
            val importedCount = withContext(Dispatchers.IO) {
                val repo = com.tvapp.livetv.data.XmlTvRepository(context)
                val source = repo.sources().firstOrNull { it.id == id } ?: return@withContext -1
                runCatching { repo.refreshSource(source) }.getOrElse { -2 }
            }
            if (importedCount < 0) {
                return WebReply(400, JSONObject().put("success", false).toString())
            }
            degisiklikBildir()
            return WebReply(200, JSONObject().put("success", true).put("count", importedCount).toString())
        }
        if (action == "xmltv_toggle") {
            sessionTimeout.touch()
            val id = data.optLong("id", -1L)
            val enabled = data.optBoolean("enabled", true)
            if (id <= 0L) return WebReply(400, JSONObject().put("success", false).toString())
            withContext(Dispatchers.IO) {
                com.tvapp.livetv.data.XmlTvRepository(context).setSourceEnabled(id, enabled)
            }
            degisiklikBildir()
            return WebReply(200, JSONObject().put("success", true).toString())
        }
        if (action == "xmltv_delete") {
            sessionTimeout.touch()
            val id = data.optLong("id", -1L)
            if (id <= 0L) return WebReply(400, JSONObject().put("success", false).toString())
            withContext(Dispatchers.IO) {
                com.tvapp.livetv.data.XmlTvRepository(context).deleteSource(id)
            }
            degisiklikBildir()
            return WebReply(200, JSONObject().put("success", true).toString())
        }
        if (action == "remote_text") {
            sessionTimeout.touch()
            val text = data.optString("text")
            val replace = data.optBoolean("replace", false)
            val submit = data.optBoolean("submit", false)
            val delivered = WebAdminHost.aktifInputaMetinGonder(
                metin = text,
                temizle = replace,
                enterGonder = submit,
            )
            return WebReply(
                200,
                JSONObject()
                    .put("success", true)
                    .put("delivered", delivered)
                    .toString(),
            )
        }
        if (action == "youtube_pip_start") {
            sessionTimeout.touch()
            val rawUrl = data.optString("url")
            val videoId = YoutubeAdresCozumleyici.videoIdCoz(rawUrl)
                ?: return WebReply(400, JSONObject().put("success", false).toString())
            val delivered = WebAdminHost.youtubePipIstegiGonder(videoId)
            return WebReply(
                200,
                JSONObject()
                    .put("success", true)
                    .put("videoId", videoId)
                    .put("delivered", delivered)
                    .toString(),
            )
        }
        if (action == "youtube_pip_stop") {
            sessionTimeout.touch()
            WebAdminHost.youtubePipIstegiGonder(null)
            return WebReply(200, JSONObject().put("success", true).toString())
        }
        if (action == "editor_batch_update") {
            sessionTimeout.touch()
            val explicitKeys = jsonAnahtarListesi(data.optJSONArray("keys"))
            val onlyBroken = data.optBoolean("onlyBroken", false)
            val keys = if (explicitKeys.isNotEmpty()) {
                explicitKeys
            } else if (onlyBroken && data.optBoolean("removeFromMain", false)) {
                val rawCategory = data.optString("category")
                val category = if (rawCategory.isBlank() || rawCategory == "ALL") null else rawCategory
                val query = data.optString("query").trim().lowercase()
                withContext(Dispatchers.IO) {
                    channelRepository.channels(includeHidden = true).getOrElse { emptyList() }
                        .asSequence()
                        .filter { it.source == com.tvapp.livetv.model.LiveChannel.Source.IPTV }
                        .filter { category == null || it.groupTitle == category }
                        .filter {
                            query.isEmpty() ||
                                it.displayName.lowercase().contains(query) ||
                                it.displayNumber.lowercase().contains(query) ||
                                it.groupTitle?.lowercase()?.contains(query) == true
                        }
                        .filter {
                            WebKanalDuzenleyiciMantigi.saglikDurumuEslesiyorMu(
                                "broken",
                                healthChecker.resultFor(it.sourceKey)?.status,
                            )
                        }
                        .map { it.sourceKey }
                        .toList()
                }
            } else {
                emptyList()
            }
            var affectedCount = keys.size
            if (keys.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    if (data.has("favorite")) {
                        val fav = data.getBoolean("favorite")
                        keys.forEach { channelRepository.setFavorite(it, fav) }
                    }
                    if (data.has("hidden")) {
                        val hid = data.getBoolean("hidden")
                        keys.forEach { channelRepository.setHidden(it, hid) }
                    }
                    if (data.has("locked")) {
                        val lck = data.getBoolean("locked")
                        keys.forEach { parentalControlStore.setLocked(it, lck) }
                    }
                    if (data.optBoolean("removeFromMain", false)) {
                        val iptvAnahtarlari = keys.filter { repository.channel(it) != null }
                        if (iptvAnahtarlari.isNotEmpty()) {
                            repository.setChannelsSelected(iptvAnahtarlari, false)
                            sources = repository.sources()
                        }
                        affectedCount = iptvAnahtarlari.size
                    }
                }
                degisiklikBildir()
            }
            return WebReply(200, JSONObject().put("success", true).put("count", affectedCount).toString())
        }
        if (action == "tkgs_assign_categories") {
            sessionTimeout.touch()
            val count = withContext(Dispatchers.IO) {
                channelRepository.tkgsKategorileriniAta(sadeceBosOlanlar = false)
            }
            degisiklikBildir()
            return WebReply(200, JSONObject().put("success", true).put("count", count).toString())
        }
        if (action == "tkgs_apply_initial_order") {
            sessionTimeout.touch()
            val count = withContext(Dispatchers.IO) {
                channelRepository.tkgsIlkKurulumSirasiUygula()
            }
            degisiklikBildir()
            return WebReply(200, JSONObject().put("success", true).put("count", count).toString())
        }
        if (action == "tkgs_export") {
            sessionTimeout.touch()
            val json = withContext(Dispatchers.IO) {
                val kanallar = channelRepository.channels(includeHidden = true).getOrElse { emptyList() }
                com.tvapp.livetv.data.TkgsSiralayici.sablonJsonUret(kanallar)
            }
            return WebReply(
                200,
                JSONObject()
                    .put("success", true)
                    .put("filename", "tkgs_siralamasi.json")
                    .put("json", json)
                    .toString(),
            )
        }
        if (action == "tkgs_import") {
            sessionTimeout.touch()
            val icerik = data.optString("content").trim()
            if (icerik.isBlank()) {
                return WebReply(400, JSONObject().put("success", false).toString())
            }
            val eslesen = withContext(Dispatchers.IO) {
                runCatching { channelRepository.tkgsSablonuIceAktar(icerik) }.getOrElse { -1 }
            }
            if (eslesen < 0) {
                return WebReply(400, JSONObject().put("success", false).toString())
            }
            if (eslesen > 0) degisiklikBildir()
            return WebReply(200, JSONObject().put("success", true).put("matched", eslesen).toString())
        }
        return withContext(Dispatchers.Main.immediate) {
            if (operationGate.isBusy || server == null) return@withContext WebReply(409)
            val kind = data.optString("kind")
            if (action !in listOf("add", "update", "delete", "rename", "add_bulk") ||
                (action == "rename" && (data.optString("name").isBlank() || data.optString("name").length > 200)) ||
                (action == "add" && (kind !in listOf("URL", "DOCUMENT", "XTREAM", "STALKER") ||
                    data.optString("name").isBlank() || data.optString("name").length > 200)) ||
                (action == "add_bulk" && (data.optJSONArray("items") == null || data.optJSONArray("items")!!.length() == 0))) {
                return@withContext WebReply(400)
            }
            if (!operationGate.tryAcquire()) return@withContext WebReply(409)
            sessionTimeout.touch()
            val bulkItems = data.optJSONArray("items")
            val sourceName = when (action) {
                "add" -> data.optString("name")
                "add_bulk" -> context.getString(R.string.github_bulk_title)
                else -> sources.firstOrNull { it.source.id == data.optLong("id") }?.source?.name.orEmpty()
            }
            message = if (action == "add_bulk") {
                context.getString(R.string.iptv_source_bulk_progress, 0, bulkItems?.length() ?: 0, context.getString(R.string.iptv_import_connecting))
            } else {
                context.getString(R.string.iptv_source_progress, sourceName, context.getString(R.string.iptv_import_connecting))
            }
            onState(true, message, false)
            scope.launch {
                val progressUi = launch {
                    while (true) { delay(500); onState(true, message, false) }
                }
                var changed = false
                try {
                    val resultMessage = withContext(Dispatchers.IO) {
                        if (action == "add_bulk" && bulkItems != null) {
                            executeBulkAdd(bulkItems).also { sources = repository.sources() }
                        } else {
                            execute(action, kind, data, sourceName).also { sources = repository.sources() }
                        }
                    }
                    message = resultMessage
                    changed = true
                } catch (cancelled: CancellationException) { throw cancelled
                } catch (error: Exception) {
                    CrashReportStore(context).recordDebug("IPTV_WEB FAILURE | ${error.javaClass.simpleName}")
                    message = context.getString(R.string.web_operation_failed)
                } finally {
                    progressUi.cancel()
                    sessionTimeout.touch()
                    operationGate.release()
                    onState(false, message, changed)
                    if (changed) WebAdminHost.veriDegisikligiBildir()
                }
            }
            WebReply(202)
        }
    }

    private suspend fun execute(action: String, kind: String, data: JSONObject, sourceName: String): String {
        val progress: (IptvImportProgress) -> Unit = { value ->
            val stage = when (value.stage) {
                IptvImportStage.CONNECTING -> context.getString(R.string.iptv_import_connecting)
                IptvImportStage.READING -> context.getString(R.string.iptv_import_reading, value.processedChannels)
                IptvImportStage.SAVING -> context.getString(R.string.iptv_import_saving)
                IptvImportStage.FINISHING -> context.getString(R.string.iptv_import_finishing)
            }
            message = context.getString(R.string.iptv_source_progress, sourceName, stage)
        }
        val imported = if (action == "add") {
            val name = data.getString("name").trim()
            when (kind) {
                IptvRepository.KIND_URL -> repository.importUrl(httpUrl(data), name, progress)
                IptvRepository.KIND_XTREAM -> repository.importXtream(httpUrl(data),
                    data.getString("username"), data.getString("password"), name, onProgress = progress)
                IptvRepository.KIND_STALKER -> repository.importStalker(httpUrl(data),
                    data.getString("mac"), name, onProgress = progress)
                else -> {
                    val directory = File(context.filesDir, "web-playlists").apply { mkdirs() }
                    val file = File(directory, "${UUID.randomUUID()}.m3u")
                    try {
                        file.writeText(data.getString("content"))
                        repository.importDocument(Uri.fromFile(file), name, onProgress = progress)
                    } catch (error: Exception) {
                        // Cancellation can arrive after commit; never remove a referenced playlist.
                        withContext(NonCancellable) {
                            val saved = runCatching {
                                repository.sources().any { it.source.location == Uri.fromFile(file).toString() }
                            }.getOrDefault(true)
                            if (!saved) file.delete()
                        }
                        throw error
                    }
                }
            }
        } else {
            val source = sources.firstOrNull { it.source.id == data.optLong("id", -1) }?.source
                ?: error("Missing source")
            if (action == "delete") {
                repository.delete(source)
                return context.getString(R.string.iptv_source_deleted)
            }
            if (action == "rename") {
                repository.rename(source, data.getString("name"))
                return context.getString(R.string.iptv_source_renamed)
            }
            require(source.kind != IptvRepository.KIND_DOCUMENT)
            repository.refresh(source, progress)
        }
        return context.getString(R.string.iptv_source_import_complete, imported.sourceName, imported.channelCount)
    }

    private suspend fun executeBulkAdd(itemsJson: JSONArray): String {
        val total = itemsJson.length()
        var successCount = 0
        for (i in 0 until total) {
            val item = itemsJson.optJSONObject(i) ?: continue
            val name = item.optString("name").trim()
            val url = item.optString("url").trim()
            if (name.isEmpty() || url.isEmpty()) continue

            // Zaten kayitli olan adresi atla veya guncelle
            val alreadySaved = repository.sources().any { it.source.location == url }
            if (alreadySaved) {
                successCount++
                continue
            }

            val progress: (IptvImportProgress) -> Unit = { p ->
                val stage = when (p.stage) {
                    IptvImportStage.CONNECTING -> context.getString(R.string.iptv_import_connecting)
                    IptvImportStage.READING -> context.getString(R.string.iptv_import_reading, p.processedChannels)
                    IptvImportStage.SAVING -> context.getString(R.string.iptv_import_saving)
                    IptvImportStage.FINISHING -> context.getString(R.string.iptv_import_finishing)
                }
                message = context.getString(R.string.iptv_source_bulk_progress, i + 1, total, "$name ($stage)")
            }
            message = context.getString(R.string.iptv_source_bulk_progress, i + 1, total, name)
            runCatching {
                repository.importUrl(url, name, progress)
                successCount++
            }.onFailure { error ->
                CrashReportStore(context).recordDebug("BULK_IMPORT FAILURE | $name | ${error.javaClass.simpleName}")
            }
        }
        return context.getString(R.string.iptv_source_bulk_import_complete, successCount)
    }

    private fun editorKanallariSayfala(
        data: JSONObject,
        kanallar: List<com.tvapp.livetv.model.LiveChannel>,
        iptvKaynakAdlari: Map<String, String>,
        degisenAnahtarlar: Set<String>,
        ekstraAlanlar: Map<String, Any> = emptyMap(),
    ): WebReply {
        val rawCategory = data.optString("category")
        val category = if (rawCategory.isBlank() || rawCategory == "ALL") null else rawCategory
        val query = data.optString("query").trim().lowercase()
        val filter = data.optString("filter", "all")
        val sourceType = data.optString("sourceType", "all")
        val page = data.optInt("page", 0).coerceAtLeast(0)
        val pageSize = data.optInt("pageSize", 100).coerceIn(20, 1000)
        val lockedKeys = parentalControlStore.snapshot().lockedSourceKeys

        val filtered = kanallar.filter { ch ->
            if (!WebKanalDuzenleyiciMantigi.kaynakTuruEslesiyorMu(sourceType, ch.source)) return@filter false
            if (category != null && ch.groupTitle != category) return@filter false
            if (query.isNotEmpty()) {
                val inName = ch.displayName.lowercase().contains(query)
                val inNum = ch.displayNumber.lowercase().contains(query)
                val inGroup = ch.groupTitle?.lowercase()?.contains(query) == true
                val inSourceName = ch.source == com.tvapp.livetv.model.LiveChannel.Source.IPTV &&
                    iptvKaynakAdlari[ch.inputId]?.lowercase()?.contains(query) == true
                if (!inName && !inNum && !inGroup && !inSourceName) return@filter false
            }
            when (filter) {
                "fav" -> ch.favorite
                "hidden" -> ch.hidden
                "locked" -> ch.locked || (ch.sourceKey in lockedKeys)
                "working", "broken", "unchecked" ->
                    ch.source == com.tvapp.livetv.model.LiveChannel.Source.IPTV &&
                        WebKanalDuzenleyiciMantigi.saglikDurumuEslesiyorMu(
                            filter,
                            healthChecker.resultFor(ch.sourceKey)?.status,
                        )
                else -> true
            }
        }

        val total = filtered.size
        val maxPage = if (total == 0) 0 else (total - 1) / pageSize
        val safePage = page.coerceAtMost(maxPage)
        val paged = filtered.drop(safePage * pageSize).take(pageSize)
        val arr = JSONArray()
        paged.forEach { ch ->
            val isIptv = ch.source == com.tvapp.livetv.model.LiveChannel.Source.IPTV
            val health = if (isIptv) healthChecker.resultFor(ch.sourceKey) else null
            val sourceName = if (isIptv) iptvKaynakAdlari[ch.inputId].orEmpty() else ""
            arr.put(
                JSONObject()
                    .put("key", ch.sourceKey)
                    .put("name", ch.displayName)
                    .put("number", ch.displayNumber)
                    .put("group", ch.groupTitle.orEmpty())
                    .put("source", ch.source.name)
                    .put("sourceName", sourceName)
                    .put("isIptv", isIptv)
                    .put("favorite", ch.favorite)
                    .put("hidden", ch.hidden)
                    .put("locked", ch.locked || (ch.sourceKey in lockedKeys))
                    .put("logo", ch.logoUrl.orEmpty())
                    .put("health", health?.status?.wireValue.orEmpty())
                    .put("healthDetail", health?.detail.orEmpty())
                    .put("previewChanged", ch.sourceKey in degisenAnahtarlar),
            )
        }
        val yanit = JSONObject()
            .put("total", total)
            .put("totalAll", kanallar.size)
            .put("page", safePage)
            .put("pageSize", pageSize)
            .put("channels", arr)
        ekstraAlanlar.forEach { (k, v) -> yanit.put(k, v) }
        return WebReply(200, yanit.toString())
    }

    private fun degisiklikBildir() {
        onState(false, message, true)
        WebAdminHost.veriDegisikligiBildir()
    }

    private suspend fun secilenKaynagiGerekirseEtkinlestir(
        sourceId: Long,
        keys: List<String>,
    ): Boolean {
        val guncelKaynaklar = repository.sources()
        val hedefKaynakIdleri = buildSet {
            if (sourceId > 0L) add(sourceId)
            if (isEmpty() && keys.isNotEmpty()) {
                val ilkKanal = repository.channel(keys.first())
                ilkKanal?.inputId?.removePrefix("iptv:")?.toLongOrNull()?.let(::add)
            }
        }
        var etkinlestirildi = false
        for (id in hedefKaynakIdleri) {
            val kaynak = guncelKaynaklar.firstOrNull { it.source.id == id }?.source ?: continue
            if (!kaynak.enabled) {
                repository.setSourceEnabled(id, true)
                etkinlestirildi = true
            }
        }
        return etkinlestirildi
    }

    private data class KaynakSayfaSonucu(
        val toplam: Int,
        val sayfa: Int,
        val seciliToplam: Int,
        val kanallar: List<com.tvapp.livetv.data.local.IptvChannelListProjection>,
    )

    private fun jsonAnahtarListesi(dizi: JSONArray?): List<String> {
        if (dizi == null) return emptyList()
        val sonuc = ArrayList<String>(dizi.length())
        for (i in 0 until dizi.length()) {
            val k = dizi.optString(i)
            if (k.isNotBlank()) sonuc.add(k)
        }
        return sonuc
    }

    private suspend fun kaynakFiltreliKanallariTopla(
        kaynakId: Long,
        kategori: String?,
        sorgu: String,
        sadeceSecililer: Boolean,
        saglikFiltresi: String,
        maksimumAdet: Int = Int.MAX_VALUE,
    ): List<com.tvapp.livetv.data.local.IptvChannelListProjection> {
        val toplanan = mutableListOf<com.tvapp.livetv.data.local.IptvChannelListProjection>()
        var ofset = 0
        while (toplanan.size < maksimumAdet) {
            val parca = repository.selectionPage(
                sourceId = kaynakId,
                category = kategori,
                query = sorgu,
                selectedOnly = sadeceSecililer,
                limit = KATALOG_TARAMA_SAYFA_BOYUTU,
                offset = ofset,
            )
            if (parca.isEmpty()) break
            for (kanal in parca) {
                val durum = healthChecker.resultFor(kanal.sourceKey)?.status
                if (WebKanalDuzenleyiciMantigi.saglikDurumuEslesiyorMu(saglikFiltresi, durum)) {
                    toplanan.add(kanal)
                    if (toplanan.size >= maksimumAdet) break
                }
            }
            if (parca.size < KATALOG_TARAMA_SAYFA_BOYUTU) break
            ofset += parca.size
        }
        return toplanan
    }

    private suspend fun youtubeCanliKomutuIsle(action: String, data: JSONObject): WebReply? {
        if (!action.startsWith("yt_")) return null
        sessionTimeout.touch()
        val store = com.tvapp.livetv.data.YoutubeAbonelikStore(context)

        fun durumJson(): JSONObject {
            val kanallar = store.kanallariOku()
            val dizi = JSONArray()
            kanallar.forEach { k ->
                dizi.put(
                    JSONObject()
                        .put("channelId", k.kanalId)
                        .put("name", k.ad)
                        .put("handle", k.handle)
                        .put("logo", k.logoUrl),
                )
            }
            return JSONObject()
                .put("success", true)
                .put("channels", dizi)
                .put("oauthConfigured", store.oauthYapilandirildiMi())
                .put("oauthConnected", store.oauthBagliMi())
                .put("oauthClientIdMask", store.oauthClientIdOzet())
        }

        return when (action) {
            "yt_state" -> WebReply(200, durumJson().toString())
            "yt_channel_add" -> {
                val input = data.optString("input").trim()
                if (input.isBlank()) {
                    return WebReply(400, JSONObject().put("success", false).put("error", "Channel required").toString())
                }
                val cozulmus = withContext(Dispatchers.IO) {
                    com.tvapp.livetv.data.YoutubeCanliTarayici.kanalBilgisiCoz(input)
                } ?: return WebReply(400, JSONObject().put("success", false).put("error", "Channel not resolved").toString())
                store.kanalEkle(cozulmus)
                WebReply(200, durumJson().put("added", cozulmus.ad).toString())
            }
            "yt_channel_delete" -> {
                val channelId = data.optString("channelId").trim()
                store.kanalSil(channelId)
                WebReply(200, durumJson().toString())
            }
            "yt_import_csv" -> {
                val content = data.optString("content")
                val parsed = com.tvapp.livetv.data.YoutubeAbonelikStore.takeoutCsvAyristir(content)
                val added = store.kanallariBirlestir(parsed)
                WebReply(
                    200,
                    durumJson()
                        .put("parsed", parsed.size)
                        .put("imported", added)
                        .toString(),
                )
            }
            "yt_scan_live" -> {
                val kanallar = store.kanallariOku()
                val canlilar = withContext(Dispatchers.IO) {
                    com.tvapp.livetv.data.YoutubeCanliTarayici.topluCanliTara(kanallar)
                }
                val arr = JSONArray()
                canlilar.forEach { y ->
                    arr.put(
                        JSONObject()
                            .put("channelId", y.kanalId)
                            .put("channelName", y.kanalAdi)
                            .put("videoId", y.videoId)
                            .put("title", y.yayinBasligi)
                            .put("thumbnail", y.kucukResimUrl),
                    )
                }
                WebReply(
                    200,
                    JSONObject()
                        .put("success", true)
                        .put("scanned", kanallar.size)
                        .put("live", arr)
                        .toString(),
                )
            }
            "yt_play" -> {
                val rawVideoId = data.optString("videoId").trim()
                val videoId = YoutubeAdresCozumleyici.videoIdCoz(rawVideoId)
                    ?: return WebReply(400, JSONObject().put("success", false).toString())
                val fullscreen = data.optBoolean("fullscreen", true)
                val delivered = WebAdminHost.youtubePipIstegiGonder(videoId, tamEkran = fullscreen)
                WebReply(
                    200,
                    JSONObject()
                        .put("success", true)
                        .put("videoId", videoId)
                        .put("fullscreen", fullscreen)
                        .put("delivered", delivered)
                        .toString(),
                )
            }
            "yt_oauth_config_save" -> {
                val clientId = data.optString("clientId").trim()
                val clientSecret = data.optString("clientSecret").trim()
                if (clientId.isBlank()) {
                    return WebReply(400, JSONObject().put("success", false).put("error", "Client ID required").toString())
                }
                store.oauthAyarKaydet(clientId, clientSecret)
                WebReply(200, durumJson().toString())
            }
            "yt_oauth_device_start" -> {
                val clientId = store.oauthClientIdOku()
                if (clientId.isBlank()) {
                    return WebReply(400, JSONObject().put("success", false).put("error", "Client ID required").toString())
                }
                val yanit = runCatching {
                    com.tvapp.livetv.data.YoutubeOAuthIstemci.cihazKoduIste(clientId)
                }.getOrElse { err ->
                    return WebReply(502, JSONObject().put("success", false).put("error", err.message ?: "OAuth error").toString())
                }
                WebReply(
                    200,
                    JSONObject()
                        .put("success", true)
                        .put("deviceCode", yanit.deviceCode)
                        .put("userCode", yanit.userCode)
                        .put("verificationUrl", yanit.verificationUrl)
                        .put("expiresInSec", yanit.expiresInSec)
                        .put("intervalSec", yanit.intervalSec)
                        .toString(),
                )
            }
            "yt_oauth_device_poll" -> {
                val deviceCode = data.optString("deviceCode").trim()
                val clientId = store.oauthClientIdOku()
                if (deviceCode.isBlank() || clientId.isBlank()) {
                    return WebReply(400, JSONObject().put("success", false).put("status", "error").toString())
                }
                val sonuc = com.tvapp.livetv.data.YoutubeOAuthIstemci.tokenSorgula(
                    clientId = clientId,
                    clientSecret = store.oauthClientSecretOku(),
                    deviceCode = deviceCode,
                )
                val statusStr = when (sonuc) {
                    is com.tvapp.livetv.data.TokenSorguSonucu.Basarili -> {
                        store.oauthTokenKaydet(sonuc.accessToken, sonuc.refreshToken, sonuc.expiresInSec)
                        "connected"
                    }
                    com.tvapp.livetv.data.TokenSorguSonucu.Bekliyor -> "pending"
                    com.tvapp.livetv.data.TokenSorguSonucu.Yavasla -> "slow_down"
                    is com.tvapp.livetv.data.TokenSorguSonucu.Hata -> "error:${sonuc.kod}"
                }
                WebReply(
                    200,
                    durumJson()
                        .put("status", statusStr)
                        .toString(),
                )
            }
            "yt_oauth_sync" -> {
                val abonelikler = runCatching {
                    com.tvapp.livetv.data.YoutubeOAuthIstemci.gecerliTokenIleAbonelikCek(store)
                }.getOrElse { err ->
                    return WebReply(502, JSONObject().put("success", false).put("error", err.message ?: "Sync error").toString())
                }
                val added = store.kanallariBirlestir(abonelikler)
                WebReply(
                    200,
                    durumJson()
                        .put("synced", abonelikler.size)
                        .put("imported", added)
                        .toString(),
                )
            }
            "yt_oauth_logout" -> {
                store.oauthBaglantiKes()
                WebReply(200, durumJson().toString())
            }
            else -> null
        }
    }

    private fun httpUrl(data: JSONObject): String = data.getString("url").trim().also {
        val uri = java.net.URI(it)
        require(uri.scheme in listOf("http", "https") && !uri.host.isNullOrBlank())
    }

    companion object {
        private val LABELS = mapOf(
            "title" to R.string.web_manage, "pair" to R.string.web_pair,
            "code" to R.string.web_code, "security" to R.string.web_security,
            "name" to R.string.source_name_hint, "url" to R.string.iptv_url,
            "username" to R.string.username_hint, "password" to R.string.password_hint,
            "mac" to R.string.mac_address_hint, "add" to R.string.import_action,
            "saved" to R.string.saved_iptv_sources, "update" to R.string.update,
            "rename" to R.string.rename_iptv_source, "save" to R.string.save, "cancel" to R.string.cancel,
            "delete" to R.string.delete, "file" to R.string.source_type_m3u_file,
            "URL" to R.string.source_type_m3u_url, "DOCUMENT" to R.string.source_type_m3u_file,
            "XTREAM" to R.string.source_type_xtream, "STALKER" to R.string.source_type_stalker,
            "confirm" to R.string.web_delete_confirm, "failed" to R.string.web_operation_failed,
            "offline" to R.string.web_disconnected, "empty" to R.string.web_empty,
            "counts" to R.string.web_counts, "uploadLimit" to R.string.web_upload_limit,
            "github" to R.string.import_github_manifest,
            "githubUser" to R.string.github_username_hint,
            "githubFetch" to R.string.github_fetch_lists,
            "githubLive" to R.string.github_live_lists,
            "githubVod" to R.string.github_vod_lists,
            "githubAddSelected" to R.string.github_add_selected,
            "githubSelectAll" to R.string.github_select_all,
            "githubDeselectAll" to R.string.github_deselect_all,
            "githubEmpty" to R.string.github_manifest_empty,
            "githubError" to R.string.github_manifest_error,
            "githubNote" to R.string.github_guide_note,
            "enable" to R.string.enable_iptv_source,
            "disable" to R.string.disable_iptv_source,
            "enabled" to R.string.iptv_source_enabled,
            "disabled" to R.string.iptv_source_disabled,
            "tabSources" to R.string.web_tab_sources,
            "tabEditor" to R.string.web_tab_channel_editor,
            "tabXmltv" to R.string.web_tab_xmltv,
            "selectChannels" to R.string.web_select_channels,
            "selectChannelsTitle" to R.string.web_select_channels_title,
            "editorTitle" to R.string.web_channel_editor_title,
            "GITHUB" to R.string.import_github_manifest,
            "filterAll" to R.string.web_filter_all,
            "filterFav" to R.string.web_filter_fav,
            "filterHidden" to R.string.web_filter_hidden,
            "filterLocked" to R.string.web_filter_locked,
            "allCategories" to R.string.web_all_categories,
            "onlySelected" to R.string.web_only_selected,
            "addFiltered" to R.string.web_add_filtered,
            "removeFiltered" to R.string.web_remove_filtered,
            "batchFav" to R.string.web_batch_fav,
            "batchUnfav" to R.string.web_batch_unfav,
            "batchHide" to R.string.web_batch_hide,
            "batchUnhide" to R.string.web_batch_unhide,
            "batchLock" to R.string.web_batch_lock,
            "batchUnlock" to R.string.web_batch_unlock,
            "batchRemove" to R.string.web_batch_remove,
            "prevPage" to R.string.web_prev_page,
            "nextPage" to R.string.web_next_page,
            "savedToast" to R.string.web_saved_toast,
            "noChannelsFound" to R.string.web_no_channels_found,
            "filterBroken" to R.string.web_filter_broken,
            "healthCheck" to R.string.web_health_check,
            "healthStop" to R.string.web_health_stop,
            "healthWorking" to R.string.web_health_working,
            "healthBroken" to R.string.web_health_broken,
            "healthTimeout" to R.string.web_health_timeout,
            "healthProgress" to R.string.web_health_progress,
            "filterWorking" to R.string.web_filter_working,
            "healthFilterAll" to R.string.web_health_filter_all,
            "healthFilterUnchecked" to R.string.web_health_filter_unchecked,
            "deleteBroken" to R.string.web_delete_broken,
            "batchDeleteCatalog" to R.string.web_batch_delete_catalog,
            "orderSaved" to R.string.web_order_saved,
            "sourceAll" to R.string.web_source_all,
            "sourceTif" to R.string.web_source_tif,
            "sourceIptv" to R.string.web_source_iptv,
            "moveToNumber" to R.string.web_move_to_number,
            "moveSelectedBtn" to R.string.web_move_selected_btn,
            "removeBrokenMain" to R.string.web_remove_broken_main,
            "selectedCount" to R.string.web_selected_count,
            "clearSelection" to R.string.web_clear_selection,
            "dragHint" to R.string.web_drag_hint,
            "playOnTv" to R.string.web_play_on_tv,
            "checkSingle" to R.string.web_check_single,
            "deleteSingle" to R.string.web_delete_single,
            "playingOnTv" to R.string.web_playing_on_tv,
            "sourceAutoEnabled" to R.string.web_source_auto_enabled,
            "tkgsCategoriesBtn" to R.string.web_tkgs_categories_btn,
            "tkgsExportBtn" to R.string.web_tkgs_export_btn,
            "tkgsImportBtn" to R.string.web_tkgs_import_btn,
            "tkgsInitialOrderBtn" to R.string.web_tkgs_initial_order_btn,
            "sortScopeAll" to R.string.web_sort_scope_all,
            "sortScopeSelected" to R.string.web_sort_scope_selected,
            "sortNameAsc" to R.string.web_sort_name_asc,
            "sortNameDesc" to R.string.web_sort_name_desc,
            "sortCategory" to R.string.web_sort_category,
            "sortSource" to R.string.web_sort_source,
            "sortHealth" to R.string.web_sort_health,
            "sortFavorite" to R.string.web_sort_favorite,
            "sortPreviewBtn" to R.string.web_sort_preview_btn,
            "sortApplyBtn" to R.string.web_sort_apply_btn,
            "sortCancelBtn" to R.string.web_sort_cancel_btn,
            "sortPreviewBanner" to R.string.web_sort_preview_banner,
            "sortNoChanges" to R.string.web_sort_no_changes,
            "sortApplied" to R.string.web_sort_applied,
            "sortNeedSelection" to R.string.web_sort_need_selection,
            "tabRemote" to R.string.web_tab_remote,
            "playInPip" to R.string.web_play_in_pip,
            "playingInPip" to R.string.web_playing_in_pip,
            "filtersToggle" to R.string.web_filters_toggle,
            "remoteTitle" to R.string.web_remote_title,
            "remoteBringFront" to R.string.web_remote_bring_front,
            "remoteNoPlayback" to R.string.web_remote_no_playback,
            "remoteVolUp" to R.string.web_remote_vol_up,
            "remoteVolDown" to R.string.web_remote_vol_down,
            "remoteMute" to R.string.web_remote_mute,
            "remoteLongOk" to R.string.web_remote_long_ok,
            "remotePipAudio" to R.string.web_remote_pip_audio,
            "remotePipSwap" to R.string.web_remote_pip_swap,
            "remotePipClose" to R.string.web_remote_pip_close,
            "tabStats" to R.string.web_tab_stats,
            "statsTitle" to R.string.watch_stats_title,
            "statsTotal" to R.string.watch_stats_total,
            "statsToday" to R.string.watch_stats_today,
            "statsWeek" to R.string.watch_stats_week,
            "statsSources" to R.string.watch_stats_sources,
            "statsTopChannels" to R.string.watch_stats_top_channels,
            "statsTopCategories" to R.string.watch_stats_top_categories,
            "statsClear" to R.string.watch_stats_clear,
            "statsEmpty" to R.string.watch_stats_empty,
            "xmltvSectionTitle" to R.string.web_xmltv_section_title,
            "xmltvNameHint" to R.string.web_xmltv_name_hint,
            "xmltvUrlHint" to R.string.web_xmltv_url_hint,
            "xmltvAddBtn" to R.string.web_xmltv_add_btn,
            "xmltvEmpty" to R.string.web_xmltv_empty,
            "xmltvAdded" to R.string.web_xmltv_added,
            "xmltvUpdated" to R.string.web_xmltv_updated,
            "remoteTextTitle" to R.string.web_remote_text_title,
            "remoteTextHint" to R.string.web_remote_text_hint,
            "remoteTextAppend" to R.string.web_remote_text_append,
            "remoteTextReplace" to R.string.web_remote_text_replace,
            "remoteTextSubmit" to R.string.web_remote_text_submit,
            "remoteTextClear" to R.string.web_remote_text_clear,
            "remoteTextNoInput" to R.string.web_remote_text_no_input,
            "youtubePipTitle" to R.string.web_youtube_pip_title,
            "youtubePipHint" to R.string.web_youtube_pip_hint,
            "youtubePipStart" to R.string.web_youtube_pip_start,
            "youtubePipStop" to R.string.web_youtube_pip_stop,
            "youtubePipInvalid" to R.string.web_youtube_pip_invalid,
            "tabYoutube" to R.string.web_tab_youtube,
            "ytLiveTitle" to R.string.web_yt_live_title,
            "ytScanBtn" to R.string.web_yt_scan_btn,
            "ytChannelsTitle" to R.string.web_yt_channels_title,
            "ytAddHint" to R.string.web_yt_add_hint,
            "ytAddBtn" to R.string.web_yt_add_btn,
            "ytCsvBtn" to R.string.web_yt_csv_btn,
            "ytOAuthTitle" to R.string.web_yt_oauth_title,
            "ytOAuthSave" to R.string.web_yt_oauth_save,
            "ytOAuthConnect" to R.string.web_yt_oauth_connect,
            "ytOAuthSync" to R.string.web_yt_oauth_sync,
            "ytOAuthLogout" to R.string.web_yt_oauth_logout,
            "ytPlayFullscreen" to R.string.web_yt_play_fullscreen,
            "ytPlayPip" to R.string.web_yt_play_pip,
        )
        private const val MAX_HEALTH_CHECK_KEYS = 1000
        private const val KATALOG_TARAMA_SAYFA_BOYUTU = 2000
        private val IZINLI_KUMANDA_TUSLARI = setOf(
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_CHANNEL_UP,
            KeyEvent.KEYCODE_CHANNEL_DOWN,
            KeyEvent.KEYCODE_INFO,
            KeyEvent.KEYCODE_GUIDE,
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_TV_INPUT,
            KeyEvent.KEYCODE_SETTINGS,
            KeyEvent.KEYCODE_LAST_CHANNEL,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_PROG_RED,
            KeyEvent.KEYCODE_PROG_GREEN,
            KeyEvent.KEYCODE_PROG_YELLOW,
            KeyEvent.KEYCODE_PROG_BLUE,
            KeyEvent.KEYCODE_0,
            KeyEvent.KEYCODE_1,
            KeyEvent.KEYCODE_2,
            KeyEvent.KEYCODE_3,
            KeyEvent.KEYCODE_4,
            KeyEvent.KEYCODE_5,
            KeyEvent.KEYCODE_6,
            KeyEvent.KEYCODE_7,
            KeyEvent.KEYCODE_8,
            KeyEvent.KEYCODE_9,
        )
    }
}
